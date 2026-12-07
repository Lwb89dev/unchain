package app.unchain.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.Container
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.ProxySettings
import app.unchain.core.model.ProxyType
import app.unchain.core.model.QualityPreset
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.SwitchRow
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.modeLabel
import app.unchain.core.ui.presetLabel
import app.unchain.core.ui.rememberActions

/** Reads the settings and gives a way to change them. */
@Composable
internal fun settingsState(): Pair<AppSettings, ((AppSettings) -> AppSettings) -> Unit> {
    val services = LocalServices.current
    val actions = rememberActions()
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    return settings to { change -> actions.run { services.settings.update(change) } }
}

@Composable
internal fun NumberField(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text,
        { input ->
            text = input.filter(Char::isDigit).take(7)
            text.toIntOrNull()?.takeIf { it in range }?.let(onChange)
        },
        label = { Text(label) },
        isError = text.toIntOrNull()?.let { it !in range } ?: true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
    )
}

@Composable
fun DownloadsPage(onBack: () -> Unit) {
    val (settings, update) = settingsState()
    Screen(title = stringResource(R.string.settings_downloads), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            SurfaceCard {
                SectionHeader(stringResource(R.string.settings_downloads), icon = Icons.Outlined.Download)
                Picker(
                    stringResource(R.string.default_action), settings.defaultMode, PipelineMode.entries,
                    { stringResource(modeLabel(it)) }, { value -> update { it.copy(defaultMode = value) } }, Modifier.fillMaxWidth(),
                )
                Picker(
                    stringResource(R.string.default_quality), settings.defaultPreset, QualityPreset.entries,
                    { stringResource(presetLabel(it)) }, { value -> update { it.copy(defaultPreset = value) } }, Modifier.fillMaxWidth(),
                )
                val auto = stringResource(R.string.automatic)
                val original = stringResource(R.string.preset_original)
                Picker(
                    stringResource(R.string.default_container), settings.defaultContainer, Container.entries,
                    { if (it == Container.AUTO) auto else it.name }, { value -> update { it.copy(defaultContainer = value) } },
                    Modifier.fillMaxWidth(),
                )
                Picker(
                    stringResource(R.string.audio_format), settings.defaultAudioFormat, AudioFormat.entries,
                    { if (it == AudioFormat.ORIGINAL) original else it.name }, { value -> update { it.copy(defaultAudioFormat = value) } },
                    Modifier.fillMaxWidth(),
                )
            }

            SurfaceCard {
                SectionHeader(stringResource(R.string.preset_nostr), icon = Icons.Outlined.AutoAwesome)
                Picker(
                    stringResource(R.string.max_resolution), settings.compatibleMaxHeight, listOf(480, 720, 1080, 1440, 2160),
                    { "${it}p" }, { value -> update { it.copy(compatibleMaxHeight = value) } }, Modifier.fillMaxWidth(),
                )
                NumberField(stringResource(R.string.max_size_mb), settings.compatibleMaxSizeMb, 0..100_000, { value ->
                    update { it.copy(compatibleMaxSizeMb = value) }
                })
                SwitchRow(stringResource(R.string.embed_metadata), settings.embedMetadata, { v -> update { it.copy(embedMetadata = v) } })
                SwitchRow(stringResource(R.string.save_thumbnail), settings.saveThumbnail, { v -> update { it.copy(saveThumbnail = v) } })
            }

            SurfaceCard {
                SectionHeader(stringResource(R.string.queue), icon = Icons.Outlined.Speed)
                Picker(
                    stringResource(R.string.concurrent_transfers), settings.concurrentTransfers, listOf(1, 2, 3, 4, 5),
                    { it.toString() }, { value -> update { it.copy(concurrentTransfers = value) } }, Modifier.fillMaxWidth(),
                )
                SwitchRow(stringResource(R.string.auto_retry), settings.autoRetry, { v -> update { it.copy(autoRetry = v) } })
                if (settings.autoRetry) {
                    NumberField(stringResource(R.string.max_attempts), settings.maxAttempts, 1..20, { v -> update { it.copy(maxAttempts = v) } })
                }
                NumberField(stringResource(R.string.bandwidth_limit), settings.bandwidthLimitKbps, 0..1_000_000, { v ->
                    update { it.copy(bandwidthLimitKbps = v) }
                })
                SwitchRow(stringResource(R.string.wifi_only), settings.wifiOnly, { v -> update { it.copy(wifiOnly = v) } })
                SwitchRow(stringResource(R.string.charging_only), settings.chargingOnly, { v -> update { it.copy(chargingOnly = v) } })
            }
        }
    }
}

