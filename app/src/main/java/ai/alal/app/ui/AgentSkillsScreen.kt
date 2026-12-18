package ai.alal.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alal.app.mcp.SkillParser
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.AgentTaskViewModel

/**
 * Skills: instruction packs for kinds of tasks. The agent loads one when it fits the goal, or
 * the user picks one here. [onUse] gets the skill name and, for a template, its goal text.
 */
@Composable
fun SkillsPane(vm: AgentTaskViewModel, onUse: (String, String?) -> Unit, modifier: Modifier = Modifier) {
    val skills by vm.skills.collectAsState()
    val notice by vm.skillNotice.collectAsState()
    var importing by rememberSaveable { mutableStateOf(false) }

    if (importing) {
        ImportSkillDialog(vm, onDone = { importing = false })
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "A skill is a set of instructions for one kind of task. The agent loads a skill that fits the goal. A skill can limit which tools a run uses; it can never skip an approval.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = AlalBlue) }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(skills, key = { it.id }) { skill ->
                val templates = remember(skill.templates) { SkillParser.templatesFromJson(skill.templates) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp, end = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(skill.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (skill.builtIn) "Built in" else "Imported",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = skill.enabled, onCheckedChange = { vm.setSkillEnabled(skill, it) })
                        }
                        Text(skill.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (skill.tools.isNotEmpty()) {
                            Text(
                                "Tools: " + skill.tools.replace(",", ", "),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        if (skill.enabled) {
                            templates.forEach { t ->
                                TextButton(onClick = { onUse(skill.name, t.text) }) { Text("Start: ${t.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (skill.enabled) TextButton(onClick = { onUse(skill.name, null) }) { Text("Use for the next task") }
                            Spacer(Modifier.weight(1f))
                            if (!skill.builtIn) {
                                IconButton(onClick = { vm.deleteSkill(skill) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Delete the skill ${skill.name}")
                                }
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = { vm.findSkillFiles(); importing = true },
            colors = ButtonDefaults.buttonColors(containerColor = AlalBlue),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Import from workspace")
        }
    }
}

@Composable
private fun ImportSkillDialog(vm: AgentTaskViewModel, onDone: () -> Unit) {
    val found by vm.skillFiles.collectAsState()
    var path by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(found) { if (path.isEmpty() && found.size == 1) path = found.first() }

    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Import a skill") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Pick a skill file from a workspace folder. A skill file is a text file whose name ends in SKILL.md, with a name, a description and instructions.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (found.isEmpty()) {
                    Text("No file ending in SKILL.md was found in your workspace folders. You can still type a path.", style = MaterialTheme.typography.bodySmall)
                }
                found.forEach { f ->
                    TextButton(onClick = { path = f }) { Text(f, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
                OutlinedTextField(
                    value = path, onValueChange = { path = it },
                    label = { Text("File path") }, placeholder = { Text("Folder/my-SKILL.md") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 2
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.importSkill(path); onDone() }, enabled = path.isNotBlank()) { Text("Import skill") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } }
    )
}
