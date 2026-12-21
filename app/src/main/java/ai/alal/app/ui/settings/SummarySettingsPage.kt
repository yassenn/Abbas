@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package ai.alal.app.ui.settings

import ai.alal.app.data.PersonalSource
import ai.alal.app.data.SummaryOptions
import ai.alal.app.data.SummaryPromptEntity
import ai.alal.app.ui.SummaryInstructionsCard
import ai.alal.app.ui.SummarySettingsCard
import ai.alal.app.viewmodel.PersonalViewModel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Summaries system page: Schedule, Sources, Style, Prompts, Actions. Uses only the existing storage. */
@Composable
internal fun SummariesSettingsPage(vm: PersonalViewModel, onBack: () -> Unit) {
    val sources by vm.sources.collectAsState()
    val counts by vm.counts.collectAsState()
    val presets by vm.promptPresets.collectAsState()
    val progress by vm.progress.collectAsState()
    val o = sources.summaryOptions
    var confirmReset by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset summary options?") },
            text = { Text("Resets model, length, grouping, tone, language, scope, schedule interval, excluded sources, VIP/mute lists and to-do options to defaults. Saved prompts, custom instructions and collected data are kept.") },
            confirmButton = {
                TextButton(onClick = { vm.updateSummaryOptions { SummaryOptions() }; confirmReset = false }) {
                    Text("Reset", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("New summary prompt") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text("Name") })
                    OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Prompt") }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && text.isNotBlank(), onClick = { vm.savePromptPreset(name.trim(), text.trim()); adding = false }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } }
        )
    }

    SettingsSystemPage("Summaries", onBack) {
        SettingsSection("Schedule") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Background summaries", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (sources.background) "Next run: ${nextRun(sources.lastRunAt, o.scheduleHours)}" else "Off — summaries only run when you tap Run summary now",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = sources.background, onCheckedChange = vm::setBackground, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
            }
            Chips("Every", listOf("1", "2", "4", "8", "12", "24"), o.scheduleHours.toString(), { "$it h" }) { v ->
                vm.updateSummaryOptions { it.copy(scheduleHours = v.toInt()) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Only while charging", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = o.requireCharging, onCheckedChange = { c -> vm.updateSummaryOptions { it.copy(requireCharging = c) } }, colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary))
            }
        }

        SettingsSection("Sources") {
            Chips("Covers", listOf("NEW", "DAY", "WEEK"), o.scope, { scopeLabel(it) }) { v -> vm.updateSummaryOptions { it.copy(scope = v) } }
            val byName = counts.associate { it.source to it.count }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PersonalSource.values().forEach { src ->
                    val included = src.name !in o.excludedSources
                    FilterChip(
                        selected = included,
                        onClick = {
                            vm.updateSummaryOptions {
                                it.copy(excludedSources = if (included) it.excludedSources + src.name else it.excludedSources - src.name)
                            }
                        },
                        label = { Text("${src.label} · ${byName[src.name] ?: 0}") }
                    )
                }
            }
            Text("Unselected sources stay available to chat but are left out of summaries. Turn collection on in Phone data.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsSection("Style") {
            val models = listOf("" to "Recommended") + sources.summaryModels
            Chips("Model", models.map { it.first }, o.modelId, { id -> models.firstOrNull { it.first == id }?.second ?: id }) { v ->
                vm.updateSummaryOptions { it.copy(modelId = v) }
            }
            Chips("Length", listOf("BRIEF", "STANDARD", "DETAILED"), o.length, { cap(it) }) { v -> vm.updateSummaryOptions { it.copy(length = v) } }
            Chips("Group by", listOf("IMPORTANCE", "PERSON", "SOURCE", "TIME"), o.grouping, { cap(it) }) { v -> vm.updateSummaryOptions { it.copy(grouping = v) } }
            Chips("Tone", listOf("NEUTRAL", "CASUAL", "PROFESSIONAL", "KEYWORDS"), o.tone, { cap(it) }) { v -> vm.updateSummaryOptions { it.copy(tone = v) } }
            Text("Example: ${styleExample(o)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            SummaryInstructionsCard(vm, sources)
            SummarySettingsCard(vm, sources)
        }

        SettingsSection("Prompts") {
            if (presets.isEmpty()) {
                Text("No saved prompts yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            presets.forEach { p -> PromptRow(p, vm::renamePromptPreset, vm::deletePromptPreset) }
            OutlinedButton(onClick = { adding = true }) { Text("Add prompt") }
            Text("Prompts are listed in the order they were saved; reordering is not supported yet.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SettingsSection("Actions") {
            Button(onClick = vm::summarizeNow, enabled = progress == null, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                Text(progress ?: "Run summary now")
            }
            OutlinedButton(onClick = { confirmReset = true }) { Text("Reset to defaults", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun Chips(label: String, values: List<String>, selected: String, name: (String) -> String, onPick: (String) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            values.forEach { v -> FilterChip(selected = v == selected, onClick = { onPick(v) }, label = { Text(name(v)) }) }
        }
    }
}

@Composable
private fun PromptRow(p: SummaryPromptEntity, onRename: (Long, String) -> Unit, onDelete: (Long) -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, contentDescription = "Rename prompt ${p.name}") }
        IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete prompt ${p.name}") }
    }
    if (renaming) {
        var name by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename prompt") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onRename(p.id, name); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete prompt?") },
            text = { Text("\"${p.name}\" will be removed. Summaries already made with it are kept.") },
            confirmButton = { TextButton(onClick = { onDelete(p.id); deleting = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } }
        )
    }
}

private fun cap(s: String): String = s.lowercase().replaceFirstChar { it.uppercase() }

private fun scopeLabel(s: String): String = when (s) {
    "DAY" -> "Last 24 h"
    "WEEK" -> "Last 7 days"
    else -> "New since last run"
}

private fun nextRun(lastRunAt: Long, hours: Int): String {
    val at = if (lastRunAt > 0) lastRunAt + hours * 3_600_000L else System.currentTimeMillis() + hours * 3_600_000L
    return SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(at)) + " (about, while idle)"
}

/** One-line illustration of how length, grouping and tone change the summary. */
internal fun styleExample(o: SummaryOptions): String {
    val body = when (o.length) {
        "BRIEF" -> "2 urgent, 5 other."
        "DETAILED" -> "Anna asked about Friday's plan; the bank flagged a payment; 5 other messages."
        else -> "Anna asked about Friday; bank flagged a payment."
    }
    val head = when (o.grouping) {
        "PERSON" -> "Anna: "
        "SOURCE" -> "SMS: "
        "TIME" -> "This morning: "
        else -> "Important: "
    }
    return when (o.tone) {
        "CASUAL" -> "$head$body Easy stuff, really."
        "PROFESSIONAL" -> "$head$body Action required."
        "KEYWORDS" -> "$head Anna · Friday · bank · payment"
        else -> head + body
    }
}
