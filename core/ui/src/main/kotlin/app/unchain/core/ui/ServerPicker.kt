package app.unchain.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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

/** Used by the "manual" upload policy: the user chooses the targets for this upload. */
@Composable
fun ServerPickerDialog(onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    val services = LocalServices.current
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey.orEmpty()
    val servers by remember(owner) { services.accounts.observeServers(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var selected by remember { mutableStateOf(emptySet<String>()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(stringResource(R.string.choose_servers)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (servers.isEmpty()) Text(stringResource(R.string.error_no_server))
                servers.forEach { server ->
                    val checked = server in selected
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable { selected = if (checked) selected - server else selected + server },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(server, Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selected.isNotEmpty(),
                onClick = {
                    onDismiss()
                    // Keep the configured order: the first one stays the primary.
                    onPick(servers.filter { it in selected })
                },
            ) { Text(stringResource(R.string.upload)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
