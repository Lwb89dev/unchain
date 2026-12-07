package app.unchain.feature.home

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.UploadPolicy
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.ServerPickerDialog
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.clipboardText
import app.unchain.core.ui.errorLabel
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
) {
    val services = LocalServices.current
    val context = LocalContext.current
    val actions = rememberActions()
    val model: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(services) } })
    val state by model.state.collectAsStateWithLifecycle()
    val recent by model.recent.collectAsStateWithLifecycle()
    val settings by services.settings.settings.collectAsStateWithLifecycle()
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
        bottomBar = { if (somethingToSave) PipelineBar(settings.defaultMode, ::request, canSave) },
    ) { modifier ->
        ScrollColumn(modifier) {
            OutlinedTextField(
                value = state.input,
                onValueChange = model::setInput,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.url_hint)) },
                maxLines = 4,
                trailingIcon = {
                    if (state.input.isNotEmpty() || state.stage != HomeStage.Idle) {
                        IconButton(onClick = model::clear) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.clear))
                        }
                    }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { context.clipboardText()?.let(model::submit) }) {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = null)
                    Text(stringResource(R.string.paste), Modifier.padding(start = 8.dp))
                }
                Button(onClick = model::analyze, enabled = state.input.isNotBlank()) {
                    Icon(Icons.Outlined.Search, contentDescription = null)
                    Text(stringResource(R.string.analyze), Modifier.padding(start = 8.dp))
                }
                var menu by remember { mutableStateOf(false) }
                Column {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Outlined.FileOpen, contentDescription = stringResource(R.string.import_action))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.import_list)) },
                            onClick = {
                                menu = false
                                listPicker.launch(arrayOf("text/*"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.import_media)) },
                            onClick = {
                                menu = false
                                mediaPicker.launch(arrayOf("video/*", "audio/*"))
                            },
                        )
                    }
                }
            }

            when (stage) {
                HomeStage.Idle -> Unit
                HomeStage.Analyzing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(stringResource(R.string.state_extracting), Modifier.weight(1f))
                        TextButton(onClick = model::clear) { Text(stringResource(R.string.cancel)) }
                    }
                }
                is HomeStage.Failed -> Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(errorLabel(stage.code)), color = MaterialTheme.colorScheme.error)
                        stage.detail?.let { Hint(it) }
                        if (stage.code.retryable) OutlinedButton(onClick = model::analyze) { Text(stringResource(R.string.retry)) }
                    }
                }
                is HomeStage.Ready -> {
                    MediaSummary(stage.info)
                    QualityControls(state.options, stage.info, settings, model::setOptions)
                    MediaDetails(stage.info)
                }
                is HomeStage.Playlist -> {
                    SectionHeader(stage.playlist.title)
                    val all = stage.playlist.entries.indices.toSet()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(
                            pluralStringResource(R.plurals.items_selected, stage.selected.size, stage.selected.size),
                            Modifier.weight(1f),
                        )
                        TextButton(onClick = { model.select(all) }) { Text(stringResource(R.string.select_all)) }
                        TextButton(onClick = { model.select(emptySet()) }) { Text(stringResource(R.string.select_none)) }
                    }
                    // Bounded: playlists are capped by the extractor.
                    stage.playlist.entries.forEachIndexed { index, entry ->
                        val checked = index in stage.selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable { model.select(if (checked) stage.selected - index else stage.selected + index) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(entry.title ?: entry.url, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                entry.durationSeconds?.let { Hint(formatDuration(it)) }
                            }
                        }
                    }
                    QualityControls(state.options, null, settings, model::setOptions)
                }
                is HomeStage.Batch -> {
                    SectionHeader(pluralStringResource(R.plurals.links_found, stage.urls.size, stage.urls.size))
                    stage.urls.take(30).forEach { Hint(Uri.decode(it).takeLast(90)) }
                    QualityControls(state.options, null, settings, model::setOptions)
                }
            }

            if (state.stage == HomeStage.Idle && recent.isNotEmpty()) {
                SectionHeader(stringResource(R.string.recent_downloads))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    recent.forEach { item ->
                        Column(Modifier.width(168.dp).clickable { onOpenItem(item.id) }) {
                            Thumbnail(item.thumbnailPath, Modifier.fillMaxWidth().aspectRatio(16f / 9f), item.kind)
                            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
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

/** Download & Blossom is the main action unless the user made another one their default. */
@Composable
private fun PipelineBar(preferred: PipelineMode, onPick: (PipelineMode) -> Unit, enabled: Boolean) {
    val primary = if (preferred == PipelineMode.DOWNLOAD_ONLY) PipelineMode.DOWNLOAD_AND_BLOSSOM else preferred
    var menu by remember { mutableStateOf(false) }
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = { onPick(PipelineMode.DOWNLOAD_ONLY) }, enabled = enabled) {
                Text(stringResource(R.string.mode_download))
            }
            Button(onClick = { onPick(primary) }, enabled = enabled, modifier = Modifier.weight(1f, fill = false)) {
                Text(stringResource(modeLabel(primary)), textAlign = TextAlign.Center)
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
