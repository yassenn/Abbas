package ai.alal.app.voice.conversation

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.personal.PhoneActionParser
import ai.alal.app.viewmodel.ChatMessage
import ai.alal.app.voice.TtsAvailability
import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.VoiceLanguage
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import ai.alal.app.voice.stt.SttPack
import ai.alal.app.voice.stt.SttPackManager
import ai.alal.app.voice.stt.SttPacks
import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Hands-free voice conversation over the current chat. What is said is sent as an ordinary
 * message and the reply is read aloud, so the whole exchange is saved in the chat as usual.
 * The caller must keep `VoiceAutoRead(force = true)` composed while this is shown.
 */
@Composable
fun ConversationScreen(
    messages: List<ChatMessage>,
    voice: VoiceController,
    onSend: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onClose: () -> Unit,
    /** Called with the instruction that makes the model answer in the conversation's language ("" to clear it). */
    onReplyLanguage: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val language by voice.prefs.conversationLanguage.collectAsState()
    val pack = SttPacks.forLanguage(language)
    // While this screen is open the model answers in the chosen language and its voice speaks.
    DisposableEffect(language) {
        onReplyLanguage(language.replyInstruction)
        voice.output.languageHint = if (language == VoiceLanguage.ENGLISH) null else language.code
        onDispose {
            onReplyLanguage("")
            voice.output.languageHint = null
        }
    }
    val manager = remember { SttPackManager(context.applicationContext) }
    var installed by remember(pack.id) { mutableStateOf(manager.isInstalled(pack)) }
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var denied by remember { mutableStateOf(false) }
    // A language with its own voice (Darija) needs that voice for the replies.
    val voiceManager = remember { VoicePackManager(context.applicationContext) }
    val languageVoice = if (language == VoiceLanguage.ENGLISH) null else VoicePacks.forLanguage(language.code)
    var voiceReady by remember(languageVoice?.id) { mutableStateOf(languageVoice?.let { voiceManager.isInstalled(it) } ?: true) }
    var voiceSkipped by remember(languageVoice?.id) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        denied = !it
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        // Keep the screen awake: the microphone is released as soon as the screen goes off.
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Voice conversation", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Runs on this phone. Nothing you say leaves it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    !installed -> SetupPane(
                        title = "Download speech recognition",
                        body = "To understand you without the internet, Alal needs a speech model: " +
                            "${pack.displayName}, ${pack.downloadMb} MB to download, about ${pack.installedMb} MB on " +
                            "your phone (${pack.license}). The download uses your Network privacy settings " +
                            "and is checksum-verified.",
                        action = "Download speech recognition",
                        install = { manager.install(pack) },
                        onInstalled = { installed = true },
                        onClose = onClose,
                    )
                    languageVoice != null && !voiceReady && !voiceSkipped -> SetupPane(
                        title = "Download the ${language.label} voice",
                        body = "To answer out loud in this language, Alal needs its voice: ${languageVoice.displayName}, " +
                            "about ${languageVoice.approxSizeMb} MB (${languageVoice.license}). The download uses " +
                            "your Network privacy settings and is checksum-verified.",
                        action = "Download the voice",
                        install = { voiceManager.install(languageVoice) },
                        onInstalled = {
                            voiceReady = true
                            voice.output.refreshAvailability()
                        },
                        onClose = { voiceSkipped = true },
                    )
                    !granted -> PermissionPane(
                        denied = denied,
                        onAllow = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                        onClose = onClose,
                    )
                    else -> LivePane(messages, voice, pack, language, onSend, onStopGeneration, onClose)
                }
            }
        }
    }
}

