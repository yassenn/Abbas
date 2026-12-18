package ai.alal.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemoryLimits
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.AgentTaskViewModel

private data class MemoryDraft(val id: Long, val kind: MemoryKind, val text: String)

/**
 * Memory: what the agent was asked to remember about the user. Everything is stored encrypted
 * on this phone; the user can read, change, delete or wipe it here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryPane(vm: AgentTaskViewModel, modifier: Modifier = Modifier) {
    val memories by vm.memories.collectAsState()
    val autoSave by vm.memoryAutoSave.collectAsState()
    val inAgent by vm.memoryInAgent.collectAsState()
    val notice by vm.memoryNotice.collectAsState()
    var draft by remember { mutableStateOf<MemoryDraft?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.loadMemorySettings() }

    draft?.let { d ->
        AlertDialog(
            onDismissRequest = { draft = null },
            title = { Text(if (d.id == 0L) "Add a memory" else "Edit memory") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = d.text, onValueChange = { draft = d.copy(text = it.take(MemoryLimits.MAX_TEXT)) },
                        label = { Text("What to remember") }, modifier = Modifier.fillMaxWidth(), maxLines = 4,
                        supportingText = { Text("One short sentence. ${d.text.length}/${MemoryLimits.MAX_TEXT}") }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MemoryKind.values().forEach { k ->
                            FilterChip(selected = d.kind == k, onClick = { draft = d.copy(kind = k) }, label = { Text(k.label) })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.saveMemory(d.id, d.kind, d.text); draft = null },
                    enabled = d.text.trim().length >= MemoryLimits.MIN_TEXT
                ) { Text("Save memory") }
            },
            dismissButton = { TextButton(onClick = { draft = null }) { Text("Cancel") } }
        )
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Wipe all ${memories.size} memories?") },
            text = { Text("Everything the agent remembers about you is deleted from this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { vm.wipeMemories(); confirmWipe = false }) {
                    Text("Wipe all memories", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Keep them") } }
        )
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Preferences, corrections and facts the agent saved about you. Stored encrypted on this phone and used as background for tasks and chats.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingRow("Use memory in agent tasks", "Chats have their own switch in the + menu.", inAgent, vm::setMemoryInAgent)
        SettingRow("Save without asking", "Off: you approve every memory before it is saved.", autoSave, vm::setMemoryAutoSave)
        notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (memories.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Nothing is remembered yet. Add something yourself, or tell the agent to remember it during a task.",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }
            items(memories, key = { it.id }) { m ->
                val kind = runCatching { MemoryKind.valueOf(m.kind) }.getOrDefault(MemoryKind.FACT)
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(kind.label, style = MaterialTheme.typography.labelSmall, color = AlalBlue)
                            Text(m.text, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onClick = { draft = MemoryDraft(m.id, kind, m.text) }) { Icon(Icons.Filled.Edit, contentDescription = "Edit this memory") }
                        IconButton(onClick = { vm.deleteMemory(m.id) }) { Icon(Icons.Filled.Delete, contentDescription = "Delete this memory") }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            OutlinedButton(onClick = { confirmWipe = true }, enabled = memories.isNotEmpty()) {
                Text("Wipe all", color = if (memories.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = { draft = MemoryDraft(0, MemoryKind.PREFERENCE, "") },
                colors = ButtonDefaults.buttonColors(containerColor = AlalBlue), modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Add memory")
            }
        }
    }
}

@Composable
private fun SettingRow(title: String, caption: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
