package app.unchain.engine.downloader

import app.unchain.core.model.AudioAction
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.Container
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.ProbeResult
import app.unchain.core.model.ProcessingPlan
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.VideoAction
import app.unchain.core.model.VideoStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/** Targets of the presets that aim at playing everywhere. */
data class CompatibilityTarget(val maxShortSide: Int, val maxBytes: Long?, val bitrateCeiling: Int)

/**
 * Decides what has to happen to a downloaded file. The rule is to do as little as possible:
 * keep the original, otherwise remux without re-encoding, and transcode only when a codec,
 * the resolution or the size limit leaves no other way.
 */
object ProcessingPlanner {

    private const val AUDIO_BITRATE = 128_000
    private val LADDER = listOf(2160 to 16_000_000, 1440 to 9_000_000, 1080 to 5_000_000, 720 to 2_800_000, 480 to 1_400_000, 360 to 800_000, 240 to 400_000)

    fun bitrateFor(shortSide: Int): Int = LADDER.lastOrNull { it.first >= shortSide }?.second ?: LADDER.first().second

    fun target(options: DownloadOptions): CompatibilityTarget? {
        fun limit(presetLimit: Int) = minOf(options.maxHeight ?: presetLimit, presetLimit)
        return when (options.preset) {
            QualityPreset.NOSTR_COMPATIBLE -> {
                val side = options.maxHeight ?: 1080
                CompatibilityTarget(side, options.maxSizeBytes, bitrateFor(side) * 8 / 5)
            }
            QualityPreset.MAX_COMPATIBILITY -> CompatibilityTarget(limit(720), options.maxSizeBytes, bitrateFor(limit(720)) * 8 / 5)
            QualityPreset.DATA_SAVER -> CompatibilityTarget(limit(480), options.maxSizeBytes, bitrateFor(limit(480)))
            QualityPreset.SMALL_FILE -> CompatibilityTarget(limit(360), options.maxSizeBytes ?: (25L * 1024 * 1024), bitrateFor(limit(360)))
            QualityPreset.ORIGINAL, QualityPreset.CUSTOM, QualityPreset.AUDIO_ONLY -> null
        }
    }

    /** Null means the downloaded file is already what was asked for. */
    fun plan(
        input: File,
        probe: ProbeResult,
        options: DownloadOptions,
        info: MediaInfo?,
        subtitles: List<File> = emptyList(),
        cover: File? = null,
    ): ProcessingPlan? {
        val extension = input.extension.lowercase()
        val metadata = if (options.embedMetadata && info != null) metadata(info) else emptyMap()
        val plan = when {
            options.wantsAudioOnly || probe.video == null -> audioPlan(probe, options, extension)
            else -> videoPlan(probe, options, extension, subtitles)
        }
        val trimmed = options.startSeconds != null || options.endSeconds != null
        val untouched = plan.video == VideoAction.Copy && plan.audio == AudioAction.Copy &&
            plan.extension == extension && !trimmed && plan.subtitles.isEmpty() &&
            // An MP4 meant for streaming gets its index moved to the front.
            !plan.fastStart
        val audioOnlyUntouched = plan.video == VideoAction.Drop && probe.video == null &&
            plan.audio == AudioAction.Copy && plan.extension == extension && !trimmed
        val needsMetadata = metadata.isNotEmpty() && plan.extension in TAGGABLE
        if ((untouched || audioOnlyUntouched) && !needsMetadata) return null
        val art = cover.takeIf { options.embedMetadata && plan.video == VideoAction.Drop && plan.extension in COVERABLE }
        return plan.copy(trimStart = options.startSeconds, trimEnd = options.endSeconds, metadata = metadata, cover = art)
    }

    private val COVERABLE = setOf("mp3", "m4a", "flac")
    private val TAGGABLE = setOf("mp4", "m4a", "mkv", "webm", "mp3", "flac", "opus", "ogg", "mov")

    private fun audioPlan(probe: ProbeResult, options: DownloadOptions, extension: String): ProcessingPlan {
        val codec = probe.audio?.codec?.lowercase().orEmpty()
        val native = when {
            codec == "aac" -> "m4a"
            codec == "mp3" -> "mp3"
            codec == "opus" -> "opus"
            codec == "vorbis" -> "ogg"
            codec == "flac" -> "flac"
            codec.startsWith("pcm") -> "wav"
            else -> "mka"
        }
        val format = options.audioFormat
        val alreadyThere = when (format) {
            AudioFormat.ORIGINAL -> true
            AudioFormat.MP3 -> codec == "mp3"
            AudioFormat.AAC, AudioFormat.M4A -> codec == "aac"
            AudioFormat.OPUS -> codec == "opus"
            AudioFormat.FLAC -> codec == "flac"
            AudioFormat.WAV -> codec == "pcm_s16le"
        }
        val action = if (alreadyThere) {
            AudioAction.Copy
        } else {
            AudioAction.Encode(
                format,
                when (format) {
                    AudioFormat.MP3 -> 192_000
                    AudioFormat.AAC, AudioFormat.M4A -> 160_000
                    AudioFormat.OPUS -> 128_000
                    else -> null
                },
            )
        }
        val output = format.extension ?: if (probe.video == null && extension in AUDIO_CONTAINERS) extension else native
        return ProcessingPlan(
            video = VideoAction.Drop,
            audio = action,
            extension = output,
            fastStart = output == "m4a" && (probe.video != null || action != AudioAction.Copy),
        )
    }

