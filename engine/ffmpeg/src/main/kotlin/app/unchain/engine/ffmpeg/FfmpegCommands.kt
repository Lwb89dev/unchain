package app.unchain.engine.ffmpeg

import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.AudioAction
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.AudioStream
import app.unchain.core.model.ProbeResult
import app.unchain.core.model.ProcessingPlan
import app.unchain.core.model.VideoAction
import app.unchain.core.model.VideoStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.Locale

/**
 * Argument lists for ffmpeg and ffprobe. Every value is its own argv element — there is no shell —
 * and only the `file` protocol is allowed on inputs.
 */
object FfmpegCommands {

    fun probe(file: File): List<String> = listOf(
        "-v", "error", "-protocol_whitelist", "file", "-print_format", "json", "-show_format", "-show_streams",
        "file:${file.absolutePath}",
    )

    private fun muxer(extension: String) = when (extension) {
        "mp4" -> "mp4"
        "m4a" -> "ipod"
        "mp3" -> "mp3"
        "aac" -> "adts"
        "opus" -> "opus"
        "ogg" -> "ogg"
        "flac" -> "flac"
        "wav" -> "wav"
        "mkv", "mka" -> "matroska"
        "webm" -> "webm"
        "mov" -> "mov"
        "ts" -> "mpegts"
        else -> throw UnchainException(ErrorCode.PROCESSING_FAILED, "cannot write .$extension files")
    }

    private fun subtitleCodec(extension: String) = when (extension) {
        "mp4", "mov" -> "mov_text"
        "webm" -> "webvtt"
        "mkv" -> "srt"
        else -> null
    }

    private fun audioCodec(action: AudioAction): List<String> = when (action) {
        AudioAction.Copy -> listOf("-c:a", "copy")
        is AudioAction.Encode -> {
            val codec = when (action.format) {
                AudioFormat.MP3 -> "libmp3lame"
                AudioFormat.AAC, AudioFormat.M4A -> "aac"
                AudioFormat.OPUS -> "libopus"
                AudioFormat.FLAC -> "flac"
                AudioFormat.WAV -> "pcm_s16le"
                AudioFormat.ORIGINAL -> "copy"
            }
            listOf("-c:a", codec) + (action.bitrate?.let { listOf("-b:a", it.toString()) } ?: emptyList())
        }
    }

    private fun seconds(value: Double) = String.format(Locale.US, "%.3f", value)

    private fun input(file: File, plan: ProcessingPlan?): List<String> = buildList {
        plan?.trimStart?.let { addAll(listOf("-ss", seconds(it))) }
        plan?.trimEnd?.let { addAll(listOf("-to", seconds(it))) }
        addAll(listOf("-protocol_whitelist", "file", "-i", "file:${file.absolutePath}"))
    }