@Composable
fun StoragePage(onBack: () -> Unit) {
    val services = LocalServices.current
    val context = LocalContext.current
    val (settings, update) = settingsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // Keep access across restarts, to this folder only.
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            update { it.copy(saveTreeUri = uri.toString()) }
        }
    }
    Screen(title = stringResource(R.string.settings_storage), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            SurfaceCard {
                SectionHeader(stringResource(R.string.save_location), icon = Icons.Outlined.Folder)
                val folder = settings.saveTreeUri?.let { Uri.decode(Uri.parse(it).lastPathSegment) }
                LabeledValue(stringResource(R.string.save_location), folder ?: stringResource(R.string.save_location_default))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { picker.launch(null) },
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.choose_folder))
                    }
                    if (settings.saveTreeUri != null) {
                        OutlinedButton(
                            onClick = { update { it.copy(saveTreeUri = null) } },
                            shape = RoundedCornerShape(14.dp),
                        ) { Text(stringResource(R.string.use_default)) }
                    }
                }
            }
            SurfaceCard {
                LabeledValue(stringResource(R.string.free_space), formatBytes(remember { services.storage.freeSpace() }))
                LabeledValue(stringResource(R.string.temporary_files), formatBytes(remember { services.storage.workSize() }))
                Hint(stringResource(R.string.temporary_files_hint))
            }
        }
    }
}

@Composable
fun NetworkPage(onBack: () -> Unit) {
    val (settings, update) = settingsState()
    val proxy = settings.proxy
    fun change(value: ProxySettings) = update { it.copy(proxy = value) }
    Screen(title = stringResource(R.string.settings_network), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            SurfaceCard {
                SectionHeader(stringResource(R.string.proxy), icon = Icons.Outlined.Security)
                val none = stringResource(R.string.none)
                Picker(
                    stringResource(R.string.proxy_type), proxy.type, ProxyType.entries,
                    { if (it == ProxyType.NONE) none else it.name }, { change(proxy.copy(type = it)) }, Modifier.fillMaxWidth(),
                )
                if (proxy.type != ProxyType.NONE) {
                    var host by remember(proxy.host) { mutableStateOf(proxy.host) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            host,
                            {
                                host = it.trim()
                                if (host.isNotEmpty() && host.none(Char::isWhitespace)) change(proxy.copy(host = host))
                            },
                            label = { Text(stringResource(R.string.proxy_host)) },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.weight(2f),
                        )
                        NumberField(stringResource(R.string.proxy_port), proxy.port, 1..65535, { change(proxy.copy(port = it)) }, Modifier.weight(1f))
                    }
                }
                OutlinedButton(
                    onClick = { change(ProxySettings(ProxyType.SOCKS5, "127.0.0.1", 9050)) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.use_orbot))
                }
                Notice(stringResource(R.string.proxy_notice))
            }

            SurfaceCard {
                SectionHeader(stringResource(R.string.timeouts), icon = Icons.Outlined.Schedule)
                NumberField(stringResource(R.string.connect_timeout), settings.connectTimeoutSeconds, 3..120, { v ->
                    update { it.copy(connectTimeoutSeconds = v) }
                })
                NumberField(stringResource(R.string.read_timeout), settings.readTimeoutSeconds, 5..600, { v ->
                    update { it.copy(readTimeoutSeconds = v) }
                })
                Hint(stringResource(R.string.vpn_notice))
            }
        }
    }
}
