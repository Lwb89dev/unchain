package app.unchain.engine.downloader

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.FileNames
import app.unchain.core.common.MimeTypes
import app.unchain.core.common.Sha256
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.asUnchain
import app.unchain.core.common.await
import app.unchain.core.model.Analysis
import app.unchain.core.model.DownloadEngine
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EnginePhase
import app.unchain.core.model.EngineProgress
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.EngineResult
import app.unchain.core.model.FormatInfo
import app.unchain.core.model.MediaInfo
import app.unchain.core.network.HttpClients
import app.unchain.core.network.SpeedMeter
import app.unchain.core.network.Throttle
import app.unchain.protocol.blossom.BlobSource
import app.unchain.protocol.blossom.BlossomUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.net.URLDecoder

private fun fileTitle(url: String): String {
    val segment = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() } ?: "media"
    return segment.substringBeforeLast('.').ifBlank { segment }.take(150)
}

private fun dispositionName(header: String?): String? {
    if (header == null) return null
    Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let { match ->
        return runCatching { URLDecoder.decode(match.groupValues[1], "UTF-8") }.getOrNull()
    }
    return Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
}

/** A media file served over plain HTTP(S). */
class DirectHttpDownloadEngine(private val clients: HttpClients, throttle: Throttle) : DownloadEngine {
    override val kind = EngineKind.DIRECT_HTTP
    private val downloader = HttpFileDownloader(throttle)

    private data class Head(val mime: String, val size: Long?, val name: String?)

    private suspend fun head(url: String): Head {
        suspend fun request(builder: Request.Builder) = clients.guarded().newCall(builder.build()).await()
        var response = request(Request.Builder().url(url).head().header("Accept-Encoding", "identity"))
        // Plenty of servers refuse HEAD; ask for the first byte instead.
        if (!response.isSuccessful) {
            response.close()
            response = request(Request.Builder().url(url).header("Range", "bytes=0-0").header("Accept-Encoding", "identity"))
        }
        response.use {
            if (!response.isSuccessful) throw HttpFileDownloader.httpError(response)
            val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() ?: "application/octet-stream"
            val size = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: response.header("Content-Length")?.toLongOrNull().takeIf { response.code == 200 }
            return Head(mime, size, dispositionName(response.header("Content-Disposition")))
        }
    }

    override suspend fun analyze(url: String): Analysis = withContext(Dispatchers.IO) {
        val head = try {
            head(url)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw error.asUnchain()
        }
        val extension = MimeTypes.extensionFor(head.mime) ?: FileNames.extension(url.substringBefore('?'))
        val media = head.mime.startsWith("video/") || head.mime.startsWith("audio/") ||
            (head.mime == "application/octet-stream" && MimeTypes.forExtension(extension).let { it.startsWith("video/") || it.startsWith("audio/") })
        if (!media) throw UnchainException(ErrorCode.UNSUPPORTED_URL, "not a media file (${head.mime})")
        Analysis.Single(
            MediaInfo(
                sourceUrl = url,
                engine = kind,
                title = head.name?.substringBeforeLast('.') ?: fileTitle(url),
                webpageUrl = url,
                platform = UrlPolicy.hostOf(url),
                formats = listOf(FormatInfo(id = "direct", extension = extension, size = head.size)),
            ),
        )
    }

    override suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult {
        val info = request.info ?: (analyze(request.url) as Analysis.Single).info
        val part = File(request.workDir, "direct.part")
        try {
            downloader.download(clients.guarded(), request.url, part, onProgress)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw error.asUnchain()
        }
        val mime = MimeTypes.sniff(part)
        val extension = MimeTypes.extensionFor(mime) ?: info.formats.firstOrNull()?.extension ?: "bin"
        val file = File(request.workDir, FileNames.sanitize(info.title, extension))
        check(part.renameTo(file)) { "could not rename the downloaded file" }
        return EngineResult(file, info)
    }
}

/**
 * A content-addressed blob. Any server that has it will do, and the bytes are accepted only if
 * their SHA-256 matches the address.
 */