    private fun language(subtitle: File): String? {
        // yt-dlp names them media.<language>.vtt
        val code = subtitle.nameWithoutExtension.substringAfterLast('.', "").substringBefore('-')
        if (code.length !in 2..3 || !code.all { it.isLetter() }) return null
        return runCatching { Locale(code).isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Builds the command that produces [output]. [video] is the file the picture comes from: the
     * input itself, or the freshly re-encoded track when the video was transcoded.
     */
    fun process(input: File, plan: ProcessingPlan, output: File, video: File? = null): List<String> = buildList {
        addAll(listOf("-hide_banner", "-nostdin", "-y", "-v", "error", "-nostats", "-progress", "pipe:1"))
        // A re-encoded track was already trimmed; the original still has to be.
        addAll(input(input, plan))
        var next = 1
        val videoIndex = if (video != null) {
            addAll(input(video, null))
            next++
        } else {
            0
        }
        val subtitleCodec = subtitleCodec(plan.extension)
        val subtitles = if (subtitleCodec != null) plan.subtitles else emptyList()
        val firstSubtitle = next
        subtitles.forEach {
            addAll(input(it, plan))
            next++
        }
        val coverIndex = plan.cover?.let {
            addAll(input(it, null))
            next++
        }

        if (plan.video != VideoAction.Drop) addAll(listOf("-map", "$videoIndex:V:0?"))
        addAll(listOf("-map", "0:a:0?"))
        subtitles.indices.forEach { addAll(listOf("-map", "${firstSubtitle + it}:s:0?")) }
        coverIndex?.let { addAll(listOf("-map", "$it:v:0")) }

        when {
            plan.video != VideoAction.Drop -> addAll(listOf("-c:v", "copy"))
            // Covers are stored as JPEG whatever the site served.
            coverIndex != null -> addAll(listOf("-c:v", "mjpeg", "-disposition:v:0", "attached_pic", "-pix_fmt", "yuvj420p"))
            else -> add("-vn")
        }
        addAll(audioCodec(plan.audio))
        if (subtitles.isNotEmpty()) {
            addAll(listOf("-c:s", subtitleCodec!!))
            subtitles.forEachIndexed { index, file ->
                language(file)?.let { addAll(listOf("-metadata:s:s:$index", "language=$it")) }
            }
        }
        addAll(listOf("-map_metadata", "0"))
        plan.metadata.forEach { (key, value) -> addAll(listOf("-metadata", "$key=${value.replace('\u0000', ' ')}")) }
        if (plan.fastStart && plan.extension in setOf("mp4", "m4a", "mov")) addAll(listOf("-movflags", "+faststart"))
        if (plan.extension == "mp3" && coverIndex != null) addAll(listOf("-id3v2_version", "3"))
        addAll(listOf("-f", muxer(plan.extension), "file:${output.absolutePath}"))
    }
}

object ProbeParser {
    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.rotation(): Int {
        val side = (this["side_data_list"] as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.firstNotNullOfOrNull { it.text("rotation")?.toDoubleOrNull() }
        val tag = (this["tags"] as? JsonObject)?.text("rotate")?.toDoubleOrNull()
        return Math.floorMod((side ?: tag ?: 0.0).toInt(), 360)
    }

    private fun frameRate(value: String?): Double? {
        val parts = value?.split('/') ?: return null
        val top = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val bottom = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
        return if (bottom > 0 && top > 0) top / bottom else null
    }

    fun parse(json: String, size: Long): ProbeResult {
        val root = Json.parseToJsonElement(json) as JsonObject
        val format = root["format"] as? JsonObject
            ?: throw UnchainException(ErrorCode.PROCESSING_FAILED, "not a media file")
        val streams = (root["streams"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val video = streams.firstOrNull {
            it.text("codec_type") == "video" && (it["disposition"] as? JsonObject)?.text("attached_pic") != "1"
        }
        val audio = streams.firstOrNull { it.text("codec_type") == "audio" }
        return ProbeResult(
            format = format.text("format_name").orEmpty(),
            durationSeconds = format.text("duration")?.toDoubleOrNull()?.takeIf { it > 0 },
            size = size,
            video = video?.let {
                VideoStream(
                    codec = it.text("codec_name") ?: "unknown",
                    width = it.text("width")?.toIntOrNull() ?: 0,
                    height = it.text("height")?.toIntOrNull() ?: 0,
                    pixelFormat = it.text("pix_fmt"),
                    fps = frameRate(it.text("avg_frame_rate")),
                    rotation = it.rotation(),
                    hdr = it.text("color_transfer") in setOf("smpte2084", "arib-std-b67"),
                )
            },
            audio = audio?.let {
                AudioStream(
                    codec = it.text("codec_name") ?: "unknown",
                    channels = it.text("channels")?.toIntOrNull(),
                    sampleRate = it.text("sample_rate")?.toIntOrNull(),
                    language = (it["tags"] as? JsonObject)?.text("language"),
                )
            },
        )
    }
}
