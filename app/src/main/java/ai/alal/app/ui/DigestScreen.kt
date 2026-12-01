@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)

package ai.alal.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.style.TextOverflow
import ai.alal.app.viewmodel.SummaryFilter
import ai.alal.app.viewmodel.SummaryInfo
import ai.alal.app.viewmodel.SummaryKind
import ai.alal.app.viewmodel.SummarySort
import ai.alal.app.viewmodel.applySummaryQuery
import ai.alal.app.viewmodel.summaryPreview
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import ai.alal.app.data.DigestEntity
import ai.alal.app.data.PersonalSource
import ai.alal.app.data.TodoEntity
import ai.alal.app.personal.HealthCollector
import androidx.health.connect.client.PermissionController
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.PersonalViewModel
import ai.alal.app.viewmodel.SourceState
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.material3.Material3RichText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Summaries & To-dos tab: digests and tasks drafted from the user's phone activity. */
@Composable
fun DigestScreen(viewModel: PersonalViewModel, showSettings: Boolean, onOpenSettings: () -> Unit) {
    val sources by viewModel.sources.collectAsState()
    val message by viewModel.message.collectAsState()

    // Permissions and system toggles are granted in other screens; re-read on return.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); viewModel.consumeMessage() }
    }

    Box(Modifier.fillMaxSize()) {
        if (showSettings) SummarySettingsScreen(viewModel, sources)
        else SummariesPage(viewModel, sources, onOpenSettings = onOpenSettings)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

internal fun SourceState.anyOn(): Boolean =
    sms || calls || notifications || (files && folders.isNotEmpty()) || allFiles || (email && emailAccounts.isNotEmpty()) || usage || calendar || health || location || screen

@Composable
private fun SummariesPage(viewModel: PersonalViewModel, sources: SourceState, onOpenSettings: () -> Unit) {
    val todos by viewModel.todos.collectAsState()
    val digests by viewModel.digests.collectAsState()
    val pending by viewModel.pendingCount.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val routine by viewModel.routine.collectAsState()
    val info by viewModel.summaryInfo.collectAsState()
    val busy by viewModel.summaryBusy.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SummaryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(SummarySort.NEWEST) }
    val titleOf: (DigestEntity) -> String = { displayTitle(it) }
    val visible = remember(digests, info, query, filter, sort) {
        applySummaryQuery(digests, info, query, filter, sort, titleOf)
    }
    val pinnedList = remember(visible) { visible.filter { it.pinned } }
    val restList = remember(visible) { visible.filter { !it.pinned } }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var renaming by remember { mutableStateOf<DigestEntity?>(null) }
    var deleting by remember { mutableStateOf<DigestEntity?>(null) }
    var showParentsOf by remember { mutableStateOf<DigestEntity?>(null) }
    var showRunPrompt by remember { mutableStateOf(false) }
    val savedPrompts by viewModel.promptPresets.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    if (showRunPrompt && selected.isNotEmpty()) {
        RunPromptDialog(
            count = selected.size,
            saved = savedPrompts,
            onRun = { spec ->
                viewModel.runPrompt(selected, spec)
                showRunPrompt = false; selecting = false; selected = emptySet()
            },
            onSave = viewModel::savePromptPreset,
            onDismiss = { showRunPrompt = false }
        )
    }

    renaming?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.title.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename summary") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(80) }, singleLine = true,
                    label = { Text("Name") }, placeholder = { Text(formatStamp(target.createdAt)) }
                )
            },
            confirmButton = { TextButton(onClick = { viewModel.renameDigest(target, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
    }
    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${displayTitle(target)}\"?") },
            text = { Text("Only this summary is deleted. Summaries it was combined from, or combined from it, are kept.") },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteDigest(target); selected = selected - target.id; deleting = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
    showParentsOf?.let { child ->
        var parents by remember(child.id) { mutableStateOf<List<DigestEntity>?>(null) }
        LaunchedEffect(child.id) { parents = viewModel.parentsOf(child.id) }
        AlertDialog(
            onDismissRequest = { showParentsOf = null },
            title = { Text("Generated from") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val list = parents
                    if (list == null) CircularProgressIndicator(Modifier.size(20.dp))
                    else if (list.isEmpty()) Text("The source summaries were deleted.")
                    else list.forEach { p ->
                        TextButton(onClick = {
                            showParentsOf = null
                            // Show everything so the parent is guaranteed to be in the list, then scroll to it.
                            query = ""; filter = SummaryFilter.ALL
                            val all = applySummaryQuery(digests, info, "", SummaryFilter.ALL, sort, titleOf)
                            val pins = all.filter { it.pinned }
                            val ordered = pins + all.filter { !it.pinned }
                            val index = ordered.indexOfFirst { it.id == p.id }
                            // Rows above the cards: control card, [turn-on hint], routine card, to-do header, to-dos, list header.
                            val above = 1 + (if (!sources.anyOn()) 1 else 0) + 1 + 1 + maxOf(1, todos.size) + 1
                            val sectionRows = if (pins.isNotEmpty()) (if (index < pins.size) 1 else 2) else 0
                            if (index >= 0) scope.launch { listState.animateScrollToItem(above + sectionRows + index) }
                        }) { Text(displayTitle(p), maxLines = 1) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showParentsOf = null }) { Text("Close") } }
        )
    }

    Column(Modifier.fillMaxSize()) {
    if (selecting) {
        SelectionBar(
            count = selected.size,
            busy = busy,
            onClose = { selecting = false; selected = emptySet() },
            onRunPrompt = { showRunPrompt = true }
        )
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ControlCard(
                sources = sources,
                pending = pending,
                progress = progress,
                onSummarize = viewModel::summarizeNow,
                enabled = sources.anyOn()
            )
        }
        if (!sources.anyOn()) {
            item {
                TextButton(onClick = onOpenSettings) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Turn on a data source in Summary settings")
                }
            }
        }

        item { RoutineCard(routine?.describe()) }

        item {
            SectionHeader("To-dos", Icons.Outlined.Checklist) {
                if (todos.any { it.done }) {
                    TextButton(onClick = { viewModel.clearDoneTodos() }) { Text("Clear done") }
                }
            }
        }
        if (todos.isEmpty()) {
            item { EmptyLine("No to-dos yet. They're drafted from your activity when you summarize, or added from chat.") }
        } else {
            items(todos, key = { "todo-${it.id}" }) { todo ->
                TodoRow(todo, onToggle = { viewModel.setTodoDone(todo, it) }, onDelete = { viewModel.deleteTodo(todo) })
            }
        }

        // ── The summaries list: its own area, separate from the header cards above ──
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Divider(color = Color.Gray.copy(alpha = 0.2f))
                SectionHeader("Summaries", Icons.Outlined.AutoAwesome) {
                    if (busy) {
                        TextButton(onClick = viewModel::cancelSummaryTask) { Text("Cancel") }
                    } else if (digests.isNotEmpty() && !selecting) {
                        TextButton(onClick = { selecting = true; selected = emptySet() }) {
                            Icon(Icons.Outlined.Checklist, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Select")
                        }
                    }
                }
                if (digests.isNotEmpty()) {
                    SummaryControls(
                        query = query, onQuery = { query = it },
                        filter = filter, onFilter = { filter = it },
                        sort = sort, onSort = { sort = it }
                    )
                }
            }
        }
        if (digests.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Outlined.AutoAwesome,
                    title = "No summaries yet",
                    body = if (sources.anyOn()) "Summarize your recent activity to create your first summary."
                    else "Turn on a data source, then summarize to create your first summary.",
                    actionLabel = if (sources.anyOn()) "Summarize now" else "Open Summary settings",
                    onAction = if (sources.anyOn()) viewModel::summarizeNow else onOpenSettings
                )
            }
        } else if (visible.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Outlined.SearchOff,
                    title = "No matching summaries",
                    body = "Nothing matches your search or filter.",
                    actionLabel = "Clear search and filters",
                    onAction = { query = ""; filter = SummaryFilter.ALL }
                )
            }
        } else {
            val card: @Composable (DigestEntity) -> Unit = { digest ->
                val details = info[digest.id]
                DigestCard(
                    digest = digest,
                    info = details,
                    parentTitle = details?.parentId?.let { id -> digests.firstOrNull { it.id == id }?.let(::displayTitle) },
                    selecting = selecting,
                    selected = digest.id in selected,
                    busy = busy,
                    onToggleSelect = { selected = if (digest.id in selected) selected - digest.id else selected + digest.id },
                    onSelect = { selecting = true; selected = setOf(digest.id) },
                    onCopy = { viewModel.copyDigest(digest) },
                    onRename = { renaming = digest },
                    onPin = { viewModel.setDigestPinned(digest, !digest.pinned) },
                    onRegenerate = { viewModel.regenerateDigest(digest) },
                    onDelete = { deleting = digest },
                    onOpenParents = { showParentsOf = digest }
                )
            }
            if (pinnedList.isNotEmpty()) item(key = "pinned-header") { GroupLabel("Pinned") }
            items(pinnedList, key = { "digest-${it.id}" }) { card(it) }
            if (pinnedList.isNotEmpty() && restList.isNotEmpty()) item(key = "others-header") { GroupLabel("Other summaries") }
            items(restList, key = { "digest-${it.id}" }) { card(it) }
        }
    }
    }
}

