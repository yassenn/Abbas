@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ai.alal.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.alal.app.data.DigestEntity
import ai.alal.app.viewmodel.BranchRow
import ai.alal.app.viewmodel.PersonalViewModel
import ai.alal.app.viewmodel.buildBranchRows
import ai.alal.app.viewmodel.joinCandidates
import ai.alal.app.viewmodel.parentIdsOf
import ai.alal.app.viewmodel.summaryBadge
import ai.alal.app.viewmodel.summaryPreview
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.material3.Material3RichText

/**
 * Full view of one summary: text, prompt, dates, lineage, and every per-summary action.
 * [onOpen] opens another summary (parent or branch); [onBack] returns to the previous screen.
 */
@Composable
fun SummaryDetailScreen(viewModel: PersonalViewModel, id: Long, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val digests by viewModel.digests.collectAsState()
    val links by viewModel.summaryLinks.collectAsState()
    val info by viewModel.summaryInfo.collectAsState()
    val busy by viewModel.summaryBusy.collectAsState()
    val presets by viewModel.promptPresets.collectAsState()
    val digest = digests.firstOrNull { it.id == id }
    val byId = remember(digests) { digests.associateBy { it.id } }

    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var branching by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var joinIds by remember { mutableStateOf<Set<Long>?>(null) } // set once the picker is confirmed

    BackHandler(onBack = onBack)
    // Deleted (here or elsewhere): leave the screen.
    LaunchedEffect(digest == null) { if (digest == null) onBack() }
    if (digest == null) return

    val title = displayTitle(digest)
    val me = info[id]
    val parentTitle = me?.parentId?.let { byId[it] }?.let(::displayTitle)

    if (branching) {
        RunPromptDialog(
            count = 1, saved = presets,
            onRun = { spec -> viewModel.runPrompt(setOf(id), spec); branching = false },
            onSave = viewModel::savePromptPreset,
            onDismiss = { branching = false }
        )
    }
    if (picking) {
        JoinPickerDialog(
            digests = digests, selfId = id,
            onConfirm = { joinIds = it; picking = false },
            onDismiss = { picking = false }
        )
    }
    joinIds?.let { others ->
        RunPromptDialog(
            count = others.size + 1, saved = presets,
            onRun = { spec -> viewModel.runPrompt(others + id, spec); joinIds = null },
            onSave = viewModel::savePromptPreset,
            onDismiss = { joinIds = null }
        )
    }
    if (renaming) {
        var text by remember(id) { mutableStateOf(digest.title.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename summary") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(80) }, singleLine = true,
                    label = { Text("Name") }
                )
            },
            confirmButton = { TextButton(onClick = { viewModel.renameDigest(digest, text); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete \"$title\"?") },
            text = { Text("Only this summary is deleted. Summaries it was combined from, or combined from it, are kept.") },
            confirmButton = {
                TextButton(onClick = { deleting = false; viewModel.deleteDigest(digest) }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } }
        )
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, contentDescription = "Go back to summaries") }
                },
                actions = {
                    IconButton(onClick = { viewModel.copyDigest(digest) }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy summary") }
                    IconButton(onClick = { viewModel.setDigestPinned(digest, !digest.pinned) }) {
                        Icon(
                            Icons.Outlined.PushPin,
                            contentDescription = if (digest.pinned) "Unpin summary" else "Pin summary",
                            tint = if (digest.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More actions for $title") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                onClick = { menu = false; renaming = true }
                            )
                            DropdownMenuItem(
                                text = { Text("Regenerate") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                enabled = !busy, onClick = { menu = false; viewModel.regenerateDigest(digest) }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                onClick = { menu = false; deleting = true }
                            )
                        }
                    }
                }
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(
                            summaryBadge(me, parentTitle), style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Text("Created ${formatStamp(digest.createdAt)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (digest.updatedAt > digest.createdAt) {
                        Text("Updated ${formatStamp(digest.updatedAt)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "${digest.itemCount} items · ${formatStamp(digest.periodStart)} – ${formatStamp(digest.periodEnd)}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { branching = true }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Outlined.CallSplit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp)); Text("Branch")
                    }
                    OutlinedButton(
                        onClick = { picking = true },
                        enabled = !busy && digests.size > 1,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Outlined.CallMerge, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp)); Text("Join with…")
                    }
                }

                digest.prompt?.takeIf { it.isNotBlank() }?.let { prompt ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Prompt used", style = MaterialTheme.typography.titleSmall)
                        SelectionContainer { Text(prompt, style = MaterialTheme.typography.bodyMedium) }
                    }
                }

                SelectionContainer {
                    Material3RichText {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp)) {
                            Markdown(content = digest.summary)
                        }
                    }
                }

                Lineage(id, links, byId, onOpen)
            }
        }
    }
}

@Composable
private fun Lineage(
    id: Long,
    links: List<ai.alal.app.data.SummaryLinkEntity>,
    byId: Map<Long, DigestEntity>,
    onOpen: (Long) -> Unit
) {
    val parents = remember(id, links) { parentIdsOf(id, links) }
    val rows = remember(id, links) { buildBranchRows(id, links) }
    if (parents.isEmpty() && rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
        if (parents.isNotEmpty()) {
            Text("Made from", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            parents.forEach { p -> LineageLink(byId[p]?.let(::displayTitle), 0) { onOpen(p) } }
        }
        if (rows.isNotEmpty()) {
            Text("Branches", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            rows.forEach { row ->
                when (row) {
                    is BranchRow.Node -> LineageLink(byId[row.id]?.let(::displayTitle), row.depth - 1) { onOpen(row.id) }
                    is BranchRow.More -> Text(
                        "+${row.count} more",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = (16 * (row.depth - 1)).dp, top = 4.dp, bottom = 4.dp)
                    )
                }
            }
        }
    }
}

/** A tappable lineage entry, indented by [indent] levels; [title] null means it no longer exists. */
@Composable
private fun LineageLink(title: String?, indent: Int, onClick: () -> Unit) {
    val label = title ?: "Deleted summary"
    Row(
        Modifier.fillMaxWidth().padding(start = (16 * indent).dp).heightIn(min = 48.dp)
            .clickable(enabled = title != null, onClickLabel = "Open $label", onClick = onClick)
            .semantics { contentDescription = if (indent > 0) "Branch $label" else label },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (indent > 0) Icons.Outlined.SubdirectoryArrowRight else Icons.Outlined.Description,
            contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (title != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Pick one or more other summaries to join with; the current one is implied. */
@Composable
private fun JoinPickerDialog(digests: List<DigestEntity>, selfId: Long, onConfirm: (Set<Long>) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    val shown = remember(digests, query) { joinCandidates(digests, selfId, query, ::displayTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join with…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(100) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), placeholder = { Text("Search summaries") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) }
                )
                if (shown.isEmpty()) Text("No matching summaries.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(shown, key = { it.id }) { d ->
                        val checked = d.id in chosen
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
                                onClickLabel = if (checked) "Deselect" else "Select"
                            ) { chosen = if (checked) chosen - d.id else chosen + d.id },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(displayTitle(d), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                Text(
                                    summaryPreview(d.summary), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(chosen) }, enabled = chosen.isNotEmpty()) {
                Text(if (chosen.isEmpty()) "Continue" else "Continue with ${chosen.size + 1}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
