package ai.alal.app.voice

import androidx.compose.material3.MaterialTheme

import ai.alal.app.personal.PhoneActionParser
import ai.alal.app.viewmodel.ChatMessage
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

val LocalVoice = staticCompositionLocalOf<VoiceController?> { null }

/** Creates one VoiceController on the main thread and releases it when the screen leaves. */
@Composable
fun rememberVoice(): VoiceController {
    val context = LocalContext.current
    val voice = remember { VoiceController(context.applicationContext) }
    DisposableEffect(voice) { onDispose { voice.dispose() } }
    return voice
}

/**
 * Reads each assistant reply aloud while it is being written, when auto-read is on: speech
 * starts after the first sentence instead of after the last one.
 * Only the final answer text is read: tool status lines are skipped and the model's
 * thinking is a separate field, so neither reaches the speaker.
 */
@Composable
fun VoiceAutoRead(messages: List<ChatMessage>, voice: VoiceController, enabled: Boolean = true, force: Boolean = false) {
    // [force]: a voice conversation reads every reply, whatever the setting says.
    val autoRead = voice.prefs.autoRead.collectAsState().value || force
    val last = messages.lastOrNull()
    var streamingId by remember { mutableStateOf<String?>(null) }
    var generatingId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(last?.id, last?.isGenerating, last?.text, autoRead, enabled) {
        if (last == null || last.isUser) return@LaunchedEffect
        val text = if (last.text == ai.alal.app.mcp.ChatToolLoop.STATUS) "" else PhoneActionParser.strip(last.text)
        if (last.isGenerating) {
            generatingId = last.id
            if (!autoRead || !enabled) return@LaunchedEffect
            if (streamingId != last.id) {
                if (text.isBlank()) return@LaunchedEffect
                if (!voice.beginReply(last.id)) return@LaunchedEffect
                streamingId = last.id
            }
            voice.output.feed(last.id, text)
        } else if (streamingId == last.id) {
            streamingId = null
            generatingId = null
            voice.output.endStream(last.id, text)
        } else if (generatingId == last.id) {
            // The answer arrived in one piece at the end (nothing to stream): read it now.
            generatingId = null
            // A reply that was stopped is not read out after the fact.
            if (autoRead && enabled && text.isNotBlank() && !last.text.endsWith(INTERRUPTED)) voice.speak(last.id, text)
        }
    }
}

private const val INTERRUPTED = "[Interrupted]"

@Composable
fun MicButton(isListening: Boolean, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "mic-pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "mic-scale"
    )
    val glow by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "mic-alpha"
    )
    // 36dp disc inside a 44dp touch area, like the other composer controls.
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .then(if (isListening) Modifier.scale(pulse).alpha(glow) else Modifier)
                .clip(CircleShape)
                .background(if (isListening) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Mic,
                contentDescription = if (isListening) "Stop listening" else "Dictate a message",
                tint = if (isListening) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** Play/stop button for one assistant message. Renders nothing if no offline voice exists. */
@Composable
fun SpeakerButton(messageId: String, text: String) {
    val voice = LocalVoice.current ?: return
    val availability by voice.output.availability.collectAsState()
    if (availability != TtsAvailability.Ready) return
    val speakingId by voice.output.speakingMessageId.collectAsState()
    val speaking = speakingId == messageId
    IconButton(
        onClick = { if (speaking) voice.stopSpeaking() else voice.speak(messageId, text) },
        modifier = Modifier.size(40.dp)
    ) {
        Icon(
            if (speaking) Icons.Outlined.Stop else Icons.Default.VolumeUp,
            contentDescription = if (speaking) "Stop reading" else "Read aloud",
            modifier = Modifier.size(18.dp),
            tint = if (speaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
