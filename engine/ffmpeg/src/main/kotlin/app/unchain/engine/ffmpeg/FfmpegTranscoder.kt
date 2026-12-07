package app.unchain.engine.ffmpeg

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.ProbeResult
import app.unchain.core.model.ProcessingPlan
import app.unchain.core.model.ThumbnailResult
import app.unchain.core.model.TranscodingEngine
import app.unchain.core.model.VideoAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class FfmpegTranscoder(context: Context, private val tools: NativeTools) : TranscodingEngine {
    private val video = VideoTranscoder(context.applicationContext)

    override suspend fun probe(file: File): ProbeResult {
        val result = runNative(tools.ffprobe, FfmpegCommands.probe(file), tools.libraryDir)
        if (result.exitCode != 0) {
            throw UnchainException(ErrorCode.PROCESSING_FAILED, "the file cannot be read: ${result.stderr.takeLast(300)}")
        }
        return ProbeParser.parse(result.stdout, file.length())
    }

    override suspend fun process(input: File, plan: ProcessingPlan, workDir: File, onProgress: (Float) -> Unit): File {
        val output = File(workDir, "out.${plan.extension}").apply { delete() }
        val source = probe(input)
        val start = plan.trimStart ?: 0.0
        val duration = ((plan.trimEnd ?: source.durationSeconds ?: 0.0) - start).coerceAtLeast(0.0)

        val action = plan.video
        var encoded: File? = null
        try {
            if (action is VideoAction.Transcode) {
                val picture = source.video ?: throw UnchainException(ErrorCode.PROCESSING_FAILED, "there is no video to convert")
                encoded = File(workDir, "video.tmp.mp4").apply { delete() }
                video.transcode(
                    input, encoded, action, minOf(picture.displayWidth, picture.displayHeight), plan.trimStart, plan.trimEnd,
                ) { onProgress(it * 0.9f) }
            }
            val share = if (encoded != null) 0.1f else 1f
            val result = runNative(tools.ffmpeg, FfmpegCommands.process(input, plan, output, encoded), tools.libraryDir) { line ->
                if (duration > 0 && line.startsWith("out_time_us=")) {
                    val done = line.substringAfter('=').toLongOrNull() ?: return@runNative
                    onProgress((1f - share) + share * (done / 1_000_000.0 / duration).toFloat().coerceIn(0f, 1f))
                }
            }
            if (result.exitCode != 0 || !output.isFile || output.length() == 0L) {
                output.delete()
                val full = result.stderr.contains("No space left")
                throw UnchainException(
                    if (full) ErrorCode.STORAGE_FULL else ErrorCode.PROCESSING_FAILED,
                    "conversion failed: ${result.stderr.takeLast(400)}",
                )
            }
            return output
        } finally {
            encoded?.delete()
        }
    }

    override suspend fun thumbnail(file: File, output: File): ThumbnailResult? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val at = minOf(millis / 10, 3_000) * 1_000
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            val frame = when {
                !hasVideo -> retriever.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 ->
                    retriever.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_SIDE, MAX_SIDE)
                else -> retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return@withContext null
            val scaled = shrink(frame, MAX_SIDE)
            output.parentFile?.mkdirs()
            output.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            ThumbnailResult(output, scaled.width, scaled.height, blurhash(scaled))
        } catch (error: Exception) {
            AppLog.d("Thumbnail", "no frame: ${error.javaClass.simpleName}")
            null
        } finally {
            retriever.release()
        }
    }

    private fun shrink(bitmap: Bitmap, side: Int): Bitmap {
        val largest = maxOf(bitmap.width, bitmap.height)
        if (largest <= side) return bitmap
        return Bitmap.createScaledBitmap(bitmap, bitmap.width * side / largest, bitmap.height * side / largest, true)
    }

    private fun blurhash(bitmap: Bitmap): String {
        val small = Bitmap.createScaledBitmap(bitmap, 32, 32, true).copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(32 * 32)
        small.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        val portrait = bitmap.height > bitmap.width
        return Blurhash.encode(pixels, 32, 32, if (portrait) 3 else 4, if (portrait) 4 else 3)
    }

    private companion object {
        const val MAX_SIDE = 720
    }
}
