package ai.alal.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alal.app.agent.ScheduleKind
import ai.alal.app.agent.ScheduleMath
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.data.AgentTaskEntity
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemoryLimits
import ai.alal.app.mcp.TaskSummarizer
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.agent.AgentCenter
import ai.alal.desktop.agent.AppChoice
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.desktop.agent.AgentState
import ai.alal.desktop.agent.DesktopWorkspaceFs
import ai.alal.desktop.agent.spec
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

enum class AgentSection(val label: String) { Tasks("Tasks"), Schedules("Schedules"), Memory("Memory"), Skills("Skills"), Tools("Tools") }

/** What is typed and chosen on the Agent screen. Kept outside it so the screen check can set it. */
class AgentUi {
    /** Index of the waiting step whose plan or arguments the person is editing, or null. */
    var editingStep by mutableStateOf<Int?>(null)
    var section by mutableStateOf(AgentSection.Tasks)
    var goal by mutableStateOf("")
    var redirect by mutableStateOf("")
    var deletingTask by mutableStateOf<AgentTaskEntity?>(null)

    /** The running task was said aloud, so its result is read aloud. */
    var spokenTask by mutableStateOf(false)
    var voiceNotice by mutableStateOf<String?>(null)
    var appFilter by mutableStateOf("")

    var memoryText by mutableStateOf("")
    var memoryKind by mutableStateOf(MemoryKind.PREFERENCE)
    var wipingMemory by mutableStateOf(false)

    var scheduleGoal by mutableStateOf("")
    var scheduleKind by mutableStateOf(ScheduleKind.DAILY)
    var scheduleHour by mutableStateOf("9")
    var scheduleMinute by mutableStateOf("00")
    var scheduleWeekday by mutableStateOf(1)
    var scheduleMonthDay by mutableStateOf("1")
    var scheduleEvery by mutableStateOf("6")
    var scheduleDate by mutableStateOf("")
    var scheduleTools by mutableStateOf(emptySet<String>())
    var scheduleProblem by mutableStateOf<String?>(null)
    var deletingSchedule by mutableStateOf<AgentScheduleEntity?>(null)

    /** The schedule the form describes, or null with [scheduleProblem] saying what to fix. */
    fun scheduleDraft(now: Long, zone: ZoneId): AgentScheduleEntity? {
        val hour = scheduleHour.trim().toIntOrNull()?.takeIf { it in 0..23 }
        val minute = scheduleMinute.trim().toIntOrNull()?.takeIf { it in 0..59 }
        val timed = scheduleKind != ScheduleKind.CUSTOM
        val monthDay = scheduleMonthDay.trim().toIntOrNull()?.takeIf { it in 1..31 }
        val every = scheduleEvery.trim().toIntOrNull()?.takeIf { it in 1..ScheduleMath.MAX_INTERVAL_HOURS }
        val onceAt = if (scheduleKind != ScheduleKind.ONCE || hour == null || minute == null) 0L else {
            runCatching { LocalDate.parse(scheduleDate.trim()).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() }.getOrDefault(0L)
        }
        scheduleProblem = when {
            scheduleGoal.isBlank() -> "Write what the agent should do."
            timed && (hour == null || minute == null) -> "Check the time: hours are 0 to 23, minutes 0 to 59."
            scheduleKind == ScheduleKind.MONTHLY && monthDay == null -> "The day of the month is a number from 1 to 31."
            scheduleKind == ScheduleKind.CUSTOM && every == null -> "Write how many hours lie between two runs (1 to ${ScheduleMath.MAX_INTERVAL_HOURS})."
            scheduleKind == ScheduleKind.ONCE && onceAt == 0L -> "Write the date like 2027-01-31."
            scheduleKind == ScheduleKind.ONCE && onceAt <= now -> "That time has passed. Choose a later one."
            else -> null
        }
        if (scheduleProblem != null) return null
        return AgentScheduleEntity(
            goal = scheduleGoal.trim(), kind = scheduleKind.name, hour = hour ?: 9, minute = minute ?: 0, dayOfWeek = scheduleWeekday,
            dayOfMonth = monthDay ?: 1, intervalHours = every ?: 6, onceAt = onceAt, enabled = true,
            allowedTools = scheduleTools.sorted().joinToString(","), maxSteps = AgentConfig.DEFAULT_STEPS, minBattery = 0, createdAt = now,
        )
    }
}