/** Contextual top bar shown in Select mode: count, close, and the run-prompt action. */
@Composable
private fun SelectionBar(count: Int, busy: Boolean, onClose: () -> Unit, onRunPrompt: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Exit select mode") }
            Text(
                if (count == 0) "Select summaries" else "$count selected",
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
            )
            Button(onClick = onRunPrompt, enabled = count > 0 && !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (count > 0) "Run prompt on $count" else "Run prompt")
            }
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** Search field, filter chips and sort menu. */
@Composable
private fun SummaryControls(
    query: String, onQuery: (String) -> Unit,
    filter: SummaryFilter, onFilter: (SummaryFilter) -> Unit,
    sort: SummarySort, onSort: (SummarySort) -> Unit
) {
    var sortMenu by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { onQuery(it.take(100)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text("Search summaries") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
                }
            }
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryFilter.values().forEach { f ->
                    FilterChip(selected = filter == f, onClick = { onFilter(f) }, label = { Text(f.label) })
                }
            }
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.Outlined.Sort, contentDescription = "Sort summaries, currently ${sort.label}")
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SummarySort.values().forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            leadingIcon = { if (s == sort) Icon(Icons.Outlined.Check, contentDescription = "Selected") },
                            onClick = { sortMenu = false; onSort(s) }
                        )
                    }
                }
            }
        }
    }
}

