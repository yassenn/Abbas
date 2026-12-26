@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ai.alal.app.ui.settings

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.VoiceLanguage
import ai.alal.app.voice.conversation.MicCapture
import ai.alal.app.voice.stt.SttPackManager
import ai.alal.app.voice.stt.SttPacks
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Settings for the hands-free voice conversation: its speech model and how interrupting works. */
@Composable
fun ConversationSettingsSection(voice: VoiceController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val language by voice.prefs.conversationLanguage.collectAsState()
    val pack = SttPacks.forLanguage(language)
    val manager = remember { SttPackManager(context.applicationContext) }
    var installed by remember(pack.id) { mutableStateOf(manager.isInstalled(pack)) }
    var progress by remember { mutableStateOf<DownloadProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val bargeIn by voice.prefs.bargeInOnSpeaker.collectAsState()

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete speech recognition?") },
            text = { Text("Voice conversation will ask to download it again (${pack.downloadMb} MB) the next time you use it.") },
            confirmButton = {
                TextButton(onClick = {
                    manager.delete(pack)
                    installed = false
                    confirmDelete = false
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }

    SettingsSection("Voice conversation") {
        Text(
            "Talk with Alal hands-free from the chat screen. Speech is recognised on this phone.",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Language", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceLanguage.values().forEach { option ->
                FilterChip(
                    selected = option == language,
                    enabled = progress == null,
                    onClick = { voice.prefs.setConversationLanguage(option) },
                    label = { Text(option.label) },
                )
            }
        }
        if (language == VoiceLanguage.DARIJA) {
            Text(
                "Alal listens and answers in Moroccan Darija. It needs the Darija speech model below and the " +
                    "Piper Darija voice from Voice packs. Text appears when you pause, after a short wait. " +
                    "How good the answers are depends on the chat model you have loaded.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (language == VoiceLanguage.DARIJA) HighQualityDarijaRow(voice)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(pack.displayName, style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (installed) "Installed · about ${pack.installedMb} MB · ${pack.license}"
                    else "${pack.downloadMb} MB download · ${pack.license}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                progress != null -> TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
                installed -> TextButton(onClick = { confirmDelete = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                else -> Button(onClick = {
                    error = null
                    job = scope.launch {
                        try {
                            manager.install(pack).collect { progress = it }
                            installed = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Download failed"
                        } finally {
                            progress = null
                        }
                    }
                }) { Text("Download") }
            }
        }
        progress?.let {
            LinearProgressIndicator(progress = it.progress, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            Text(it.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        SettingsToggleRow(
            "Interrupt by speaking on the loudspeaker",
            if (MicCapture.echoCancellerAvailable)
                "Off: tap the circle to interrupt. On many phones Alal hears its own voice on the loudspeaker and " +
                    "cuts itself off mid-word. With headphones you can always interrupt by speaking."
            else "This phone has no echo canceller. Use headphones, or tap the circle to interrupt.",
            checked = bargeIn && MicCapture.echoCancellerAvailable,
            enabled = MicCapture.echoCancellerAvailable,
            onChange = { voice.prefs.setBargeInOnSpeaker(it) },
        )
    }
}
