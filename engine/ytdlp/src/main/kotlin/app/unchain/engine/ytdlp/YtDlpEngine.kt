package app.unchain.engine.ytdlp

import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.Analysis
import app.unchain.core.model.DownloadEngine
import app.unchain.core.model.EngineKind
import app.unchain.core.model.EnginePhase
import app.unchain.core.model.EngineProgress
import app.unchain.core.model.EngineRequest
import app.unchain.core.model.EngineResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.util.concurrent.Executors

/** Turns yt-dlp's messages into causes the app can explain and act on. */
object YtDlpErrors {
    private val rules: List<Pair<ErrorCode, List<String>>> = listOf(
        ErrorCode.DRM_PROTECTED to listOf("drm protected", "drm-protected", "is drm", "uses drm"),
        ErrorCode.UNSUPPORTED_URL to listOf("unsupported url", "no video could be found", "no media found", "no video formats found"),
        ErrorCode.RATE_LIMITED to listOf("http error 429", "too many requests", "rate-limit", "rate limit"),
        ErrorCode.ACCESS_RESTRICTED to listOf(
            "sign in", "log in", "login", "logged-in", "private video", "is private", "members-only", "members only",
            "confirm your age", "age-restricted", "not available in your country", "geo restrict", "geo-restrict",
            "http error 401", "http error 403", "authentication", "registered users", "cookies", "premium",
            "purchase", "tls fingerprint", "impersonat", "is blocked", "been blocked",
        ),
        ErrorCode.NOT_FOUND to listOf(
            "http error 404", "http error 410", "video unavailable", "has been removed", "does not exist",
            "no longer available", "not available", "this video is unavailable", "account has been terminated",
        ),
        ErrorCode.STORAGE_FULL to listOf("no space left", "enospc"),
        ErrorCode.SERVER_UNAVAILABLE to listOf("http error 500", "http error 502", "http error 503", "http error 504"),
        ErrorCode.TIMEOUT to listOf("timed out", "timeout"),
        ErrorCode.NETWORK to listOf(
            "unable to download", "urlopen error", "connection", "network is unreachable", "name resolution",
            "no address associated", "failed to resolve", "ssl", "incompleteread", "remote end closed",
            "did not get any data blocks", "proxy",
        ),
        ErrorCode.PROCESSING_FAILED to listOf("ffmpeg", "postprocessing", "conversion failed"),
    )

    fun map(message: String): UnchainException {
        val clean = message.removePrefix("ERROR: ").trim()
        val lower = clean.lowercase()
        val code = rules.firstOrNull { (_, needles) -> needles.any { it in lower } }?.first ?: ErrorCode.EXTRACTOR_FAILED
        return UnchainException(code, clean.take(600))
    }
}

/** Runs blocking Python calls so that cancelling the coroutine stops them. */
class YtDlpRunner(private val bridge: YtDlpBridge) {
    private val threads = Executors.newCachedThreadPool { task -> Thread(task, "yt-dlp").apply { isDaemon = true } }

    private suspend fun invoke(call: YtDlpCall, block: () -> String): JsonObject {
        val done = CompletableDeferred<String>()
        threads.execute { done.completeWith(runCatching(block)) }
        val raw = try {
            done.await()
        } catch (error: CancellationException) {
            call.markCancelled()
            bridge.cancel(call.id)
            // Give it a moment to let go of its files before anyone else touches them.
            withContext(NonCancellable) { withTimeoutOrNull(15_000) { done.join() } }
            throw error
        } catch (error: Exception) {
            AppLog.w("YtDlp", "bridge failure: ${error.message}")
            throw UnchainException(ErrorCode.EXTRACTOR_FAILED, error.message, error)
        }
        val answer = Json.parseToJsonElement(raw) as JsonObject
        (answer["error"] as? JsonPrimitive)?.let { throw YtDlpErrors.map(it.content) }
        return answer["ok"] as? JsonObject ?: throw UnchainException(ErrorCode.EXTRACTOR_FAILED, "empty answer from yt-dlp")
    }

    suspend fun extract(url: String, options: JsonObject): JsonObject {
        val call = YtDlpCall { event -> parse(event)?.let(::log) }
        return invoke(call) { bridge.extract(url, options.toString(), call) }
    }

