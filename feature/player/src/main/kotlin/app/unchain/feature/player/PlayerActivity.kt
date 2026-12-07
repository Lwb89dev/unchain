@file:OptIn(UnstableApi::class)

package app.unchain.feature.player

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import app.unchain.core.designsystem.UnchainTheme
import app.unchain.core.model.MediaKind
import app.unchain.core.ui.R
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Plays a library item or a blob, local or remote. */
class PlayerActivity : ComponentActivity() {

    private val player by lazy { Playback.player(this) }
    private val dependencies get() = application as PlayerDependencies
    private var controller: ListenableFuture<MediaController>? = null

    private var sources: List<String> = emptyList()
    private var sourceIndex = 0
    private var template: MediaItem? = null
    private var libraryId: Long? = null
    private var audio = false
    private var tracking: Job? = null

    /** Message to show once nothing else can be tried. */
    private var failure by mutableStateOf<Int?>(null)
    private var inPictureInPicture by mutableStateOf(false)
    private var fullscreen by mutableStateOf(false)

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val position = player.currentPosition
            val decoding = error.errorCode in DECODING_ERRORS
            when {
                // Some hardware decoders fail on valid files: try once more with software ones.
                decoding && !Playback.preferSoftwareDecoders -> {
                    Playback.preferSoftwareDecoders = true
                    start(position)
                }
                // Same bytes elsewhere? Carry on from where this source stopped.
                !decoding && sourceIndex + 1 < sources.size -> {
                    sourceIndex++
                    start(position)
                }
                else -> failure = if (decoding) R.string.error_decoding else R.string.error_playback
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) = updatePictureInPicture()
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePictureInPicture()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        // Connecting starts the service that keeps audio playing in the background.
        controller = MediaController.Builder(this, token).buildAsync()
        player.addListener(listener)
        load(intent, savedInstanceState == null)

