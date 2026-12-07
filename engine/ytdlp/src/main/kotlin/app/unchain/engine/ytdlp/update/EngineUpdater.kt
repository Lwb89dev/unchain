package app.unchain.engine.ytdlp.update

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.Sha256
import app.unchain.core.common.UnchainException
import app.unchain.core.common.asUnchain
import app.unchain.core.common.await
import app.unchain.core.model.EngineChannel
import app.unchain.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

data class EngineRelease(
    val version: String,
    val channel: EngineChannel,
    val archiveUrl: String,
    val checksumsUrl: String,
    val signatureUrl: String,
)

/**
 * Installs newer yt-dlp releases next to the one bundled in the app. A release is used only if
 * its checksum list is signed by the yt-dlp release key, the archive matches that list, and the
 * version inside the archive is the one that was announced. Nothing else is ever executed.
 */
class EngineUpdater(
    private val clients: HttpClients,
    private val directory: File,
    private val bundledVersion: () -> String,
    private val signingKey: ByteArray = defaultSigningKey(),
    private val apiBase: String = "https://api.github.com",
    private val downloadHost: String = "github.com",
) {
    private val current = File(directory, "current")
    private val previous = File(directory, "previous")

    private fun repository(channel: EngineChannel) = when (channel) {
        EngineChannel.STABLE -> "yt-dlp/yt-dlp"
        EngineChannel.NIGHTLY -> "yt-dlp/yt-dlp-nightly-builds"
    }

    private fun archiveOf(version: String) = File(directory, "$version/yt-dlp.zip")

    private fun read(pointer: File): String? =
        pointer.takeIf { it.isFile }?.readText()?.trim()?.takeIf { VERSION.matches(it) && archiveOf(it).isFile }

    /** The installed update in use, or null when the bundled engine is. */
    fun activeVersion(): String? = read(current)?.takeIf { compare(it, bundledVersion()) > 0 }

    fun activeArchive(): File? = activeVersion()?.let(::archiveOf)

    fun canRollback(): Boolean = activeVersion() != null

    private fun point(pointer: File, version: String?) {
        directory.mkdirs()
        if (version == null) {
            pointer.delete()
            return
        }
        val temporary = File(directory, pointer.name + ".tmp").apply { writeText(version) }
        Files.move(temporary.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Goes back to the previous update, or to the bundled engine. */
    fun rollback() {
        val back = read(previous)?.takeIf { it != read(current) }
        point(current, back)
        point(previous, null)
        cleanUp()
    }

    private suspend fun bytes(url: String, limit: Int): ByteArray = withContext(Dispatchers.IO) {
        try {
            clients.trusted().newCall(Request.Builder().url(url).header("Accept", "*/*").build()).await().use { response ->
                if (!response.isSuccessful) {
                    val code = if (response.code == 403 || response.code == 429) ErrorCode.RATE_LIMITED else ErrorCode.SERVER_UNAVAILABLE
                    throw UnchainException(code, "update server answered HTTP ${response.code}")
                }
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                val input = response.body.byteStream()
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > limit) throw UnchainException(ErrorCode.TOO_LARGE, "update file is unexpectedly large")
                }
                output.toByteArray()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw error.asUnchain()
        }
    }

    suspend fun latest(channel: EngineChannel): EngineRelease {
        val repository = repository(channel)
        val json = Json.parseToJsonElement(
            bytes("$apiBase/repos/$repository/releases/latest", MAX_METADATA).decodeToString(),
        ).jsonObject
        val version = json["tag_name"]?.jsonPrimitive?.content?.takeIf { VERSION.matches(it) }
            ?: throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "unexpected release tag")
        val assets = json["assets"]?.jsonArray.orEmpty().associate {
            val asset = it.jsonObject
            asset.getValue("name").jsonPrimitive.content to asset.getValue("browser_download_url").jsonPrimitive.content
        }

        fun asset(name: String): String {
            val url = assets[name] ?: throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "the release has no $name")
            val parsed = url.toHttpUrlOrNull()
            // Only the official release downloads of the repository we asked about.
            if (parsed == null || parsed.host != downloadHost || !parsed.encodedPath.startsWith("/$repository/releases/download/")) {
                throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "unexpected download location")
            }
            return url
        }
        return EngineRelease(version, channel, asset("yt-dlp"), asset("SHA2-256SUMS"), asset("SHA2-256SUMS.sig"))
    }

    /** The release worth installing on this channel, or null when already up to date. */
    suspend fun available(channel: EngineChannel): EngineRelease? {
        val release = latest(channel)
        val using = activeVersion() ?: bundledVersion()
        return release.takeIf { it.version != using && compare(it.version, bundledVersion()) > 0 }
    }

    suspend fun install(release: EngineRelease): String = withContext(Dispatchers.IO) {
        require(VERSION.matches(release.version))
        if (compare(release.version, bundledVersion()) <= 0) {
            throw UnchainException(ErrorCode.SERVER_INCOMPATIBLE, "this release is not newer than the bundled engine")
        }
        val checksums = bytes(release.checksumsUrl, MAX_METADATA)
        val signature = bytes(release.signatureUrl, MAX_METADATA)
        if (!OpenPgp.verify(checksums, signature, OpenPgp.publicKeys(signingKey))) {
            throw UnchainException(ErrorCode.HASH_MISMATCH, "the release signature is not valid")
        }
        val expected = checksums.decodeToString().lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size == 2 && it[1] == "yt-dlp" }?.get(0)
            ?: throw UnchainException(ErrorCode.HASH_MISMATCH, "the signed list does not name the engine")

        val staging = File(directory, "staging").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val archive = File(staging, "yt-dlp.zip")
            archive.writeBytes(bytes(release.archiveUrl, MAX_ARCHIVE))
            if (Sha256.of(archive).hex != expected.lowercase()) {
                throw UnchainException(ErrorCode.HASH_MISMATCH, "the download does not match the signed checksum")
            }
            val inside = versionInside(archive)
            if (inside != release.version) {
                throw UnchainException(ErrorCode.HASH_MISMATCH, "the archive is version $inside, not ${release.version}")
            }
            archive.setReadOnly()
            val target = File(directory, release.version)
            target.deleteRecursively()
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            staging.deleteRecursively()
        }
        val before = read(current)
        point(current, release.version)
        point(previous, before?.takeIf { it != release.version })
        cleanUp()
        AppLog.i("EngineUpdater", "installed yt-dlp ${release.version}")
        release.version
    }

    private fun versionInside(archive: File): String? = ZipFile(archive).use { zip ->
        val entry = zip.getEntry("yt_dlp/version.py") ?: return null
        val text = zip.getInputStream(entry).use { it.readNBytesCompat(MAX_VERSION_FILE) }.decodeToString()
        Regex("__version__\\s*=\\s*'([^']+)'").find(text)?.groupValues?.get(1)
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4_096)
        while (output.size() < limit) {
            val read = read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun cleanUp() {
        val keep = setOfNotNull(read(current), read(previous))
        directory.listFiles { file -> file.isDirectory && VERSION.matches(file.name) && file.name !in keep }
            ?.forEach { it.deleteRecursively() }
    }

    private fun kotlinx.serialization.json.JsonArray?.orEmpty() = this ?: kotlinx.serialization.json.JsonArray(emptyList())

    companion object {
        private val VERSION = Regex("\\d{4}\\.\\d{1,2}\\.\\d{1,2}(\\.\\d{1,10})?")
        private const val MAX_METADATA = 512 * 1024
        private const val MAX_ARCHIVE = 40 * 1024 * 1024
        private const val MAX_VERSION_FILE = 16 * 1024

        /** Numeric comparison, so that 2026.12.6 and 2026.12.06 are the same version. */
        fun compare(first: String, second: String): Int {
            val a = first.split('.').map { it.toLongOrNull() ?: 0 }
            val b = second.split('.').map { it.toLongOrNull() ?: 0 }
            for (index in 0 until maxOf(a.size, b.size)) {
                val result = a.getOrElse(index) { 0 }.compareTo(b.getOrElse(index) { 0 })
                if (result != 0) return result
            }
            return 0
        }

        /** The public key of the yt-dlp release signer (AC0C BBE6 848D 6A87 3464 AF4E 57CF 6593 3B5A 7581). */
        fun defaultSigningKey(): ByteArray = EngineUpdater::class.java
            .getResourceAsStream("/app/unchain/engine/ytdlp/yt-dlp-signing.asc")!!
            .use { it.readBytes() }
    }
}
