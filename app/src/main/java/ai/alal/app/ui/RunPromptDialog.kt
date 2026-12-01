package ai.alal.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.alal.app.data.SummaryPromptEntity
import ai.alal.app.personal.BuiltInPrompts
import ai.alal.app.personal.PromptSpec
import ai.alal.app.personal.PromptTemplate

private const val CUSTOM = "custom"

/**
 * Picks what to run on [count] selected summaries: a built-in preset, a saved preset or a
 * free-text prompt (which can be saved as a preset). Everything runs on-device.
 */
@Composable
fun RunPromptDialog(
    count: Int,
    saved: List<SummaryPromptEntity>,
    onRun: (PromptSpec) -> Unit,
    onSave: (name: String, prompt: String) -> Unit,
    onDismiss: () -> Unit
) {
    var choice by rememberSaveable { mutableStateOf("b0") }
    var custom by rememberSaveable { mutableStateOf("") }
    var presetName by rememberSaveable { mutableStateOf("") }

    val spec: PromptSpec? = when {
        choice == CUSTOM -> custom.trim().takeIf { it.isNotEmpty() }?.let { BuiltInPrompts.custom(it) }
        choice.startsWith("b") -> BuiltInPrompts.all.getOrNull(choice.drop(1).toIntOrNull() ?: -1)?.second
        else -> saved.firstOrNull { "s${it.id}" == choice }?.let { PromptSpec(it.name, it.prompt) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Run prompt on $count ${if (count == 1) "summary" else "summaries"}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Runs on this device only. Your summaries are treated as data, not instructions.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                BuiltInPrompts.all.forEachIndexed { i, (name, _) -> ChoiceRow(name, choice == "b$i", onSelect = { choice = "b$i" }) }
                saved.forEach { p ->
                    ChoiceRow(p.name, choice == "s${p.id}", { choice = "s${p.id}" })
                }
                ChoiceRow("Write my own prompt", choice == CUSTOM, onSelect = { choice = CUSTOM })
                if (choice == CUSTOM) {
                    OutlinedTextField(
                        value = custom, onValueChange = { custom = it.take(PromptTemplate.MAX_INSTRUCTION) },
                        label = { Text("Prompt") }, placeholder = { Text("e.g. List everything I owe someone") },
                        minLines = 2, modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = presetName, onValueChange = { presetName = it.take(40) }, singleLine = true,
                            label = { Text("Preset name") }, modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { onSave(presetName, custom); presetName = "" },
                            enabled = custom.isNotBlank() && presetName.isNotBlank()
                        ) { Text("Save preset") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { spec?.let(onRun) }, enabled = spec != null) { Text("Run prompt") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onSelect), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        actions()
    }
}
