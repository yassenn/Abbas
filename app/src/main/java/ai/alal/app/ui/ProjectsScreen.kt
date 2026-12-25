package ai.alal.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.alal.app.data.ProjectEntity
import ai.alal.app.projects.ProjectText
import ai.alal.app.viewmodel.ProjectsViewModel

/**
 * Projects: group chats and agent tasks, and give them shared instructions, files and notes.
 * Shown as a full-screen dialog like Agent Tasks (the app has no NavHost).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(
    onClose: () -> Unit,
    onOpenChat: (String) -> Unit,
    onNewChat: (Long) -> Unit,
    onOpenTask: (Long) -> Unit,
    /** A project to show at once, e.g. from a search result. */
    openProjectId: Long? = null,
    vm: ProjectsViewModel = viewModel()
) {
    val projects by vm.projects.collectAsState()
    val notice by vm.notice.collectAsState()
    var openId by rememberSaveable { mutableStateOf(openProjectId) }
    var creating by remember { mutableStateOf(false) }
    val open = projects.firstOrNull { it.id == openId }
    val back: () -> Unit = { if (openId != null) openId = null else onClose() }

    notice?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::clearNotice,
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = vm::clearNotice) { Text("Close") } }
        )
    }
    if (creating) {
        NameDialog(
            title = "New project", initial = "", confirm = "Create project",
            onDismiss = { creating = false },
            onConfirm = { name -> creating = false; vm.create(name) { openId = it } }
        )
    }

    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().imePadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                    Text(
                        open?.name ?: "Projects", style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    if (open == null) {
                        IconButton(onClick = { creating = true }) { Icon(Icons.Filled.Add, contentDescription = "New project") }
                    }
                }
                if (open != null) {
                    ProjectDetail(
                        open, vm, Modifier.weight(1f),
                        onOpenChat = onOpenChat, onNewChat = onNewChat, onOpenTask = onOpenTask,
                        onDeleted = { openId = null }
                    )
                } else if (projects.isEmpty()) {
                    Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("No projects yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "A project keeps related chats and agent tasks together and gives them the same instructions, files and notes. Everything stays on this phone.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = { creating = true }) { Text("Create project") }
                    }
                } else {
                    val chatLinks by vm.chatLinks.collectAsState()
                    val taskLinks by vm.taskLinks.collectAsState()
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(projects, key = { it.id }) { p ->
                            Card(onClick = { openId = p.id }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val c = chatLinks.count { it.projectId == p.id }
                                    val t = taskLinks.count { it.projectId == p.id }
                                    Text(
                                        "$c ${if (c == 1) "chat" else "chats"} · $t ${if (t == 1) "task" else "tasks"}",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(ProjectText.MAX_NAME) },
                label = { Text("Project name") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun LineRow(title: String, subtitle: String?, onClick: (() -> Unit)?, removeLabel: String, onRemove: () -> Unit, delete: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            if (onClick != null) {
                TextButton(onClick = onClick, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onRemove) {
            Icon(if (delete) Icons.Filled.Delete else Icons.Filled.Close, contentDescription = removeLabel)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectDetail(
    project: ProjectEntity,
    vm: ProjectsViewModel,
    modifier: Modifier,
    onOpenChat: (String) -> Unit,
    onNewChat: (Long) -> Unit,
    onOpenTask: (Long) -> Unit,
    onDeleted: () -> Unit
) {
    val chatLinks by vm.chatLinks.collectAsState()
    val taskLinks by vm.taskLinks.collectAsState()
    val allChats by vm.chats.collectAsState()
    val allTasks by vm.tasks.collectAsState()
    val allFiles by vm.files.collectAsState()
    val allNotes by vm.notes.collectAsState()
    val chatIds = chatLinks.filter { it.projectId == project.id }.map { it.sessionId }.toSet()
    val taskIds = taskLinks.filter { it.projectId == project.id }.map { it.taskId }.toSet()
    val chats = allChats.filter { it.id in chatIds }
    val tasks = allTasks.filter { it.id in taskIds }
    val files = allFiles.filter { it.projectId == project.id }
    val notes = allNotes.filter { it.projectId == project.id }

    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var instructions by remember(project.id) { mutableStateOf(project.instructions) }
    var note by remember(project.id) { mutableStateOf("") }
    /** "chat" or "task" while the picker for adding an existing one is open. */
    var picking by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.addFile(project.id, uri)
    }

    if (renaming) {
        NameDialog("Rename project", project.name, "Rename", onDismiss = { renaming = false }) {
            renaming = false; vm.rename(project.id, it)
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete project \"${project.name}\"?") },
            text = { Text("Its instructions, files and notes are deleted for good. Its ${chats.size} ${if (chats.size == 1) "chat" else "chats"} and ${tasks.size} ${if (tasks.size == 1) "task" else "tasks"} are kept, outside any project.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.delete(project.id); onDeleted() }) {
                    Text("Delete project", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
    picking?.let { kind ->
        val linkedChats = chatLinks.associate { it.sessionId to it.projectId }
        val linkedTasks = taskLinks.associate { it.taskId to it.projectId }
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(if (kind == "chat") "Add a chat" else "Add a task") },
            text = {
                LazyColumn(Modifier.height(360.dp)) {
                    if (kind == "chat") {
                        val rest = allChats.filter { it.id !in chatIds }
                        if (rest.isEmpty()) item { Text("Every chat is already in this project.") }
                        items(rest, key = { it.id }) { c ->
                            TextButton(onClick = { vm.moveChat(c.id, project.id); picking = null }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    c.title + if (linkedChats[c.id] != null) "  (moves from another project)" else "",
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    } else {
                        val rest = allTasks.filter { it.id !in taskIds }
                        if (rest.isEmpty()) item { Text("No other task runs to add.") }
                        items(rest, key = { it.id }) { t ->
                            TextButton(onClick = { vm.moveTask(t.id, project.id); picking = null }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    t.goal + if (linkedTasks[t.id] != null) "  (moves from another project)" else "",
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }) { Text("Close") } }
        )
    }

    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onNewChat(project.id) }) { Text("New chat in project") }
                OutlinedButton(onClick = { renaming = true }) {
                    Icon(Icons.Filled.Edit, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Rename")
                }
            }
        }
        item {
            SectionTitle("Instructions")
            OutlinedTextField(
                value = instructions, onValueChange = { instructions = it.take(ProjectText.MAX_INSTRUCTIONS) },
                placeholder = { Text("How should Alal answer in this project? For example: reply in French, keep answers short.") },
                modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                supportingText = { Text("${instructions.length} of ${ProjectText.MAX_INSTRUCTIONS}. Added to every chat in this project.") }
            )
            if (instructions.trim() != project.instructions) {
                TextButton(onClick = { vm.setInstructions(project.id, instructions) }) { Text("Save instructions") }
            }
        }
        item { SectionTitle("Chats", "Add a chat") { picking = "chat" } }
        if (chats.isEmpty()) item { Hint("No chats in this project yet.") }
        items(chats, key = { "c" + it.id }) { c ->
            LineRow(c.title, c.lastMessage, { onOpenChat(c.id) }, "Remove chat from project", { vm.moveChat(c.id, null) })
        }
        item { SectionTitle("Agent tasks", "Add a task") { picking = "task" } }
        if (tasks.isEmpty()) item { Hint("No task runs in this project yet.") }
        items(tasks, key = { "t" + it.id }) { t ->
            LineRow(t.goal, t.status.lowercase().replace('_', ' '), { onOpenTask(t.id) }, "Remove task from project", { vm.moveTask(t.id, null) })
        }
        item { SectionTitle("Files", "Attach a text file") { filePicker.launch(arrayOf("text/*", "application/json", "application/xml")) } }
        if (files.isEmpty()) item { Hint("Text files you attach are read by Alal in this project's chats. Up to ${ProjectText.MAX_FILES} files.") }
        items(files, key = { "f" + it.id }) { f ->
            LineRow(f.name, "${f.text.length} characters", null, "Delete file from project", { vm.deleteFile(f.id) }, delete = true)
        }
        item {
            SectionTitle("Notes")
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = note, onValueChange = { note = it.take(ProjectText.MAX_NOTE) },
                    placeholder = { Text("Something to remember in this project only") },
                    modifier = Modifier.weight(1f), maxLines = 3
                )
                IconButton(onClick = { vm.addNote(project.id, note); note = "" }, enabled = note.isNotBlank()) {
                    Icon(Icons.Filled.Add, contentDescription = "Add note")
                }
            }
        }
        items(notes, key = { "n" + it.id }) { n ->
            LineRow(n.text, null, null, "Delete note", { vm.deleteNote(n.id) }, delete = true)
        }
        item {
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { confirmDelete = true }) { Text("Delete project", color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
}
