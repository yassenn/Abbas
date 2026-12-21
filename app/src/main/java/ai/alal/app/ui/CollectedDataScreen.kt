@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)

package ai.alal.app.ui

import ai.alal.app.data.AppDatabase
import ai.alal.app.data.PersonalDao
import ai.alal.app.data.PersonalSource
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

private const val PAGE_SIZE = 100
private const val PREVIEW_CHARS = 120
private const val KEY_TODOS = "TODOS"
private const val KEY_LOCATION = "LOCATION_HISTORY"

private data class DataType(
    val key: String,
    val label: String,
    val description: String,
    val count: Int,
    val oldest: Long?,
    val newest: Long?
)

private data class TableRow(val key: String, val time: Long, val who: String, val preview: String, val full: String)

private fun describe(source: String): String = when (source) {
    "SMS" -> "Text messages: sender, time and message text."
    "CALL" -> "Call log: number or name, time, direction and duration."
    "NOTIFICATION" -> "Notifications from other apps: app, title and text."
    "FILE" -> "Text found in the folders you chose to watch."
    "USAGE" -> "Which apps you used and for how long."
    "CALENDAR" -> "Calendar events: title, time and place."
    "HEALTH" -> "Health Connect summaries such as steps and sleep."
    "LOCATION" -> "Places derived from your location."
    "SCREEN" -> "Text read from the screen."
    "EMAIL" -> "Emails from accounts you connected: sender, subject and text."
    "IMPORT" -> "Chat exports you imported."
    else -> "Collected items."
}

private fun stamp(ms: Long?): String =
    if (ms == null || ms <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun dayStamp(ms: Long?): String =
    if (ms == null || ms <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))

private fun flatten(text: String, max: Int): String {
    val flat = text.replace('\n', ' ').replace('\r', ' ').trim()
    return if (flat.length <= max) flat else flat.substring(0, max) + "…"
}

private fun likePattern(query: String): String {
    if (query.isEmpty()) return "%"
    val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return "%$escaped%"
}

private suspend fun loadTypes(dao: PersonalDao): List<DataType> = withContext(Dispatchers.IO) {
    val out = ArrayList<DataType>()
    for (s in dao.sourceStats().sortedBy { it.source }) {
        val label = PersonalSource.values().firstOrNull { it.name == s.source }?.label ?: s.source
        out += DataType(s.source, label, describe(s.source), s.count, s.oldest, s.newest)
    }
    val todos = dao.todoStat()
    if (todos.count > 0) {
        out += DataType(KEY_TODOS, "To-dos", "Tasks drafted from your activity or added by you.", todos.count, todos.oldest, todos.newest)
    }
    val points = dao.pointStat()
    if (points.count > 0) {
        out += DataType(KEY_LOCATION, "Location history", "Recorded location fixes: time, latitude, longitude, accuracy.", points.count, points.oldest, points.newest)
    }
    out
}

private suspend fun loadPage(dao: PersonalDao, key: String, query: String, offset: Int): List<TableRow> =
    withContext(Dispatchers.IO) {
        when (key) {
            KEY_TODOS -> dao.todosPage(likePattern(query), PAGE_SIZE, offset).mapIndexed { i, t ->
                val state = (if (t.done) "[x] done" else "[ ] open") + (t.dueAt?.let { " · due ${stamp(it)}" } ?: "")
                TableRow("${offset + i}", t.createdAt, state, flatten(t.text, PREVIEW_CHARS), t.text)
            }
            KEY_LOCATION -> dao.pointsPage(PAGE_SIZE, offset).mapIndexed { i, p ->
                val coords = String.format(Locale.US, "%.5f, %.5f", p.latitude, p.longitude)
                val acc = String.format(Locale.US, "accuracy ±%.0f m", p.accuracy)
                TableRow("${offset + i}", p.time, coords, acc, "$coords\n$acc")
            }
            else -> dao.itemsPage(key, likePattern(query), PAGE_SIZE, offset).mapIndexed { i, it ->
                val who = listOfNotNull(it.sender, it.title).joinToString(" · ").ifEmpty { it.app ?: "—" }
                val shown = it.body.ifBlank { it.title ?: "" }
                val full = buildString {
                    if (!it.title.isNullOrBlank()) append(it.title).append("\n\n")
                    append(it.body)
                }
                TableRow("${offset + i}", it.timestamp, who, flatten(shown, PREVIEW_CHARS), full)
            }
        }
    }

/** Entry point on the personal sources screen. */
@Composable
fun CollectedDataEntryCard() {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))) {
        Column(Modifier.padding(16.dp)) {
            Text("Collected data", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "See which types of data this app has collected and browse each one. Everything stays on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { open = true }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                Text("View collected data")
            }
        }
    }
    if (open) CollectedDataDialog(onClose = { open = false })
}

