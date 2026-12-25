package ai.alal.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alal.app.data.DigestEntity
import ai.alal.app.data.DocumentWithChunkCount
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.docs.Library
import ai.alal.desktop.docs.LibraryState
import ai.alal.desktop.docs.Summaries
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A document or a summary: what the right side of the Documents screen shows, or a dialog is about. */
sealed interface Shown {
    data class Document(val id: Long) : Shown
    data class Summary(val id: Long) : Shown
}

/** What is selected on the Documents screen and which dialog is open. Kept outside the screen so it can be set from code. */
class DocumentsUi {
    var shown by mutableStateOf<Shown?>(null)
        private set
    var renaming by mutableStateOf<Shown?>(null)
    var deleting by mutableStateOf<Shown?>(null)

    fun show(what: Shown?) {
        shown = what
    }
}

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")

private fun day(millis: Long): String = DAY.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

private fun summaryTitle(summary: DigestEntity) = summary.title?.takeIf { it.isNotBlank() } ?: "Summary"

/** The library on the left, the selected document or summary on the right. */
@Composable
fun DocumentsScreen(
    state: LibraryState,
    library: Library,
    ui: DocumentsUi,
    /** What the model is busy with, when it is a summary. */
    task: String?,
    canSummarize: Boolean,
    onStopTask: () -> Unit,
    onAdd: () -> Unit,
) {
    val document = (ui.shown as? Shown.Document)?.let { s -> state.documents.firstOrNull { it.id == s.id } }
    val summary = (ui.shown as? Shown.Summary)?.let { s -> state.summaries.firstOrNull { it.id == s.id } }
    // A summary written from this screen is opened when it is ready.
    LaunchedEffect(state.newSummary) {
        state.newSummary?.let { ui.show(Shown.Summary(it)); library.seenNewSummary() }
    }

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(300.dp).fillMaxHeight().padding(bottom = Space.l)) {
            Button(onClick = onAdd, enabled = state.working == null, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l)) {
                Icon(AlalIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.s))
                Text("Add files")
            }
            Text(
                "PDF, text, Markdown and Word (.docx). You can also drop files on this window.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
            )
            state.working?.let { Progress(it, null, null) }
            task?.let { Progress(it, "Stop", onStopTask) }
            state.problem?.let { problem ->
                Column(Modifier.padding(horizontal = Space.l)) {
                    Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = library::dismissProblem) { Text("Dismiss") }
                }
            }
            LazyColumn(contentPadding = PaddingValues(horizontal = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (state.documents.isNotEmpty()) item(key = "documents") { ListHeading("Documents") }
                items(state.documents, key = { "d${it.id}" }) { item ->
                    ListRow(
                        item.title, "${parts(item.chunkCount)} · added ${day(item.addedAt)}",
                        selected = document?.id == item.id,
                    ) { ui.show(Shown.Document(item.id)) }
                }
                if (state.summaries.isNotEmpty()) item(key = "summaries") { ListHeading("Summaries") }
                items(state.summaries, key = { "s${it.id}" }) { item ->
                    ListRow(summaryTitle(item), "written ${day(item.createdAt)}", selected = summary?.id == item.id) {
                        ui.show(Shown.Summary(item.id))
                    }
                }
            }
        }
        Divider()
        when {
            document != null -> DocumentPane(document, library, ui, canSummarize)
            summary != null -> SummaryPane(summary, ui)
            state.documents.isEmpty() && state.summaries.isEmpty() -> EmptyState(Destination.Documents)
            else -> Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
                Text(
                    "Choose a document or a summary on the left to read it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    Dialogs(state, library, ui)
}

private fun parts(count: Int) = if (count == 1) "1 part" else "$count parts"

@Composable
private fun Progress(text: String, action: String?, onAction: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs)) {
        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Space.m))
        Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (action != null && onAction != null) TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun ListHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.s, top = Space.m, bottom = Space.xs),
    )
}