/** Empty / no-results state with one clear action. */
@Composable
private fun EmptyState(icon: ImageVector, title: String, body: String, actionLabel: String, onAction: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(40.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
        FilledTonalButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(actionLabel) }
    }
}

@Composable
private fun RoutineCard(text: String?) {
    OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, contentDescription = null, tint = AlalBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Your routine", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            if (text == null) {
                Text(
                    "Turn on App usage (and Location for places) in Summary settings, and Alal will learn your daily routine.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            } else {
                Material3RichText {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp)) {
                        Markdown(content = text.lines().drop(1).joinToString("\n"))
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.dataAccessItems(viewModel: PersonalViewModel, sources: SourceState, counts: Map<String, Int>) {
    item { SourcesCard(sources, counts, viewModel) }
    item { EmailAndImportCard(viewModel, sources) }
    item { NetworkPrivacyCard() }
}

@Composable
private fun ControlCard(
    sources: SourceState,
    pending: Int,
    progress: String?,
    onSummarize: () -> Unit,
    enabled: Boolean
) {
    OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onSummarize,
                    enabled = enabled && progress == null,
                    colors = ButtonDefaults.buttonColors(containerColor = AlalBlue)
                ) {
                    if (progress != null) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Summarize now")
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    progress ?: buildString {
                        append(if (pending == 1) "1 new item" else "$pending new items")
                        if (sources.lastRunAt > 0) append(" · last run ${formatStamp(sources.lastRunAt)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
            }
        }
    }
}

@Composable
private fun SourcesCard(sources: SourceState, counts: Map<String, Int>, viewModel: PersonalViewModel) {
    val context = LocalContext.current
    fun open(action: String, withPackage: Boolean = false) {
        val intent = Intent(action)
        if (withPackage) intent.data = Uri.parse("package:${context.packageName}")
        try { context.startActivity(intent) } catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.setSms(it[Manifest.permission.READ_SMS] == true)
    }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.setCalls(it[Manifest.permission.READ_CALL_LOG] == true)
    }
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.setCalendar(it)
    }
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.setContacts(it)
    }
    val healthPermission = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract()
    ) { granted -> viewModel.setHealth(granted.isNotEmpty()) }
    val backgroundLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh()
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val ok = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.setLocation(ok)
        // "All the time" must be asked separately, after foreground access (Android 11+).
        if (ok && Build.VERSION.SDK_INT >= 29) backgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::addFolder)
    }

    OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
        Column(Modifier.padding(vertical = 8.dp)) {
            GroupLabel("Messages & calls")
            SourceRow(Icons.Outlined.Sms, "Text messages", countLabel(counts[PersonalSource.SMS.name]), sources.sms) { on ->
                if (on) smsPermission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS))
                else viewModel.setSms(false)
            }
            SourceRow(Icons.Outlined.Call, "Call log", countLabel(counts[PersonalSource.CALL.name]), sources.calls) { on ->
                if (on) callPermission.launch(arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS))
                else viewModel.setCalls(false)
            }
            SourceRow(
                Icons.Outlined.Notifications, "App notifications",
                if (sources.notifications && !sources.notificationAccess) "Tap to grant notification access"
                else "WhatsApp, Telegram, email and more · " + countLabel(counts[PersonalSource.NOTIFICATION.name]),
                sources.notifications && sources.notificationAccess,
                onClick = if (sources.notifications && !sources.notificationAccess) {
                    { open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
                } else null
            ) { on ->
                viewModel.setNotifications(on)
                if (on && !sources.notificationAccess) open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
            SourceRow(Icons.Outlined.Contacts, "Contacts", "Names, numbers and emails for chat and messages", sources.contacts) { on ->
                if (on) contactsPermission.launch(Manifest.permission.READ_CONTACTS) else viewModel.setContacts(false)
            }

            GroupLabel("Your day")
            SourceRow(
                Icons.Outlined.QueryStats, "App usage & routine",
                if (sources.usage && !sources.usageAccess) "Tap to grant Usage access"
                else "Screen time per app, wake and sleep times · " + countLabel(counts[PersonalSource.USAGE.name]),
                sources.usage && sources.usageAccess,
                onClick = if (sources.usage && !sources.usageAccess) {
                    { open(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
                } else null
            ) { on ->
                viewModel.setUsage(on)
                if (on && !sources.usageAccess) open(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            }
            SourceRow(Icons.Outlined.Event, "Calendar", "Upcoming events · " + countLabel(counts[PersonalSource.CALENDAR.name]), sources.calendar) { on ->
                if (on) calendarPermission.launch(Manifest.permission.READ_CALENDAR) else viewModel.setCalendar(false)
            }
            SourceRow(
                Icons.Outlined.FavoriteBorder, "Health",
                when {
                    !sources.healthAvailable -> "Needs the Health Connect app"
                    sources.health && !sources.healthGranted -> "Tap to grant Health Connect access"
                    else -> "Steps, sleep, heart rate, workouts · " + countLabel(counts[PersonalSource.HEALTH.name])
                },
                sources.health && sources.healthGranted,
                onClick = if (!sources.healthAvailable) {
                    {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
                        } catch (_: Exception) { }
                    }
                } else null
            ) { on ->
                if (!on) viewModel.setHealth(false)
                else if (sources.healthAvailable) healthPermission.launch(HealthCollector.PERMISSIONS)
            }
            SourceRow(
                Icons.Outlined.Place, "Location",
                when {
                    sources.location && !sources.backgroundLocation -> "Tap to allow \"All the time\" so places are tracked"
                    else -> "Places & visits from now on, never uploaded · " + countLabel(counts[PersonalSource.LOCATION.name])
                },
                sources.location,
                onClick = if (sources.location && !sources.backgroundLocation) {
                    { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, withPackage = true) }
                } else null
            ) { on ->
                if (on) locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else viewModel.setLocation(false)
            }

            GroupLabel("Files & screen")
            val allFilesPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                viewModel.setAllFiles(it)
            }
            SourceRow(
                Icons.Outlined.SdStorage, "All files on phone",
                if (sources.allFiles && !sources.allFilesAccess) "Tap to grant \"All files access\""
                else "PDF, Word and text files in all folders · " + countLabel(counts[PersonalSource.FILE.name]),
                sources.allFiles && sources.allFilesAccess,
                onClick = if (sources.allFiles && !sources.allFilesAccess) {
                    { open(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, withPackage = true) }
                } else null
            ) { on ->
                when {
                    !on -> viewModel.setAllFiles(false)
                    Build.VERSION.SDK_INT >= 30 -> {
                        viewModel.setAllFiles(true)
                        if (!sources.allFilesAccess) open(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, withPackage = true)
                    }
                    else -> allFilesPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
            SourceRow(
                Icons.Outlined.Folder, "Specific folders",
                if (sources.folders.isEmpty()) "Pick a folder such as Downloads" else countLabel(counts[PersonalSource.FILE.name]),
                sources.files && sources.folders.isNotEmpty()
            ) { on ->
                if (on && sources.folders.isEmpty()) folderPicker.launch(null) else viewModel.setFiles(on)
            }
            sources.folders.forEach { folder ->
                Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(folderName(folder), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { viewModel.removeFolder(folder) }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Stop watching folder", modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (sources.folders.isNotEmpty()) {
                TextButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.padding(start = 48.dp)) {
                    Text("Add another folder")
                }
            }
            SourceRow(
                Icons.Outlined.Visibility, "Screen reader",
                if (sources.screen && !sources.screenAccess) "Tap to switch on Alal in Accessibility settings"
                else "Reads text shown in any app · " + countLabel(counts[PersonalSource.SCREEN.name]),
                sources.screen && sources.screenAccess,
                onClick = if (sources.screen && !sources.screenAccess) {
                    { open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
                } else null
            ) { on ->
                viewModel.setScreen(on)
                if (on && !sources.screenAccess) open(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            if (sources.screen && !sources.screenAccess && Build.VERSION.SDK_INT >= 33) {
                Text(
                    "If Alal is greyed out in Accessibility: open App info → ⋮ menu → Allow restricted settings, then try again.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray,
                    modifier = Modifier.padding(horizontal = 56.dp)
                )
                TextButton(onClick = { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, withPackage = true) }, modifier = Modifier.padding(start = 48.dp)) {
                    Text("Open App info")
                }
            }

            Text(
                "Android keeps other apps' own data (e.g. WhatsApp history) private. Notifications are collected from the moment access is granted; the screen reader captures what you view.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = AlalBlue,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp)
    )
}

@Composable
internal fun WriteAccessSection(viewModel: PersonalViewModel, sources: SourceState) {
    val w = sources.write
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        viewModel.setWrite { it.writeCalendar = r.values.all { granted -> granted } }
    }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        viewModel.setWrite { it.writeSms = r[Manifest.permission.SEND_SMS] == true }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        run {
            Text(
                "Choose what Alal may do for you from chat. Every action appears as a card you must Confirm — nothing happens on its own.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )
        }
        run {
            OutlinedCard(shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Color.Gray.copy(alpha = 0.15f))) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    GroupLabel("Phone")
                    SourceRow(Icons.Outlined.Alarm, "Alarms & timers", "Set alarms and timers in your Clock app", w.alarms) { on ->
                        viewModel.setWrite { it.writeAlarms = on }
                    }
                    SourceRow(Icons.Outlined.Event, "Calendar", "Add reminders and events", w.calendar) { on ->
                        if (on) calendarPermission.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                        else viewModel.setWrite { it.writeCalendar = false }
                    }
                    SourceRow(Icons.Outlined.Checklist, "To-dos", "Add items to your To-dos list", w.todos) { on ->
                        viewModel.setWrite { it.writeTodos = on }
                    }
                    GroupLabel("Messages on your behalf")
                    SourceRow(Icons.Outlined.Sms, "Send text messages", "Sent from your SIM after you confirm", w.sms) { on ->
                        if (on) smsPermission.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS))
                        else viewModel.setWrite { it.writeSms = false }
                    }
                    SourceRow(Icons.Outlined.Email, "Emails", "Opens a ready-to-send draft in your mail app", w.email) { on ->
                        viewModel.setWrite { it.writeEmail = on }
                    }
                    SourceRow(Icons.Outlined.Chat, "WhatsApp, Telegram, Signal", "Opens the chat with your message filled in", w.appMessages) { on ->
                        viewModel.setWrite { it.writeAppMessages = on }
                    }
                }
            }
        }
        run {
            Text(
                "Android doesn't let any app send email or WhatsApp messages silently from your accounts, so those open as drafts and you press send. Text messages are the only thing Alal can send directly. Phone settings stay read-only.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray
            )
        }
        if (!sources.contacts) {
            run {
                Text(
                    "Tip: turn on Contacts in Sources so you can say “text Mom” instead of typing numbers.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlalBlue
                )
            }
        }
    }
}

