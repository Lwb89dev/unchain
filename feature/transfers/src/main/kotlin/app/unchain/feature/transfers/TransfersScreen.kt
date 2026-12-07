package app.unchain.feature.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferProgress
import app.unchain.core.model.TransferTask
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.errorLabel
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.formatSpeed
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.stateLabel

private enum class Group(val title: Int) {
    SIGNATURE(R.string.group_signature),
    DOWNLOADS(R.string.group_downloads),
    CONVERSIONS(R.string.group_conversions),
    UPLOADS(R.string.group_uploads),
    QUEUED(R.string.group_queued),
    FAILED(R.string.group_failed),
    COMPLETED(R.string.group_completed),
}

private fun group(state: TaskState): Group = when (state) {
    TaskState.AWAITING_SIGNATURE -> Group.SIGNATURE
    TaskState.EXTRACTING, TaskState.DOWNLOADING -> Group.DOWNLOADS
    TaskState.MERGING, TaskState.TRANSCODING, TaskState.HASHING -> Group.CONVERSIONS
    TaskState.UPLOADING, TaskState.VERIFYING, TaskState.PUBLISHING -> Group.UPLOADS
    TaskState.PENDING, TaskState.PAUSED -> Group.QUEUED
    TaskState.FAILED -> Group.FAILED
    TaskState.COMPLETED, TaskState.CANCELLED -> Group.COMPLETED
}

@Composable
fun TransfersScreen(onOpenItem: (Long) -> Unit, onCompose: (String) -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val tasks by services.transfers.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val progress by services.transfers.progress.collectAsStateWithLifecycle()

    Screen(
        title = stringResource(R.string.nav_transfers),
        actions = {
            if (tasks.any { it.state.isFinished }) {
                IconButton(onClick = { actions.run { services.transfers.clearFinished() } }) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = stringResource(R.string.clear_finished))
                }
            }
        },
    ) { modifier ->
        if (tasks.isEmpty()) {
            EmptyState(Icons.Outlined.SwapVert, stringResource(R.string.transfers_empty), modifier)
            return@Screen
        }
        val grouped = tasks.groupBy { group(it.state) }
        LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Group.entries.forEach { group ->
                val members = grouped[group].orEmpty()
                    .sortedWith(
                        if (group == Group.COMPLETED || group == Group.FAILED) compareByDescending { it.updatedAt }
                        else compareByDescending<TransferTask> { it.priority }.thenBy { it.createdAt },
                    )
                if (members.isNotEmpty()) {
                    item(key = group.name) { SectionHeader(stringResource(group.title)) }
                    items(members, key = { it.id }) { task -> TaskCard(task, progress[task.id], onOpenItem, onCompose) }
                }
            }
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = stringResource(label)) }
}

@Composable
private fun TaskCard(task: TransferTask, live: TransferProgress?, onOpenItem: (Long) -> Unit, onCompose: (String) -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val copied = stringResource(R.string.copied)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Thumbnail(task.thumbnailUrl, Modifier.size(width = 80.dp, height = 45.dp))
                Column(Modifier.weight(1f)) {
                    Text(task.title ?: task.url, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    val waiting = task.state == TaskState.PENDING && task.nextAttemptAt != null
                    Hint(
                        listOfNotNull(
                            stringResource(if (waiting) R.string.state_waiting_retry else stateLabel(task.state)),
                            task.info?.platform,
                        ).joinToString(" · "),
                    )
                }
            }
            if (task.state.isRunning) {
                val fraction = live?.fraction
                    ?: live?.bytesTotal?.takeIf { it > 0 }?.let { live.bytesDone.toFloat() / it }
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (live != null) {
                    val parts = mutableListOf<String>()
                    if (fraction != null) parts += "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"
                    if (live.bytesDone > 0) {
                        parts += listOfNotNull(formatBytes(live.bytesDone), live.bytesTotal?.let { formatBytes(it) }).joinToString(" / ")
                    }
                    live.bytesPerSecond?.takeIf { it > 0 }?.let { parts += formatSpeed(it) }
                    live.etaSeconds?.let { parts += stringResource(R.string.eta, formatDuration(it.toDouble())) }
                    if (parts.isNotEmpty()) Hint(parts.joinToString(" · "))
                }
            }
            task.errorCode?.let { code ->
                Text(stringResource(errorLabel(code)), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                task.errorDetail?.let { Hint(it) }
                // A failed upload keeps the file: retrying starts from there.
                if (task.outputPath != null || task.mediaId != null) Hint(stringResource(R.string.file_kept))
            }
            task.resultUrl?.let { url -> Hint(url) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val transfers = services.transfers
                when {
                    task.state.isRunning -> {
                        Action(Icons.Outlined.Pause, R.string.pause) { actions.run { transfers.pause(task.id) } }
                        Action(Icons.Outlined.Close, R.string.cancel) { actions.run { transfers.cancel(task.id) } }
                    }
                    task.state == TaskState.PENDING || task.state == TaskState.PAUSED -> {
                        Action(Icons.Outlined.ArrowUpward, R.string.raise_priority) {
                            actions.run { transfers.setPriority(task.id, task.priority + 1) }
                        }
                        if (task.state == TaskState.PAUSED) {
                            Action(Icons.Outlined.PlayArrow, R.string.resume) { actions.run { transfers.resume(task.id) } }
                        } else {
                            Action(Icons.Outlined.Pause, R.string.pause) { actions.run { transfers.pause(task.id) } }
                        }
                        Action(Icons.Outlined.Close, R.string.cancel) { actions.run { transfers.cancel(task.id) } }
                    }
                    else -> {
                        task.resultUrl?.let { url ->
                            Action(Icons.Outlined.Link, R.string.copy_link) {
                                context.copyToClipboard(url)
                                actions.message(copied)
                            }
                        }
                        val sha256 = task.sha256
                        if (task.state == TaskState.COMPLETED && task.mode != PipelineMode.DOWNLOAD_ONLY && sha256 != null) {
                            Action(Icons.Outlined.Edit, R.string.compose_publication) { onCompose(sha256) }
                        }
                        task.mediaId?.let { id -> Action(Icons.Outlined.VideoLibrary, R.string.open_in_library) { onOpenItem(id) } }
                        if (task.state != TaskState.COMPLETED) {
                            Action(Icons.Outlined.Refresh, R.string.retry) { actions.run { transfers.retry(task.id) } }
                        }
                        Action(Icons.Outlined.Delete, R.string.remove) { actions.run { transfers.remove(task.id) } }
                    }
                }
            }
        }
    }
}