    suspend fun download(url: String, options: JsonObject, onEvent: (JsonObject) -> Unit): JsonObject {
        val call = YtDlpCall { event -> parse(event)?.let { if (!log(it)) onEvent(it) } }
        return invoke(call) { bridge.download(url, options.toString(), call) }
    }

    private fun parse(event: String): JsonObject? = runCatching { Json.parseToJsonElement(event) as JsonObject }.getOrNull()

    /** Keeps yt-dlp's warnings in the (redacted) diagnostic log. Returns false for other events. */
    private fun log(event: JsonObject): Boolean {
        if ((event["status"] as? JsonPrimitive)?.content != "log") return false
        AppLog.i("yt-dlp", (event["message"] as? JsonPrimitive)?.content.orEmpty())
        return true
    }
}

/** Sums the progress of the separate files (video, audio) that make up one download. */
internal class ProgressAggregator {
    private data class Part(val done: Long, val total: Long?)

    private val parts = LinkedHashMap<String, Part>()

    fun update(event: JsonObject): EngineProgress? {
        fun number(key: String) = (event[key] as? JsonPrimitive)?.doubleOrNull
        val status = (event["status"] as? JsonPrimitive)?.content
        if (status == "processing") return EngineProgress(EnginePhase.MERGING)
        if (status != "downloading" && status != "finished") return null
        val name = (event["file"] as? JsonPrimitive)?.content ?: "media"
        // Subtitles and thumbnails would make the numbers jump.
        if (name.substringAfterLast('.').lowercase() in setOf("vtt", "srt", "ass", "jpg", "jpeg", "png", "webp")) return null
        val done = number("downloaded_bytes")?.toLong() ?: parts[name]?.done ?: 0
        val total = number("total_bytes")?.toLong()
            ?: number("total_bytes_estimate")?.toLong()
            ?: parts[name]?.total
            ?: done.takeIf { status == "finished" }
        parts[name] = Part(done, total)
        val doneSum = parts.values.sumOf { it.done }
        val totals = parts.values.map { it.total }
        val totalSum = if (totals.all { it != null }) totals.sumOf { it!! } else null
        val fragments = number("fragment_count")
        val fraction = when {
            totalSum != null && totalSum > 0 -> (doneSum.toDouble() / totalSum).toFloat()
            fragments != null && fragments > 0 -> (number("fragment_index")?.div(fragments))?.toFloat()
            else -> null
        }
        return EngineProgress(
            phase = EnginePhase.DOWNLOADING,
            bytesDone = doneSum,
            bytesTotal = totalSum,
            bytesPerSecond = number("speed")?.toLong(),
            etaSeconds = number("eta")?.toLong(),
            fraction = fraction?.coerceIn(0f, 1f),
        )
    }
}

class YtDlpDownloadEngine(private val runner: YtDlpRunner, private val options: YtDlpOptions) : DownloadEngine {
    override val kind = EngineKind.YTDLP

    override suspend fun analyze(url: String): Analysis =
        InfoParser.parse(runner.extract(url, options.forExtraction()), url)

    override suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult {
        val aggregator = ProgressAggregator()
        val answer = runner.download(request.url, options.forDownload(request.options, request.workDir)) { event ->
            aggregator.update(event)?.let(onProgress)
        }
        val workDir = request.workDir.canonicalFile

        // The paths come back from the engine: accept them only inside the task's own directory.
        fun inside(path: String?): File? = path?.let { File(it).canonicalFile }
            ?.takeIf { it.isFile && it.path.startsWith(workDir.path + File.separator) }

        fun text(key: String) = (answer[key] as? JsonPrimitive)?.content

        val file = inside(text("file")) ?: throw UnchainException(ErrorCode.EXTRACTOR_FAILED, "yt-dlp reported no output file")
        val info = (answer["info"] as? JsonObject)?.let { InfoParser.single(it, request.url) }
            ?: request.info
            ?: throw UnchainException(ErrorCode.EXTRACTOR_FAILED, "yt-dlp reported no information")
        val subtitles = (answer["subtitles"] as? JsonArray).orEmptyList().mapNotNull { inside((it as? JsonPrimitive)?.content) }
        return EngineResult(
            file = file,
            info = info.copy(playlistTitle = info.playlistTitle ?: request.info?.playlistTitle),
            subtitles = subtitles,
            thumbnail = inside(text("thumbnail")),
        )
    }

    private fun JsonArray?.orEmptyList(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()
}
