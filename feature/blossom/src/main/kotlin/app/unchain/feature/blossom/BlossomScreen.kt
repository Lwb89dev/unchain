package app.unchain.feature.blossom

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Publish
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UrlPolicy
import app.unchain.core.common.asUnchain
import app.unchain.core.designsystem.extras
import app.unchain.core.model.BlobCopy
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.MediaItem
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.TransferRequest
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.SearchField
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.errorLabel
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDate
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.shareText
import app.unchain.protocol.blossom.BlossomUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun filterLabel(filter: BlobFilter) = when (filter) {
    BlobFilter.ALL -> R.string.all
    BlobFilter.VIDEO -> R.string.videos
    BlobFilter.AUDIO -> R.string.audio
    BlobFilter.IMAGE -> R.string.images
    BlobFilter.OTHER -> R.string.other
}

private fun sortLabel(sort: BlobSort) = when (sort) {
    BlobSort.NEWEST -> R.string.sort_newest
    BlobSort.LARGEST -> R.string.sort_largest
    BlobSort.NAME -> R.string.sort_title
}

@Composable
fun BlossomScreen(
    onOpenServers: () -> Unit,
    onOpenAccounts: () -> Unit,
    onPlay: (String) -> Unit,
    onCompose: (String) -> Unit,
) {
    val services = LocalServices.current
    val scope = rememberCoroutineScope()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey
    val servers by remember(owner) { services.accounts.observeServers(owner.orEmpty()) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val copies by services.blobs.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val library by remember { services.library.observe(LibraryQuery()) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val byHash = remember(library) { library.associateBy { it.sha256 } }

    var server by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(BlobFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(BlobSort.NEWEST) }
    var refreshing by remember { mutableStateOf(false) }
    var problems by remember(owner) { mutableStateOf(emptyMap<String, ErrorCode>()) }
    var open by rememberSaveable(owner) { mutableStateOf<String?>(null) }

    fun refresh() {
        val identity = owner ?: return
        val targets = server?.let(::listOf) ?: servers
        scope.launch {
            refreshing = true
            val failures = mutableMapOf<String, ErrorCode>()
            // One server failing does not hide what the others have.
            targets.forEach { target ->
                try {
                    services.blossom.list(target, identity)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failures[target] = error.asUnchain().code
                }
            }
            problems = failures
            refreshing = false
        }
    }

    Screen(
        title = stringResource(R.string.nav_blossom),
        actions = {
            if (owner != null) {
                IconButton(onClick = ::refresh, enabled = !refreshing && servers.isNotEmpty()) {
                    Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.refresh))
                }
                Box {
                    var sorting by remember { mutableStateOf(false) }
                    IconButton(onClick = { sorting = true }) {
                        Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = stringResource(R.string.sort))
                    }
                    DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                        BlobSort.entries.forEach {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(sortLabel(it)),
                                        fontWeight = if (it == sort) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (it == sort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                },
                                onClick = { sort = it; sorting = false },
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onOpenServers) { Icon(Icons.Outlined.Dns, contentDescription = stringResource(R.string.servers)) }
        },
    ) { modifier ->
        if (owner == null) {
            EmptyState(
                icon = Icons.Outlined.Cloud,
                text = stringResource(R.string.blossom_login_needed),
                modifier = modifier,
                action = {
                    Button(onClick = onOpenAccounts, shape = RoundedCornerShape(14.dp)) {
                        Text(stringResource(R.string.log_in))
                    }
                },
            )
            return@Screen
        }
        if (servers.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Dns,
                text = stringResource(R.string.error_no_server),
                modifier = modifier,
                action = {
                    Button(onClick = onOpenServers, shape = RoundedCornerShape(14.dp)) {
                        Text(stringResource(R.string.add_server))
                    }
                },
            )
            return@Screen
        }
        val groups = groupBlobs(copies, owner, server, search, filter, sort, byHash.mapValues { it.value.title })
        Column(modifier) {
            if (refreshing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(5.dp).clip(CircleShape),
                    strokeCap = StrokeCap.Round,
                )
            }
            SearchField(
                value = search,
                onValueChange = { search = it },
                placeholder = stringResource(R.string.search),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(server == null, { server = null }, { Text(stringResource(R.string.all_servers)) })
                servers.forEach { url -> FilterChip(server == url, { server = url }, { Text(UrlPolicy.hostOf(url) ?: url) }) }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BlobFilter.entries.forEach { value ->
                    FilterChip(filter == value, { filter = value }, { Text(stringResource(filterLabel(value))) })
                }
            }
            problems.forEach { (url, code) ->
                Text(
                    "${UrlPolicy.hostOf(url)}: ${stringResource(errorLabel(code))}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
            if (groups.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.Cloud,
                    text = stringResource(R.string.blossom_empty),
                    action = {
                        FilledTonalButton(onClick = ::refresh, enabled = !refreshing, shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.refresh))
                        }
                    },
                )
            } else {
                LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(groups, key = { it.sha256 }) { group ->
                        val local = byHash[group.sha256]
                        SurfaceCard(
                            shape = MaterialTheme.shapes.medium,
                            contentPadding = PaddingValues(12.dp),
                            onClick = { open = group.sha256 },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Thumbnail(preview(group, local), Modifier.size(width = 96.dp, height = 56.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        local?.title ?: group.name ?: group.sha256.take(16),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        PillBadge(formatBytes(group.size))
                                        PillBadge(
                                            text = pluralStringResource(R.plurals.copies, group.copies.size, group.copies.size),
                                            icon = Icons.Outlined.CloudDone,
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                    Hint(
                                        listOfNotNull(
                                            group.mime,
                                            group.uploadedAt.takeIf { it > 0 }?.let { formatDate(it) },
                                        ).joinToString(" · "),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        val selected = open?.let { hash -> groups.firstOrNull { it.sha256 == hash } }
        if (selected != null) {
            BlobDialog(selected, byHash[selected.sha256], servers, { open = null }, onPlay, onCompose)
        }
    }
}

/** A local picture when we have one; otherwise only images are fetched from the server. */
private fun preview(group: BlobGroup, local: MediaItem?): Any? =
    local?.thumbnailPath ?: group.copies.first().thumbnailUrl
        ?: group.copies.first().url.takeIf { group.mime.startsWith("image/") && group.size < 5_000_000 }

@Composable
private fun BlobDialog(
    group: BlobGroup,
    local: MediaItem?,
    servers: List<String>,
    onClose: () -> Unit,
    onPlay: (String) -> Unit,
    onCompose: (String) -> Unit,
) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val extras = MaterialTheme.extras
    var deleting by remember { mutableStateOf<BlobCopy?>(null) }
    var availability by remember(group.sha256) { mutableStateOf(emptyMap<String, Boolean>()) }
    val queued = stringResource(R.string.added_to_queue)
    val mirrored = stringResource(R.string.mirrored)
    val deleted = stringResource(R.string.deleted_from_server)
    val copied = stringResource(R.string.copied)

    AlertDialog(
        onDismissRequest = onClose,
        shape = MaterialTheme.shapes.extraLarge,
        title = {
            Text(
                local?.title ?: group.name ?: group.sha256.take(16),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LabeledValue("SHA-256", group.sha256, copyable = true, monospace = true)
                LabeledValue(stringResource(R.string.type), group.mime)
                LabeledValue(stringResource(R.string.size), formatBytes(group.size))
                local?.let { LabeledValue(stringResource(R.string.file_name), it.fileName) }
                if (group.mime.startsWith("video/") || group.mime.startsWith("audio/")) {
                    Button(
                        onClick = { onPlay(group.sha256) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.play))
                    }
                }
                if (local == null) {
                    FilledTonalButton(
                        onClick = {
                            actions.run {
                                val uri = BlossomUri(
                                    group.sha256,
                                    group.copies.first().url.substringAfterLast('.', "bin").takeIf { it.length <= 8 } ?: "bin",
                                    group.copies.map { it.server },
                                )
                                services.transfers.enqueue(
                                    listOf(TransferRequest(uri.toString(), PipelineMode.DOWNLOAD_ONLY, DownloadOptions(preset = QualityPreset.ORIGINAL))),
                                )
                                actions.message(queued)
                                onClose()
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.download_local_copy))
                    }
                }
                OutlinedButton(
                    onClick = { onCompose(group.sha256) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Publish, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.compose_publication))
                }
                SectionHeader(stringResource(R.string.copies_on_servers))
                group.copies.forEachIndexed { index, copy ->
                    if (index > 0) HorizontalDivider(color = extras.cardBorder)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                UrlPolicy.hostOf(copy.server) ?: copy.server,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            availability[copy.server]?.let { ok ->
                                PillBadge(
                                    text = stringResource(if (ok) R.string.available else R.string.not_available),
                                    icon = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                    containerColor = if (ok) extras.successContainer else MaterialTheme.colorScheme.errorContainer,
                                    contentColor = if (ok) extras.success else MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Hint(copy.url)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    actions.run {
                                        val present = services.blossom.verify(copy)
                                        availability = availability + (copy.server to present)
                                    }
                                },
                            ) { Text(stringResource(R.string.check)) }
                            IconButton(onClick = {
                                context.copyToClipboard(copy.url)
                                actions.message(copied)
                            }) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy), modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { context.shareText(copy.url) }) {
                                Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.share), modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { deleting = copy }) {
                                Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete_from_server), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                val missing = servers.filter { target -> group.copies.none { it.server == target } }
                if (missing.isNotEmpty()) {
                    SectionHeader(stringResource(R.string.mirror_to))
                    missing.forEach { target ->
                        OutlinedButton(
                            onClick = {
                                actions.run {
                                    services.blossom.mirror(group.copies.first(), target)
                                    actions.message(mirrored)
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(UrlPolicy.hostOf(target) ?: target) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )

    deleting?.let { copy ->
        ConfirmDialog(
            title = stringResource(R.string.delete_from_server),
            text = stringResource(R.string.delete_from_server_text, UrlPolicy.hostOf(copy.server) ?: copy.server),
            confirm = stringResource(R.string.delete),
            onConfirm = {
                actions.run {
                    services.blossom.delete(copy.server, copy.sha256, copy.ownerPubkey)
                    actions.message(deleted)
                }
            },
            onDismiss = { deleting = null },
        )
    }
}
