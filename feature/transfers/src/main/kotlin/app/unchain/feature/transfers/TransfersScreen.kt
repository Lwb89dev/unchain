package app.unchain.feature.transfers

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.designsystem.extras
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.TaskState
import app.unchain.core.model.TransferProgress
import app.unchain.core.model.TransferTask
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.errorLabel
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.formatSpeed
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.stateLabel

private enum class Group(val title: Int, val icon: ImageVector) {
    SIGNATURE(R.string.group_signature, Icons.Outlined.Key),
    DOWNLOADS(R.string.group_downloads, Icons.Outlined.Download),
    CONVERSIONS(R.string.group_conversions, Icons.Outlined.Tune),
    UPLOADS(R.string.group_uploads, Icons.Outlined.CloudUpload),
    QUEUED(R.string.group_queued, Icons.Outlined.Schedule),
    FAILED(R.string.group_failed, Icons.Outlined.ErrorOutline),
    COMPLETED(R.string.group_completed, Icons.Outlined.CheckCircle),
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
        LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Group.entries.forEach { group ->
                val members = grouped[group].orEmpty()
                    .sortedWith(
                        if (group == Group.COMPLETED || group == Group.FAILED) compareByDescending { it.updatedAt }
                        else compareByDescending<TransferTask> { it.priority }.thenBy { it.createdAt },
                    )
                if (members.isNotEmpty()) {
                    item(key = group.name) {
                        SectionHeader(
                            stringResource(group.title),
                            icon = group.icon,
                            badge = members.size.toString(),
                        )
                    }
                    items(members, key = { it.id }) { task -> TaskCard(task, progress[task.id], onOpenItem, onCompose) }
                }
            }
        }
    }
}

@Composable
private fun Action(icon: ImageVector, label: Int, tonal: Boolean = false, onClick: () -> Unit) {
    if (tonal) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
            Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(18.dp))
        }
    } else {
        IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
            Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun TaskCard(task: TransferTask, live: TransferProgress?, onOpenItem: (Long) -> Unit, onCompose: (String) -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val copied = stringResource(R.string.copied)
    val extras = MaterialTheme.extras
    val waiting = task.state == TaskState.PENDING && task.nextAttemptAt != null

    val (badgeContainer, badgeContent) = when (task.state) {
        TaskState.COMPLETED -> extras.successContainer to extras.success
        TaskState.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.error
        TaskState.AWAITING_SIGNATURE -> extras.warningContainer to extras.warning
        TaskState.EXTRACTING, TaskState.DOWNLOADING, TaskState.UPLOADING ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
        TaskState.MERGING, TaskState.TRANSCODING, TaskState.HASHING, TaskState.VERIFYING, TaskState.PUBLISHING ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val openableId = task.mediaId?.takeIf { task.state == TaskState.COMPLETED }
    SurfaceCard(
        contentPadding = PaddingValues(14.dp),
        borderColor = if (task.state == TaskState.FAILED) MaterialTheme.colorScheme.error.copy(alpha = 0.35f) else extras.cardBorder,
        onClick = openableId?.let { id -> { onOpenItem(id) } },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(task.thumbnailUrl, Modifier.size(width = 88.dp, height = 50.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    task.title ?: task.url,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillBadge(
                        text = stringResource(if (waiting) R.string.state_waiting_retry else stateLabel(task.state)),
                        containerColor = badgeContainer,
                        contentColor = badgeContent,
                    )
                    task.info?.platform?.let { Hint(it) }
                }
            }
        }
        if (task.state.isRunning) {
            val rawFraction = live?.fraction
                ?: live?.bytesTotal?.takeIf { it > 0 }?.let { live.bytesDone.toFloat() / it }
            if (rawFraction != null) {
                val animated by animateFloatAsState(rawFraction.coerceIn(0f, 1f), label = "taskProgress")
                LinearProgressIndicator(
                    progress = { animated },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    strokeCap = StrokeCap.Round,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    strokeCap = StrokeCap.Round,
                )
            }
            if (live != null) {
                val parts = mutableListOf<String>()
                if (rawFraction != null) parts += "${(rawFraction.coerceIn(0f, 1f) * 100).toInt()}%"
                if (live.bytesDone > 0) {
                    parts += listOfNotNull(formatBytes(live.bytesDone), live.bytesTotal?.let { formatBytes(it) }).joinToString(" / ")
                }
                live.bytesPerSecond?.takeIf { it > 0 }?.let { parts += formatSpeed(it) }
                live.etaSeconds?.let { parts += stringResource(R.string.eta, formatDuration(it.toDouble())) }
                if (parts.isNotEmpty()) Hint(parts.joinToString(" · "))
            }
        }
        task.errorCode?.let { code ->
            Text(
                stringResource(errorLabel(code)),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            task.errorDetail?.let { Hint(it) }
            // A failed upload keeps the file: retrying starts from there.
            if (task.outputPath != null || task.mediaId != null) Hint(stringResource(R.string.file_kept))
        }
        task.resultUrl?.let { url ->
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val transfers = services.transfers
            when {
                task.state.isRunning -> {
                    Action(Icons.Outlined.Pause, R.string.pause, tonal = true) { actions.run { transfers.pause(task.id) } }
                    Action(Icons.Outlined.Close, R.string.cancel) { actions.run { transfers.cancel(task.id) } }
                }
                task.state == TaskState.PENDING || task.state == TaskState.PAUSED -> {
                    Action(Icons.Outlined.ArrowUpward, R.string.raise_priority) {
                        actions.run { transfers.setPriority(task.id, task.priority + 1) }
                    }
                    if (task.state == TaskState.PAUSED) {
                        Action(Icons.Outlined.PlayArrow, R.string.resume, tonal = true) { actions.run { transfers.resume(task.id) } }
                    } else {
                        Action(Icons.Outlined.Pause, R.string.pause, tonal = true) { actions.run { transfers.pause(task.id) } }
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
                        Action(Icons.Outlined.Edit, R.string.compose_publication, tonal = true) { onCompose(sha256) }
                    }
                    task.mediaId?.let { id ->
                        Action(Icons.Outlined.VideoLibrary, R.string.open_in_library, tonal = true) { onOpenItem(id) }
                    }
                    if (task.state != TaskState.COMPLETED) {
                        Action(Icons.Outlined.Refresh, R.string.retry, tonal = true) { actions.run { transfers.retry(task.id) } }
                    }
                    Action(Icons.Outlined.Delete, R.string.remove) { actions.run { transfers.remove(task.id) } }
                }
            }
        }
    }
}