        val settings = dependencies.services.settings.settings.value
        setContent {
            UnchainTheme(settings.theme, settings.textScale) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    AndroidView(
                        factory = { context ->
                            PlayerView(context).apply {
                                this.player = this@PlayerActivity.player
                                setShowSubtitleButton(true)
                                setShowNextButton(false)
                                setShowPreviousButton(false)
                                setFullscreenButtonClickListener { full -> applyFullscreen(full) }
                            }
                        },
                        update = { view -> view.useController = !inPictureInPicture },
                        onRelease = { view -> view.player = null },
                        modifier = Modifier.fillMaxSize().then(if (fullscreen) Modifier else Modifier.safeDrawingPadding()),
                    )
                    if (!inPictureInPicture) {
                        Row(
                            Modifier.safeDrawingPadding().padding(10.dp).align(Alignment.TopStart),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
                                }
                            }
                            if (supportsPictureInPicture() && !audio) {
                                Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
                                    IconButton(onClick = { enterPictureInPicture() }) {
                                        Icon(Icons.Outlined.PictureInPictureAlt, stringResource(R.string.picture_in_picture), tint = Color.White)
                                    }
                                }
                            }
                        }
                    }
                    failure?.let { message ->
                        // Above the playback buttons, clear of the seek bar.
                        Text(
                            stringResource(message),
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.align(BiasAlignment(0f, -0.4f)).safeDrawingPadding().padding(24.dp),
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The notification reopens the screen without extras: keep what is playing.
        if (intent.hasExtra(EXTRA_MEDIA_ID) || intent.hasExtra(EXTRA_SHA256)) {
            setIntent(intent)
            load(intent, true)
        }
    }

    private fun load(intent: Intent, autoplay: Boolean) {
        val id = intent.getLongExtra(EXTRA_MEDIA_ID, -1).takeIf { it >= 0 }
        val hash = intent.getStringExtra(EXTRA_SHA256)
        if (id == null && hash == null) return
        failure = null
        lifecycleScope.launch {
            val services = dependencies.services
            val item = id?.let { services.library.get(it) } ?: hash?.let { services.library.findByHash(it) }
            val sha256 = item?.sha256 ?: hash ?: return@launch
            val copies = services.blobs.observeAll().first().filter { it.sha256 == sha256 }
            val local = item?.location?.takeIf { services.storage.source(it) != null }
            sources = playbackSources(local, copies)
            sourceIndex = 0
            libraryId = item?.id
            audio = item?.kind == MediaKind.AUDIO || copies.firstOrNull()?.mime?.startsWith("audio/") == true

            val subtitles = services.storage.subtitleDir(sha256).listFiles().orEmpty().map { file -> subtitle(file) }
            template = MediaItem.Builder()
                .setMediaId(sha256)
                .setSubtitleConfigurations(subtitles)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(item?.title ?: copies.firstOrNull()?.fileName ?: sha256.take(16))
                        .setArtist(item?.author)
                        .setArtworkUri(item?.thumbnailPath?.let { Uri.fromFile(File(it)) })
                        .build(),
                )
                .build()

            if (sources.isEmpty()) {
                failure = R.string.error_playback
                return@launch
            }
            if (player.currentMediaItem?.mediaId == sha256 && !autoplay) return@launch
            if (player.currentMediaItem?.mediaId != sha256) start(item?.positionMillis ?: 0)
        }
    }

    private fun subtitle(file: File): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(
                when (file.extension.lowercase()) {
                    "srt" -> MimeTypes.APPLICATION_SUBRIP
                    "ass" -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.TEXT_VTT
                },
            )
            .setLanguage(subtitleLanguage(file.name))
            .build()

    private fun start(position: Long) {
        val item = template ?: return
        player.setMediaItem(item.buildUpon().setUri(sources[sourceIndex]).build(), position)
        player.prepare()
        player.play()
    }

    private fun savePosition() {
        val id = libraryId ?: return
        val duration = player.duration
        val position = player.currentPosition
        if (player.mediaItemCount == 0 || duration <= 0) return
        // Watched to the end: next time start over.
        val resume = if (position > duration * 0.95) 0 else position
        val services = dependencies.services
        saveScope.launch { services.library.savePosition(id, resume) }
    }

    override fun onStart() {
        super.onStart()
        tracking = lifecycleScope.launch {
            while (isActive) {
                delay(5_000)
                if (player.isPlaying) savePosition()
            }
        }
    }

    override fun onStop() {
        tracking?.cancel()
        savePosition()
        super.onStop()
    }

    override fun onDestroy() {
        player.removeListener(listener)
        if (isFinishing && !audio) {
            // Leaving a video stops it; audio keeps playing with its notification.
            player.stop()
            player.clearMediaItems()
        }
        controller?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    private fun applyFullscreen(full: Boolean) {
        fullscreen = full
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (full) insets.hide(WindowInsetsCompat.Type.systemBars()) else insets.show(WindowInsetsCompat.Type.systemBars())
        val size = player.videoSize
        requestedOrientation = when {
            !full -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            size.height > size.width -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun supportsPictureInPicture(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pictureParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val size = player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) {
            // The system only accepts ratios between 1:2.39 and 2.39:1.
            Rational((size.width.toFloat() / size.height).coerceIn(0.42f, 2.39f).times(1000).toInt(), 1000)
        } else {
            Rational(16, 9)
        }
        return PictureInPictureParams.Builder().setAspectRatio(ratio).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(player.isPlaying && !audio)
        }.build()
    }

    private fun updatePictureInPicture() {
        if (!supportsPictureInPicture()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pictureParams()?.let { setPictureInPictureParams(it) }
    }

    private fun enterPictureInPicture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) pictureParams()?.let { enterPictureInPictureMode(it) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && supportsPictureInPicture() && player.isPlaying && !audio) {
            enterPictureInPicture()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPictureInPicture = isInPictureInPictureMode
    }

    companion object {
        private const val EXTRA_MEDIA_ID = "mediaId"
        private const val EXTRA_SHA256 = "sha256"

        /** Media3 numbers every decoder related error in the 4000s. */
        private val DECODING_ERRORS = 4000..4999

        /** Outlives the screen so the last position is not lost while it closes. */
        private val saveScope = kotlinx.coroutines.MainScope()

        fun forItem(context: Context, id: Long): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(EXTRA_MEDIA_ID, id)

        fun forBlob(context: Context, sha256: String): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(EXTRA_SHA256, sha256)
    }
}