/** Dialogs get their own window, so the sensitive-screen flag has to be set on it too. */
@Composable
private fun SecureDialogWindow() {
    val view = LocalView.current
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
    }
}

@Composable
private fun CollectedDataDialog(onClose: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedLabel by rememberSaveable { mutableStateOf("") }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        SecureDialogWindow()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val key = selected
            if (key == null) {
                TypesPage(onClose = onClose, onOpen = { selected = it.key; selectedLabel = it.label })
            } else {
                BackHandler { selected = null }
                TablePage(key = key, label = selectedLabel, onBack = { selected = null })
            }
        }
    }
}

@Composable
private fun TypesPage(onClose: () -> Unit, onOpen: (DataType) -> Unit) {
    val context = LocalContext.current
    val dao = remember { AppDatabase.getInstance(context).personalDao() }
    var types by remember { mutableStateOf<List<DataType>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableStateOf(0) }

    LaunchedEffect(retry) {
        error = null
        types = null
        try {
            types = loadTypes(dao)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.javaClass.simpleName
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Collected data",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClose) { Text("Close") }
        }
        Spacer(Modifier.height(8.dp))
        val list = types
        when {
            error != null -> ErrorBox("Couldn't read the collected data ($error).") { retry++ }
            list == null -> CenterBox { CircularProgressIndicator() }
            list.isEmpty() -> CenterBox { Text("Nothing has been collected yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, key = { it.key }) { t ->
                    OutlinedCard(
                        onClick = { onOpen(t) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(t.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(t.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "${t.count} item(s) · ${dayStamp(t.oldest)} → ${dayStamp(t.newest)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TablePage(key: String, label: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val dao = remember { AppDatabase.getInstance(context).personalDao() }
    var rows by remember(key) { mutableStateOf<List<TableRow>>(emptyList()) }
    var loading by remember(key) { mutableStateOf(true) }
    var loadingMore by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    var endReached by remember(key) { mutableStateOf(false) }
    var retry by remember(key) { mutableStateOf(0) }
    var query by rememberSaveable(key) { mutableStateOf("") }
    var detail by remember(key) { mutableStateOf<TableRow?>(null) }
    val searchable = key != KEY_LOCATION
    val listState = rememberLazyListState()
    val horizontal = rememberScrollState()

    LaunchedEffect(key, query, retry) {
        if (query.isNotEmpty()) delay(300)
        loading = true
        error = null
        endReached = false
        rows = emptyList()
        try {
            val first = loadPage(dao, key, query.trim(), 0)
            rows = first
            endReached = first.size < PAGE_SIZE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= rows.size - 10
        }
    }
    LaunchedEffect(nearEnd, rows.size, endReached) {
        if (nearEnd && rows.isNotEmpty() && !endReached && !loading && !loadingMore && error == null) {
            loadingMore = true
            try {
                val next = loadPage(dao, key, query.trim(), rows.size)
                rows = rows + next
                endReached = next.size < PAGE_SIZE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.javaClass.simpleName
            } finally {
                loadingMore = false
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text(
                label,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (searchable) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                label = { Text("Search in $label") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
        }
        when {
            error != null -> ErrorBox("Couldn't load rows ($error).") { error = null; retry++ }
            loading -> CenterBox { CircularProgressIndicator() }
            rows.isEmpty() -> CenterBox {
                Text(if (query.isEmpty()) "No rows." else "No rows match your search.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> Box(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
                LazyColumn(state = listState, modifier = Modifier.width(TABLE_WIDTH).fillMaxSize()) {
                    stickyHeader {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                            TableLine("Date", "From / title", "Preview", bold = true)
                        }
                    }
                    items(rows, key = { it.key }) { r ->
                        Column(Modifier.clickable { detail = r }) {
                            TableLine(stamp(r.time), r.who, r.preview, bold = false)
                            Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                        }
                    }
                    if (loadingMore) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }
    }

    detail?.let { r ->
        AlertDialog(
            onDismissRequest = { detail = null },
            confirmButton = { TextButton(onClick = { detail = null }) { Text("Close") } },
            title = { Text(r.who, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                SecureDialogWindow()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stamp(r.time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text(r.full)
                }
            }
        )
    }
}

private val TABLE_WIDTH = 760.dp

@Composable
private fun TableLine(date: String, who: String, preview: String, bold: Boolean) {
    val weight = if (bold) FontWeight.SemiBold else FontWeight.Normal
    Row(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.Top) {
        Text(date, Modifier.width(140.dp), fontWeight = weight, fontSize = 13.sp, maxLines = 1)
        Text(who, Modifier.width(180.dp).padding(end = 8.dp), fontWeight = weight, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(preview, Modifier.width(420.dp), fontWeight = weight, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CenterBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun ErrorBox(message: String, onRetry: () -> Unit) {
    CenterBox {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}
