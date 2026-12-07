package app.unchain.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.unchain.MainActivity
import app.unchain.R
import app.unchain.UnchainApp
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferProgress
import app.unchain.core.model.TransferTask
import app.unchain.protocol.signer.SignerActivityBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import app.unchain.core.ui.R as Strings

private const val CHANNEL_TRANSFERS = "transfers"
private const val CHANNEL_ATTENTION = "attention"
private const val SIGNATURE_ID = 2

/** The id of the ongoing notification shared by the service and the job. */
const val ONGOING_ID = 1

class TransferNotifications(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)

    fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_TRANSFERS, context.getString(Strings.string.channel_transfers), NotificationManager.IMPORTANCE_LOW),
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_ATTENTION, context.getString(Strings.string.channel_attention), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    private fun open(request: Int, target: String, configure: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getActivity(
        context,
        request,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN, target)
            .apply(configure),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun builder(channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setOnlyAlertOnce(true)

    fun ongoing(tasks: List<TransferTask>, progress: Map<Long, TransferProgress>): Notification {
        val running = tasks.filter { it.state.isRunning }
        val single = running.singleOrNull()
        val fraction = single?.let { progress[it.id] }?.let { live ->
            live.fraction ?: live.bytesTotal?.takeIf { it > 0 }?.let { live.bytesDone.toFloat() / it }
        }
        val title = if (running.isEmpty()) {
            context.getString(Strings.string.notification_waiting)
        } else {
            context.resources.getQuantityString(Strings.plurals.notification_working, running.size, running.size)
        }
        val pause = PendingIntent.getBroadcast(
            context, 0, Intent(context, PauseAllReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder(CHANNEL_TRANSFERS)
            .setContentTitle(title)
            .setContentText(single?.title)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt().coerceIn(0, 100), fraction == null && running.isNotEmpty())
            .setOngoing(true)
            .setContentIntent(open(ONGOING_ID, MainActivity.OPEN_TRANSFERS))
            .addAction(0, context.getString(Strings.string.pause_all), pause)
            .build()
    }

    private fun post(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        @Suppress("MissingPermission")
        manager.notify(id, notification)
    }

    private fun finished(task: TransferTask) {
        val id = 1_000 + (task.id % 100_000).toInt()
        val sha256 = task.sha256
        val publish = task.state == TaskState.COMPLETED && task.mode == PipelineMode.DOWNLOAD_AND_PUBLISH && sha256 != null
        val title = context.getString(
            when {
                publish -> Strings.string.notification_publish_title
                task.state == TaskState.COMPLETED -> Strings.string.notification_completed
                else -> Strings.string.notification_failed
            },
        )
        val intent = when {
            publish -> open(id, MainActivity.OPEN_COMPOSE) { putExtra(MainActivity.EXTRA_SHA256, sha256) }
            task.state == TaskState.COMPLETED && task.mediaId != null ->
                open(id, MainActivity.OPEN_ITEM) { putExtra(MainActivity.EXTRA_ID, task.mediaId) }
            else -> open(id, MainActivity.OPEN_TRANSFERS)
        }
        post(
            id,
            builder(CHANNEL_ATTENTION)
                .setContentTitle(title)
                .setContentText(if (publish) context.getString(Strings.string.notification_publish_text) else task.title)
                .setContentIntent(intent)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Announces what finishes or needs the user while the process is alive. */
    fun watch(scope: CoroutineScope, tasks: Flow<List<TransferTask>>, bridge: SignerActivityBridge) {
        scope.launch {
            var known: Map<Long, TaskState>? = null
            tasks.collect { current ->
                val before = known
                known = current.associate { it.id to it.state }
                // The first reading is history, not news.
                if (before == null) return@collect
                current.filter { it.state == TaskState.COMPLETED || it.state == TaskState.FAILED }
                    .filter { before[it.id] != null && before[it.id] != it.state }
                    .forEach(::finished)
            }
        }
        scope.launch {
            bridge.needsForeground.collect { needed ->
                if (needed) {
                    post(
                        SIGNATURE_ID,
                        builder(CHANNEL_ATTENTION)
                            .setContentTitle(context.getString(Strings.string.notification_signature_title))
                            .setContentText(context.getString(Strings.string.notification_signature_text))
                            .setContentIntent(open(SIGNATURE_ID, MainActivity.OPEN_TRANSFERS))
                            .setAutoCancel(true)
                            .build(),
                    )
                } else {
                    manager.cancel(SIGNATURE_ID)
                }
            }
        }
    }
}

/** The "Pause all" button of the ongoing notification. */
class PauseAllReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as UnchainApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                container.pauseAll()
            } finally {
                pending.finish()
            }
        }
    }
}
