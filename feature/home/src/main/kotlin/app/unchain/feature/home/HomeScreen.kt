package app.unchain.feature.home

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Publish
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.designsystem.extras
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.UploadPolicy
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.HeroCard
import app.unchain.core.ui.Hint
import app.unchain.core.ui.IconBadge
import app.unchain.core.ui.InfoRow
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SearchField
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.ServerPickerDialog
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.TorPill
import app.unchain.core.ui.UnchainMark
import app.unchain.core.ui.clipboardText
import app.unchain.core.ui.errorLabel
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.modeLabel
import app.unchain.core.ui.rememberActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something another app handed over: shared text or files. */
data class IncomingInput(val text: String? = null, val files: List<String> = emptyList())

private suspend fun Context.readList(uri: Uri): String = withContext(Dispatchers.IO) {
    contentResolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArray(256 * 1024)
        var size = 0
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        buffer.decodeToString(0, size)
    }.orEmpty()
}

@Composable
fun HomeScreen(
    incoming: IncomingInput?,
    onIncomingConsumed: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenServers: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenItem: (Long) -> Unit,
    onOpenAppearance: () -> Unit = {},
    onSearchWeb: (String) -> Unit,
) {
    val services = LocalServices.current
    val context = LocalContext.current
    val actions = rememberActions()
    val model: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(services) } })
    val state by model.state.collectAsStateWithLifecycle()
    val recent by model.recent.collectAsStateWithLifecycle()
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    var confirmUpload by remember { mutableStateOf<PipelineMode?>(null) }
    var chooseServers by remember { mutableStateOf<PipelineMode?>(null) }

    LaunchedEffect(incoming) {
        if (incoming == null) return@LaunchedEffect
        if (incoming.files.isNotEmpty()) model.submitFiles(incoming.files) else incoming.text?.let(model::submit)
        onIncomingConsumed()
    }

    val listPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) actions.run { model.submit(context.readList(uri)) }
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) model.submitFiles(uris.map { it.toString() })
    }

    val queuedMessage = stringResource(R.string.added_to_queue)
    val showQueue = stringResource(R.string.show)
    val needAccount = stringResource(R.string.error_not_logged_in)
    val needServer = stringResource(R.string.error_no_server)
    val logIn = stringResource(R.string.log_in)
    val addServer = stringResource(R.string.add_server)

    fun start(mode: PipelineMode, servers: List<String> = emptyList()) {
        actions.run {
            try {
                if (model.enqueue(mode, servers) > 0) actions.message(queuedMessage, showQueue, onOpenTransfers)
            } catch (error: UnchainException) {
                when (error.code) {
                    ErrorCode.NOT_LOGGED_IN -> actions.message(needAccount, logIn, onOpenAccounts)
                    ErrorCode.NO_SERVER -> actions.message(needServer, addServer, onOpenServers)
                    else -> throw error
                }
            }
        }
    }

    fun proceed(mode: PipelineMode) {
        if (mode.uploads && settings.uploadPolicy == UploadPolicy.MANUAL) chooseServers = mode else start(mode)
    }

    fun request(mode: PipelineMode) {
        // The first upload explains what publishing a file means.
        if (mode.uploads && !settings.publicUploadAcknowledged) confirmUpload = mode else proceed(mode)
    }

    val stage = state.stage
    val somethingToSave = stage is HomeStage.Ready || stage is HomeStage.Playlist || stage is HomeStage.Batch
    val canSave = somethingToSave && (stage !is HomeStage.Playlist || stage.selected.isNotEmpty())

    Screen(
        title = stringResource(R.string.app_title),
        titleContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UnchainMark(modifier = Modifier.size(30.dp))
                Text(
                    stringResource(R.string.app_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }
        },
        actions = {
            IconButton(onClick = { onSearchWeb("") }) {
                Icon(Icons.Outlined.TravelExplore, contentDescription = stringResource(R.string.browser_title))
            }
            IconButton(onClick = onOpenAppearance) {
                Icon(
                    Icons.Outlined.Palette,
                    contentDescription = stringResource(R.string.theme),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (account?.picture != null) {
                Box(
                    Modifier
                        .padding(end = 8.dp)
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onOpenAccounts),
                ) {
                    Thumbnail(account?.picture, Modifier.size(32.dp), shape = CircleShape)
                }
            } else {
                IconButton(onClick = onOpenAccounts) {
                    Icon(
                        Icons.Outlined.AccountCircle,
                        contentDescription = stringResource(R.string.accounts),
                        tint = if (account != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        bottomBar = { if (somethingToSave) PipelineBar(settings.defaultMode, ::request, canSave) },
    ) { modifier ->
        ScrollColumn(modifier) {
            WebSearchBar(onSearchWeb)
            HeroCard {
                OutlinedTextField(
                    value = state.input,
                    onValueChange = model::setInput,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.url_hint), color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    leadingIcon = {
                        Icon(Icons.Outlined.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedBorderColor = MaterialTheme.extras.cardBorder,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                    ),
                    trailingIcon = {
                        if (state.input.isNotEmpty() || state.stage != HomeStage.Idle) {
                            IconButton(onClick = model::clear) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear))
                            }
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = { context.clipboardText()?.let(model::submit) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.paste), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Button(
                        onClick = model::analyze,
                        enabled = state.input.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1.15f),
                    ) {
                        Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.analyze), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        FilledTonalIconButton(onClick = { menu = true }) {
                            Icon(Icons.Outlined.FileOpen, contentDescription = stringResource(R.string.import_action))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.import_list)) },
                                leadingIcon = { Icon(Icons.Outlined.Link, contentDescription = null) },
                                onClick = {
                                    menu = false
                                    listPicker.launch(arrayOf("text/*"))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.import_media)) },
                                leadingIcon = { Icon(Icons.Outlined.VideoLibrary, contentDescription = null) },
                                onClick = {
                                    menu = false
                                    mediaPicker.launch(arrayOf("video/*", "audio/*"))
                                },
                            )
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = stage,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
                contentKey = { it::class },
                label = "homeStage",
            ) { currentStage ->
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (currentStage) {
                        HomeStage.Idle -> Unit
                        HomeStage.Analyzing -> SurfaceCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                IconBadge(Icons.Outlined.Search)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(R.string.state_extracting), style = MaterialTheme.typography.titleMedium)
                                    Hint(state.input.trim().take(60))
                                }
                                TextButton(onClick = model::clear) { Text(stringResource(R.string.cancel)) }
                            }
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                                strokeCap = StrokeCap.Round,
                            )
                        }
                        is HomeStage.Failed -> SurfaceCard(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                IconBadge(
                                    Icons.Outlined.ErrorOutline,
                                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                                    contentColor = MaterialTheme.colorScheme.error,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        stringResource(errorLabel(currentStage.code)),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    currentStage.detail?.let { Hint(it) }
                                    if (currentStage.code.retryable) {
                                        OutlinedButton(onClick = model::analyze, shape = RoundedCornerShape(12.dp)) {
                                            Text(stringResource(R.string.retry))
                                        }
                                    }
                                }
                            }
                        }
                        is HomeStage.Ready -> {
                            MediaSummary(currentStage.info)
                            QualityControls(state.options, currentStage.info, settings, model::setOptions)
                            MediaDetails(currentStage.info)
                        }
                        is HomeStage.Playlist -> {
                            SurfaceCard {
                                SectionHeader(
                                    currentStage.playlist.title,
                                    icon = Icons.Outlined.PlaylistPlay,
                                    badge = "${currentStage.selected.size}/${currentStage.playlist.entries.size}",
                                )
                                val all = currentStage.playlist.entries.indices.toSet()
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Hint(
                                        pluralStringResource(R.plurals.items_selected, currentStage.selected.size, currentStage.selected.size),
                                        Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { model.select(all) }) { Text(stringResource(R.string.select_all)) }
                                    TextButton(onClick = { model.select(emptySet()) }) { Text(stringResource(R.string.select_none)) }
                                }
                                HorizontalDivider(color = MaterialTheme.extras.cardBorder)
                                // Bounded: playlists are capped by the extractor.
                                currentStage.playlist.entries.forEachIndexed { index, entry ->
                                    val checked = index in currentStage.selected
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(MaterialTheme.shapes.small)
                                            .heightIn(min = 48.dp)
                                            .clickable {
                                                model.select(if (checked) currentStage.selected - index else currentStage.selected + index)
                                            }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                            Text(
                                                entry.title ?: entry.url,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            entry.durationSeconds?.let { Hint(formatDuration(it)) }
                                        }
                                    }
                                }
                            }
                            QualityControls(state.options, null, settings, model::setOptions)
                        }
                        is HomeStage.Batch -> {
                            SurfaceCard {
                                SectionHeader(
                                    pluralStringResource(R.plurals.links_found, currentStage.urls.size, currentStage.urls.size),
                                    icon = Icons.Outlined.Link,
                                    badge = currentStage.urls.size.toString(),
                                )
                                currentStage.urls.take(30).forEach { url ->
                                    Text(
                                        Uri.decode(url).takeLast(90),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            QualityControls(state.options, null, settings, model::setOptions)
                        }
                    }
                }
            }

            if (state.stage == HomeStage.Idle) {
                if (recent.isNotEmpty()) {
                    SectionHeader(
                        stringResource(R.string.recent_downloads),
                        icon = Icons.Outlined.History,
                        badge = recent.size.toString(),
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        recent.forEach { item ->
                            SurfaceCard(
                                modifier = Modifier.width(196.dp),
                                shape = MaterialTheme.shapes.medium,
                                contentPadding = PaddingValues(0.dp),
                                onClick = { onOpenItem(item.id) },
                            ) {
                                Thumbnail(
                                    model = item.thumbnailPath,
                                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                                    kind = item.kind,
                                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                                    duration = item.durationSeconds?.let(::formatDuration),
                                    scrim = true,
                                )
                                Column(
                                    Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        item.title,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Hint(
                                        listOfNotNull(formatBytes(item.size), item.platform).joinToString(" · "),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    SurfaceCard {
                        InfoRow(
                            icon = Icons.Outlined.Download,
                            title = stringResource(R.string.mode_download),
                            text = stringResource(R.string.guest_explanation),
                        )
                        HorizontalDivider(color = MaterialTheme.extras.cardBorder)
                        InfoRow(
                            icon = Icons.Outlined.CloudUpload,
                            title = stringResource(R.string.nav_blossom),
                            text = stringResource(R.string.servers_explanation),
                        )
                        HorizontalDivider(color = MaterialTheme.extras.cardBorder)
                        InfoRow(
                            icon = Icons.Outlined.Publish,
                            title = stringResource(R.string.publication),
                            text = stringResource(R.string.privacy_statement),
                        )
                    }
                }
            }
        }
    }

    confirmUpload?.let { mode ->
        ConfirmDialog(
            title = stringResource(R.string.upload_warning_title),
            text = stringResource(R.string.upload_warning),
            confirm = stringResource(R.string.understood),
            onConfirm = {
                actions.run { services.settings.update { it.copy(publicUploadAcknowledged = true) } }
                proceed(mode)
            },
            onDismiss = { confirmUpload = null },
        )
    }
    chooseServers?.let { mode ->
        ServerPickerDialog(onDismiss = { chooseServers = null }, onPick = { start(mode, it) })
    }
}

/** A labeled entry point so web search is distinct from download analysis. */
@Composable
private fun WebSearchBar(onSearch: (String) -> Unit) {
    // Not saveable: what is searched for is not written anywhere.
    var query by remember { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    fun submit() {
        if (query.isNotBlank()) {
            focusManager.clearFocus()
            onSearch(query.trim())
            query = ""
        }
    }
    HeroCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader(stringResource(R.string.browser_title), modifier = Modifier.weight(1f), icon = Icons.Outlined.TravelExplore)
            TorPill()
        }
        Hint(stringResource(R.string.browser_entry_hint))
        SearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.browser_input),
            onSearch = ::submit,
        )
        FilledTonalButton(onClick = ::submit, enabled = query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.search))
        }
    }
}

/** Download & Blossom is the main action unless the user made another one their default. */
@Composable
private fun PipelineBar(preferred: PipelineMode, onPick: (PipelineMode) -> Unit, enabled: Boolean) {
    val primary = if (preferred == PipelineMode.DOWNLOAD_ONLY) PipelineMode.DOWNLOAD_AND_BLOSSOM else preferred
    var menu by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.extras.cardBorder),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = { onPick(PipelineMode.DOWNLOAD_ONLY) },
                enabled = enabled,
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.mode_download), maxLines = 1)
            }
            Button(
                onClick = { onPick(primary) },
                enabled = enabled,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(modeLabel(primary)), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box {
                IconButton(onClick = { menu = true }, enabled = enabled) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    PipelineMode.entries.filter { it != primary && it != PipelineMode.DOWNLOAD_ONLY }.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(stringResource(modeLabel(mode))) },
                            onClick = {
                                menu = false
                                onPick(mode)
                            },
                        )
                    }
                }
            }
        }
    }
}
