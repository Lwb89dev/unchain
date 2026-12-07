package app.unchain.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.MediaItem
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.TransferRequest
import app.unchain.core.model.UploadPolicy
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.ServerPickerDialog
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDate
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.openWeb
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.shareFile
import app.unchain.core.ui.shareText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ItemScreen(
    id: Long,
    onBack: () -> Unit,
    onPlay: (Long) -> Unit,
    onCompose: (String) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenServers: () -> Unit,
) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val item by remember(id) { services.library.observeItem(id) }.collectAsStateWithLifecycle(initialValue = null)
    val allCopies by services.blobs.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val collections by services.library.observeCollections().collectAsStateWithLifecycle(initialValue = emptyList())
    val member by remember(id) { services.library.observeCollectionsOf(id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var confirmUpload by remember { mutableStateOf(false) }
    var chooseServers by remember { mutableStateOf(false) }

    val queued = stringResource(R.string.added_to_queue)
    val needAccount = stringResource(R.string.error_not_logged_in)
    val needServer = stringResource(R.string.error_no_server)
    val logIn = stringResource(R.string.log_in)
    val addServer = stringResource(R.string.add_server)

    Screen(
        title = item?.title.orEmpty(),
        onBack = onBack,
        actions = {
            item?.let { current ->
                IconButton(onClick = { actions.run { services.library.update(current.copy(favorite = !current.favorite)) } }) {
                    Icon(
                        if (current.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = stringResource(R.string.favorite),
                    )
                }
                IconButton(onClick = { editing = true }) { Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.edit)) }
                IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete)) }
            }
        },
    ) { modifier ->
        val current = item ?: return@Screen
        val copies = allCopies.filter { it.sha256 == current.sha256 }

        fun upload(servers: List<String> = emptyList()) = actions.run {
            try {
                services.transfers.enqueue(
                    listOf(
                        TransferRequest(
                            url = current.sourceUrl ?: current.location,
                            mode = PipelineMode.DOWNLOAD_AND_BLOSSOM,
                            options = DownloadOptions(preset = QualityPreset.ORIGINAL),
                            servers = servers,
                            mediaId = current.id,
                        ),
                    ),
                )
                actions.message(queued)
            } catch (error: UnchainException) {
                when (error.code) {
                    ErrorCode.NOT_LOGGED_IN -> actions.message(needAccount, logIn, onOpenAccounts)
                    ErrorCode.NO_SERVER -> actions.message(needServer, addServer, onOpenServers)
                    else -> throw error
                }
            }
        }

        fun proceed() {
            if (settings.uploadPolicy == UploadPolicy.MANUAL) chooseServers = true else upload()
        }

        ScrollColumn(modifier) {
            Box(Modifier.fillMaxWidth().clickable { onPlay(current.id) }, contentAlignment = Alignment.Center) {
                Thumbnail(current.thumbnailPath, Modifier.fillMaxWidth().aspectRatio(16f / 9f), current.kind)
                Icon(
                    Icons.Outlined.PlayCircle,
                    contentDescription = stringResource(R.string.play),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp),
                )
            }
            Text(current.title, style = MaterialTheme.typography.titleMedium)
            Button(onClick = { onPlay(current.id) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.play)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { if (settings.publicUploadAcknowledged) proceed() else confirmUpload = true },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null)
                    Text(stringResource(R.string.upload), Modifier.padding(start = 8.dp))
                }
                FilledTonalButton(onClick = { context.shareFile(current.location, current.mime) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Share, contentDescription = null)
                    Text(stringResource(R.string.share), Modifier.padding(start = 8.dp))
                }
            }
            if (copies.isNotEmpty()) {
                Button(onClick = { onCompose(current.sha256) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.compose_publication))
                }
                SectionHeader(stringResource(R.string.copies_on_servers))
                copies.forEach { copy ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(copy.url, Modifier.weight(1f))
                        IconButton(onClick = { context.shareText(copy.url) }) {
                            Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share))
                        }
                    }
                }
            }

            SectionHeader(stringResource(R.string.details))
            current.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (current.originalTitle != current.title) LabeledValue(stringResource(R.string.original_title), current.originalTitle)
            current.author?.let { LabeledValue(stringResource(R.string.author), it) }
            current.platform?.let { LabeledValue(stringResource(R.string.platform), it) }
            current.sourceUrl?.takeIf { it.startsWith("http") }?.let { url ->
                LabeledValue(stringResource(R.string.original_url), url, copyable = true)
                TextButton(onClick = { context.openWeb(url) }) { Text(stringResource(R.string.open_original)) }
            }
            current.license?.let { LabeledValue(stringResource(R.string.license), it) }
            current.publishedAt?.let { LabeledValue(stringResource(R.string.published), formatDate(it)) }
            LabeledValue(stringResource(R.string.acquired), formatDate(current.acquiredAt / 1000))
            current.durationSeconds?.let { LabeledValue(stringResource(R.string.duration), formatDuration(it)) }
            if (current.width != null && current.height != null) {
                LabeledValue(stringResource(R.string.resolution), "${current.width}×${current.height}")
            }
            LabeledValue(stringResource(R.string.size), formatBytes(current.size))
            LabeledValue(stringResource(R.string.type), current.mime)
            LabeledValue(stringResource(R.string.file_name), current.fileName)
            LabeledValue("SHA-256", current.sha256, copyable = true, monospace = true)
            if (current.tags.isNotEmpty()) LabeledValue(stringResource(R.string.tags), current.tags.joinToString { "#$it" })

            if (collections.isNotEmpty()) {
                SectionHeader(stringResource(R.string.collections))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    collections.forEach { entry ->
                        val inside = entry.id in member
                        FilterChip(
                            inside,
                            { actions.run { services.library.setInCollection(entry.id, current.id, !inside) } },
                            { Text(entry.name) },
                        )
                    }
                }
            }
        }

        if (editing) EditDialog(current, onDismiss = { editing = false })
        if (deleting) {
            ConfirmDialog(
                title = stringResource(R.string.delete_item_title),
                text = stringResource(R.string.delete_item_text),
                confirm = stringResource(R.string.delete),
                onConfirm = {
                    actions.run {
                        services.storage.delete(current.location)
                        services.library.remove(current.id)
                        withContext(Dispatchers.IO) {
                            services.storage.thumbnailFile(current.sha256).delete()
                            services.storage.subtitleDir(current.sha256).deleteRecursively()
                        }
                        onBack()
                    }
                },
                onDismiss = { deleting = false },
            )
        }
        if (confirmUpload) {
            ConfirmDialog(
                title = stringResource(R.string.upload_warning_title),
                text = stringResource(R.string.upload_warning),
                confirm = stringResource(R.string.understood),
                onConfirm = {
                    actions.run { services.settings.update { it.copy(publicUploadAcknowledged = true) } }
                    proceed()
                },
                onDismiss = { confirmUpload = false },
            )
        }
        if (chooseServers) {
            ServerPickerDialog(onDismiss = { chooseServers = false }, onPick = { upload(it) })
        }
    }
}

/** Edits the user's own title, description and tags; what the source said is kept as it was. */
@Composable
private fun EditDialog(item: MediaItem, onDismiss: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    var title by remember { mutableStateOf(item.title) }
    var description by remember { mutableStateOf(item.description.orEmpty()) }
    var tags by remember { mutableStateOf(item.tags.joinToString(" ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(300) }, label = { Text(stringResource(R.string.title)) })
                OutlinedTextField(description, { description = it.take(5_000) }, label = { Text(stringResource(R.string.description)) }, maxLines = 5)
                OutlinedTextField(tags, { tags = it.take(500) }, label = { Text(stringResource(R.string.tags)) })
                Hint(stringResource(R.string.original_kept))
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = {
                    onDismiss()
                    actions.run {
                        services.library.update(
                            item.copy(
                                title = title.trim(),
                                description = description.trim().ifEmpty { null },
                                tags = tags.split(' ', ',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct(),
                            ),
                        )
                    }
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