class BlossomDownloadEngine(
    private val clients: HttpClients,
    throttle: Throttle,
    /** Extra servers for a URI: the author's published list and the user's own. */
    private val serversFor: suspend (BlossomUri) -> List<String>,
) : DownloadEngine {
    override val kind = EngineKind.BLOSSOM
    private val downloader = HttpFileDownloader(throttle)

    private data class Target(val sha256: String, val extension: String, val candidates: List<String>)

    private suspend fun resolve(url: String): Target {
        val uri = BlossomUri.parse(url)
        if (uri != null) {
            val servers = (uri.servers + serversFor(uri)).distinct()
            if (servers.isEmpty()) throw UnchainException(ErrorCode.NO_SERVER, "no server is known for this blob")
            return Target(uri.sha256, uri.extension, servers.map { "$it/${uri.sha256}.${uri.extension}" })
        }
        val hash = BlossomUri.hashInUrl(url) ?: throw UnchainException(ErrorCode.INVALID_URL, "not a Blossom address")
        val extension = FileNames.extension(url.substringBefore('?').substringAfterLast('/'))
        val fallbacks = serversFor(BlossomUri(hash, extension)).map { "$it/$hash" }
        return Target(hash, extension, (listOf(url) + fallbacks).distinct())
    }

    override suspend fun analyze(url: String): Analysis = withContext(Dispatchers.IO) {
        val target = resolve(url)
        var last: UnchainException? = null
        for (candidate in target.candidates) {
            try {
                clients.guarded().newCall(Request.Builder().url(candidate).head().build()).await().use { response ->
                    if (!response.isSuccessful) throw HttpFileDownloader.httpError(response)
                    val mime = response.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    val extension = MimeTypes.extensionFor(mime) ?: target.extension
                    return@withContext Analysis.Single(
                        MediaInfo(
                            sourceUrl = url,
                            engine = kind,
                            title = target.sha256.take(16),
                            id = target.sha256,
                            webpageUrl = candidate,
                            platform = "Blossom",
                            formats = listOf(
                                FormatInfo(id = "blob", extension = extension, size = response.header("Content-Length")?.toLongOrNull()),
                            ),
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                last = error.asUnchain()
            }
        }
        throw last ?: UnchainException(ErrorCode.NOT_FOUND)
    }

    override suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult {
        val target = resolve(request.url)
        val info = request.info ?: (analyze(request.url) as Analysis.Single).info
        val part = File(request.workDir, "blob.part")
        var last: UnchainException? = null
        for (candidate in target.candidates) {
            try {
                downloader.download(clients.guarded(), candidate, part, onProgress)
                val actual = withContext(Dispatchers.IO) { Sha256.of(part).hex }
                if (actual != target.sha256) {
                    part.delete()
                    throw UnchainException(ErrorCode.HASH_MISMATCH, "${UrlPolicy.hostOf(candidate)} served different content")
                }
                val mime = MimeTypes.sniff(part)
                val extension = MimeTypes.extensionFor(mime) ?: target.extension
                val file = File(request.workDir, FileNames.sanitize(info.title, extension))
                check(part.renameTo(file)) { "could not rename the downloaded file" }
                return EngineResult(file, info)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                last = error.asUnchain()
                AppLog.i("BlossomDownload", "falling back after: ${last.message}")
            }
        }
        throw last ?: UnchainException(ErrorCode.NOT_FOUND)
    }
}

data class ImportedFile(val name: String, val source: BlobSource)

/** A file the user handed to the app through the system picker or the share sheet. */
class LocalFileImportEngine(private val open: (String) -> ImportedFile?) : DownloadEngine {
    override val kind = EngineKind.LOCAL_FILE

    private fun file(url: String): ImportedFile =
        open(url) ?: throw UnchainException(ErrorCode.FILE_MISSING, "the file is no longer accessible")

    override suspend fun analyze(url: String): Analysis = withContext(Dispatchers.IO) {
        val imported = file(url)
        val extension = FileNames.extension(imported.name)
        Analysis.Single(
            MediaInfo(
                sourceUrl = url,
                engine = kind,
                title = imported.name.substringBeforeLast('.').ifBlank { imported.name },
                formats = listOf(FormatInfo(id = "local", extension = extension, size = imported.source.length.takeIf { it >= 0 })),
            ),
        )
    }

    override suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult =
        withContext(Dispatchers.IO) {
            val imported = file(request.url)
            val info = request.info ?: (analyze(request.url) as Analysis.Single).info
            val target = File(request.workDir, FileNames.sanitize(info.title, FileNames.extension(imported.name)))
            val total = imported.source.length.takeIf { it >= 0 }
            val meter = SpeedMeter()
            var done = 0L
            imported.source.open().use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var lastReport = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 300) {
                            lastReport = now
                            onProgress(
                                EngineProgress(
                                    EnginePhase.DOWNLOADING, done, total, meter.update(done),
                                    fraction = total?.takeIf { it > 0 }?.let { (done.toDouble() / it).toFloat() },
                                ),
                            )
                        }
                    }
                }
            }
            EngineResult(target, info)
        }
}
