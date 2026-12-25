package ai.alal.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.alal.app.data.PluginEntity
import ai.alal.app.plugins.PluginPack
import ai.alal.app.plugins.PluginStore.pack
import ai.alal.app.viewmodel.PluginsViewModel

/** Plugins: bundles of skills, slash commands and sub-agents. Shown inside Agent Tasks > More. */
@Composable
fun PluginsPane(modifier: Modifier = Modifier, vm: PluginsViewModel = viewModel()) {
    val plugins by vm.plugins.collectAsState()
    val notice by vm.notice.collectAsState()
    val bundles by vm.bundles.collectAsState()
    var importing by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PluginEntity?>(null) }

    if (importing) {
        AlertDialog(
            onDismissRequest = { importing = false },
            title = { Text("Import a plugin") },
            text = {
                val found = bundles
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when {
                        found == null -> Text("Looking in your folders…")
                        found.isEmpty() -> Text("No plugin found. Put a plugin folder (with a plugin.md file in it) or its zip in a folder you shared under Workspace, then try again.")
                        else -> {
                            Text("Pick a plugin. It is imported switched off.", style = MaterialTheme.typography.bodySmall)
                            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                                items(found) { path ->
                                    TextButton(onClick = { vm.import(path); importing = false }) { Text(path, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { importing = false }) { Text("Cancel") } }
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete the plugin \"${p.name}\"?") },
            text = { Text("Its skills, commands and agents are removed from the app. The plugin files in your folder stay.") },
            confirmButton = { TextButton(onClick = { vm.delete(p); deleting = null }) { Text("Delete plugin", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "A plugin bundles skills, slash commands and sub-agents. It is only text: it cannot run code or go online, and it can only narrow the tools a task uses, never skip an approval.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::clearNotice) { Text("Hide") }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(plugins, key = { it.id }) { plugin ->
                val pack = remember(plugin.content) { plugin.pack() }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(plugin.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(if (plugin.builtIn) "Built in" else "Imported", plugin.version.ifBlank { null }?.let { "version $it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = plugin.enabled, onCheckedChange = { vm.setEnabled(plugin, it) })
                        }
                        if (plugin.description.isNotBlank()) {
                            Text(plugin.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        PluginContents(pack)
                        if (!plugin.builtIn) {
                            Row {
                                Spacer(Modifier.weight(1f))
                                IconButton(onClick = { deleting = plugin }) { Icon(Icons.Filled.Delete, contentDescription = "Delete the plugin ${plugin.name}") }
                            }
                        }
                    }
                }
            }
        }
        Button(onClick = { vm.findBundles(); importing = true }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Text("Import plugin")
        }
    }
}

/** Everything a plugin holds, listed so it can be read before the plugin is turned on. */
@Composable
private fun PluginContents(pack: PluginPack) {
    @Composable
    fun line(label: String, value: String) {
        Text("$label: $value", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
    if (pack.skills.isNotEmpty()) line("Skills", pack.skills.joinToString(", ") { it.name })
    if (pack.commands.isNotEmpty()) line("Commands", pack.commands.joinToString(", ") { "/" + it.name })
    if (pack.agents.isNotEmpty()) line("Sub-agents", pack.agents.joinToString(", ") { it.name })
    line("Tools it may limit a task to", pack.tools.joinToString(", ").ifEmpty { "none named" })
    if (pack.ignored.isNotEmpty()) line("Files in the bundle that are not used", pack.ignored.joinToString(", "))
}
