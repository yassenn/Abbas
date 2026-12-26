package ai.alal.desktop.ui

import ai.alal.desktop.net.DownloadState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.voice.InstalledPack
import ai.alal.desktop.voice.VoiceCenter
import java.io.File

/** What the Voice screen has open. Kept outside the screen so the screen check can set it. */
class VoiceUi {
    var deleting by mutableStateOf<InstalledPack?>(null)
}

private fun packDetail(pack: InstalledPack): String {
    val size = "%.0f MB".format(pack.sizeBytes / 1_000_000.0)
    val kind = pack.voice?.engine?.label
    val check = when {
        pack.verified -> "checked against Alal's list"
        pack.listed -> "in Alal's list, imported from a folder, not checked"
        else -> "not in Alal's list, not checked"
    }
    return listOfNotNull(kind, size, check).joinToString(" · ")
}

/** Installed voice and speech recognition packs, importing one, the reading voice and speed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceScreen(
    center: VoiceCenter,
    ui: VoiceUi,
    canTalk: Boolean,
    pickArchive: () -> File?,
    pickFolder: () -> File?,
    onStartConversation: () -> Unit,
    session: Session,
    downloads: Map<String, DownloadState>,
    networkAllowed: Boolean,
) {
    val state by center.state.collectAsState()
    val speaker by center.speaker.state.collectAsState()
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.xl),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl)
            .padding(bottom = Space.xl)
            .widthIn(max = 760.dp),
    ) {
        SettingsGroup("Voices on this computer") {
            Column(Modifier.selectableGroup().padding(vertical = Space.s)) {
                if (state.voices.isEmpty()) {
                    Text(
                        "No voice yet. Import a voice pack and Alal can read replies aloud.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(Space.l),
                    )
                }
                state.voices.forEach { pack ->
                    PackRow(pack, selected = pack.id == state.voice?.id, onSelect = { center.chooseVoice(pack.id) }, onDelete = { ui.deleting = pack })
                }
            }
        }

        SettingsGroup("Speech recognition") {
            Column(Modifier.padding(vertical = Space.s)) {
                val pack = state.recognition
                if (pack == null) {
                    Text(
                        "No speech recognition pack yet. Import one to speak your messages and to use conversation mode.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(Space.l),
                    )
                } else {
                    PackRow(pack, selected = null, onSelect = {}, onDelete = { ui.deleting = pack })
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { pickArchive()?.let(center::import) }, enabled = state.working == null) { Text("Import pack archive") }
                OutlinedButton(onClick = { pickFolder()?.let(center::import) }, enabled = state.working == null) { Text("Import pack folder") }
                state.working?.let {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(
                "Packs from Alal's list are checked against the list's checksums, downloaded or imported; " +
                    "a file that does not match is refused.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            (state.problem ?: speaker.problem)?.let { problem ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { center.dismissProblem(); center.speaker.dismissProblem() }) { Text("Dismiss") }
                }
            }
        }

        state.voice?.let { voice ->
            SettingsGroup("Reading aloud") {
                Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                    val speakers = remember(voice.id) { center.speakers(voice) }
                    if (speakers.size > 1) {
                        Text("Speaker", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            speakers.take(24).forEach { s ->
                                FilterChip(
                                    selected = s.id == state.settings.speakerId,
                                    onClick = { center.chooseSpeaker(s.id) },
                                    label = { Text(if (s.tag.isEmpty()) s.name else "${s.name} (${s.tag})") },
                                )
                            }
                        }
                    }
                    Text("Speed: ${"%.2f".format(state.settings.speed)}×", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.settings.speed,
                        onValueChange = center::setSpeed,
                        valueRange = VoiceCenter.MIN_SPEED..VoiceCenter.MAX_SPEED,
                        modifier = Modifier.widthIn(max = 360.dp),
                    )
                    val playing = speaker.speakingId == VoiceCenter.PREVIEW_ID
                    OutlinedButton(onClick = { if (playing) center.speaker.stop() else center.preview() }, enabled = state.output) {
                        Text(if (playing) "Stop sample" else "Play sample")
                    }
                }
            }
        }

        SettingsGroup("Conversation mode") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                Text(
                    "Talk without touching the keyboard: Alal listens, answers and reads the answer aloud, then listens again. " +
                        "Start talking while it reads to interrupt it.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val missing = listOfNotNull(
                    "a voice pack".takeIf { state.voice == null },
                    "a speech recognition pack".takeIf { state.recognition == null },
                    "a microphone".takeIf { !state.microphone },
                    "a sound output".takeIf { !state.output },
                    "a loaded model that is not busy".takeIf { !canTalk },
                )
                Button(onClick = onStartConversation, enabled = missing.isEmpty()) { Text("Start conversation") }
                if (missing.isNotEmpty()) {
                    Text(
                        "Needs ${missing.joinToString(", ")}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SettingsGroup("Sound devices") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(Space.l)) {
                Text("Microphone: ${if (state.microphone) "found" else "none found"}", style = MaterialTheme.typography.bodyMedium)
                Text("Sound output: ${if (state.output) "found" else "none found"}", style = MaterialTheme.typography.bodyMedium)
            }
        }

        val available = remember(state.packs) { center.notInstalled() }
        val toGet = remember(state.packs) { center.downloadable().associateBy { it.archiveName } }
        if (available.isNotEmpty()) {
            SettingsGroup("Packs Alal knows") {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(Space.l)) {
                    Text(
                        (if (networkAllowed) "Download a pack here, or import" else "$DOWNLOADS_OFF Or import") +
                            " the archive with this exact file name. Alal checks it before using it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    available.forEach { (name, archive) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            Text("$name: $archive", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            toGet[archive]?.let { pack ->
                                DownloadControl(
                                    downloads["pack:${pack.id}"], networkAllowed,
                                    if (pack.sizeBytes > 0) "Download (${formatSize(pack.sizeBytes)})" else "Download",
                                    onStart = { session.downloadPack(pack) }, onCancel = { session.downloads.cancel("pack:${pack.id}") },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    ui.deleting?.let { pack ->
        AlertDialog(
            onDismissRequest = { ui.deleting = null },
            title = { Text("Delete ${pack.name}?") },
            text = { Text("Its files are removed from this computer. You can import the pack again later.") },
            confirmButton = { TextButton(onClick = { center.delete(pack); ui.deleting = null }) { Text("Delete pack") } },
            dismissButton = { TextButton(onClick = { ui.deleting = null }) { Text("Keep pack") } },
        )
    }
}

/** One installed pack. [selected] is null for a pack that is not chosen among others. */
@Composable
private fun PackRow(pack: InstalledPack, selected: Boolean?, onSelect: () -> Unit, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.s)) {
        if (selected != null) RadioButton(selected = selected, onClick = onSelect) else Spacer(Modifier.width(Space.s))
        Column(Modifier.weight(1f).padding(vertical = Space.s)) {
            Text(pack.name, style = MaterialTheme.typography.bodyLarge)
            Text(packDetail(pack), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onDelete) { Text("Delete") }
    }
}
