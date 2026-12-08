package app.unchain.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.AppLog
import app.unchain.core.common.UrlPolicy
import app.unchain.core.designsystem.Palette
import app.unchain.core.designsystem.extras
import app.unchain.core.designsystem.previewPalette
import app.unchain.core.model.EngineChannel
import app.unchain.core.model.EngineDiagnostics
import app.unchain.core.model.EngineVersion
import app.unchain.core.model.ThemeId
import app.unchain.core.ui.AppLanguages
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.HeroCard
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.SwitchRow
import app.unchain.core.ui.UnchainMark
import app.unchain.core.ui.openWeb
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.themeName
import app.unchain.protocol.nostr.RelayEntry
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun RelaysPage(onBack: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val relays by remember(owner) { services.accounts.observeRelays(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var input by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val published = stringResource(R.string.relay_list_published)
    val refused = stringResource(R.string.error_publish_rejected)

    fun save(list: List<RelayEntry>) = actions.run { services.accounts.setRelays(owner, list) }

    Screen(title = stringResource(R.string.relays), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            SurfaceCard {
                Hint(stringResource(R.string.relays_explanation))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        input, { input = it },
                        label = { Text(stringResource(R.string.add_relay)) },
                        placeholder = { Text("wss://") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = UrlPolicy.normalizeRelay(input) != null,
                        shape = RoundedCornerShape(14.dp),
                        onClick = {
                            val url = UrlPolicy.normalizeRelay(input)!!
                            save(relays.filter { it.url != url } + RelayEntry(url))
                            input = ""
                        },
                    ) { Text(stringResource(R.string.add)) }
                }
            }

            relays.forEach { relay ->
                SurfaceCard(contentPadding = PaddingValues(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text(
                            relay.url,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { save(relays.filter { it.url != relay.url }) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.remove), modifier = Modifier.size(20.dp))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        fun change(value: RelayEntry) = save(relays.map { if (it.url == relay.url) value else it })
                        FilterChip(relay.read, { change(relay.copy(read = !relay.read)) }, { Text(stringResource(R.string.relay_read)) })
                        FilterChip(relay.write, { change(relay.copy(write = !relay.write)) }, { Text(stringResource(R.string.relay_write)) })
                    }
                }
            }
            if (account != null && relays.isNotEmpty()) {
                OutlinedButton(
                    onClick = { confirm = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.publish_relay_list))
                }
            }
        }
    }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.publish_relay_list),
            text = stringResource(R.string.publish_relay_list_text),
            confirm = stringResource(R.string.publish),
            onConfirm = {
                actions.run {
                    val result = services.login.publishRelayList(owner)
                    actions.message(if (result.accepted) published else refused)
                }
            },
            onDismiss = { confirm = false },
        )
    }
}

@Composable
fun PrivacyPage(onBack: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val (settings, update) = settingsState()
    var clearing by remember { mutableStateOf(false) }
    val cleared = stringResource(R.string.history_cleared)
    Screen(title = stringResource(R.string.settings_privacy), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            Notice(stringResource(R.string.privacy_statement), icon = Icons.Outlined.VerifiedUser)
            SurfaceCard {
                SwitchRow(stringResource(R.string.keep_history), settings.keepHistory, { v -> update { it.copy(keepHistory = v) } })
                OutlinedButton(
                    onClick = { clearing = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.clear_history)) }
                Hint(stringResource(R.string.clear_history_hint))
            }
            SurfaceCard {
                Hint(stringResource(R.string.backup_statement))
                Hint(stringResource(R.string.upload_warning))
            }
        }
    }
    if (clearing) {
        ConfirmDialog(
            title = stringResource(R.string.clear_history),
            text = stringResource(R.string.clear_history_hint),
            confirm = stringResource(R.string.clear),
            onConfirm = {
                actions.run {
                    services.transfers.clearFinished()
                    AppLog.clear()
                    actions.message(cleared)
                }
            },
            onDismiss = { clearing = false },
        )
    }
}

@Composable
fun EnginePage(onBack: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val (settings, update) = settingsState()
    val updating by services.engine.updating.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    val version by produceState<EngineVersion?>(null, revision) { value = runCatching { services.engine.version() }.getOrNull() }
    var diagnostics by remember { mutableStateOf<EngineDiagnostics?>(null) }
    var available by remember(settings.engineChannel) { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val upToDate = stringResource(R.string.engine_up_to_date)

    Screen(title = stringResource(R.string.settings_engine), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            if (updating || checking) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    strokeCap = StrokeCap.Round,
                )
            }
            version?.let { current ->
                SurfaceCard {
                    SectionHeader("yt-dlp", icon = Icons.Outlined.Extension, badge = current.ytDlp)
                    LabeledValue(stringResource(R.string.engine_bundled), current.bundled)
                    Picker(
                        stringResource(R.string.engine_channel), settings.engineChannel, EngineChannel.entries,
                        { it.name.lowercase().replaceFirstChar(Char::uppercase) },
                        { value -> update { it.copy(engineChannel = value) } }, Modifier.fillMaxWidth(),
                    )
                    FilledTonalButton(
                        enabled = !updating && !checking,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            actions.run {
                                checking = true
                                try {
                                    available = services.engine.checkForUpdate()
                                    if (available == null) actions.message(upToDate)
                                } finally {
                                    checking = false
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.engine_check)) }
                    available?.let { next ->
                        Button(
                            enabled = !updating,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                actions.run {
                                    services.engine.installUpdate()
                                    available = null
                                    revision++
                                }
                            },
                        ) { Text(stringResource(R.string.engine_install, next)) }
                    }
                    if (current.canRollback) {
                        OutlinedButton(
                            enabled = !updating,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                actions.run {
                                    services.engine.rollback()
                                    revision++
                                }
                            },
                        ) { Text(stringResource(R.string.engine_rollback)) }
                    }
                    Hint(stringResource(R.string.engine_verification))
                }
            }
            SurfaceCard {
                SectionHeader(stringResource(R.string.diagnostics))
                OutlinedButton(
                    onClick = { actions.run { diagnostics = services.engine.diagnostics() } },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.run_diagnostics))
                }
                diagnostics?.let {
                    LabeledValue("Python", it.python)
                    LabeledValue("yt-dlp", it.ytDlp)
                    LabeledValue("JavaScript", it.javaScript)
                    LabeledValue("FFmpeg", it.ffmpeg)
                }
            }
        }
    }
}

