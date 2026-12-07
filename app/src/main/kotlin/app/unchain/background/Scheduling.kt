package app.unchain.background

import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.unchain.AppContainer
import app.unchain.UnchainApp
import app.unchain.core.common.AppLog
import app.unchain.core.model.AppSettings
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferScheduler
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val WORK_NAME = "transfers"
private const val JOB_ID = 4_210

/**
 * Keeps transfers going: a user-initiated data transfer job on Android 14+, a foreground service
 * before that, and a WorkManager request as a safety net after process death or a reboot.
 */
class AndroidTransferScheduler(private val context: Context, private val settings: () -> AppSettings) : TransferScheduler {

    override fun schedule() {
        val current = settings()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (current.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(current.chargingOnly)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<TransferWorker>().setConstraints(constraints).build(),
        )
        // Long running work may only be started while the user is looking at the app.
        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                scheduleJob(current)
            } else {
                ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            }
        }.onFailure { AppLog.w("Scheduler", "could not start background transfer", it) }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleJob(current: AppSettings) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        // Scheduling an id again would stop the job that is already running.
        if (jobs.getPendingJob(JOB_ID) != null || !jobs.canRunUserInitiatedJobs()) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, TransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(if (current.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setRequiresCharging(current.chargingOnly)
            .setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
            .build()
        jobs.schedule(job)
    }
}

/** Something is being worked on, or will be within moments. */
private suspend fun AppContainer.isBusy(): Boolean {
    if (transfers.active.value > 0) return true
    if (!conditions.allowed.value) return false
    val soon = System.currentTimeMillis() + 60_000
    return transfers.tasks.first().any { it.state == TaskState.PENDING && (it.nextAttemptAt ?: 0) < soon }
}

/** Returns once there has been nothing to do for a few seconds, refreshing the notification meanwhile. */
private suspend fun AppContainer.holdWhileBusy(notify: (android.app.Notification) -> Unit) {
    var idle = 0
    transfers.pump()
    while (idle < 3) {
        delay(1_000)
        if (isBusy()) {
            idle = 0
            notify(notifications.ongoing(transfers.tasks.first(), transfers.progress.value))
        } else {
            idle++
        }
    }
}

class TransferService : Service() {
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as UnchainApp).container
        ServiceCompat.startForeground(
            this, ONGOING_ID, container.notifications.ongoing(emptyList(), emptyMap()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        job?.cancel()
        job = container.scope.launch {
            container.holdWhileBusy { notification ->
                getSystemService(android.app.NotificationManager::class.java).notify(ONGOING_ID, notification)
            }
            ServiceCompat.stopForeground(this@TransferService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class TransferJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val container = (application as UnchainApp).container
        fun show(notification: android.app.Notification) =
            setNotification(params, ONGOING_ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        show(container.notifications.ongoing(emptyList(), emptyMap()))
        job = container.scope.launch {
            container.holdWhileBusy(::show)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        val byUser = params.stopReason == JobParameters.STOP_REASON_USER
        if (byUser) {
            val container = (application as UnchainApp).container
            container.scope.launch { container.pauseAll() }
        }
        return !byUser
    }
}

class TransferWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as UnchainApp).container
        container.transfers.pump()
        // Stay under the ten minutes the system gives; WorkManager brings us back if needed.
        withTimeoutOrNull(9 * 60_000L) {
            while (container.isBusy()) delay(2_000)
        }
        return if (container.transfers.hasPendingWork()) Result.retry() else Result.success()
    }
}
