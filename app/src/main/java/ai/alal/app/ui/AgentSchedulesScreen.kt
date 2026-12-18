package ai.alal.app.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alal.app.agent.AgentNotifications
import ai.alal.app.agent.ScheduleKind
import ai.alal.app.agent.ScheduleMath
import ai.alal.app.agent.spec
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.UnattendedPolicy
import ai.alal.app.ui.theme.AlalBlue
import ai.alal.app.viewmodel.AgentTaskViewModel
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** A new schedule for [goal], with safe defaults: daily at 09:00, read-only, skip under 20 % battery. */
fun newScheduleDraft(goal: String): AgentScheduleEntity = AgentScheduleEntity(
    goal = goal, kind = ScheduleKind.DAILY.name, hour = 9, minute = 0, dayOfWeek = 1, dayOfMonth = 1,
    intervalHours = 6, onceAt = System.currentTimeMillis() + 3_600_000L, enabled = true, allowedTools = "",
    maxSteps = AgentConfig.DEFAULT_STEPS, minBattery = 20, createdAt = System.currentTimeMillis()
)

/** Schedules: saved agent tasks that run on their own. Shown inside the Agent Tasks dialog. */
@Composable
fun SchedulesPane(
    vm: AgentTaskViewModel,
    draft: AgentScheduleEntity?,
    onDraft: (AgentScheduleEntity?) -> Unit,
    onOpenRun: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val schedules by vm.schedules.collectAsState()
    val zone = remember { ZoneId.systemDefault() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    draft?.let { d ->
        ScheduleEditor(
            draft = d, writeTools = vm.preApprovableTools, zone = zone,
            onChange = onDraft, onCancel = { onDraft(null) },
            onSave = {
                vm.saveSchedule(d)
                onDraft(null)
                // The result notification is how an unattended run reports back.
                if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        )
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Scheduled tasks run on their own. They can read, and change files only with the tools you allow for each schedule. They never delete.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (schedules.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "No schedules yet. Add one to run a task daily, weekly or at a time you pick.",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }
            items(schedules, key = { it.id }) { s ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp, end = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.goal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    ScheduleMath.describe(s.spec(), zone),
                                    style = MaterialTheme.typography.labelMedium, color = AlalBlue
                                )
                            }
                            Switch(checked = s.enabled, onCheckedChange = { vm.setScheduleEnabled(s, it) })
                        }
                        Text(
                            when {
                                !s.enabled -> "Paused"
                                s.nextRunAt != null -> "Next run: " + ScheduleMath.formatTime(s.nextRunAt, zone)
                                else -> "No further run"
                            } + (s.lastStatus?.let { "\nLast run: " + AgentNotifications.statusLabel(it).removePrefix("Scheduled task ") } ?: ""),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (s.lastTaskId != null) TextButton(onClick = { onOpenRun(s.lastTaskId) }) { Text("Open last run") }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { onDraft(s) }) { Icon(Icons.Filled.Edit, contentDescription = "Edit schedule") }
                            IconButton(onClick = { vm.deleteSchedule(s) }) { Icon(Icons.Filled.Delete, contentDescription = "Delete schedule") }
                        }
                    }
                }
            }
        }
        Button(
            onClick = { onDraft(newScheduleDraft("")) },
            colors = ButtonDefaults.buttonColors(containerColor = AlalBlue),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Add schedule")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditor(
    draft: AgentScheduleEntity,
    writeTools: List<String>,
    zone: ZoneId,
    onChange: (AgentScheduleEntity) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit
) {
    val context = LocalContext.current
    val kind = runCatching { ScheduleKind.valueOf(draft.kind) }.getOrDefault(ScheduleKind.DAILY)
    val allowed = UnattendedPolicy.parse(draft.allowedTools)
    val once = LocalDateTime.ofInstant(Instant.ofEpochMilli(draft.onceAt), zone)
    val onceInPast = kind == ScheduleKind.ONCE && draft.onceAt <= System.currentTimeMillis()

    fun pickTime(hour: Int, minute: Int, onPicked: (Int, Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> onPicked(h, m) }, hour, minute, true).show()
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (draft.id == 0L) "New schedule" else "Edit schedule") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft.goal, onValueChange = { onChange(draft.copy(goal = it)) },
                    label = { Text("Goal") }, modifier = Modifier.fillMaxWidth(), maxLines = 4
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleKind.values().forEach { k ->
                        FilterChip(selected = kind == k, onClick = { onChange(draft.copy(kind = k.name)) }, label = { Text(k.label) })
                    }
                }
                when (kind) {
                    ScheduleKind.ONCE -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                DatePickerDialog(context, { _, y, mo, d ->
                                    onChange(draft.copy(onceAt = once.withYear(y).withMonth(mo + 1).withDayOfMonth(d).atZone(zone).toInstant().toEpochMilli()))
                                }, once.year, once.monthValue - 1, once.dayOfMonth).show()
                            }) { Text(String.format(Locale.US, "%04d-%02d-%02d", once.year, once.monthValue, once.dayOfMonth)) }
                            OutlinedButton(onClick = {
                                pickTime(once.hour, once.minute) { h, m ->
                                    onChange(draft.copy(onceAt = once.withHour(h).withMinute(m).withSecond(0).withNano(0).atZone(zone).toInstant().toEpochMilli()))
                                }
                            }) { Text(String.format(Locale.US, "%02d:%02d", once.hour, once.minute)) }
                        }
                        if (onceInPast) {
                            Text("Pick a time in the future.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    ScheduleKind.CUSTOM -> Stepper(
                        if (draft.intervalHours == 1) "Every hour" else "Every ${draft.intervalHours} hours",
                        draft.intervalHours, 1, ScheduleMath.MAX_INTERVAL_HOURS
                    ) { onChange(draft.copy(intervalHours = it)) }
                    else -> {
                        if (kind == ScheduleKind.WEEKLY) {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DayOfWeek.values().forEach { d ->
                                    FilterChip(
                                        selected = draft.dayOfWeek == d.value, onClick = { onChange(draft.copy(dayOfWeek = d.value)) },
                                        label = { Text(d.getDisplayName(TextStyle.SHORT, Locale.US)) }
                                    )
                                }
                            }
                        }
                        if (kind == ScheduleKind.MONTHLY) {
                            Stepper("On day ${draft.dayOfMonth}", draft.dayOfMonth, 1, 31) { onChange(draft.copy(dayOfMonth = it)) }
                        }
                        OutlinedButton(onClick = { pickTime(draft.hour, draft.minute) { h, m -> onChange(draft.copy(hour = h, minute = m)) } }) {
                            Text(String.format(Locale.US, "At %02d:%02d", draft.hour, draft.minute))
                        }
                    }
                }
                Stepper("Up to ${draft.maxSteps} steps", draft.maxSteps, 1, AgentConfig.HARD_STEP_CAP) { onChange(draft.copy(maxSteps = it)) }

                Text("Skip the run when the battery is below", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Never skip", 20 to "20%", 40 to "40%").forEach { (value, label) ->
                        FilterChip(selected = draft.minBattery == value, onClick = { onChange(draft.copy(minBattery = value)) }, label = { Text(label) })
                    }
                }

                Text("Allowed without asking", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Unattended runs can always read. Tick a tool to let this schedule use it with nobody approving. Deleting is never allowed.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                writeTools.forEach { tool ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = tool in allowed,
                            onCheckedChange = { on ->
                                onChange(draft.copy(allowedTools = (if (on) allowed + tool else allowed - tool).sorted().joinToString(",")))
                            }
                        )
                        Text(tool, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = draft.goal.isNotBlank() && !onceInPast) { Text("Save schedule") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

@Composable
private fun Stepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { onChange(value - 1) }, enabled = value > min) { Text("−") }
        TextButton(onClick = { onChange(value + 1) }, enabled = value < max) { Text("+") }
    }
}
