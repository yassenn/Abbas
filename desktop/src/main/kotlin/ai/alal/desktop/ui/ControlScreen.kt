package ai.alal.desktop.ui

import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.desktop.agent.AgentCenter
import ai.alal.desktop.computer.ControlLoop
import ai.alal.desktop.computer.ControlPhase
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.app.ui.theme.Space
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * Control: say or type what should be done on this computer, and watch Alal do it in the
 * programs it was allowed to use. Moving the mouse takes the computer back at once.
 */
@Composable
fun ControlScreen(
    control: ControlLoop, agent: AgentCenter, voice: VoiceCenter,
    text: String, onText: (String) -> Unit,
    onOpenPermissions: () -> Unit, onOpenVoice: () -> Unit,
    /** The loaded model runs on the processor alone although this copy of Alal could use a graphics card. */
    slowWithoutCard: Boolean = false, onOpenSettings: () -> Unit = {},
) {
    val state by control.state.collectAsState()
    val work by agent.state.collectAsState()
    val voiceState by voice.state.collectAsState()
    val blocked = agent.controlProblem()
    val working = state.phase == ControlPhase.Working
    // The model reads its instructions while the person is still thinking of the command.
    androidx.compose.runtime.LaunchedEffect(blocked == null) { if (blocked == null) control.prepare() }

    Column(
        Modifier.fillMaxSize().padding(horizontal = Space.xl).padding(bottom = Space.xl).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Text(
            "Say or type what you want done. Alal opens the programs you allowed, reads their windows, clicks and types, and tells you what happened. " +
                "It runs on this computer only: nothing you say and nothing on your screen leaves it. Move the mouse and Alal stops at once.",
            style = MaterialTheme.typography.bodyLarge,
        )
        if (blocked != null) {
            SettingsGroup("Before Control can start") {
                Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text(blocked, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = onOpenPermissions) { Text("Open permissions") }
                }
            }
        }
        if (slowWithoutCard) {
            SettingsGroup("Faster commands") {
                Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    Text(
                        "The model is running on the processor alone. If this computer has a graphics card, switch it on in Settings and load the model again: commands then take about a third of the time.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onOpenSettings) { Text("Open Settings") }
                }
            }
        }
        SettingsGroup("Command") {
            Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { if (state.listening) control.stopListening() else control.startListening() },
                        enabled = state.listening || (blocked == null && voiceState.canListen),
                    ) { Text(if (state.listening) "Stop listening" else "Start listening") }
                    Text(
                        when (state.phase) {
                            ControlPhase.Listening -> "Listening… " + state.heard
                            ControlPhase.Working -> "Working"
                            ControlPhase.Speaking -> "Speaking"
                            ControlPhase.Idle -> if (state.listening) "Listening…" else "Not listening"
                        },
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                    )
                    if (working || state.phase == ControlPhase.Speaking) OutlinedButton(onClick = control::stopWork) { Text("Stop Alal") }
                }
                if (!voiceState.canListen && !state.listening) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (voiceState.recognition == null) "To give commands by voice, add a speech recognition pack." else "No microphone was found.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        if (voiceState.recognition == null) TextButton(onClick = onOpenVoice) { Text("Open Voice") }
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = { onText(it.take(2000)) }, label = { Text("Or type a command") },
                    minLines = 2, maxLines = 4, enabled = !working, modifier = Modifier.fillMaxWidth(),
                )
                Button(onClick = { if (control.run(text)) onText("") }, enabled = !working && text.isNotBlank() && blocked == null) { Text("Do it") }
                (state.problem ?: work.notice?.takeIf { state.command.isNotEmpty() })?.let { problem ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = { control.dismissProblem(); agent.dismissNotice() }) { Text("Dismiss") }
                    }
                }
            }
        }
        if (state.command.isNotEmpty() && work.goal == state.command) {
            SettingsGroup("What Alal is doing") {
                Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text("“${state.command}”", style = MaterialTheme.typography.titleSmall)
                    work.steps.filter { it.kind == AgentStepKind.TOOL }.forEach { step ->
                        Text(
                            "${step.toolName.orEmpty()}  ·  " + when (step.status) {
                                AgentStepStatus.RUNNING -> "working"
                                AgentStepStatus.AWAITING_APPROVAL -> "waiting for you"
                                AgentStepStatus.DONE -> "done"
                                else -> step.status.name.lowercase().replace('_', ' ')
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    work.pending?.let { step ->
                        Text(step.preview ?: step.summary, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            Button(onClick = { agent.decide(ApprovalDecision.Approve) }) { Text("Allow") }
                            OutlinedButton(onClick = { agent.decide(ApprovalDecision.Reject) }) { Text("Don't allow") }
                        }
                    }
                    if (!work.running) {
                        work.outcome?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                        work.answer?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    }
                }
            }
        }
    }
}