    private val AUDIO_CONTAINERS = setOf("m4a", "mp3", "opus", "ogg", "flac", "wav", "aac")

    private fun videoPlan(probe: ProbeResult, options: DownloadOptions, extension: String, subtitles: List<File>): ProcessingPlan {
        val video = probe.video!!
        val audioCodec = probe.audio?.codec?.lowercase()
        val target = target(options)
        val embedded = if (options.embedSubtitles) subtitles else emptyList()

        if (target == null) {
            val wanted = when (options.container) {
                Container.AUTO -> extension
                Container.MP4 -> "mp4"
                Container.MKV -> "mkv"
                Container.WEBM -> if (fitsWebm(video, audioCodec)) "webm" else extension
            }
            // Subtitles need a container that can hold them.
            val output = if (embedded.isNotEmpty() && wanted !in setOf("mp4", "mkv", "webm", "mov")) "mkv" else wanted
            return ProcessingPlan(VideoAction.Copy, AudioAction.Copy, output, subtitles = embedded, fastStart = output == "mp4" && extension != "mp4")
        }

        val shortSide = minOf(video.displayWidth, video.displayHeight)
        val h264 = video.codec.lowercase() == "h264"
        val eightBit420 = video.pixelFormat == null || video.pixelFormat in setOf("yuv420p", "yuvj420p", "nv12")
        val tooBig = target.maxBytes != null && probe.size > target.maxBytes
        val tooLarge = shortSide > target.maxShortSide
        val needsTranscode = !h264 || !eightBit420 || video.hdr || tooLarge || tooBig

        val videoAction = if (!needsTranscode) {
            VideoAction.Copy
        } else {
            transcode(probe, target, shortSide)
        }
        val audioAction = when {
            audioCodec == null || audioCodec == "aac" -> AudioAction.Copy
            else -> AudioAction.Encode(AudioFormat.AAC, AUDIO_BITRATE)
        }
        val isMp4 = extension == "mp4" && probe.format.contains("mp4")
        return ProcessingPlan(
            video = videoAction,
            audio = audioAction,
            extension = "mp4",
            subtitles = embedded,
            // Only rewrite an already compatible MP4 when it is not known to be fine.
            fastStart = !isMp4 || videoAction != VideoAction.Copy || audioAction != AudioAction.Copy,
        )
    }

    private fun transcode(probe: ProbeResult, target: CompatibilityTarget, shortSide: Int): VideoAction.Transcode {
        var side = minOf(shortSide, target.maxShortSide)
        var bitrate = minOf(bitrateFor(side), target.bitrateCeiling)
        // Never spend more bits than the source had.
        probe.durationSeconds?.takeIf { it > 0 }?.let { duration ->
            val source = (probe.size * 8 / duration).toInt()
            if (source > 0) bitrate = minOf(bitrate, maxOf(source * 3 / 2, 300_000))
            target.maxBytes?.let { limit ->
                // 5% headroom for the container and the encoder's overshoot.
                val budget = (limit * 8 * 0.95 / duration).toLong() - AUDIO_BITRATE
                bitrate = minOf(bitrate.toLong(), maxOf(budget, 120_000L)).toInt()
                // Fewer pixels look better than starved ones.
                while (side > 240 && bitrate < bitrateFor(side) / 3) side = LADDER.firstOrNull { it.first < side }?.first ?: 240
            }
        }
        return VideoAction.Transcode(maxShortSide = side, bitrate = bitrate)
    }

    private fun fitsWebm(video: VideoStream, audio: String?): Boolean =
        video.codec.lowercase() in setOf("vp8", "vp9", "av1") && (audio == null || audio in setOf("opus", "vorbis"))

    fun metadata(info: MediaInfo): Map<String, String> = buildMap {
        put("title", info.title)
        info.author?.let { put("artist", it) }
        (info.webpageUrl ?: info.sourceUrl).takeIf { it.startsWith("http") }?.let { put("comment", it) }
        info.publishedAt?.let { put("date", Instant.ofEpochSecond(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
    }
}
