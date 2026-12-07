package app.unchain.feature.blossom

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.designsystem.extras
import app.unchain.core.model.ServerCheck
import app.unchain.core.model.UploadPolicy
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.policyLabel
import app.unchain.core.ui.rememberActions
import app.unchain.protocol.blossom.DefaultBlossomServers

@Composable
fun ServersScreen(onBack: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val servers by remember(owner) { services.accounts.observeServers(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val extras = MaterialTheme.extras

    var input by remember { mutableStateOf("") }
    var checks by remember(owner) { mutableStateOf(emptyMap<String, ServerCheck>()) }
    var published by remember(owner) { mutableStateOf<List<String>?>(null) }
    var confirmPublish by remember { mutableStateOf(false) }
    val nothingFound = stringResource(R.string.server_list_not_found)
    val publishedMessage = stringResource(R.string.server_list_published)
    val refused = stringResource(R.string.error_publish_rejected)

    fun save(list: List<String>) = actions.run { services.accounts.setServers(owner, list) }
    fun check(server: String) = actions.run { checks = checks + (server to services.blossom.test(server)) }

    Screen(title = stringResource(R.string.servers), onBack = onBack) { modifier ->
        ScrollColumn(modifier) {
            SurfaceCard {
                Hint(stringResource(R.string.servers_explanation))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        input, { input = it },
                        label = { Text(stringResource(R.string.server_address)) },
                        placeholder = { Text("https://blossom.example.org") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = input.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                        onClick = {
                            actions.run {
                                val server = UrlPolicy.normalizeServer(input) ?: throw UnchainException(ErrorCode.INVALID_URL)
                                services.accounts.setServers(owner, (servers + server).distinct())
                                input = ""
                                checks = checks + (server to services.blossom.test(server))
                            }
                        },
                    ) { Text(stringResource(R.string.add)) }
                }
                val suggestions = DefaultBlossomServers.FREE.filter { it !in servers }
                if (suggestions.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestions.forEach { suggested ->
                            AssistChip(
                                onClick = {
                                    actions.run {
                                        services.accounts.setServers(owner, (servers + suggested).distinct())
                                        checks = checks + (suggested to services.blossom.test(suggested))
                                    }
                                },
                                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(UrlPolicy.hostOf(suggested) ?: suggested) },
                            )
                        }
                    }
                }
            }

            // Plain http is accepted only because the user typed it, for servers on their own network.
            if (input.trim().startsWith("http://") || servers.any { it.startsWith("http://") }) {
                Notice(stringResource(R.string.cleartext_warning))
            }

            servers.forEachIndexed { index, server ->
                SurfaceCard(contentPadding = PaddingValues(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Dns, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text(
                            server,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillBadge(
                            text = stringResource(if (index == 0) R.string.primary_server else R.string.backup_server),
                            containerColor = if (index == 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (index == 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        checks[server]?.let { result ->
                            PillBadge(
                                text = stringResource(if (result.reachable) R.string.server_reachable else R.string.server_unreachable),
                                icon = if (result.reachable) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                containerColor = if (result.reachable) extras.successContainer else MaterialTheme.colorScheme.errorContainer,
                                contentColor = if (result.reachable) extras.success else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    checks[server]?.let { result ->
                        if (result.reachable) {
                            result.capabilities?.takeIf { it.answersOptions }?.let { features ->
                                val names = listOfNotNull(
                                    "upload".takeIf { features.pathUpload || features.legacyUpload },
                                    "mirror".takeIf { features.pathMirror || features.legacyMirror },
                                    "list".takeIf { features.list },
                                    "delete".takeIf { features.delete },
                                    "preflight".takeIf { features.preflight },
                                    "media".takeIf { features.media },
                                )
                                if (names.isNotEmpty()) Hint(stringResource(R.string.server_features, names.joinToString()))
                            }
                        } else {
                            result.detail?.let { Hint(it) }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { check(server) }) { Text(stringResource(R.string.test_connection)) }
                        IconButton(
                            enabled = index > 0,
                            onClick = { save(servers.toMutableList().apply { add(index - 1, removeAt(index)) }) },
                        ) { Icon(Icons.Outlined.ArrowUpward, contentDescription = stringResource(R.string.move_up)) }
                        IconButton(
                            enabled = index < servers.lastIndex,
                            onClick = { save(servers.toMutableList().apply { add(index + 1, removeAt(index)) }) },
                        ) { Icon(Icons.Outlined.ArrowDownward, contentDescription = stringResource(R.string.move_down)) }
                        IconButton(onClick = { save(servers - server) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.remove))
                        }
                    }
                }
            }

            SurfaceCard {
                Picker(
                    stringResource(R.string.upload_policy), settings.uploadPolicy, UploadPolicy.entries,
                    { stringResource(policyLabel(it)) },
                    { policy -> actions.run { services.settings.update { it.copy(uploadPolicy = policy) } } },
                    Modifier.fillMaxWidth(),
                )

                if (account != null) {
                    FilledTonalButton(
                        onClick = {
                            actions.run {
                                val found = services.blossom.publishedServers(owner)
                                if (found.isNullOrEmpty()) actions.message(nothingFound) else published = found
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.fetch_server_list)) }
                    OutlinedButton(
                        onClick = { confirmPublish = true },
                        enabled = servers.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.publish_server_list)) }
                }
            }
        }
    }

    published?.let { found ->
        ConfirmDialog(
            title = stringResource(R.string.use_published_list),
            text = found.joinToString("\n"),
            confirm = stringResource(R.string.merge),
            // Merged, never silently replaced: the local order is kept.
            onConfirm = { save((servers + found.mapNotNull(UrlPolicy::normalizeServer)).distinct()) },
            onDismiss = { published = null },
        )
    }
    if (confirmPublish) {
        ConfirmDialog(
            title = stringResource(R.string.publish_server_list),
            text = stringResource(R.string.publish_server_list_text) + "\n\n" + servers.joinToString("\n"),
            confirm = stringResource(R.string.publish),
            onConfirm = {
                actions.run {
                    val result = services.blossom.publishServers(owner, servers)
                    actions.message(if (result.accepted) publishedMessage else refused)
                }
            },
            onDismiss = { confirmPublish = false },
        )
    }
}
