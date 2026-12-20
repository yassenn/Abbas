package ai.alal.app.ui.settings

import ai.alal.app.cloud.CloudLlm
import ai.alal.app.cloud.CloudProviders
import ai.alal.app.cloud.CloudSettings
import ai.alal.app.viewmodel.ChatViewModel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Opt-in cloud models. Off by default; turning it on explains what leaves the phone
 * first. Stored keys are never shown again, only replaced or removed.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.CloudModelsSection(chatViewModel: ChatViewModel) {
    val context = LocalContext.current
    val settings = remember { CloudSettings(context.applicationContext) }
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(settings.enabled) }
    var providerId by remember { mutableStateOf(settings.providerId) }
    var hasKey by remember { mutableStateOf(settings.hasKey(providerId)) }
    var keyDraft by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(settings.model(providerId)) }
    var shareDocs by remember { mutableStateOf(settings.shareDocuments) }
    var confirmEnable by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelFilter by remember { mutableStateOf("") }
    var showModels by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    val provider = CloudProviders.byId(providerId) ?: CloudProviders.all.first()

    fun selectProvider(id: String) {
        providerId = id
        settings.providerId = id
        hasKey = settings.hasKey(id)
        model = settings.model(id)
        keyDraft = ""
        models = emptyList()
        note = null
        chatViewModel.refreshCloud()
    }

    fun loadModels() {
        val target = settings.targetFor(providerId, requireModel = false) ?: return
        loading = true
        note = null
        scope.launch {
            try {
                models = CloudLlm.listModels(target)
                if (models.isEmpty()) note = "${provider.name} returned no models for this key." else showModels = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note = e.message ?: "Could not load the model list."
            } finally {
                loading = false
            }
        }
    }

    SettingsToggleRow(
        label = "Use cloud models",
        description = if (enabled) "On. You still choose per chat, from the + menu in the composer."
        else "Off. Everything is answered on this phone.",
        checked = enabled
    ) { on ->
        if (on) confirmEnable = true else {
            enabled = false
            settings.enabled = false
            chatViewModel.refreshCloud()
        }
    }

    if (enabled) {
        Text("Service", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CloudProviders.all.forEach { p ->
                FilterChip(selected = p.id == providerId, onClick = { selectProvider(p.id) }, label = { Text(p.name) })
            }
        }
        Text(
            "${provider.pricing}. Create a key at ${provider.keyPage}.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (hasKey) {
            SettingsActionRow("${provider.name} key", "Saved, encrypted on this phone. It is never shown again.", "Remove", destructive = true) {
                settings.setKey(providerId, "")
                hasKey = false
                chatViewModel.refreshCloud()
            }
        } else {
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("${provider.name} API key") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false, imeAction = ImeAction.Done)
            )
            OutlinedButton(
                enabled = keyDraft.isNotBlank(),
                onClick = {
                    settings.setKey(providerId, keyDraft)
                    keyDraft = ""
                    hasKey = true
                    chatViewModel.refreshCloud()
                }
            ) { Text("Save key") }
        }

        if (hasKey) {
            OutlinedTextField(
                value = model,
                onValueChange = {
                    model = it
                    settings.setModel(providerId, it)
                    chatViewModel.refreshCloud()
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Model") },
                placeholder = { Text("Choose from the list or type a model id") },
                keyboardOptions = KeyboardOptions(autoCorrect = false, imeAction = ImeAction.Done)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !loading, onClick = { loadModels() }) {
                    Text(if (loading) "Loading models…" else "Choose from ${provider.name}'s models")
                }
            }
            if (model.isBlank()) {
                Text("Choose a model to finish setting up.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }

        SettingsToggleRow(
            label = "Include attached files",
            description = "Send excerpts of files attached to a chat along with cloud chats",
            checked = shareDocs
        ) {
            shareDocs = it
            settings.shareDocuments = it
        }
        SettingsInfoRow(
            "What a cloud chat sends",
            "The messages of that chat, your system prompt and, if on, web results. Never your collected phone data or memory. " +
                "It uses your Tor or proxy route when one is set."
        )
        SettingsActionRow("Forget all cloud keys", "Remove every saved key and turn cloud off", "Forget", destructive = true) {
            confirmForget = true
        }
    }

    if (confirmEnable) {
        AlertDialog(
            onDismissRequest = { confirmEnable = false },
            title = { Text("Turn on cloud models?") },
            text = {
                Text(
                    "Cloud models answer faster and better, but the chats you send to them leave this phone " +
                        "and are handled under the service's own privacy terms. Alal sends them only over HTTPS, " +
                        "with your own key, and only in chats where you switch the cloud model on. " +
                        "Your collected phone data and memory are never sent."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnable = false
                    enabled = true
                    settings.enabled = true
                    chatViewModel.refreshCloud()
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { confirmEnable = false }) { Text("Keep off") } }
        )
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget all cloud keys?") },
            text = { Text("Every saved key is removed from this phone and cloud models are turned off. The keys stay valid at the services until you revoke them there.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmForget = false
                    settings.forgetAll()
                    enabled = false
                    hasKey = false
                    model = ""
                    shareDocs = false
                    chatViewModel.refreshCloud()
                }) { Text("Forget keys", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } }
        )
    }

    if (showModels) {
        val shown = remember(models, modelFilter) {
            if (modelFilter.isBlank()) models else models.filter { it.contains(modelFilter.trim(), ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { showModels = false },
            title = { Text("${provider.name} models") },
            text = {
                Column {
                    OutlinedTextField(
                        value = modelFilter,
                        onValueChange = { modelFilter = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Filter") }
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shown) { id ->
                            Text(
                                id,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        model = id
                                        settings.setModel(providerId, id)
                                        chatViewModel.refreshCloud()
                                        showModels = false
                                    }
                                    .padding(vertical = 14.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showModels = false }) { Text("Close") } }
        )
    }
}
