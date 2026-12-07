package app.unchain.core.model

import app.unchain.core.common.ErrorCode
import kotlinx.serialization.Serializable

enum class TaskState {
    PENDING,
    EXTRACTING,
    DOWNLOADING,
    PAUSED,
    MERGING,
    TRANSCODING,
    HASHING,
    AWAITING_SIGNATURE,
    UPLOADING,
    VERIFYING,
    PUBLISHING,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    /** The pipeline is working on it right now. */
    val isRunning: Boolean
        get() = this in setOf(EXTRACTING, DOWNLOADING, MERGING, TRANSCODING, HASHING, AWAITING_SIGNATURE, UPLOADING, VERIFYING, PUBLISHING)

    val isFinished: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

enum class PipelineMode {
    DOWNLOAD_ONLY,
    DOWNLOAD_AND_BLOSSOM,
    DOWNLOAD_AND_PUBLISH,
    /** Keeps no local copy, and deletes the temporary one only after the upload is verified. */
    BLOSSOM_ONLY,
    ;

    val uploads: Boolean get() = this != DOWNLOAD_ONLY
}

enum class UploadPolicy { PRIMARY_ONLY, PRIMARY_AND_BACKUP, ALL_SERVERS, MANUAL, FAILOVER }

enum class QualityPreset { ORIGINAL, NOSTR_COMPATIBLE, MAX_COMPATIBILITY, DATA_SAVER, SMALL_FILE, AUDIO_ONLY, CUSTOM }

enum class Container { AUTO, MP4, WEBM, MKV }

enum class AudioFormat(val extension: String?) {
    ORIGINAL(null), MP3("mp3"), AAC("aac"), M4A("m4a"), OPUS("opus"), FLAC("flac"), WAV("wav");

    val lossy: Boolean get() = this == MP3 || this == AAC || this == M4A || this == OPUS
}

@Serializable
data class DownloadOptions(
    val preset: QualityPreset = QualityPreset.NOSTR_COMPATIBLE,
    /** Upper bound on the video height; null means no limit beyond the preset's own. */
    val maxHeight: Int? = null,
    val container: Container = Container.AUTO,
    val audioOnly: Boolean = false,
    val audioFormat: AudioFormat = AudioFormat.ORIGINAL,
    val videoFormatId: String? = null,
    val audioFormatId: String? = null,
    val audioLanguage: String? = null,
    val subtitleLanguages: List<String> = emptyList(),
    val embedSubtitles: Boolean = false,
    val saveThumbnail: Boolean = true,
    val embedMetadata: Boolean = true,
    val startSeconds: Double? = null,
    val endSeconds: Double? = null,
    val maxSizeBytes: Long? = null,
) {
    val wantsAudioOnly: Boolean get() = audioOnly || preset == QualityPreset.AUDIO_ONLY
}

/** What the user asked for; becomes a [TransferTask]. */
data class TransferRequest(
    val url: String,
    val mode: PipelineMode,
    val options: DownloadOptions,
    val info: MediaInfo? = null,
    /** Ordered upload targets; empty means "use the account's list and the default policy". */
    val servers: List<String> = emptyList(),
    val uploadPolicy: UploadPolicy? = null,
    /** Set when re-using a file that is already in the library. */
    val mediaId: Long? = null,
)

@Serializable
data class TransferTask(
    val id: Long = 0,
    val url: String,
    val engine: EngineKind,
    val mode: PipelineMode,
    val options: DownloadOptions,
    val state: TaskState = TaskState.PENDING,
    val priority: Int = 0,
    val title: String? = null,
    val thumbnailUrl: String? = null,
    val info: MediaInfo? = null,
    /** The identity this task uploads as. Fixed at creation so accounts never mix. */
    val ownerPubkey: String? = null,
    val servers: List<String> = emptyList(),
    val uploadPolicy: UploadPolicy = UploadPolicy.PRIMARY_ONLY,
    // Checkpoints: a stage that has a result is never executed again.
    val downloadedPath: String? = null,
    val outputPath: String? = null,
    val sha256: String? = null,
    val mime: String? = null,
    val mediaId: Long? = null,
    val uploadedServers: List<String> = emptyList(),
    val resultUrl: String? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    val attempts: Int = 0,
    val nextAttemptAt: Long? = null,
    val errorCode: ErrorCode? = null,
    val errorDetail: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Live, unpersisted numbers for a running task. */
data class TransferProgress(
    val bytesDone: Long = 0,
    val bytesTotal: Long? = null,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    /** 0..1 when it can be computed. */
    val fraction: Float? = null,
)