@Composable
private fun Block(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = color, shape = MaterialTheme.shapes.medium, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs), content = content)
    }
}

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun LabeledSwitch(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Notice(text: String, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss) { Text("Dismiss") }
    }
}

/** The agent: tasks with their step log and approvals, then schedules, memory, skills and tools. */
@Composable
fun AgentScreen(center: AgentCenter, ui: AgentUi, pickSkill: () -> File?, voice: VoiceCenter? = null) {
    val state by center.state.collectAsState()
    LaunchedEffect(center) { center.refreshTools() }
    // A task that was said aloud is answered aloud, when a voice is installed.
    LaunchedEffect(state.running, state.answer) {
        val answer = state.answer
        if (!state.running && ui.spokenTask && state.outcome != null) {
            ui.spokenTask = false
            if (answer != null && voice != null && voice.state.value.canSpeak) voice.speaker.speak("agent-${state.openTaskId}", answer)
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Space.xl).padding(bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            AgentSection.entries.forEach { section ->
                FilterChip(selected = ui.section == section, onClick = { ui.section = section }, label = { Text(section.label) })
            }
        }
        when (ui.section) {
            AgentSection.Tasks -> TasksPane(center, state, ui, voice)
            AgentSection.Schedules -> SchedulesPane(center, state, ui)
            AgentSection.Memory -> MemoryPane(center, state, ui)
            AgentSection.Skills -> SkillsPane(center, state, pickSkill)
            AgentSection.Tools -> ToolsPane(center, state, ui)
        }
    }

    ui.deletingTask?.let { task ->
        AlertDialog(
            onDismissRequest = { ui.deletingTask = null },
            title = { Text("Delete this task?") },
            text = { Text("The task and the record of its steps are removed. Files the agent made stay in the workspace folder.") },
            confirmButton = { TextButton(onClick = { center.delete(task); ui.deletingTask = null }) { Text("Delete task") } },
            dismissButton = { TextButton(onClick = { ui.deletingTask = null }) { Text("Keep task") } },
        )
    }
    ui.deletingSchedule?.let { schedule ->
        AlertDialog(
            onDismissRequest = { ui.deletingSchedule = null },
            title = { Text("Delete this schedule?") },
            text = { Text("The agent will no longer run this task on its own. Earlier runs stay in the task list.") },
            confirmButton = { TextButton(onClick = { center.deleteSchedule(schedule); ui.deletingSchedule = null }) { Text("Delete schedule") } },
            dismissButton = { TextButton(onClick = { ui.deletingSchedule = null }) { Text("Keep schedule") } },
        )
    }
    if (ui.wipingMemory) {
        AlertDialog(
            onDismissRequest = { ui.wipingMemory = false },
            title = { Text("Delete everything the agent remembers?") },
            text = { Text("All ${state.memories.size} remembered items are removed. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { center.wipeMemories(); ui.wipingMemory = false }) { Text("Delete all") } },
            dismissButton = { TextButton(onClick = { ui.wipingMemory = false }) { Text("Keep them") } },
        )
    }
}

// Tasks.

@Composable
private fun TasksPane(center: AgentCenter, state: AgentState, ui: AgentUi, voice: VoiceCenter?) {
    val zone = ZoneId.systemDefault()
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
        Column(Modifier.width(340.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            OutlinedTextField(
                value = ui.goal, onValueChange = { ui.goal = it.take(2000) }, label = { Text("Task") },
                minLines = 3, maxLines = 6, enabled = !state.running, modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = state.approvalMode, onCheckedChange = center::setApprovalMode, enabled = !state.running)
                Text(
                    "Show me a plan to approve first", style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.clickable(enabled = !state.running) { center.setApprovalMode(!state.approvalMode) },
                )
            }
            Text("Tool calls allowed: ${state.maxSteps}", style = MaterialTheme.typography.labelLarge)
            Slider(
                value = state.maxSteps.toFloat(), onValueChange = { center.setMaxSteps(it.roundToInt()) },
                valueRange = 1f..AgentConfig.HARD_STEP_CAP.toFloat(), enabled = !state.running,
            )
            val usable = state.skills.filter { it.enabled }
            if (usable.isNotEmpty()) {
                Text("Skill", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    FilterChip(selected = state.pinnedSkill == null, onClick = { center.pinSkill(null) }, enabled = !state.running, label = { Text("Agent chooses") })
                    usable.forEach { skill ->
                        FilterChip(
                            selected = state.pinnedSkill == skill.name, onClick = { center.pinSkill(skill.name) }, enabled = !state.running,
                            label = { Text(skill.name) },
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { ui.spokenTask = false; center.start(ui.goal) }, enabled = !state.running && ui.goal.isNotBlank()) { Text("Start task") }
                if (voice != null) {
                    val heard by voice.dictation.state.collectAsState()
                    val voiceState by voice.state.collectAsState()
                    OutlinedButton(
                        onClick = {
                            when {
                                heard.listening -> voice.dictation.stop()
                                !voiceState.canListen -> ui.voiceNotice =
                                    if (voiceState.recognition == null) "To say a task, add a speech recognition pack on the Voice screen." else "No microphone was found."
                                else -> {
                                    ui.voiceNotice = null
                                    voice.speaker.stop()
                                    voice.dictation.start { said ->
                                        ui.goal = said.take(2000)
                                        ui.spokenTask = true
                                        center.start(ui.goal)
                                    }
                                }
                            }
                        },
                        enabled = !state.running,
                    ) { Text(if (heard.listening) "Done talking" else "Say the task") }
                }
            }
            if (voice != null) {
                val heard by voice.dictation.state.collectAsState()
                if (heard.listening) Quiet("Listening… " + heard.heard)
                (ui.voiceNotice ?: heard.problem)?.let { Notice(it) { ui.voiceNotice = null; voice.dictation.dismissProblem() } }
            }
            state.notice?.let { Notice(it, center::dismissNotice) }

            Text("Earlier tasks", style = MaterialTheme.typography.titleSmall)
            if (state.tasks.isEmpty()) Quiet("Tasks you give the agent are listed here, with what it did for each one.")
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                items(state.tasks, key = { it.id }) { task ->
                    val open = task.id == state.openTaskId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                            .background(if (open) MaterialTheme.colorScheme.surface else Color.Transparent)
                            .clickable(enabled = !state.running, onClickLabel = "Open this task") { center.open(task) }
                            .padding(start = Space.m),
                    ) {
                        Column(Modifier.weight(1f).padding(vertical = Space.s)) {
                            Text(task.goal, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (task.scheduleId != null) "Scheduled · " else "") + AgentCenter.label(task.status) + " · " +
                                    ScheduleMath.formatTime(task.createdAt, zone),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { ui.deletingTask = task }, enabled = !(state.running && open)) { Text("Delete") }
                    }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Space.m)) { RunView(center, state, ui) }
    }
}

@Composable
private fun ColumnScope.RunView(center: AgentCenter, state: AgentState, ui: AgentUi) {
    if (state.goal.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Quiet(
                "Give the agent a task on the left. It works with the model on this computer, step by step, and asks you before it changes or deletes anything.",
                Modifier.widthIn(max = 420.dp),
            )
        }
        return
    }
    SelectionContainer { Text(state.goal, style = MaterialTheme.typography.titleMedium, maxLines = 4, overflow = TextOverflow.Ellipsis) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        if (state.running) {
            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Text(
                when {
                    state.pending != null -> "Waiting for your answer"
                    state.scheduled -> "Working on a scheduled task"
                    else -> "Working"
                },
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = center::stop) { Text("Stop task") }
        } else {
            Text(state.outcome.orEmpty(), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { center.newTask(); ui.goal = "" }) { Text("New task") }
        }
    }
    state.pending?.let { ApprovalCard(center, it, ui) }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        items(state.steps, key = { it.index }) { StepCard(it) }
        if (!state.running) {
            val summary = TaskSummarizer.from(state.steps, finished = true)
            if (summary.artifacts.isNotEmpty() || summary.sources.isNotEmpty()) {
                item {
                    Block {
                        if (summary.artifacts.isNotEmpty()) {
                            Text("Files made", style = MaterialTheme.typography.labelLarge)
                            SelectionContainer { Text(summary.artifacts.joinToString("\n"), style = MaterialTheme.typography.bodyMedium) }
                        }
                        if (summary.sources.isNotEmpty()) {
                            Text("Looked at", style = MaterialTheme.typography.labelLarge)
                            SelectionContainer { Text(summary.sources.joinToString("\n"), style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
        }
    }
    if (state.running && !state.scheduled) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            OutlinedTextField(
                value = ui.redirect, onValueChange = { ui.redirect = it.take(1000) }, label = { Text("Tell the agent something") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            Button(onClick = { center.redirect(ui.redirect); ui.redirect = "" }, enabled = ui.redirect.isNotBlank()) { Text("Send to agent") }
        }
    }
}

@Composable
private fun ApprovalCard(center: AgentCenter, step: AgentStep, ui: AgentUi) {
    val plan = step.kind == AgentStepKind.PLAN
    Block(color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(if (plan) "Approve this plan?" else "Allow this action?", style = MaterialTheme.typography.titleMedium)
        if (!plan) {
            Text(
                "${step.toolName}: " + if (step.risk == ToolRisk.DESTRUCTIVE) "deletes something" else "changes something",
                style = MaterialTheme.typography.labelLarge,
            )
        }
        SelectionContainer {
            Text(
                step.preview ?: step.summary, style = MaterialTheme.typography.bodyMedium, fontFamily = if (plan) null else FontFamily.Monospace,
                modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            )
        }
        val editing = ui.editingStep == step.index
        var draft by androidx.compose.runtime.remember(step.index) { mutableStateOf(if (plan) step.summary else step.argsJson.orEmpty()) }
        var problem by androidx.compose.runtime.remember(step.index) { mutableStateOf<String?>(null) }
        if (editing) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it; problem = null },
                label = { Text(if (plan) "Your plan" else "What the action is given (JSON)") },
                isError = problem != null,
                supportingText = { Text(problem ?: if (plan) "The agent follows this plan in place of its own." else "The action runs with exactly this, once you choose Use this.") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (plan) null else FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Button(onClick = {
                    val reason = ApprovalEdit.problem(plan, draft)
                    if (reason != null) problem = reason else {
                        ui.editingStep = null
                        center.decide(ApprovalDecision.Edit(draft.trim()))
                    }
                }) { Text("Use this") }
                OutlinedButton(onClick = { ui.editingStep = null; problem = null }) { Text("Back") }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Button(onClick = { center.decide(ApprovalDecision.Approve) }) { Text(if (plan) "Approve plan" else "Allow") }
                OutlinedButton(onClick = { ui.editingStep = step.index }) { Text(if (plan) "Edit plan" else "Edit first") }
                OutlinedButton(onClick = { center.decide(ApprovalDecision.Reject) }) { Text(if (plan) "Reject plan" else "Don't allow") }
            }
        }
    }
}

@Composable
private fun StepCard(step: AgentStep) {
    Block {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (step.kind) {
                    AgentStepKind.PLAN -> "Plan"
                    AgentStepKind.TOOL -> step.toolName ?: "Tool"
                    AgentStepKind.USER -> "You"
                    AgentStepKind.FINAL -> "Answer"
                    AgentStepKind.ERROR -> "Problem"
                    AgentStepKind.SUBTASK -> "Sub-task"
                },
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
            )
            Text(
                when (step.status) {
                    AgentStepStatus.RUNNING -> "Working"
                    AgentStepStatus.AWAITING_APPROVAL -> "Waiting for you"
                    AgentStepStatus.DONE -> "Done"
                    AgentStepStatus.REJECTED -> "Not allowed"
                    AgentStepStatus.FAILED -> "Failed"
                    AgentStepStatus.STOPPED -> "Stopped"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (step.status == AgentStepStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                if (step.summary.isNotBlank()) Text(step.summary, style = MaterialTheme.typography.bodyMedium)
                if (step.kind == AgentStepKind.TOOL && !step.argsJson.isNullOrBlank()) {
                    Text(step.argsJson!!, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
                step.resultSnippet?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// Schedules.

@Composable
private fun SchedulesPane(center: AgentCenter, state: AgentState, ui: AgentUi) {
    val zone = ZoneId.systemDefault()
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
        Column(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            Quiet("Schedules run only while Alal is open. A run that comes due while Alal is closed is skipped, not made up for later.")
            OutlinedTextField(
                value = ui.scheduleGoal, onValueChange = { ui.scheduleGoal = it.take(2000) }, label = { Text("Task to repeat") },
                minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
            )
            Text("How often", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                ScheduleKind.entries.forEach { kind ->
                    FilterChip(selected = ui.scheduleKind == kind, onClick = { ui.scheduleKind = kind }, label = { Text(kind.label) })
                }
            }
            when (ui.scheduleKind) {
                ScheduleKind.CUSTOM -> OutlinedTextField(
                    value = ui.scheduleEvery, onValueChange = { text -> ui.scheduleEvery = text.filter { it.isDigit() }.take(3) },
                    label = { Text("Hours between runs") }, singleLine = true, modifier = Modifier.width(200.dp),
                )
                else -> {
                    if (ui.scheduleKind == ScheduleKind.ONCE) {
                        OutlinedTextField(
                            value = ui.scheduleDate, onValueChange = { ui.scheduleDate = it.take(10) }, label = { Text("Date") },
                            supportingText = { Text("Year-month-day, like 2027-01-31") }, singleLine = true, modifier = Modifier.width(200.dp),
                        )
                    }
                    if (ui.scheduleKind == ScheduleKind.WEEKLY) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                            DayOfWeek.values().forEach { day ->
                                FilterChip(
                                    selected = ui.scheduleWeekday == day.value, onClick = { ui.scheduleWeekday = day.value },
                                    label = { Text(day.getDisplayName(TextStyle.SHORT, Locale.US)) },
                                )
                            }
                        }
                    }
                    if (ui.scheduleKind == ScheduleKind.MONTHLY) {
                        OutlinedTextField(
                            value = ui.scheduleMonthDay, onValueChange = { text -> ui.scheduleMonthDay = text.filter { it.isDigit() }.take(2) },
                            label = { Text("Day of the month") }, singleLine = true, modifier = Modifier.width(200.dp),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        OutlinedTextField(
                            value = ui.scheduleHour, onValueChange = { text -> ui.scheduleHour = text.filter { it.isDigit() }.take(2) },
                            label = { Text("Hour") }, singleLine = true, modifier = Modifier.width(96.dp),
                        )
                        OutlinedTextField(
                            value = ui.scheduleMinute, onValueChange = { text -> ui.scheduleMinute = text.filter { it.isDigit() }.take(2) },
                            label = { Text("Minute") }, singleLine = true, modifier = Modifier.width(96.dp),
                        )
                    }
                }
            }
            Text("May do without asking", style = MaterialTheme.typography.labelLarge)
            Quiet("Nobody is there to ask when a schedule runs. It can always read. It changes files or memory only with the tools you tick here, and it never deletes.")
            state.preApprovable.forEach { tool ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val on = tool in ui.scheduleTools
                    Checkbox(checked = on, onCheckedChange = { ui.scheduleTools = if (it) ui.scheduleTools + tool else ui.scheduleTools - tool })
                    Text(tool, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clickable { ui.scheduleTools = if (on) ui.scheduleTools - tool else ui.scheduleTools + tool })
                }
            }
            ui.scheduleProblem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    ui.scheduleDraft(System.currentTimeMillis(), zone)?.let {
                        center.saveSchedule(it)
                        ui.scheduleGoal = ""
                        ui.scheduleTools = emptySet()
                    }
                },
            ) { Text("Save schedule") }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            if (state.schedules.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Quiet("No schedules yet. A schedule gives the agent the same task again and again, at the times you choose.", Modifier.widthIn(max = 420.dp))
                }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                items(state.schedules, key = { it.id }) { schedule ->
                    Block {
                        Text(schedule.goal, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Quiet(
                            ScheduleMath.describe(schedule.spec(), zone) + " · " +
                                (schedule.nextRunAt?.takeIf { schedule.enabled }?.let { "Next run " + ScheduleMath.formatTime(it, zone) } ?: "No run planned"),
                        )
                        Quiet(AgentCenter.scheduleStatus(schedule.lastStatus))
                        Quiet(if (schedule.allowedTools.isBlank()) "Reads only" else "May use without asking: " + schedule.allowedTools.replace(",", ", "))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                LabeledSwitch(if (schedule.enabled) "On" else "Off", schedule.enabled) { center.setScheduleEnabled(schedule, it) }
                            }
                            TextButton(onClick = { ui.deletingSchedule = schedule }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}

// Memory.

@Composable
private fun MemoryPane(center: AgentCenter, state: AgentState, ui: AgentUi) {
    Column(Modifier.fillMaxSize().widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Quiet("Short facts about you that the agent can use in later tasks. They are kept encrypted on this computer.")
        LabeledSwitch("Use memory in agent tasks", state.memoryInAgent, onChange = center::setMemoryInAgent)
        LabeledSwitch("Let the agent save a memory without asking", state.memoryAutoSave, enabled = state.memoryInAgent, onChange = center::setMemoryAutoSave)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            MemoryKind.entries.forEach { kind ->
                FilterChip(selected = ui.memoryKind == kind, onClick = { ui.memoryKind = kind }, label = { Text(kind.label) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            OutlinedTextField(
                value = ui.memoryText, onValueChange = { ui.memoryText = it.take(MemoryLimits.MAX_TEXT) }, label = { Text("Something to remember") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            Button(onClick = { center.saveMemory(0, ui.memoryKind, ui.memoryText); ui.memoryText = "" }, enabled = ui.memoryText.isNotBlank()) { Text("Save memory") }
        }
        state.notice?.let { Notice(it, center::dismissNotice) }
        if (state.memories.isEmpty()) Quiet("Nothing is remembered yet.")
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            items(state.memories, key = { it.id }) { item ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.text, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            runCatching { MemoryKind.valueOf(item.kind) }.getOrDefault(MemoryKind.FACT).label,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { center.deleteMemory(item.id) }) { Text("Delete") }
                }
            }
        }
        if (state.memories.isNotEmpty()) OutlinedButton(onClick = { ui.wipingMemory = true }) { Text("Delete all memories") }
    }
}

// Skills.

@Composable
private fun SkillsPane(center: AgentCenter, state: AgentState, pickSkill: () -> File?) {
    Column(Modifier.fillMaxSize().widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Quiet("A skill is a set of written instructions for one kind of task. It can narrow which tools a task uses; it never adds a tool or skips an approval.")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Button(onClick = { pickSkill()?.let(center::importSkill) }) { Text("Import skill file") }
            Quiet("A SKILL.md text file. It is read, never run.")
        }
        state.notice?.let { Notice(it, center::dismissNotice) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            items(state.skills, key = { it.id }) { skill ->
                Block {
                    Text(skill.name + if (skill.builtIn) " · comes with Alal" else "", style = MaterialTheme.typography.titleSmall)
                    Quiet(skill.description)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            LabeledSwitch(if (skill.enabled) "On" else "Off", skill.enabled) { center.setSkillEnabled(skill, it) }
                        }
                        if (!skill.builtIn) TextButton(onClick = { center.deleteSkill(skill) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

// Tools.

@Composable
private fun ToolsPane(center: AgentCenter, state: AgentState, ui: AgentUi) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        PermissionsGroup(center, state, ui)
        SettingsGroup("Workspace folder") {
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                SelectionContainer { Text(center.workspaceDir.path, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
                Quiet(
                    "The agent's own folder, which it can always read and change. In its paths it is called “${DesktopWorkspaceFs.ROOT}”. " +
                        "Files here are ordinary files that you can open with other programs: they are not encrypted like chats and documents.",
                )
            }
        }
        SettingsGroup("Tools the agent can use") {
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                state.tools.forEach { tool ->
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tool.name, style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                            Text(
                                when (tool.risk) {
                                    ToolRisk.READ -> "Reads only"
                                    ToolRisk.WRITE -> "Asks you first"
                                    ToolRisk.DESTRUCTIVE -> "Deletes: always asks you"
                                },
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Quiet(tool.description)
                    }
                }
            }
        }
        SettingsGroup("Not on the desktop") {
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                state.missing.forEach { tool ->
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(tool.name, style = MaterialTheme.typography.labelLarge)
                        Quiet(tool.why)
                    }
                }
            }
        }
    }
}

/** What the agent may reach outside its own folder. Everything here is off until the person switches it on. */
@Composable
private fun PermissionsGroup(center: AgentCenter, state: AgentState, ui: AgentUi) {
    SettingsGroup("Permissions") {
        Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
            val home = center.homeDir
            if (home != null) {
                LabeledSwitch("Let the agent read my files", state.filesRead, enabled = !state.running, onChange = center::setFilesRead)
                Quiet(
                    "The agent can list, search and read the files in your home folder (${home.path}), called “${DesktopWorkspaceFs.HOME}” in its paths. " +
                        "Hidden files and folders, whose names start with a dot, are never reachable: keys, passwords and browser data are kept there. " +
                        "Nothing it reads leaves this computer.",
                )
                LabeledSwitch("Let the agent change my files", state.filesWrite, enabled = state.filesRead && !state.running, onChange = center::setFilesWrite)
                Quiet(
                    "The agent can write, move and delete files in your home folder. It shows you each change and waits for your yes. " +
                        "Your main folders (Documents, Pictures and the like) cannot be moved or deleted. A scheduled task never gets your home folder.",
                )
            }
            LabeledSwitch("Let the agent use other apps", state.computerUse, enabled = !state.running, onChange = center::setComputerUse)
            Quiet(
                "The agent can read the window of a program you allow below, click in it and type into it, through the desktop's accessibility service. " +
                    "No screenshot is taken. Password fields are never read or filled. Terminals, system settings, installers, and banking, payment and password programs are always blocked.",
            )
            if (state.computerUse) {
                state.computerWhy?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                if (state.computerWhy == null) {
                    OutlinedTextField(
                        value = ui.appFilter, onValueChange = { ui.appFilter = it.take(60) }, label = { Text("Find a program") },
                        singleLine = true, modifier = Modifier.width(340.dp),
                    )
                    val wanted = ui.appFilter.trim()
                    val shown = state.apps.filter { wanted.isEmpty() || it.name.contains(wanted, ignoreCase = true) }
                        .sortedWith(compareByDescending<AppChoice> { it.allowed }.thenBy { it.name.lowercase() })
                    if (shown.isEmpty()) Quiet("No program matches.")
                    shown.forEach { app ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            Text(app.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            if (app.blocked) {
                                Text("Always blocked", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                if (app.allowed) {
                                    Checkbox(checked = app.trusted, onCheckedChange = { center.setAppTrusted(app.id, it) }, enabled = !state.running)
                                    Text("Without asking each time", style = MaterialTheme.typography.labelMedium)
                                }
                                Switch(checked = app.allowed, onCheckedChange = { center.setAppAllowed(app.id, it) }, enabled = !state.running)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Checks what the person typed before it replaces a plan or an action's arguments. */
object ApprovalEdit {
    fun problem(plan: Boolean, text: String): String? = when {
        text.isBlank() -> if (plan) "Write the plan first." else "Write what the action is given first."
        plan -> null
        else -> try {
            org.json.JSONObject(text)
            null
        } catch (_: org.json.JSONException) {
            "This is not complete JSON. It needs to be one object in curly brackets, like the original."
        }
    }
}
