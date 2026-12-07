@file:OptIn(UnstableApi::class)

package app.unchain.feature.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.unchain.core.model.AppServices
import okhttp3.Call
import okhttp3.OkHttpClient

/** Implemented by the Application so the player uses the app's services and network rules. */
interface PlayerDependencies {
    val services: AppServices

    /** Honors the proxy and timeouts the user configured. */
    fun mediaHttpClient(): OkHttpClient
}

/** One player per process, shared by the screen and the background service. */
internal object Playback {
    private var player: ExoPlayer? = null

    /** Set once a decoder has failed on a file: software decoders are tried first from then on. */
    var preferSoftwareDecoders = false

    private val decoders = MediaCodecSelector { mime, secure, tunneling ->
        val found = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        if (preferSoftwareDecoders) found.sortedByDescending { it.softwareOnly } else found
    }

    fun player(context: Context): ExoPlayer = player ?: build(context.applicationContext).also { player = it }

    private fun build(context: Context): ExoPlayer {
        val dependencies = context as PlayerDependencies
        val http = OkHttpDataSource.Factory(Call.Factory { request -> dependencies.mediaHttpClient().newCall(request) })
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true).setMediaCodecSelector(decoders)
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }

    fun release() {
        player?.release()
        player = null
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, Playback.player(this)).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        Playback.release()
        super.onDestroy()
    }
}
