package ai.alal.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.alal.app.library.LibraryIndex
import ai.alal.app.library.LibraryItem
import ai.alal.app.library.LibraryKind
import ai.alal.app.viewmodel.LibraryViewModel
import java.text.DateFormat
import java.util.Date

/**
 * Library: everything the app made or the user attached, in one list. It indexes what already
 * exists, so deleting here deletes the real thing. Full-screen dialog (the app has no NavHost).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(onClose: () -> Unit, vm: LibraryViewModel = viewModel()) {
    val all by vm.items.collectAsState()
    val projects by vm.projects.collectAsState()
    val loading by vm.loading.collectAsState()
    val notice by vm.notice.collectAsState()
    val text by vm.text.collectAsState()
    val image by vm.image.collectAsState()
    var kindName by rememberSaveable { mutableStateOf<String?>(null) }
    var projectId by rememberSaveable { mutableStateOf<Long?>(null) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    var projectMenu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LibraryItem?>(null) }
    val kind = LibraryKind.entries.firstOrNull { it.name == kindName }
    val shown = remember(all, kind, projectId, newestFirst) { LibraryIndex.filter(all, kind, projectId, newestFirst) }
    val counts = remember(all) { LibraryIndex.counts(all) }
    val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }

    notice?.let { msg ->
        AlertDialog(
            onDismissRequest = vm::clearNotice,
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = vm::clearNotice) { Text("Close") } }
        )
    }
    text?.let { t ->
        AlertDialog(
            onDismissRequest = vm::closeText,
            title = { Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                SelectionContainer {
                    Text(t.body, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton(onClick = vm::closeText) { Text("Close") } }
        )
    }
    image?.let { bmp ->
        AlertDialog(
            onDismissRequest = vm::closeImage,
            text = { Image(bmp.asImageBitmap(), contentDescription = "Generated image", modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = vm::closeImage) { Text("Close") } }
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${item.title}\"?") },
            text = {
                Text(
                    when (item.kind) {
                        LibraryKind.ARTIFACT -> "This deletes the real file ${item.ref} from your folder, not just this entry. It cannot be undone."
                        LibraryKind.IMAGE -> "This deletes the image from this phone. A copy you saved to Photos stays. It cannot be undone."
                        LibraryKind.DOCUMENT -> "This removes the document from the app, so chats can no longer use it. The original file on your phone stays."
                        LibraryKind.SKILL -> "This removes the skill from the app. It cannot be undone."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.delete(item); deleting = null }) {
                    Text(if (item.kind == LibraryKind.ARTIFACT) "Delete file" else "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                    Text("Library", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = { newestFirst = !newestFirst }) { Text(if (newestFirst) "Newest first" else "Oldest first") }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = kind == null, onClick = { kindName = null }, label = { Text("All ${all.size}") })
                    LibraryKind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kindName = k.name }, label = { Text("${k.label} ${counts[k] ?: 0}") })
                    }
                }
                if (projects.isNotEmpty()) {
                    Box {
                        TextButton(onClick = { projectMenu = true }) {
                            Text(
                                when (projectId) {
                                    null -> "Project: all"
                                    LibraryIndex.NO_PROJECT -> "Project: none"
                                    else -> "Project: " + (projects.firstOrNull { it.id == projectId }?.name ?: "deleted")
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        DropdownMenu(expanded = projectMenu, onDismissRequest = { projectMenu = false }) {
                            DropdownMenuItem(text = { Text("All projects") }, onClick = { projectId = null; projectMenu = false })
                            DropdownMenuItem(text = { Text("Not in a project") }, onClick = { projectId = LibraryIndex.NO_PROJECT; projectMenu = false })
                            projects.forEach { p ->
                                DropdownMenuItem(text = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = { projectId = p.id; projectMenu = false })
                            }
                        }
                    }
                }
                when {
                    loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    all.isEmpty() -> Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Nothing here yet", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Files an agent task creates, images you generate, documents you attach and skills you save all show up here. Everything stays on this phone.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    shown.isEmpty() -> Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Nothing matches these filters", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { kindName = null; projectId = null }) { Text("Clear filters") }
                    }
                    else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(shown, key = { it.key }) { item ->
                            LibraryRow(
                                item, dates.format(Date(item.date)),
                                onOpen = { vm.open(item) }, onShare = { vm.share(item) }, onDelete = { deleting = item }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryRow(item: LibraryItem, date: String, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val shareLabel = when (item.kind) {
        LibraryKind.ARTIFACT -> "Share"
        LibraryKind.IMAGE -> "Save to Photos"
        else -> null
    }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${item.kind.label} · $date", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (shareLabel != null || item.deletable) {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More for ${item.title}") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (shareLabel != null) {
                            DropdownMenuItem(
                                text = { Text(shareLabel) }, onClick = { menu = false; onShare() },
                                leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) }
                            )
                        }
                        if (item.deletable) {
                            DropdownMenuItem(
                                text = { Text("Delete") }, onClick = { menu = false; onDelete() },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) }
                            )
                        }
                    }
                }
            }
        }
    }
}