@Composable
private fun ListRow(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.s, vertical = Space.s),
    ) {
        val color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onBackground
        Text(title, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            detail,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun PaneHeader(title: String, detail: String, actions: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) { actions() }
    }
}

@Composable
private fun DocumentPane(document: DocumentWithChunkCount, library: Library, ui: DocumentsUi, canSummarize: Boolean) {
    val text by produceState(emptyList<String>(), document.id) { value = library.parts(document.id) }
    Column(Modifier.fillMaxSize()) {
        PaneHeader(document.title, "${parts(document.chunkCount)} · added ${day(document.addedAt)} · kept encrypted on this computer") {
            OutlinedButton(onClick = { library.summarizeDocument(document.id, document.title) }, enabled = canSummarize) { Text("Summarize") }
            TextButton(onClick = { ui.renaming = Shown.Document(document.id) }) { Text("Rename") }
            TextButton(onClick = { ui.deleting = Shown.Document(document.id) }) { Text("Delete") }
        }
        SelectionContainer {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = Space.xl, vertical = Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.l),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(text) { i, part ->
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.widthIn(max = 760.dp)) {
                        // The text is kept in overlapping parts, the way search uses it.
                        Text("Part ${i + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(part, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryPane(summary: DigestEntity, ui: DocumentsUi) {
    val source = when (summary.sourceRef?.substringBefore(':')) {
        Summaries.DOCUMENT -> "from a document"
        Summaries.CONVERSATION -> "from a conversation"
        else -> "summary"
    }
    Column(Modifier.fillMaxSize()) {
        PaneHeader(summaryTitle(summary), "Written ${day(summary.createdAt)} on this computer, $source") {
            TextButton(onClick = { ui.renaming = Shown.Summary(summary.id) }) { Text("Rename") }
            TextButton(onClick = { ui.deleting = Shown.Summary(summary.id) }) { Text("Delete") }
        }
        SelectionContainer {
            LazyColumn(contentPadding = PaddingValues(horizontal = Space.xl, vertical = Space.l), modifier = Modifier.fillMaxSize()) {
                item { Text(summary.summary, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(max = 760.dp)) }
            }
        }
    }
}

@Composable
private fun Dialogs(state: LibraryState, library: Library, ui: DocumentsUi) {
    fun title(what: Shown): String? = when (what) {
        is Shown.Document -> state.documents.firstOrNull { it.id == what.id }?.title
        is Shown.Summary -> state.summaries.firstOrNull { it.id == what.id }?.let(::summaryTitle)
    }

    ui.renaming?.let { what ->
        val old = title(what) ?: return@let
        var name by remember(what) { mutableStateOf(old) }
        AlertDialog(
            onDismissRequest = { ui.renaming = null },
            title = { Text(if (what is Shown.Document) "Rename document" else "Rename summary") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(Summaries.MAX_TITLE) },
                    label = { Text("Name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (what) {
                            is Shown.Document -> library.rename(what.id, name)
                            is Shown.Summary -> library.renameSummary(what.id, name)
                        }
                        ui.renaming = null
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { ui.renaming = null }) { Text("Cancel") } },
        )
    }

    ui.deleting?.let { what ->
        val name = title(what) ?: return@let
        val document = what is Shown.Document
        AlertDialog(
            onDismissRequest = { ui.deleting = null },
            title = { Text("Delete “$name”?") },
            text = {
                Text(
                    if (document) "This document and its text are removed from Alal. Chats can no longer answer from it. " +
                        "The original file on this computer is not touched. This can't be undone."
                    else "This summary is removed from this computer. This can't be undone."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (what) {
                            is Shown.Document -> library.delete(what.id)
                            is Shown.Summary -> library.deleteSummary(what.id)
                        }
                        if (ui.shown == what) ui.show(null)
                        ui.deleting = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text(if (document) "Delete document" else "Delete summary") }
            },
            dismissButton = { TextButton(onClick = { ui.deleting = null }) { Text(if (document) "Keep document" else "Keep summary") } },
        )
    }
}
