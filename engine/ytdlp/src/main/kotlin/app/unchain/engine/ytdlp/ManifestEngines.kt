package app.unchain.engine.ytdlp

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.asUnchain
import app.unchain.core.common.await
import app.unchain.core.model.Analysis
import app.unchain.core.model.DownloadEngine
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EngineProgress
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.EngineResult
import app.unchain.core.model.MediaInfo
import app.unchain.core.network.HttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Recognises protected streams so they are refused with a clear reason. We never bypass DRM. */
object DrmDetector {
    private val HLS_DRM_FORMATS = listOf("com.apple.streamingkeydelivery", "com.microsoft.playready", "urn:uuid:", "widevine")

    fun isProtectedHls(playlist: String): Boolean = playlist.lineSequence()
        .filter { it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:") }
        .any { line ->
            val lower = line.lowercase()
            "method=sample-aes" in lower || HLS_DRM_FORMATS.any { it in lower }
        }

    fun isProtectedDash(manifest: String): Boolean = Regex("<(\\w+:)?ContentProtection[\\s>/]").containsMatchIn(manifest)

    fun firstVariant(master: String): String? {
        val lines = master.lineSequence().map { it.trim() }.toList()
        val index = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        if (index < 0) return null
        return lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
    }
}

/**
 * HLS and DASH manifests. The manifest is checked for protection first; the segments are then
 * fetched by yt-dlp's native downloaders.
 */
class ManifestDownloadEngine(
    override val kind: EngineKind,
    private val clients: HttpClients,
    private val delegate: DownloadEngine,
) : DownloadEngine {
    init {
        require(kind == EngineKind.HLS || kind == EngineKind.DASH)
    }

    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        try {
            clients.guarded().newCall(Request.Builder().url(url).build()).await().use { response ->
                if (!response.isSuccessful) {
                    val code = if (response.code == 404) ErrorCode.NOT_FOUND else ErrorCode.ACCESS_RESTRICTED
                    throw UnchainException(code, "HTTP ${response.code}")
                }
                // A manifest is a small text file; never read more than this.
                response.peekBody(MAX_MANIFEST).string()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw error.asUnchain()
        }
    }

    private suspend fun check(url: String) {
        val manifest = fetch(url)
        val protected = if (kind == EngineKind.DASH) {
            DrmDetector.isProtectedDash(manifest)
        } else {
            DrmDetector.isProtectedHls(manifest) || DrmDetector.firstVariant(manifest)
                ?.let { url.toHttpUrlOrNull()?.resolve(it) }
                ?.let { DrmDetector.isProtectedHls(fetch(it.toString())) } == true
        }
        if (protected) throw UnchainException(ErrorCode.DRM_PROTECTED)
    }

    private fun own(info: MediaInfo) = info.copy(engine = kind)

    override suspend fun analyze(url: String): Analysis {
        check(url)
        return when (val result = delegate.analyze(url)) {
            is Analysis.Single -> Analysis.Single(own(result.info))
            is Analysis.Playlist -> result
        }
    }

    override suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult {
        check(request.url)
        val result = delegate.download(request, onProgress)
        return result.copy(info = own(result.info))
    }

    private companion object {
        const val MAX_MANIFEST = 2L * 1024 * 1024
    }
}
