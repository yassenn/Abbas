package ai.alal.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import ai.alal.app.repository.WorkspaceStore
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.AgentTaskViewModel

/**
 * Workspace: the folders the agent may work in. Shown inside the Agent Tasks dialog.
 * Folders are picked with the system folder picker, so the app only ever sees what the user chose.
 */
@Composable
fun WorkspacePane(vm: AgentTaskViewModel, modifier: Modifier = Modifier) {
    val folders by vm.folders.collectAsState()
    val notice by vm.workspaceNotice.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::addFolder)
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "The agent can read files in these folders. Creating, changing, moving or deleting a file always asks you first.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (folders.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "No folders yet. Add one to let the agent work with its files.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }
            items(folders, key = { it.uri }) { folder ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, contentDescription = null, tint = AlalBlue)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (folder.accessible) "Read and write" else "Access lost. Remove it and add it again.",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (folder.accessible) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                            )
                        }
                        IconButton(onClick = { vm.removeFolder(folder.uri) }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove ${folder.name} from the workspace")
                        }
                    }
                }
            }
        }

        Button(
            onClick = { picker.launch(null) },
            enabled = folders.size < WorkspaceStore.MAX_FOLDERS,
            colors = ButtonDefaults.buttonColors(containerColor = AlalBlue),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Add folder")
        }
    }
}

/** What a pending action would change: added lines green, removed lines red, markers muted. */
@Composable
fun ActionPreview(preview: String, modifier: Modifier = Modifier) {
    val added = Color(0xFF2E7D32)
    val removed = MaterialTheme.colorScheme.error
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val text = buildAnnotatedString {
        preview.split('\n').forEachIndexed { i, line ->
            if (i > 0) append('\n')
            val color = when {
                line.startsWith("+ ") || line == "+" -> added
                line.startsWith("- ") || line == "-" -> removed
                line.startsWith("@@") -> muted
                else -> Color.Unspecified
            }
            withStyle(SpanStyle(color = color)) { append(line) }
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        modifier = modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())
    )
}