@Composable
private fun SetupPane(
    title: String,
    body: String,
    action: String,
    install: () -> Flow<DownloadProgress>,
    onInstalled: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<DownloadProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        val p = progress
        if (p != null) {
            LinearProgressIndicator(progress = p.progress, modifier = Modifier.fillMaxWidth())
            Text(p.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { job?.cancel() }) { Text("Cancel download") }
        } else {
            error?.let {
                Text(
                    "The download did not finish: $it. Check your connection and try again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
            Button(onClick = {
                error = null
                job = scope.launch {
                    try {
                        install().collect { progress = it }
                        onInstalled()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "unknown error"
                    } finally {
                        progress = null
                    }
                }
            }) { Text(if (error == null) action else "Try the download again") }
            TextButton(onClick = onClose) { Text("Not now") }
        }
    }
}

@Composable
private fun PermissionPane(denied: Boolean, onAllow: () -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Allow the microphone", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            "Alal listens only while this screen is open. Your voice is turned into text on this phone " +
                "and the audio is never stored or sent anywhere.",
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
        )
        if (denied) {
            Text(
                "The microphone is still blocked. If Android no longer asks, allow it for Alal in the phone's app settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        Button(onClick = onAllow) { Text("Allow microphone") }
        TextButton(onClick = onClose) { Text("Not now") }
    }
}

@Composable
private fun LivePane(
    messages: List<ChatMessage>,
    voice: VoiceController,
    pack: SttPack,
    language: VoiceLanguage,
    onSend: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val send by rememberUpdatedState(onSend)
    val stop by rememberUpdatedState(onStopGeneration)
    val session = remember(pack.id) {
        ConversationSession(context, voice, pack, onSend = { send(it) }, onStopGeneration = { stop() })
    }
    DisposableEffect(session) {
        session.start()
        onDispose { session.end() }
    }
    // Screen off or app in the background: stop listening until the person comes back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, session) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) session.setInBackground(true)
            if (event == Lifecycle.Event.ON_START) session.setInBackground(false)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val last = messages.lastOrNull()
    val generating = last?.isGenerating == true
    val speakingId by voice.output.speakingMessageId.collectAsState()
    val speaking = speakingId != null
    LaunchedEffect(session, generating, speaking) { session.reply(generating, speaking) }

    val state by session.state.collectAsState()
    val partial by session.partial.collectAsState()
    val ready by session.ready.collectAsState()
    val error by session.error.collectAsState()
    val voiceBargeIn by session.voiceBargeIn.collectAsState()
    val understanding by session.understanding.collectAsState()
    val canSpeak = voice.output.availability.collectAsState().value == TtsAvailability.Ready
    val words = if (language == VoiceLanguage.DARIJA) ConversationWords.DARIJA else ConversationWords.ENGLISH
    // In Darija the replies need the Darija voice; any other voice would misread Arabic letters.
    val missingVoice = language != VoiceLanguage.ENGLISH && !voice.output.hasVoiceFor(language.code)

    val look = when {
        error != null -> OrbLook.Off
        state.paused || state.muted && state.phase == ConversationPhase.Listening -> OrbLook.Off
        !ready || understanding -> OrbLook.Thinking
        state.phase == ConversationPhase.Listening -> OrbLook.Listening
        state.phase == ConversationPhase.Thinking -> OrbLook.Thinking
        else -> OrbLook.Speaking
    }
    val title = when {
        error != null -> "Voice conversation stopped"
        state.paused -> "Paused"
        !ready -> "Getting ready"
        state.muted && state.phase == ConversationPhase.Listening -> "Microphone off"
        understanding -> words.understanding
        state.phase == ConversationPhase.Listening -> words.listening
        state.phase == ConversationPhase.Thinking -> words.thinking
        else -> words.speaking
    }
    val hint = when {
        error != null -> error.orEmpty()
        state.paused -> "Something else is using the sound. Tap Resume to carry on."
        !ready -> "Loading speech recognition"
        state.muted && state.phase == ConversationPhase.Listening -> "Turn the microphone on to talk."
        understanding -> ""
        state.phase == ConversationPhase.Listening -> words.saying
        state.muted || !voiceBargeIn -> "Tap the circle to interrupt."
        else -> "Speak or tap the circle to interrupt."
    }
    val caption = when {
        state.phase == ConversationPhase.Listening -> partial
        last != null && !last.isUser && last.text != ai.alal.app.mcp.ChatToolLoop.STATUS ->
            PhoneActionParser.strip(last.text).takeLast(CAPTION_CHARS)
        else -> ""
    }
    val busy = state.phase != ConversationPhase.Listening

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        val micLevel = session.micLevel.collectAsState()
        val outLevel = voice.output.level.collectAsState()
        ConversationOrb(
            look = look,
            level = {
                when (look) {
                    OrbLook.Listening -> micLevel.value
                    OrbLook.Speaking -> outLevel.value
                    else -> 0f
                }
            },
            onClick = if (busy && error == null) ({ session.interrupt() }) else null,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Spacer(Modifier.height(4.dp))
        Text(
            hint,
            style = MaterialTheme.typography.bodyMedium,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if ((!canSpeak || missingVoice) && error == null) {
            Text(
                if (missingVoice) "The Darija voice is not installed, so replies are not spoken properly. " +
                    "Download Piper Darija in Settings, Voice."
                else "No voice is installed, so replies are shown but not spoken. Add one in Settings, Voice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(120.dp).padding(top = 16.dp), contentAlignment = Alignment.TopCenter) {
            Text(
                caption,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.Top) {
            if (state.paused) {
                OutlinedButton(onClick = { session.resume() }, modifier = Modifier.height(64.dp)) { Text("Resume") }
            } else if (error == null) {
                LabelledControl(if (state.muted) "Unmute" else "Mute") {
                    FilledTonalIconButton(
                        onClick = { session.setMuted(!state.muted) },
                        modifier = Modifier.size(64.dp),
                        colors = if (state.muted) IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.inverseSurface,
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        ) else IconButtonDefaults.filledTonalIconButtonColors(),
                    ) {
                        Icon(
                            if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            contentDescription = if (state.muted) "Turn microphone on" else "Turn microphone off",
                        )
                    }
                }
            }
            LabelledControl("End") {
                FilledIconButton(
                    onClick = onClose,
                    modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Icon(Icons.Filled.CallEnd, contentDescription = "End voice conversation") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun LabelledControl(label: String, content: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        content()
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private enum class OrbLook { Listening, Thinking, Speaking, Off }

/**
 * The state indicator: a disc with two rings. The rings follow the loudness of whoever is
 * talking and breathe slowly while Alal thinks. Three flat circles, no blur or shadow, and
 * [level] is read while drawing so a new loudness value redraws without recomposing.
 */
@Composable
private fun ConversationOrb(look: OrbLook, level: () -> Float, onClick: (() -> Unit)?) {
    val context = LocalContext.current
    val motion = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val color = when (look) {
        OrbLook.Listening -> MaterialTheme.colorScheme.primary
        OrbLook.Thinking -> MaterialTheme.colorScheme.tertiary
        OrbLook.Speaking -> MaterialTheme.colorScheme.secondary
        OrbLook.Off -> MaterialTheme.colorScheme.outline
    }
    val breathe = if (motion && look == OrbLook.Thinking) {
        val t = rememberInfiniteTransition(label = "orb")
        t.animateFloat(0f, 0.6f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "breathe")
    } else null
    val description = when (look) {
        OrbLook.Listening -> "Listening"
        OrbLook.Thinking -> "Thinking"
        OrbLook.Speaking -> "Speaking. Tap to interrupt"
        OrbLook.Off -> "Not listening"
    }
    Canvas(
        Modifier
            .size(220.dp)
            .clip(CircleShape)
            .then(
                if (onClick != null) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "Interrupt",
                    onClick = onClick,
                ) else Modifier
            )
            .semantics { contentDescription = description }
    ) {
        val smooth = (breathe?.value ?: level()).coerceIn(0f, 1f)
        val core = size.minDimension * 0.27f
        val room = size.minDimension / 2f - core
        drawCircle(color.copy(alpha = 0.14f), radius = core + room * (0.35f + 0.65f * smooth))
        drawCircle(color.copy(alpha = 0.28f), radius = core + room * (0.12f + 0.45f * smooth))
        drawCircle(if (look == OrbLook.Off) color.copy(alpha = 0.6f) else color, radius = core)
    }
}

private const val CAPTION_CHARS = 220

/** The few words shown while talking, in the conversation's language. */
private data class ConversationWords(
    val listening: String,
    val understanding: String,
    val thinking: String,
    val speaking: String,
    val saying: String,
) {
    companion object {
        val ENGLISH = ConversationWords(
            "Listening", "Understanding", "Thinking", "Speaking", "Say something. Alal answers when you pause.",
        )
        val DARIJA = ConversationWords(
            "كنسمعك", "كنفهم شنو قلتي", "كنفكر", "كنهضر", "هضر معايا. غادي نجاوبك ملي تسكت.",
        )
    }
}
