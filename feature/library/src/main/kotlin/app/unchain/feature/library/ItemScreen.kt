package app.unchain.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Publish
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.designsystem.extras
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
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.ServerPickerDialog
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDate
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.formatRichText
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
    val copied = stringResource(R.string.copied)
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
                        if (current.favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = stringResource(R.string.favorite),
                        tint = if (current.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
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
            // Cinematic Hero Media Card
            SurfaceCard(contentPadding = PaddingValues(0.dp), onClick = { onPlay(current.id) }) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Thumbnail(
                        model = current.thumbnailPath,
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                        kind = current.kind,
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        duration = current.durationSeconds?.let(::formatDuration),
                        scrim = true,
                        overlay = {
                            if (current.width != null && current.height != null) {
                                PillBadge(
                                    text = "${minOf(current.width!!, current.height!!)}p",
                                    containerColor = Color.Black.copy(alpha = 0.68f),
                                    contentColor = Color.White,
                                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                                )
                            }
                        },
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        border = BorderStroke(2.dp, Color.White.copy(alpha = 0.65f)),
                        modifier = Modifier.size(60.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = stringResource(R.string.play),
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(current.title, style = MaterialTheme.typography.titleLarge)
                    val subtitle = listOfNotNull(
                        current.author,
                        current.platform,
                        formatBytes(current.size),
                    ).joinToString(" · ")
                    if (subtitle.isNotEmpty()) Hint(subtitle)

                    Button(
                        onClick = { onPlay(current.id) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.play))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { if (settings.publicUploadAcknowledged) proceed() else confirmUpload = true },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.upload))
                        }
                        FilledTonalButton(
                            onClick = { context.shareFile(current.location, current.mime) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.share))
                        }
                    }
                    if (copies.isNotEmpty()) {
                        Button(
                            onClick = { onCompose(current.sha256) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Publish, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.compose_publication))
                        }
                    }
                }
            }

            if (copies.isNotEmpty()) {
                SurfaceCard {
                    SectionHeader(
                        stringResource(R.string.copies_on_servers),
                        icon = Icons.Outlined.CloudDone,
                        badge = copies.size.toString(),
                    )
                    copies.forEachIndexed { index, copy ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.extras.cardBorder)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.extras.success,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    UrlPolicy.hostOf(copy.server) ?: copy.server,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    copy.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = {
                                context.copyToClipboard(copy.url)
                                actions.message(copied)
                            }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy), modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { context.shareText(copy.url) }) {
                                Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }

            current.description?.takeIf { it.isNotBlank() }?.let { description ->
                SurfaceCard {
                    SectionHeader(stringResource(R.string.description), icon = Icons.Outlined.Info)
                    Text(
                        formatRichText(description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SurfaceCard {
                SectionHeader(stringResource(R.string.details), icon = Icons.Outlined.Info)
                if (current.originalTitle != current.title) LabeledValue(stringResource(R.string.original_title), current.originalTitle)
                current.author?.let { LabeledValue(stringResource(R.string.author), it) }
                current.platform?.let { LabeledValue(stringResource(R.string.platform), it) }
                current.sourceUrl?.takeIf { it.startsWith("http") }?.let { url ->
                    LabeledValue(stringResource(R.string.original_url), url, copyable = true)
                    TextButton(onClick = { context.openWeb(url) }) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.open_original))
                    }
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
            }

            if (collections.isNotEmpty()) {
                SurfaceCard {
                    SectionHeader(stringResource(R.string.collections), icon = Icons.Outlined.Folder)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        collections.forEach { entry ->
                            val inside = entry.id in member
                            FilterChip(
                                selected = inside,
                                onClick = { actions.run { services.library.setInCollection(entry.id, current.id, !inside) } },
                                leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(entry.name) },
                            )
                        }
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
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(stringResource(R.string.edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(300) }, label = { Text(stringResource(R.string.title)) }, shape = MaterialTheme.shapes.medium)
                OutlinedTextField(description, { description = it.take(5_000) }, label = { Text(stringResource(R.string.description)) }, maxLines = 5, shape = MaterialTheme.shapes.medium)
                OutlinedTextField(tags, { tags = it.take(500) }, label = { Text(stringResource(R.string.tags)) }, shape = MaterialTheme.shapes.medium)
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
