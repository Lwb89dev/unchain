package app.unchain.feature.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.designsystem.extras
import app.unchain.core.model.Account
import app.unchain.core.model.SignerType
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.IconBadge
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SurfaceCard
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
            val guestSelected = active == null
            SurfaceCard(
                contentPadding = PaddingValues(14.dp),
                borderColor = if (guestSelected) MaterialTheme.colorScheme.primary else MaterialTheme.extras.cardBorder,
                onClick = { actions.run { services.accounts.setActive(null) } },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = guestSelected, onClick = null)
                    IconBadge(Icons.Outlined.PersonOutline)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.guest), style = MaterialTheme.typography.titleMedium)
                        Hint(stringResource(R.string.guest_explanation))
                    }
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
            val amber = remember {
                services.login.installedSigners().firstOrNull {
                    it.packageName.contains("nostrsigner", ignoreCase = true) || it.label.contains("amber", ignoreCase = true)
                }
            }
            if (amber != null) {
                Button(
                    onClick = { actions.run { services.login.loginWithSignerApp(amber.packageName) } },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.continue_with, amber.label))
                }
                FilledTonalButton(
                    onClick = onAddAccount,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.add_account))
                }
            } else {
                Button(
                    onClick = onAddAccount,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.add_account))
                }
            }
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
    val extras = MaterialTheme.extras

    SurfaceCard(
        contentPadding = PaddingValues(14.dp),
        borderColor = if (selected) MaterialTheme.colorScheme.primary else extras.cardBorder,
        onClick = onSelect,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RadioButton(selected = selected, onClick = onSelect)
            if (account.picture != null) {
                Thumbnail(account.picture, Modifier.size(48.dp), shape = CircleShape)
            } else {
                IconBadge(Icons.Outlined.Person, size = 48.dp, iconSize = 24.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    account.name ?: shortHash(npub),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                account.nip05?.let { nip05 ->
                    if (account.nip05Verified) {
                        PillBadge(
                            text = nip05,
                            icon = Icons.Outlined.Verified,
                            containerColor = extras.successContainer,
                            contentColor = extras.success,
                        )
                    } else {
                        Hint(nip05)
                    }
                }
                PillBadge(text = stringResource(signerLabel(account.signerType)))
            }
        }
        HorizontalDivider(color = extras.cardBorder)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable {
                        context.copyToClipboard(npub)
                        actions.message(copied)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    shortHash(npub),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { actions.run { services.login.refreshProfile(account.pubkey) } }) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.refresh), modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onLogout) {
                Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = stringResource(R.string.log_out), modifier = Modifier.size(20.dp))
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
