package ai.alal.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.alal.app.data.SummaryPromptEntity
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.PersonalViewModel
import ai.alal.app.viewmodel.SourceState

/**
 * Every setting that used to share the Summaries screen: schedule, data sources, write access,
 * summary options, saved prompt presets and data erasure. Behavior is unchanged; only the location moved.
 */
@Composable
fun SummarySettingsScreen(viewModel: PersonalViewModel, sources: SourceState) {
    val counts by viewModel.counts.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val presets by viewModel.promptPresets.collectAsState()
    var showErase by remember { mutableStateOf(false) }

    if (showErase) {
        AlertDialog(
            onDismissRequest = { showErase = false },
            title = { Text("Erase collected data?") },
            text = { Text("Deletes every collected message, call, notification, document, usage, health, location and screen record, plus all summaries and to-dos. Your chats are not affected.") },
            confirmButton = {
                TextButton(onClick = { viewModel.eraseAll(); showErase = false }) {
                    Text("Erase", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showErase = false }) { Text("Cancel") } }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        sectionHeader("Schedule")
        item { BackgroundCard(sources, viewModel::setBackground) }

        sectionHeader("Summary options")
        item { SummarySettingsCard(viewModel, sources) }
        item { SummaryInstructionsCard(viewModel, sources) }
        item { DmCheckCard(viewModel, sources, busy = progress != null) }

        sectionHeader("Saved prompts")
        if (presets.isEmpty()) {
            item {
                Text(
                    "No saved prompts yet. Save one from the Run prompt dialog on the Summaries screen.",
                    style = MaterialTheme.typography.bodySmall, color = Color.Gray
                )
            }
        } else {
            items(presets, key = { "preset-${it.id}" }) { p ->
                PresetRow(p, onRename = viewModel::renamePromptPreset, onDelete = viewModel::deletePromptPreset)
            }
        }

        sectionHeader("Data sources")
        dataAccessItems(viewModel, sources, counts.associate { it.source to it.count })

        sectionHeader("Write access")
        item { WriteAccessSection(viewModel, sources) }

        sectionHeader("Privacy & data")
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Everything is collected and summarized on this phone, in an encrypted database. Nothing is uploaded.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray
                )
                TextButton(onClick = { showErase = true }) {
                    Text("Erase collected data", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

private fun LazyListScope.sectionHeader(title: String) {
    item(key = "header-$title") {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = AlalBlue,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun BackgroundCard(sources: SourceState, onBackground: (Boolean) -> Unit) {
    OutlinedCard(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Background summaries", fontWeight = FontWeight.SemiBold)
                Text(
                    if (sources.background) "About every 4 hours while charging"
                    else "Off — summaries only run when you tap Summarize now",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            }
            Switch(
                checked = sources.background,
                onCheckedChange = onBackground,
                colors = SwitchDefaults.colors(checkedTrackColor = AlalBlue)
            )
        }
    }
}

@Composable
private fun PresetRow(preset: SummaryPromptEntity, onRename: (Long, String) -> Unit, onDelete: (Long) -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    OutlinedCard(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(preset.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, contentDescription = "Rename preset ${preset.name}") }
            IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete preset ${preset.name}") }
        }
    }
    if (renaming) {
        var name by remember(preset.id) { mutableStateOf(preset.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename preset") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { onRename(preset.id, name); renaming = false }, enabled = name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete preset?") },
            text = { Text("\"${preset.name}\" will be removed. Summaries already made with it are kept.") },
            confirmButton = { TextButton(onClick = { onDelete(preset.id); deleting = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } }
        )
    }
}
