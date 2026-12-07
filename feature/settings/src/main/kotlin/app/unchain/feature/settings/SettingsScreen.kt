package app.unchain.feature.settings

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.designsystem.extras
import app.unchain.core.designsystem.resolvePalette
import app.unchain.core.model.ProxyType
import app.unchain.core.ui.HeroCard
import app.unchain.core.ui.Hint
import app.unchain.core.ui.IconBadge
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.presetLabel
import app.unchain.core.ui.shortHash
import app.unchain.core.ui.themeName
import app.unchain.protocol.nostr.Nip19

enum class SettingsPage(val title: Int) {
    ACCOUNTS(R.string.accounts),
    RELAYS(R.string.relays),
    SERVERS(R.string.servers),
    DOWNLOADS(R.string.settings_downloads),
    STORAGE(R.string.settings_storage),
    NETWORK(R.string.settings_network),
    PRIVACY(R.string.settings_privacy),
    ENGINE(R.string.settings_engine),
    APPEARANCE(R.string.settings_appearance),
    LOGS(R.string.settings_logs),
    ABOUT(R.string.settings_about),
}

@Composable
fun SettingsScreen(versionName: String = "", onOpen: (SettingsPage) -> Unit) {
    val services = LocalServices.current
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val servers by remember(owner) { services.accounts.observeServers(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val relays by remember(owner) { services.accounts.observeRelays(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val palette = resolvePalette(settings.theme)

    val accountTitle = account?.let { acc ->
        acc.name ?: shortHash(Nip19.npub(acc.pubkey))
    } ?: stringResource(R.string.guest)
    val accountSubtitle = account?.nip05 ?: stringResource(R.string.guest_explanation)

    val storageSubtitle = settings.saveTreeUri
        ?.let { Uri.decode(Uri.parse(it).lastPathSegment) }
        ?: stringResource(R.string.save_location_default)
    val proxySubtitle = if (settings.proxy.type == ProxyType.NONE) {
        stringResource(R.string.none)
    } else {
        "${settings.proxy.type.name} · ${settings.proxy.host}:${settings.proxy.port}"
    }

    Screen(title = stringResource(R.string.nav_settings)) { modifier ->
        ScrollColumn(modifier) {
            // Active account hero banner
            HeroCard(
                modifier = Modifier.clickable { onOpen(SettingsPage.ACCOUNTS) },
                contentPadding = PaddingValues(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (account?.picture != null) {
                        Thumbnail(
                            account?.picture,
                            modifier = Modifier.size(48.dp),
                            shape = CircleShape,
                        )
                    } else {
                        IconBadge(
                            icon = if (account != null) Icons.Outlined.Person else Icons.Outlined.AccountCircle,
                            size = 48.dp,
                            iconSize = 24.dp,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            accountTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Hint(accountSubtitle)
                    }
                    Icon(
                        Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Nostr & Blossom group
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Outlined.AccountCircle,
                    title = stringResource(SettingsPage.ACCOUNTS.title),
                    subtitle = accountTitle,
                    onClick = { onOpen(SettingsPage.ACCOUNTS) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Hub,
                    title = stringResource(SettingsPage.RELAYS.title),
                    subtitle = relays.size.takeIf { it > 0 }?.toString(),
                    onClick = { onOpen(SettingsPage.RELAYS) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Dns,
                    title = stringResource(SettingsPage.SERVERS.title),
                    subtitle = servers.size.takeIf { it > 0 }?.toString(),
                    onClick = { onOpen(SettingsPage.SERVERS) },
                )
            }

            // Downloads, Storage & Engine group
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Outlined.Download,
                    title = stringResource(SettingsPage.DOWNLOADS.title),
                    subtitle = stringResource(presetLabel(settings.defaultPreset)),
                    onClick = { onOpen(SettingsPage.DOWNLOADS) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Folder,
                    title = stringResource(SettingsPage.STORAGE.title),
                    subtitle = storageSubtitle,
                    onClick = { onOpen(SettingsPage.STORAGE) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Extension,
                    title = stringResource(SettingsPage.ENGINE.title),
                    subtitle = settings.engineChannel.name.lowercase().replaceFirstChar(Char::uppercase),
                    onClick = { onOpen(SettingsPage.ENGINE) },
                )
            }

            // Network & Privacy group
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Outlined.NetworkCheck,
                    title = stringResource(SettingsPage.NETWORK.title),
                    subtitle = proxySubtitle,
                    onClick = { onOpen(SettingsPage.NETWORK) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(SettingsPage.PRIVACY.title),
                    onClick = { onOpen(SettingsPage.PRIVACY) },
                )
            }

            // Appearance, Logs & About group
            SettingsGroupCard {
                SettingsRow(
                    icon = Icons.Outlined.Palette,
                    title = stringResource(SettingsPage.APPEARANCE.title),
                    subtitle = themeName(settings.theme),
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            SwatchDot(palette.background)
                            SwatchDot(palette.primary)
                            SwatchDot(palette.accent)
                        }
                    },
                    onClick = { onOpen(SettingsPage.APPEARANCE) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.AutoMirrored.Outlined.Article,
                    title = stringResource(SettingsPage.LOGS.title),
                    onClick = { onOpen(SettingsPage.LOGS) },
                )
                GroupDivider()
                SettingsRow(
                    icon = Icons.Outlined.Info,
                    title = stringResource(SettingsPage.ABOUT.title),
                    subtitle = versionName.takeIf { it.isNotBlank() }?.let { "v$it" },
                    onClick = { onOpen(SettingsPage.ABOUT) },
                )
            }
        }
    }
}

@Composable
private fun SwatchDot(color: Color) {
    Box(
        modifier = Modifier
            .size(12.dp)
            .clip(CircleShape)
            .background(color)
            .border(1.dp, MaterialTheme.extras.cardBorder, CircleShape),
    )
}

@Composable
private fun SettingsGroupCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    SurfaceCard(contentPadding = PaddingValues(vertical = 4.dp), content = content)
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 68.dp, end = 16.dp),
        color = MaterialTheme.extras.cardBorder,
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconBadge(icon = icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            trailing()
        }
        Icon(
            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}
