@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ai.alal.app.ui.settings

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.neural.CustomVoice
import ai.alal.app.voice.neural.CustomVoices
import ai.alal.app.voice.neural.NeuTtsPack
import ai.alal.app.voice.neural.VoiceMaker
import ai.alal.app.voice.neural.VoicePackManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

/** Installs, chooses and removes the optional NeuTTS Darija voice. */
@Composable
internal fun HighQualityDarijaRow(voice: VoiceController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { VoicePackManager(context.applicationContext) }
    val pack = NeuTtsPack.pack
    var installed by remember { mutableStateOf(manager.isInstalled(pack)) }
    var progress by remember { mutableStateOf<DownloadProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val store = remember { CustomVoices(context) }
    val maker = remember(installed) { VoiceMaker(context) }
    var added by remember { mutableStateOf(store.list()) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CustomVoice?>(null) }
    val on by voice.output.highQualityDarija.collectAsState()
    val speaker by voice.output.darijaSpeaker.collectAsState()

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder == null) return@rememberLauncherForActivityResult
        error = null
        job = scope.launch {
            try {
                manager.installNeuTts(context, folder).collect { progress = it }
                installed = true
                voice.output.refreshAvailability()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "The voice could not be installed"
            } finally {
                progress = null
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the high quality voice?") },
            text = { Text("Darija goes back to the Piper voice. You can install it again from its folder.") },
            confirmButton = {
                TextButton(onClick = {
                    voice.stopSpeaking()
                    voice.output.setHighQualityDarija(false)
                    manager.delete(pack)
                    installed = false
                    confirmDelete = false
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(pack.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (installed) "Installed · about ${NeuTtsPack.totalMb} MB"
                else "${NeuTtsPack.totalMb} MB, copied from a folder on this phone. More natural than Piper, but slower to start and needs more memory.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            progress != null -> TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
            installed -> TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            else -> Button(onClick = { pickFolder.launch(null) }) { Text("Choose folder") }
        }
    }
    progress?.let {
        LinearProgressIndicator(progress = it.progress, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        Text(it.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (installed) {
        SettingsToggleRow(
            "Speak Darija with the high quality voice",
            "Off: the Piper voice speaks, which starts faster.",
            checked = on,
            onChange = { voice.output.setHighQualityDarija(it) },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pack.speakers.forEach { s ->
                FilterChip(
                    selected = s.id == speaker,
                    onClick = {
                        voice.output.setDarijaSpeaker(s.id)
                        voice.output.preview(pack, s.id, s.name)
                    },
                    label = { Text(NeuTtsPack.label(s)) },
                )
            }
            added.forEach { v ->
                FilterChip(
                    selected = v.id == speaker,
                    onClick = {
                        voice.output.setDarijaSpeaker(v.id)
                        voice.output.preview(pack, v.id, v.voice.name)
                    },
                    label = { Text(v.voice.name) },
                    trailingIcon = {
                        IconButton(onClick = { deleting = v }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Delete the voice ${v.voice.name}", modifier = Modifier.size(16.dp))
                        }
                    },
                )
            }
        }
        if (maker.available) {
            OutlinedButton(onClick = { voice.stopSpeaking(); adding = true }) { Text("Add a voice") }
        } else {
            Text(
                "To add your own voices, delete this voice and install it again from its newer folder.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (adding) {
        AddVoiceScreen(
            voice = voice,
            onSaved = { id ->
                adding = false
                added = store.list()
                voice.output.setDarijaSpeaker(id)
            },
            onClose = { adding = false },
        )
    }
    deleting?.let { v ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete the voice ${v.voice.name}?") },
            text = { Text("It cannot be brought back. You would have to record it again.") },
            confirmButton = {
                TextButton(onClick = {
                    voice.stopSpeaking()
                    store.delete(v.id)
                    if (speaker == v.id) voice.output.setDarijaSpeaker(0)
                    added = store.list()
                    deleting = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } },
        )
    }
}
