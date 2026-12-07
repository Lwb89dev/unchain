package app.unchain.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn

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

private fun icon(page: SettingsPage): ImageVector = when (page) {
    SettingsPage.ACCOUNTS -> Icons.Outlined.AccountCircle
    SettingsPage.RELAYS -> Icons.Outlined.Hub
    SettingsPage.SERVERS -> Icons.Outlined.Dns
    SettingsPage.DOWNLOADS -> Icons.Outlined.Download
    SettingsPage.STORAGE -> Icons.Outlined.Folder
    SettingsPage.NETWORK -> Icons.Outlined.NetworkCheck
    SettingsPage.PRIVACY -> Icons.Outlined.Lock
    SettingsPage.ENGINE -> Icons.Outlined.Extension
    SettingsPage.APPEARANCE -> Icons.Outlined.Palette
    SettingsPage.LOGS -> Icons.Outlined.Article
    SettingsPage.ABOUT -> Icons.Outlined.Info
}

@Composable
fun SettingsScreen(onOpen: (SettingsPage) -> Unit) {
    Screen(title = stringResource(R.string.nav_settings)) { modifier ->
        ScrollColumn(modifier) {
            SettingsPage.entries.forEach { page ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { onOpen(page) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon(page), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(stringResource(page.title), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}
