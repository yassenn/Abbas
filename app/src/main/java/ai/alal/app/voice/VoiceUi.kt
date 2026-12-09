package ai.alal.app.voice

import ai.alal.app.personal.PhoneActionParser
import ai.alal.app.ui.theme.AlalBlue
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
 * Speaks each assistant reply once, after it finished generating, when auto-read is on.
 * Only the final answer text is read: status/tool text is replaced during generation and the
 * model's thinking is a separate field, so neither reaches the speaker.
 */
@Composable
fun VoiceAutoRead(messages: List<ChatMessage>, voice: VoiceController) {
    val autoRead by voice.prefs.autoRead.collectAsState()
    val last = messages.lastOrNull()
    var generatingId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(last?.id, last?.isGenerating) {
        if (last == null || last.isUser) return@LaunchedEffect
        if (last.isGenerating) {
            generatingId = last.id
        } else if (generatingId == last.id) {
            generatingId = null
            val text = PhoneActionParser.strip(last.text)
            if (autoRead && text.isNotBlank()) voice.speak(last.id, text)
        }
    }
}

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
    Box(
        modifier = Modifier
            .size(32.dp)
            .then(if (isListening) Modifier.scale(pulse).alpha(glow) else Modifier)
            .clip(CircleShape)
            .background(if (isListening) Color.Red.copy(alpha = 0.85f) else Color.LightGray.copy(alpha = 0.3f))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.Mic,
            contentDescription = if (isListening) "Stop listening" else "Voice input",
            tint = if (isListening) Color.White else AlalBlue,
            modifier = Modifier.size(20.dp)
        )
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
    Spacer(modifier = Modifier.width(8.dp))
    IconButton(
        onClick = { if (speaking) voice.stopSpeaking() else voice.speak(messageId, text) },
        modifier = Modifier.size(24.dp)
    ) {
        Icon(
            if (speaking) Icons.Outlined.Stop else Icons.Default.VolumeUp,
            contentDescription = if (speaking) "Stop reading" else "Read aloud",
            modifier = Modifier.size(16.dp),
            tint = if (speaking) AlalBlue else Color.Gray
        )
    }
}
