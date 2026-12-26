package ai.alal.desktop.ui

import ai.alal.app.cloud.CloudProviders
import ai.alal.app.ui.theme.Space
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Which of the cloud dialogs is open. Kept outside the screen so it can be shown from code. */
class CloudUi {
    var confirmingOn by mutableStateOf(false)
    var confirmingForget by mutableStateOf(false)
}

/** Which service, key and model a cloud chat uses. The Android app's section, in the desktop's look. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudSection(session: Session) {
    val accounts = session.cloud
    val scope = rememberCoroutineScope()
    var providerId by remember { mutableStateOf(accounts.providerId) }
    var hasKey by remember { mutableStateOf(accounts.hasKey(providerId)) }
    var keyDraft by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(accounts.model(providerId)) }
    var shareDocs by remember { mutableStateOf(accounts.shareDocuments) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val provider = CloudProviders.byId(providerId) ?: CloudProviders.all.first()

    fun choose(id: String) {
        accounts.providerId = id
        providerId = id
        hasKey = accounts.hasKey(id)
        model = accounts.model(id)
        keyDraft = ""
        note = null
        session.chat.refreshOnline()
    }

    fun setModel(id: String) {
        model = id
        accounts.setModel(providerId, id)
        session.chat.refreshOnline()
    }

    Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            CloudProviders.all.forEach { p ->
                FilterChip(selected = p.id == providerId, onClick = { choose(p.id) }, label = { Text(p.name) })
            }
        }
        Muted("${provider.pricing}. Create a key at ${provider.keyPage}.")
        if (hasKey) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${provider.name} key", style = MaterialTheme.typography.bodyLarge)
                    Muted("Saved, encrypted on this computer. It is never shown again.")
                }
                TextButton(onClick = { accounts.setKey(providerId, ""); hasKey = false; session.chat.refreshOnline() }) { Text("Remove key") }
            }
            OutlinedTextField(
                model, { setModel(it) }, label = { Text("Model") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Choose from the list or type a model id") },
            )
            OutlinedButton(
                enabled = !loading,
                onClick = {
                    val target = accounts.targetFor(providerId, requireModel = false) ?: return@OutlinedButton
                    loading = true
                    note = null
                    scope.launch {
                        try {
                            val found = session.online.models(target)
                            if (found.isEmpty()) note = "${provider.name} returned no models for this key." else models = found
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            note = e.message ?: "Could not load the model list."
                        } finally {
                            loading = false
                        }
                    }
                },
            ) { Text(if (loading) "Loading models…" else "Choose from ${provider.name}'s models") }
            if (model.isBlank()) Muted("Choose a model to finish setting up.")
        } else {
            OutlinedTextField(
                keyDraft, { keyDraft = it }, label = { Text("${provider.name} API key") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                enabled = keyDraft.isNotBlank(),
                onClick = { accounts.setKey(providerId, keyDraft); keyDraft = ""; hasKey = true; session.chat.refreshOnline() },
            ) { Text("Save key") }
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        SwitchRow(
            "Include documents", "Send excerpts of your documents along with cloud chats that answer from documents.",
            checked = shareDocs, enabled = true,
        ) { shareDocs = it; accounts.shareDocuments = it }
        Muted(
            "A cloud chat sends the messages of that chat, your system prompt and, if on, web results. Never your mail or the " +
                "agent's memory. It uses your Tor or proxy route when one is set."
        )
        TextButton(onClick = { session.cloudUi.confirmingForget = true }) {
            Text("Forget all cloud keys", color = MaterialTheme.colorScheme.error)
        }
    }

    models?.let { all ->
        var filter by remember(all) { mutableStateOf("") }
        val shown = remember(all, filter) { all.filter { it.contains(filter.trim(), ignoreCase = true) } }
        AlertDialog(
            onDismissRequest = { models = null },
            title = { Text("${provider.name} models") },
            text = {
                Column {
                    OutlinedTextField(filter, { filter = it }, label = { Text("Filter") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shown) { id ->
                            Text(
                                id, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.fillMaxWidth().clickable { setModel(id); models = null }.padding(vertical = Space.m),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { models = null }) { Text("Close list") } },
        )
    }

    if (session.cloudUi.confirmingForget) {
        AlertDialog(
            onDismissRequest = { session.cloudUi.confirmingForget = false },
            title = { Text("Forget all cloud keys?") },
            text = {
                Text(
                    "Every saved key is removed from this computer and cloud models are turned off. " +
                        "The keys stay valid at the services until you revoke them there."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        session.cloudUi.confirmingForget = false
                        accounts.forgetAll()
                        session.settings.update { it.copy(cloudEnabled = false) }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Forget keys") }
            },
            dismissButton = { TextButton(onClick = { session.cloudUi.confirmingForget = false }) { Text("Keep keys") } },
        )
    }
}

/** Says what leaves this computer before cloud models are turned on. The wording is the Android app's. */
@Composable
internal fun ConfirmCloud(ui: CloudUi, onTurnOn: () -> Unit) {
    if (!ui.confirmingOn) return
    AlertDialog(
        onDismissRequest = { ui.confirmingOn = false },
        title = { Text("Turn on cloud models?") },
        text = {
            Text(
                "Cloud models answer faster and better, but the chats you send to them leave this computer " +
                    "and are handled under the service's own privacy terms. Alal sends them only over HTTPS, " +
                    "with your own key, and only in chats where you switch the cloud model on. " +
                    "Your mail and the agent's memory are never sent."
            )
        },
        confirmButton = { Button(onClick = { ui.confirmingOn = false; onTurnOn() }) { Text("Turn on") } },
        dismissButton = { TextButton(onClick = { ui.confirmingOn = false }) { Text("Keep off") } },
    )
}

@Composable
internal fun Muted(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
