package ai.alal.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.TaskSummarizer
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.ui.theme.success
import ai.alal.app.ui.theme.warning
import ai.alal.app.viewmodel.AgentTaskViewModel

/**
 * Agent Tasks: give the on-device model a goal and watch it work step by step.
 * Shown as a full-screen dialog like the settings hub (the app has no NavHost).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentTaskScreen(
    onClose: () -> Unit,
    /** A run to show at once, e.g. from a scheduled task's notification. */
    openTaskId: Long? = null,
    /** A pane to show at once, e.g. "memory" from a search result. */
    openPane: String? = null,
    vm: AgentTaskViewModel = viewModel()
) {
    val state by vm.state.collectAsState()
    val history by vm.history.collectAsState()
    var goal by rememberSaveable { mutableStateOf("") }
    var redirect by rememberSaveable { mutableStateOf("") }
    /** Which part of the dialog is showing: main, history, workspace, schedules, skills or memory. */
    var pane by rememberSaveable { mutableStateOf(openPane ?: "main") }
    var menuOpen by remember { mutableStateOf(false) }
    var scheduleDraft by remember { mutableStateOf<AgentScheduleEntity?>(null) }
    val back: () -> Unit = { if (pane != "main") pane = "main" else onClose() }

    LaunchedEffect(openTaskId) {
        if (openTaskId != null && openTaskId > 0) vm.openById(openTaskId)
    }
    var editing by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.steps.size) {
        if (state.steps.isNotEmpty()) listState.animateScrollToItem(state.steps.size - 1)
    }

    editing?.let { draft ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit plan") },
            text = {
                OutlinedTextField(value = draft, onValueChange = { editing = it }, modifier = Modifier.fillMaxWidth(), minLines = 4)
            },
            confirmButton = {
                TextButton(onClick = { vm.decide(ApprovalDecision.Edit(draft)); editing = null }) { Text("Use this plan") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }

    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().imePadding().padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text(
                        when (pane) {
                            "history" -> "Past tasks"
                            "workspace" -> "Workspace"
                            "schedules" -> "Schedules"
                            "skills" -> "Skills"
                            "plugins" -> "Plugins"
                            "memory" -> "Memory"
                            "computer" -> "Computer use"
                            "image" -> "Image"
                            else -> "Agent Tasks"
                        },
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f)
                    )
                    if (pane == "main") {
                        IconButton(onClick = { pane = "history" }) { Icon(Icons.Filled.List, contentDescription = "Past tasks") }
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More: workspace, schedules, skills, plugins, memory, computer use, image") }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Workspace") }, onClick = { menuOpen = false; pane = "workspace" },
                                    leadingIcon = { Icon(Icons.Filled.Folder, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Schedules") }, onClick = { menuOpen = false; pane = "schedules" },
                                    leadingIcon = { Icon(Icons.Filled.Schedule, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Skills") }, onClick = { menuOpen = false; pane = "skills" },
                                    leadingIcon = { Icon(Icons.Filled.Extension, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Plugins") }, onClick = { menuOpen = false; pane = "plugins" },
                                    leadingIcon = { Icon(Icons.Filled.Extension, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Memory") }, onClick = { menuOpen = false; pane = "memory" },
                                    leadingIcon = { Icon(Icons.Filled.Psychology, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Computer use") }, onClick = { menuOpen = false; pane = "computer" },
                                    leadingIcon = { Icon(Icons.Filled.TouchApp, contentDescription = null) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Image") }, onClick = { menuOpen = false; pane = "image" },
                                    leadingIcon = { Icon(Icons.Filled.Image, contentDescription = null) }
                                )
                            }
                        }
                    }
                }

                if (pane == "schedules") {
                    SchedulesPane(
                        vm, scheduleDraft, onDraft = { scheduleDraft = it },
                        onOpenRun = { vm.openById(it); pane = "main" },
                        modifier = Modifier.weight(1f)
                    )
                    return@Column
                }

                if (pane == "image") {
                    ImagePane(vm, Modifier.weight(1f))
                    return@Column
                }

                if (pane == "computer") {
                    ComputerUsePane(vm, Modifier.weight(1f))
                    return@Column
                }

                if (pane == "memory") {
                    MemoryPane(vm, Modifier.weight(1f))
                    return@Column
                }

                if (pane == "plugins") {
                    PluginsPane(Modifier.weight(1f))
                    return@Column
                }

                if (pane == "skills") {
                    SkillsPane(
                        vm,
                        onUse = { skill, template ->
                            vm.pinSkill(skill)
                            if (template != null) goal = template
                            pane = "main"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    return@Column
                }

                if (pane == "workspace") {
                    WorkspacePane(vm, Modifier.weight(1f))
                    return@Column
                }

                if (pane == "history") {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(history, key = { it.id }) { task ->
                            Card(onClick = { vm.open(task); pane = "main" }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(task.goal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            task.status.lowercase().replace('_', ' '),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { vm.delete(task) }, enabled = !state.running) {
                                        Icon(Icons.Filled.Delete, contentDescription = "Delete task")
                                    }
                                }
                            }
                        }
                    }
                    return@Column
                }

                if (!state.running) {
                    OutlinedTextField(
                        value = goal, onValueChange = { goal = it },
                        label = { Text("Goal") }, modifier = Modifier.fillMaxWidth(), maxLines = 4
                    )
                    state.pinnedSkill?.let { skill ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Skill: $skill", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            TextButton(onClick = { vm.pinSkill(null) }) { Text("Let the agent choose") }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Switch(checked = state.approvalMode, onCheckedChange = vm::setApprovalMode)
                        Spacer(Modifier.width(8.dp))
                        Text("Approve plan first", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { vm.setMaxSteps(state.maxSteps - 1) }, enabled = state.maxSteps > 1) { Text("−") }
                        Text("${state.maxSteps} steps", style = MaterialTheme.typography.bodyMedium)
                        TextButton(
                            onClick = { vm.setMaxSteps(state.maxSteps + 1) },
                            enabled = state.maxSteps < AgentConfig.HARD_STEP_CAP
                        ) { Text("+") }
                    }
                    Button(
                        onClick = { vm.start(goal) }, enabled = goal.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Run task") }
                    OutlinedButton(
                        onClick = { scheduleDraft = newScheduleDraft(goal.trim()); pane = "schedules" },
                        enabled = goal.isNotBlank(), modifier = Modifier.fillMaxWidth()
                    ) { Text("Schedule this task") }
                } else {
                    Text(state.goal, maxLines = 3, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                }

                state.outcome?.let {
                    Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                }

                if (state.steps.isNotEmpty()) {
                    TaskSummaryCard(state.steps, finished = !state.running, vm = vm)
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.steps, key = { it.index }) { step -> StepCard(step) }
                    if (state.running && state.pending == null) {
                        item(key = "working") {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("Working…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                state.pending?.let { p ->
                    Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                if (p.kind == AgentStepKind.PLAN) "Approve this plan?"
                                else "Allow ${p.toolName} (${(p.risk ?: ToolRisk.WRITE).name.lowercase()})?",
                                fontWeight = FontWeight.SemiBold
                            )
                            p.preview?.let { ActionPreview(it, Modifier.padding(top = 8.dp)) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                Button(onClick = { vm.decide(ApprovalDecision.Approve) }) { Text("Approve") }
                                if (p.kind == AgentStepKind.PLAN) {
                                    OutlinedButton(onClick = { editing = p.summary }) { Text("Edit") }
                                }
                                OutlinedButton(onClick = { vm.decide(ApprovalDecision.Reject) }) { Text("Reject") }
                            }
                        }
                    }
                }

                if (state.running) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                        OutlinedTextField(
                            value = redirect, onValueChange = { redirect = it },
                            placeholder = { Text("Redirect the agent…") },
                            modifier = Modifier.weight(1f), maxLines = 3
                        )
                        IconButton(onClick = { vm.redirect(redirect); redirect = "" }, enabled = redirect.isNotBlank()) {
                            Icon(Icons.Filled.Send, contentDescription = "Send redirect")
                        }
                        TextButton(onClick = vm::stop) { Text("Stop", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

/** Collapsible summary of the task so far: plan progress, sources read and files created (tap to open). */
@Composable
private fun TaskSummaryCard(steps: List<AgentStep>, finished: Boolean, vm: AgentTaskViewModel) {
    val summary = remember(steps, finished) { TaskSummarizer.from(steps, finished) }
    if (summary.isEmpty) return
    val notice by vm.summaryNotice.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        append("Summary")
                        if (summary.plan.isNotEmpty()) append(" · plan ${summary.plan.count { it.done }}/${summary.plan.size}")
                        if (summary.sources.isNotEmpty()) append(" · ${summary.sources.size} read")
                        if (summary.artifacts.isNotEmpty()) append(" · ${summary.artifacts.size} created")
                    },
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") }
            }
            if (open) {
                Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                    if (summary.plan.isNotEmpty()) {
                        Text("Plan", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        summary.plan.forEach { item ->
                            Text(
                                (if (item.done) "✓ " else "○ ") + item.text, style = MaterialTheme.typography.bodySmall,
                                color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (summary.sources.isNotEmpty()) {
                        Text("Read", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                        summary.sources.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    if (summary.artifacts.isNotEmpty()) {
                        Text("Created or changed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                        summary.artifacts.forEach { path ->
                            TextButton(onClick = { vm.openArtifact(path) }) { Text("Open $path", maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepCard(step: AgentStep) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (step.kind) {
                        AgentStepKind.PLAN -> "Plan"
                        AgentStepKind.TOOL -> "Tool · ${step.toolName.orEmpty()}"
                        AgentStepKind.USER -> "You"
                        AgentStepKind.FINAL -> "Answer"
                        AgentStepKind.ERROR -> "Error"
                        AgentStepKind.SUBTASK -> "Sub-task"
                    },
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                )
                Text(
                    step.status.name.lowercase().replace('_', ' '),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (step.status) {
                        AgentStepStatus.FAILED, AgentStepStatus.REJECTED -> MaterialTheme.colorScheme.error
                        AgentStepStatus.DONE -> MaterialTheme.colorScheme.success
                        AgentStepStatus.AWAITING_APPROVAL -> MaterialTheme.colorScheme.warning
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (step.summary.isNotBlank()) {
                Text(step.summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
            step.argsJson?.let {
                Text(
                    it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                    maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)
                )
            }
            step.resultSnippet?.let {
                Box(Modifier.padding(top = 4.dp)) {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall, maxLines = 8, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
