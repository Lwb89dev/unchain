package app.unchain.feature.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.model.Account
import app.unchain.core.model.SignerType
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.shortHash
import app.unchain.protocol.nostr.Nip19

private fun signerLabel(type: SignerType) = when (type) {
    SignerType.EXTERNAL -> R.string.signer_app
    SignerType.BUNKER -> R.string.signer_bunker
    SignerType.NSEC -> R.string.signer_local
}

@Composable
fun AccountsScreen(onBack: () -> Unit, onAddAccount: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val accounts by services.accounts.accounts.collectAsStateWithLifecycle()
    val active by services.accounts.active.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf<Account?>(null) }

    Screen(title = stringResource(R.string.accounts), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            Hint(stringResource(R.string.accounts_explanation))
            // Guest mode: downloading works without any identity.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { actions.run { services.accounts.setActive(null) } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = active == null, onClick = null)
                Column(Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.guest))
                    Hint(stringResource(R.string.guest_explanation))
                }
            }
            accounts.forEach { account ->
                AccountCard(
                    account = account,
                    selected = account.pubkey == active?.pubkey,
                    onSelect = { actions.run { services.accounts.setActive(account.pubkey) } },
                    onLogout = { leaving = account },
                )
            }
            Button(onClick = onAddAccount, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_account)) }
        }
    }

    leaving?.let { account ->
        ConfirmDialog(
            title = stringResource(R.string.log_out),
            text = stringResource(
                if (account.signerType == SignerType.NSEC) R.string.log_out_nsec_text else R.string.log_out_text,
            ),
            confirm = stringResource(R.string.log_out),
            onConfirm = { actions.run { services.login.logout(account.pubkey) } },
            onDismiss = { leaving = null },
        )
    }
}

@Composable
private fun AccountCard(account: Account, selected: Boolean, onSelect: () -> Unit, onLogout: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val npub = remember(account.pubkey) { Nip19.npub(account.pubkey) }
    val copied = stringResource(R.string.copied)
    Card(Modifier.fillMaxWidth().clickable(onClick = onSelect)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(selected = selected, onClick = onSelect)
                if (account.picture != null) {
                    Thumbnail(account.picture, Modifier.size(48.dp).clip(MaterialTheme.shapes.large))
                } else {
                    Icon(Icons.Outlined.Person, contentDescription = null, modifier = Modifier.size(48.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(account.name ?: shortHash(npub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    account.nip05?.let { Hint(if (account.nip05Verified) "✓ $it" else it) }
                    Hint(stringResource(signerLabel(account.signerType)))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint(
                    shortHash(npub),
                    Modifier.weight(1f).clickable {
                        context.copyToClipboard(npub)
                        actions.message(copied)
                    },
                )
                IconButton(onClick = { actions.run { services.login.refreshProfile(account.pubkey) } }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.refresh))
                }
                IconButton(onClick = onLogout) {
                    Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = stringResource(R.string.log_out))
                }
            }
        }
    }
}

/** Opens a `nostrconnect:` link in whatever signer app handles it. */
internal fun android.content.Context.openSignerLink(uri: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
    true
} catch (_: ActivityNotFoundException) {
    false
}
