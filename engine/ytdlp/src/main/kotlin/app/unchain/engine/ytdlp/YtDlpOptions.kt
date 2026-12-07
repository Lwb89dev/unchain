package app.unchain.engine.ytdlp

import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.Container
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.QualityPreset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/** Where the native helpers live on this device. */
data class YtDlpEnvironment(
    /** A directory holding executables named `ffmpeg` and `ffprobe`. */
    val ffmpegDir: File,
    /** The QuickJS executable. */
    val jsRuntime: File,
    val cacheDir: File,
)

data class FormatSelection(val format: String, val sort: List<String>, val mergeInto: String?)

/**
 * Builds the option dictionary for yt-dlp. Only values chosen here reach it: nothing from a
 * link, a deep link or remote metadata can add an option.
 */
class YtDlpOptions(private val settings: () -> AppSettings, private val environment: YtDlpEnvironment) {

    private fun JsonObjectBuilder.base() {
        val current = settings()
        put("quiet", true)
        put("no_color", true)
        put("noplaylist", true)
        put("socket_timeout", current.readTimeoutSeconds)
        current.proxy.url?.let { put("proxy", it) }
        putJsonObject("js_runtimes") { putJsonObject("quickjs") { put("path", environment.jsRuntime.absolutePath) } }
        // The challenge solver ships with the app: never fetch code at run time.
        putJsonArray("remote_components") {}
        put("ffmpeg_location", environment.ffmpegDir.absolutePath)
        put("cachedir", environment.cacheDir.absolutePath)
        put("enable_file_urls", false)
        // The bundled ffmpeg has no networking, so streams are fetched by yt-dlp itself.
        put("hls_prefer_native", true)
        put("updatetime", false)
        put("retries", 3)
        put("fragment_retries", 5)
        put("extractor_retries", 2)
        // A missing fragment must fail the download, not silently shorten the video.
        put("skip_unavailable_fragments", false)
    }

    fun forExtraction(): JsonObject = buildJsonObject {
        base()
        put("skip_download", true)
        put("extract_flat", "in_playlist")
        put("playlistend", MAX_PLAYLIST_ENTRIES)
    }

    fun forDownload(options: DownloadOptions, workDir: File): JsonObject = buildJsonObject {
        base()
        val selection = selection(options)
        put("format", selection.format)
        if (selection.sort.isNotEmpty()) putJsonArray("format_sort") { selection.sort.forEach { add(it) } }
        selection.mergeInto?.let { put("merge_output_format", it) }
        // Fixed names inside a private per-task directory: remote titles never become paths.
        putJsonObject("paths") {
            put("home", workDir.absolutePath)
            put("temp", workDir.absolutePath)
        }
        putJsonObject("outtmpl") { put("default", "media.%(ext)s") }
        put("continuedl", true)
        put("concurrent_fragment_downloads", 3)
        val limit = settings().bandwidthLimitKbps
        if (limit > 0) put("ratelimit", limit * 1024L)
        val languages = options.subtitleLanguages.filter { LANGUAGE.matches(it) }
        if (languages.isNotEmpty()) {
            put("writesubtitles", true)
            put("writeautomaticsub", true)
            putJsonArray("subtitleslangs") { languages.forEach { add(it) } }
            put("subtitlesformat", "vtt/srt/best")
        }
        if (options.saveThumbnail) put("writethumbnail", true)
    }

    fun selection(options: DownloadOptions): FormatSelection {
        val videoId = options.videoFormatId?.takeIf { FORMAT_ID.matches(it) }
        val audioId = options.audioFormatId?.takeIf { FORMAT_ID.matches(it) }
        val language = options.audioLanguage?.takeIf { LANGUAGE.matches(it) }
        val inLanguage = language?.let { "ba[language^=$it]" }

        if (options.wantsAudioOnly) {
            val format = audioId ?: listOfNotNull(inLanguage, "ba", "b").joinToString("/")
            val sort = when (options.audioFormat) {
                AudioFormat.AAC, AudioFormat.M4A -> listOf("acodec:aac")
                AudioFormat.OPUS -> listOf("acodec:opus")
                else -> emptyList()
            }
            return FormatSelection(format, sort, null)
        }

        fun height(presetLimit: Int) = "res:${minOf(options.maxHeight ?: presetLimit, presetLimit)}"
        val compatibleCodecs = listOf("vcodec:h264", "acodec:aac")
        val sort = when (options.preset) {
            QualityPreset.NOSTR_COMPATIBLE -> listOf("res:${options.maxHeight ?: 1080}") + compatibleCodecs
            QualityPreset.MAX_COMPATIBILITY -> listOf(height(720)) + compatibleCodecs
            QualityPreset.DATA_SAVER -> listOf(height(480)) + compatibleCodecs + "+size" + "+br"
            QualityPreset.SMALL_FILE -> listOf(height(360)) + compatibleCodecs + "+size" + "+br"
            QualityPreset.ORIGINAL, QualityPreset.AUDIO_ONLY -> listOfNotNull(options.maxHeight?.let { "res:$it" })
            QualityPreset.CUSTOM -> listOfNotNull(options.maxHeight?.let { "res:$it" }) + when (options.container) {
                Container.MP4 -> compatibleCodecs
                Container.WEBM -> listOf("vcodec:vp9", "acodec:opus")
                else -> emptyList()
            }
        }
        val mergeInto = when {
            options.preset == QualityPreset.ORIGINAL || options.preset == QualityPreset.CUSTOM -> when (options.container) {
                Container.MP4 -> "mp4/mkv"
                Container.WEBM -> "webm/mkv"
                Container.MKV -> "mkv"
                Container.AUTO -> null
            }
            else -> "mp4/mkv"
        }
        val format = when {
            videoId != null && audioId != null -> "$videoId+$audioId"
            videoId != null -> "$videoId+${inLanguage ?: "ba"}/$videoId"
            audioId != null -> "bv*+$audioId/$audioId"
            inLanguage != null -> "bv*+$inLanguage/bv*+ba/b"
            else -> "bv*+ba/b"
        }
        return FormatSelection(format, sort, mergeInto)
    }

    companion object {
        const val MAX_PLAYLIST_ENTRIES = 500

        // Format ids come from the remote site: only plain ids may enter the selector language.
        private val FORMAT_ID = Regex("[A-Za-z0-9_.=~-]{1,80}")
        private val LANGUAGE = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,2}")
    }
}