@Composable
private fun SourceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onClick: (() -> Unit)? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.Gray) },
        leadingContent = { Icon(icon, contentDescription = null, tint = AlalBlue) },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedTrackColor = AlalBlue)
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    )
}

@Composable
private fun SectionHeader(title: String, icon: ImageVector, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = AlalBlue, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
private fun EmptyLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Color.Gray, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun TodoRow(todo: TodoEntity, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    val overdue = !todo.done && todo.dueAt != null && todo.dueAt < System.currentTimeMillis()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = todo.done,
            onCheckedChange = onToggle,
            colors = CheckboxDefaults.colors(checkedColor = AlalBlue)
        )
        Column(Modifier.weight(1f)) {
            Text(
                todo.text,
                textDecoration = if (todo.done) TextDecoration.LineThrough else null,
                color = if (todo.done) Color.Gray else MaterialTheme.colorScheme.onBackground
            )
            val meta = listOfNotNull(
                todo.dueAt?.let { "Due ${formatStamp(it)}" },
                todo.origin?.let { "from $it" }
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overdue) MaterialTheme.colorScheme.error else Color.Gray
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Outlined.Delete, contentDescription = "Delete to-do", tint = Color.Gray, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DigestCard(
    digest: DigestEntity,
    info: SummaryInfo?,
    parentTitle: String?,
    selecting: Boolean,
    selected: Boolean,
    busy: Boolean,
    onToggleSelect: () -> Unit,
    onSelect: () -> Unit,
    onCopy: () -> Unit,
    onRename: () -> Unit,
    onPin: () -> Unit,
    onRegenerate: () -> Unit,
    onDelete: () -> Unit,
    onOpenParents: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(digest.id) { mutableStateOf(false) }
    val title = displayTitle(digest)
    val parentCount = info?.parentCount ?: 0
    val badge = when (info?.kind ?: SummaryKind.ORIGINAL) {
        SummaryKind.ORIGINAL -> "Original"
        SummaryKind.JOINT -> "Joint · from $parentCount"
        SummaryKind.BRANCH -> "Branch · of ${parentTitle ?: "deleted summary"}"
    }
    val relative = remember(digest.createdAt) {
        android.text.format.DateUtils.getRelativeTimeSpanString(
            digest.createdAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS
        ).toString()
    }
    OutlinedCard(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) AlalBlue else Color.Gray.copy(alpha = 0.15f)),
        modifier = Modifier.combinedClickable(
            onClickLabel = if (selecting) "Toggle selection" else if (expanded) "Collapse summary" else "Expand summary",
            onLongClickLabel = "Show actions",
            onClick = { if (selecting) onToggleSelect() else expanded = !expanded },
            onLongClick = { if (!selecting) menu = true }
        )
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                        modifier = Modifier.semantics { contentDescription = "Select summary $title" },
                        colors = CheckboxDefaults.colors(checkedColor = AlalBlue)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (digest.pinned) {
                            Icon(Icons.Outlined.PushPin, contentDescription = "Pinned", tint = AlalBlue, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Text(relative, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More actions for $title", tint = Color.Gray, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Select") }, leadingIcon = { Icon(Icons.Outlined.Checklist, null) },
                            onClick = { menu = false; onSelect() }
                        )
                        DropdownMenuItem(
                            text = { Text("Copy") }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                            onClick = { menu = false; onCopy() }
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                            onClick = { menu = false; onRename() }
                        )
                        DropdownMenuItem(
                            text = { Text(if (digest.pinned) "Unpin" else "Pin") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                            onClick = { menu = false; onPin() }
                        )
                        DropdownMenuItem(
                            text = { Text("Regenerate") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                            enabled = !busy, onClick = { menu = false; onRegenerate() }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            onClick = { menu = false; onDelete() }
                        )
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.padding(top = 4.dp)
            ) {
                Text(
                    badge, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            if (expanded) {
                if (parentCount > 0) {
                    TextButton(onClick = onOpenParents, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(0.dp)) {
                        Text(
                            "Show sources ($parentCount ${if (parentCount == 1) "summary" else "summaries"})",
                            style = MaterialTheme.typography.labelMedium, color = AlalBlue
                        )
                    }
                }
                Material3RichText(Modifier.padding(end = 12.dp, top = 4.dp)) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp)) {
                        Markdown(content = digest.summary)
                    }
                }
            } else {
                Text(
                    summaryPreview(digest.summary), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 12.dp, top = 6.dp)
                )
            }
        }
    }
}

private fun countLabel(count: Int?): String =
    if (count == null || count == 0) "Nothing collected yet" else "$count collected"

private fun folderName(treeUri: String): String = try {
    DocumentsContract.getTreeDocumentId(Uri.parse(treeUri)).substringAfter(':').ifBlank { "Internal storage" }
} catch (_: Exception) {
    treeUri
}

private fun displayTitle(d: DigestEntity): String = d.title?.takeIf { it.isNotBlank() } ?: formatStamp(d.createdAt)

private fun formatStamp(at: Long): String = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(at))
