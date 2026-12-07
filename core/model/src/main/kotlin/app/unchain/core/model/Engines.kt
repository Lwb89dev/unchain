package app.unchain.core.model

import java.io.File

/** Phases an engine can report while it works. */
enum class EnginePhase { EXTRACTING, DOWNLOADING, MERGING }

data class EngineRequest(
    val url: String,
    val options: DownloadOptions,
    /** Private directory for this task; partial files left here are used to resume. */
    val workDir: File,
    val info: MediaInfo? = null,
)

data class EngineProgress(
    val phase: EnginePhase,
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    val fraction: Float? = null,
)

data class EngineResult(
    val file: File,
    val info: MediaInfo,
    val subtitles: List<File> = emptyList(),
    val thumbnail: File? = null,
)

/**
 * One way of getting bytes for a URL. The pipeline only knows this interface, so engines can be
 * added or replaced without touching anything else.
 */
interface DownloadEngine {
    val kind: EngineKind

    suspend fun analyze(url: String): Analysis

    /** Cancelling the coroutine must stop all network and process activity. */
    suspend fun download(request: EngineRequest, onProgress: (EngineProgress) -> Unit): EngineResult
}

/** Turns any accepted URL into a description of what can be downloaded. */
interface MediaExtractor {
    suspend fun analyze(url: String): Analysis
}

data class VideoStream(
    val codec: String,
    val width: Int,
    val height: Int,
    val pixelFormat: String? = null,
    val fps: Double? = null,
    val rotation: Int = 0,
    val hdr: Boolean = false,
) {
    /** Dimensions as displayed, after applying the container's rotation. */
    val displayWidth: Int get() = if (rotation % 180 == 0) width else height
    val displayHeight: Int get() = if (rotation % 180 == 0) height else width
}

data class AudioStream(val codec: String, val channels: Int? = null, val sampleRate: Int? = null, val language: String? = null)

data class ProbeResult(
    /** FFmpeg's format name list, e.g. `mov,mp4,m4a,3gp,3g2,mj2`. */
    val format: String,
    val durationSeconds: Double?,
    val size: Long,
    val video: VideoStream?,
    val audio: AudioStream?,
)

sealed interface VideoAction {
    data object Copy : VideoAction
    data object Drop : VideoAction

    /** Re-encode to 8-bit H.264. Lossy, and announced to the user as such. */
    data class Transcode(val maxShortSide: Int, val bitrate: Int) : VideoAction
}

sealed interface AudioAction {
    data object Copy : AudioAction
    data class Encode(val format: AudioFormat, val bitrate: Int? = null) : AudioAction
}

data class ProcessingPlan(
    val video: VideoAction,
    val audio: AudioAction,
    /** Extension of the output file, which also selects the muxer. */
    val extension: String,
    val trimStart: Double? = null,
    val trimEnd: Double? = null,
    val metadata: Map<String, String> = emptyMap(),
    val subtitles: List<File> = emptyList(),
    val fastStart: Boolean = false,
    /** Picture to attach to an audio file as its cover. */
    val cover: File? = null,
) {
    val lossy: Boolean
        get() = video is VideoAction.Transcode || (audio as? AudioAction.Encode)?.format?.lossy == true
}

/** Merging, remuxing, converting and inspecting local files. Never touches the network. */
interface TranscodingEngine {
    suspend fun probe(file: File): ProbeResult

    suspend fun process(input: File, plan: ProcessingPlan, workDir: File, onProgress: (Float) -> Unit): File

    /** A JPEG frame and its blurhash, or nulls when the file has no decodable picture. */
    suspend fun thumbnail(file: File, output: File): ThumbnailResult?
}

data class ThumbnailResult(val file: File, val width: Int, val height: Int, val blurhash: String?)
