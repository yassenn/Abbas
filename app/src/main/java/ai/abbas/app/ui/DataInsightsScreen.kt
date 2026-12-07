package ai.abbas.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import ai.abbas.app.insights.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private fun range(min: Long?, max: Long?): String {
    if (min == null || max == null) return "—"
    val f = DateFormat.getDateInstance(DateFormat.MEDIUM)
    return if (min == max) f.format(Date(min)) else "${f.format(Date(min))} – ${f.format(Date(max))}"
}

/** "Collected data" screen: per-type counts, range, storage/encryption, plus insight digest. */
@Composable
fun DataInsightsScreen(
    repo: InsightsRepository,
    /** Runs the on-device model on a compact prompt; null when no model is loaded. */
    summarize: suspend (String) -> String?
) {
    var types by remember { mutableStateOf<List<DataTypeInfo>?>(null) }
    var selected by remember { mutableStateOf<DataTypeInfo?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { types = repo.dataTypes() }

    selected?.let { sel ->
        BackHandler { selected = null }
        RecordBrowser(repo, sel, onBack = { selected = null }, onDeleted = { selected = null; refresh++ })
        return
    }
    DataOverviewContent(types, onOpen = { selected = it }, header = { InsightsCard(repo, summarize) })
}

/** Stateless list so empty (null / zero counts) and populated states render in previews/tests. */
@Composable
fun DataOverviewContent(types: List<DataTypeInfo>?, onOpen: (DataTypeInfo) -> Unit, header: @Composable () -> Unit = {}) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { header() }
        if (types == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        items(types ?: emptyList(), key = { it.type.name }) { t ->
            Card(Modifier.fillMaxWidth().clickable(enabled = t.browsable) { onOpen(t) }) {
                Column(Modifier.padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(t.type.title, style = MaterialTheme.typography.titleSmall)
                        Text(if (t.type == DataType.APP_USAGE) "live" else "${t.count} records")
                    }
                    if (t.count == 0L && t.type != DataType.APP_USAGE) Text("Empty", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                    Text("Range: ${range(t.minTs, t.maxTs)}", style = MaterialTheme.typography.bodySmall)
                    Text("Stored: ${t.storage}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        (if (t.encrypted) "Encrypted at rest" else "Not stored by app") + " • Retention: ${t.retention}",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InsightsCard(repo: InsightsRepository, summarize: suspend (String) -> String?) {
    var g by remember { mutableStateOf(Granularity.DAILY) }
    var insights by remember { mutableStateOf<List<TypeInsight>>(emptyList()) }
    var ai by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(g) {
        ai = null; note = null
        insights = listOf(repo.chatInsight(g), repo.documentInsight(g), repo.usageInsight(g))
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Insights", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Granularity.values().forEach {
                    FilterChip(selected = g == it, onClick = { g = it }, label = { Text(if (it == Granularity.DAILY) "Daily" else "Weekly") })
                }
            }
            insights.forEach { Text(SummaryPromptBuilder.render(it), style = MaterialTheme.typography.bodySmall) }
            ai?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            note?.let { Text(it, color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
            Button(enabled = !busy && insights.any { !it.isEmpty }, onClick = {
                busy = true
                scope.launch {
                    val out = summarize(SummaryPromptBuilder.digestPrompt(insights, g))
                    if (out == null) note = "Load a model in the AI Hub to get a written digest." else ai = out.trim()
                    busy = false
                }
            }) { Text(if (busy) "Summarizing…" else "Summarize on-device") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordBrowser(repo: InsightsRepository, info: DataTypeInfo, onBack: () -> Unit, onDeleted: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<RecordRow>>(emptyList()) }
    var page by remember { mutableIntStateOf(0) }
    var endReached by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    suspend fun load(reset: Boolean) {
        if (loading) return
        loading = true
        val p = if (reset) 0 else page
        val got = repo.page(info.type, query, p)
        rows = if (reset) got else rows + got
        page = p + 1
        endReached = got.size < InsightsRepository.PAGE_SIZE
        loading = false
    }

    LaunchedEffect(query) { delay(250); load(reset = true) } // debounce search

    // Load next page when the last visible item is near the end.
    val nearEnd by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= rows.size - 5 } == true } }
    LaunchedEffect(nearEnd, endReached) { if (nearEnd && !endReached && rows.isNotEmpty()) load(reset = false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text(info.type.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (info.deletable) TextButton(onClick = { confirm = true }) { Text("Delete all", color = MaterialTheme.colorScheme.error) }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search") })
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty() && !loading) Text(if (query.isBlank()) "No records." else "No matches.", color = Color.Gray)
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(rows, key = { it.id }) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(r.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(r.subtitle, r.ts?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) }).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall, color = Color.Gray
                        )
                    }
                }
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Delete all ${info.type.title.lowercase()}?") },
        text = { Text("This permanently removes ${info.count} records from this device." +
            if (info.type != DataType.CHAT_MESSAGES) " Dependent data (e.g. document text and embeddings) is removed too." else "") },
        confirmButton = { TextButton(onClick = { confirm = false; scope.launch { repo.deleteAll(info.type); onDeleted() } }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}
