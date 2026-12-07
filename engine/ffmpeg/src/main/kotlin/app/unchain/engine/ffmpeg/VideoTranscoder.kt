package app.unchain.engine.ffmpeg

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.unchain.core.common.AppLog
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.VideoAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Re-encodes the picture to H.264 with the device's hardware codecs, tone-mapping HDR to SDR.
 * Audio is left to ffmpeg, which can read anything.
 */
@OptIn(UnstableApi::class)
class VideoTranscoder(private val context: Context) {

    suspend fun transcode(
        input: File,
        output: File,
        action: VideoAction.Transcode,
        shortSide: Int,
        trimStart: Double?,
        trimEnd: Double?,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<Unit>()
        val encoders = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(action.bitrate).build())
            .build()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setEncoderFactory(encoders)
            .addListener(
                object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        done.complete(Unit)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        AppLog.w("Transcoder", "export failed: ${exportException.errorCodeName}")
                        done.completeExceptionally(
                            UnchainException(ErrorCode.PROCESSING_FAILED, "the device could not convert this video (${exportException.errorCodeName})"),
                        )
                    }
                },
            )
            .build()

        val clipping = MediaItem.ClippingConfiguration.Builder().apply {
            trimStart?.let { setStartPositionMs((it * 1000).toLong()) }
            trimEnd?.let { setEndPositionMs((it * 1000).toLong()) }
        }.build()
        val item = MediaItem.Builder().setUri(Uri.fromFile(input)).setClippingConfiguration(clipping).build()
        val target = minOf(action.maxShortSide, shortSide)
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(true)
            .apply {
                if (target < shortSide) {
                    // Keeps the aspect ratio, so vertical video stays vertical.
                    setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(target - target % 2))))
                }
            }
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.withVideoFrom(listOf(edited)))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        transformer.start(composition, output.absolutePath)
        try {
            coroutineScope {
                val reporter = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        delay(500)
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                    }
                }
                try {
                    done.await()
                } finally {
                    reporter.cancel()
                }
            }
        } finally {
            if (!done.isCompleted) transformer.cancel()
        }
    }
}
