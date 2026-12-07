package app.unchain.feature.blossom

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.ServerCheck
import app.unchain.core.model.UploadPolicy
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.policyLabel
import app.unchain.core.ui.rememberActions

@Composable
fun ServersScreen(onBack: () -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val settings by services.settings.settings.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val servers by remember(owner) { services.accounts.observeServers(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())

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
            Hint(stringResource(R.string.servers_explanation))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input, { input = it },
                    label = { Text(stringResource(R.string.server_address)) },
                    placeholder = { Text("https://blossom.example.org") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    enabled = input.isNotBlank(),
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
            // Plain http is accepted only because the user typed it, for servers on their own network.
            if (input.trim().startsWith("http://") || servers.any { it.startsWith("http://") }) {
                Notice(stringResource(R.string.cleartext_warning))
            }

            servers.forEachIndexed { index, server ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(server)
                        Hint(stringResource(if (index == 0) R.string.primary_server else R.string.backup_server))
                        checks[server]?.let { result ->
                            if (result.reachable) {
                                Hint(stringResource(R.string.server_reachable))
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
                                Hint(stringResource(R.string.server_unreachable))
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
            }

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
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.fetch_server_list)) }
                OutlinedButton(
                    onClick = { confirmPublish = true },
                    enabled = servers.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.publish_server_list)) }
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