/** Languages the app ships, shown with their own names. */
private fun languageName(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
}

@Composable
fun AppearancePage(onBack: () -> Unit) {
    val (settings, update) = settingsState()
    var scale by remember(settings.textScale) { mutableStateOf(settings.textScale) }
    val systemDark = isSystemInDarkTheme()

    Screen(title = stringResource(R.string.settings_appearance), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            // Interactive Visual Theme Gallery
            SectionHeader(
                stringResource(R.string.theme),
                icon = Icons.Outlined.Palette,
                badge = "${ThemeId.entries.size}",
            )
            ThemeId.entries.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { theme ->
                        ThemePreviewCard(
                            theme = theme,
                            palette = previewPalette(theme, systemDark),
                            selected = settings.theme == theme,
                            onSelect = { update { it.copy(theme = theme) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }

            // Text size card with live percentage badge
            SurfaceCard {
                SectionHeader(
                    stringResource(R.string.text_size),
                    icon = Icons.Outlined.FormatSize,
                    badge = "${(scale * 100).toInt()}%",
                )
                Slider(
                    value = scale,
                    onValueChange = { scale = it },
                    onValueChangeFinished = { update { it.copy(textScale = scale) } },
                    valueRange = 0.85f..1.5f,
                    steps = 12,
                )
            }

            // Language picker card
            SurfaceCard {
                SectionHeader(stringResource(R.string.language), icon = Icons.Outlined.Language)
                val system = stringResource(R.string.theme_system)
                Picker(
                    stringResource(R.string.language), settings.language, listOf("") + AppLanguages,
                    { if (it.isEmpty()) system else languageName(it) }, { value -> update { it.copy(language = value) } },
                    Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Miniature live mockup card for one theme in the Appearance gallery. */
@Composable
private fun ThemePreviewCard(
    theme: ThemeId,
    palette: Palette,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val border = if (selected) {
        BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.extras.cardBorder)
    }
    Surface(
        onClick = onSelect,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = border,
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Miniature app window preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(78.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.background)
                    .border(1.dp, palette.text.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                    .padding(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Mini top bar + colour dots
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .width(34.dp)
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(palette.text.copy(alpha = 0.85f)),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(palette.primary))
                            Box(Modifier.size(8.dp).clip(CircleShape).background(palette.accent))
                        }
                    }
                    // Mini card surface
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.surface)
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(
                                Modifier
                                    .width(44.dp)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(palette.text.copy(alpha = 0.78f)),
                            )
                            Box(
                                Modifier
                                    .width(30.dp)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(palette.muted.copy(alpha = 0.7f)),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.primary)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Box(
                                Modifier
                                    .width(12.dp)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(palette.onPrimary),
                            )
                        }
                    }
                }
                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }

            // Label & light/dark/system icon
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = when {
                        theme == ThemeId.SYSTEM -> Icons.Outlined.BrightnessAuto
                        palette.dark -> Icons.Outlined.DarkMode
                        else -> Icons.Outlined.LightMode
                    },
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    themeName(theme),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun LogsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val actions = rememberActions()
    var lines by remember { mutableStateOf(AppLog.snapshot()) }
    val exported = stringResource(R.string.exported)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            actions.run {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(lines.joinToString("\n").toByteArray()) }
                }
                actions.message(exported)
            }
        }
    }
    Screen(
        title = stringResource(R.string.settings_logs),
        onBack = onBack,
        actions = {
            IconButton(onClick = { export.launch("unchain-log.txt") }) {
                Icon(Icons.Outlined.Save, contentDescription = stringResource(R.string.export))
            }
            IconButton(onClick = {
                AppLog.clear()
                lines = emptyList()
            }) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.clear)) }
        },
    ) { modifier ->
        LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Notice(stringResource(R.string.logs_notice)) }
            items(lines.asReversed()) { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
fun AboutPage(versionName: String, sourceUrl: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var licenses by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        licenses = withContext(Dispatchers.IO) {
            listOf("LICENSE", "THIRD_PARTY_LICENSES.md", "ARTI_LICENSES.txt").mapNotNull { name ->
                runCatching { context.assets.open("licenses/$name").bufferedReader().use { it.readText() } }.getOrNull()
            }.joinToString("\n\n")
        }
    }
    Screen(title = stringResource(R.string.settings_about), onBack = onBack) { modifier ->
        LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                HeroCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        UnchainMark(modifier = Modifier.size(44.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.app_title), style = MaterialTheme.typography.headlineSmall)
                            PillBadge(
                                text = "v$versionName",
                                icon = Icons.Outlined.AutoAwesome,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    Hint(stringResource(R.string.privacy_statement))
                    FilledTonalButton(
                        onClick = { context.openWeb(sourceUrl) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.source_code))
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.licenses)) }
            // Split so a long text does not become one enormous layout.
            items(licenses.split("\n\n")) { paragraph ->
                Text(paragraph, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
