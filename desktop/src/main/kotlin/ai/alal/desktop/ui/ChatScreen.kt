package ai.alal.desktop.ui

import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.runtime.collectAsState
import ai.alal.app.voice.SpeechText
import ai.alal.app.voice.conversation.ConversationPhase
import ai.alal.desktop.voice.DictationState
import ai.alal.desktop.voice.SpeakerState
import ai.alal.desktop.voice.TalkState
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.desktop.voice.VoiceState

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatMessage
import ai.alal.desktop.chat.ChatState
import ai.alal.desktop.chat.Conversation
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.Role
import ai.alal.desktop.models.ChatModels
import ai.alal.desktop.net.DownloadState
import java.io.File

/** Which of the chat screen's dialogs is open. Kept outside the screen so it can be shown from code. */
class ChatUi {
    var renaming by mutableStateOf<Conversation?>(null)
    var deleting by mutableStateOf<Conversation?>(null)

    /** The voice feature whose missing pack is being offered. */
    var need by mutableStateOf<VoiceNeed?>(null)
}

/** What the chat screen needs from the document library. */
class ChatDocuments(
    /** Documents in the library. The "use documents" switch shows when there is at least one. */
    val count: Int,
    /** A summary of a conversation was just written. */
    val summaryReady: Boolean,
    val onSummarize: (Conversation) -> Unit,
    val onViewSummary: () -> Unit,
)

/** Saved conversations on the left, the open one on the right. */
@Composable
fun ChatScreen(
    state: ChatState, controller: ChatController, onPickModel: () -> Unit, ui: ChatUi, center: VoiceCenter, documents: ChatDocuments,
    session: Session, downloads: Map<String, DownloadState>, networkAllowed: Boolean, onOpenModels: () -> Unit,
) {
    val voice = ChatVoice(
        center,
        center.state.collectAsState().value,
        center.speaker.state.collectAsState().value,
        center.dictation.state.collectAsState().value,
        center.conversation.state.collectAsState().value,
        onNeed = { ui.need = it },
    )
    Row(Modifier.fillMaxSize()) {
        ConversationList(state, controller, ui)
        Divider()
        ConversationPane(state, controller, onPickModel, documents, voice) { ChatModelOffer(state, session, downloads, networkAllowed, onOpenModels) }
    }
    ui.need?.let { need ->
        VoiceNeedDialog(
            need, session, downloads, networkAllowed, hasVoice = voice.voice.voice != null, hasRecognition = voice.voice.recognition != null,
            onClose = { ui.need = null },
        )
    }
}

@Composable
private fun ConversationList(state: ChatState, controller: ChatController, ui: ChatUi) {
    var renaming by ui::renaming
    var deleting by ui::deleting

    Column(Modifier.width(264.dp).fillMaxHeight().padding(vertical = Space.l)) {
        Text("Chat", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = Space.l))
        Spacer(Modifier.size(Space.m))
        OutlinedButton(
            onClick = controller::newChat,
            enabled = state.currentId != null || state.messages.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l),
        ) {
            Icon(AlalIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.s))
            Text("New chat")
        }
        Spacer(Modifier.size(Space.m))
        if (state.conversations.isEmpty()) {
            Text(
                "Conversations you have are saved here, encrypted on this computer.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.l),
            )
        } else {
            LazyColumn(contentPadding = PaddingValues(horizontal = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                items(state.conversations, key = { it.id }) { conversation ->
                    val selected = conversation.id == state.currentId
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background)
                            .clickable { controller.open(conversation.id) }
                            .padding(horizontal = Space.s, vertical = Space.s),
                    ) {
                        Text(
                            conversation.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            Row {
                                TextButton(onClick = { renaming = conversation }) { Text("Rename") }
                                TextButton(onClick = { deleting = conversation }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    renaming?.let { conversation ->
        var title by remember(conversation.id) { mutableStateOf(conversation.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename conversation") },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(ChatController.MAX_TITLE) },
                    label = { Text("Name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = { controller.rename(conversation.id, title); renaming = null },
                    enabled = title.isNotBlank(),
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }

    deleting?.let { conversation ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${conversation.title}”?") },
            text = { Text("This conversation and all its messages are removed from this computer. This can't be undone.") },
            confirmButton = {
                Button(
                    onClick = { controller.delete(conversation.id); deleting = null },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Delete conversation") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep conversation") } },
        )
    }
}

@Composable
private fun HeaderSwitch(label: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Switch(checked = on, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun ConversationPane(state: ChatState, controller: ChatController, onPickModel: () -> Unit, documents: ChatDocuments, voice: ChatVoice, modelOffer: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        val model = state.model
        val open = state.conversations.firstOrNull { it.id == state.currentId }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(top = Space.l, bottom = Space.xs),
        ) {
            Text(
                when (model) {
                    is ModelState.Ready -> model.model.name
                    is ModelState.Loading -> loadingText(model)
                    else -> "No model loaded"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (open != null && state.messages.isNotEmpty()) {
                OutlinedButton(onClick = { documents.onSummarize(open) }, enabled = state.canUseModel) { Text("Summarize") }
            }
        }
        // The switches have a line of their own, so the model's name keeps its room.
        if (state.webAvailable || state.cloudAvailable != null || documents.count > 0) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Space.l),
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.xs),
            ) {
                if (state.webAvailable) HeaderSwitch("Search the web", state.useWeb, onChange = controller::setUseWeb)
                if (state.cloudAvailable != null) HeaderSwitch("Cloud model", state.useCloud, !state.busy, controller::setUseCloud)
                if (documents.count > 0) HeaderSwitch("Answer from documents", state.useDocuments, onChange = controller::setUseDocuments)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.messages.isEmpty()) {
                val missing = !state.useCloud && (model is ModelState.None || model is ModelState.Failed)
                if (missing) Box(Modifier.align(Alignment.Center).padding(Space.xl).widthIn(max = 480.dp)) { modelOffer() }
                else Text(
                    if (state.useCloud) "Ask anything. ${state.cloudAvailable} writes the reply, so this chat leaves this computer."
                    else if (model is ModelState.Ready) "Ask anything. The reply is written on this computer."
                    else "Load a model to start. It runs on this computer and nothing you write leaves it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(Space.xl).widthIn(max = 420.dp),
                )
            } else {
                MessageList(state.messages, voice)
            }
        }

        state.error?.let { ErrorBanner(it, controller::dismissError) }
        if (documents.summaryReady && state.task == null) {
            Notice("The summary is saved with your documents.", "View summary", documents.onViewSummary)
        }
        VoiceBar(voice, canStart = state.canSend)
        state.task?.let { Notice("$it. Chat waits until it is done.", "Stop", controller::stop) }
        if (state.generatingElsewhere) {
            val title = state.conversations.firstOrNull { it.id == state.generatingId }?.title
            Notice(
                "A reply is still being written in ${if (title != null) "“$title”" else "another conversation"}. " +
                    "It is saved there. You can write here when it is done.",
                "Stop", controller::stop,
            )
        }
        if (state.useCloud) {
            Notice("Replies come from ${state.cloudAvailable}. This chat is sent there, earlier messages included.", "Use this computer") { controller.setUseCloud(false) }
        }
        when (if (state.useCloud) null else model) {
            null, is ModelState.Ready -> Composer(state.busy, canStop = state.generating && !state.generatingElsewhere, onSend = controller::send, onStop = controller::stop, voice = voice)
            is ModelState.Loading -> ModelBar {
                val loading = model as ModelState.Loading
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.m))
                Text(
                    loadingText(loading) + if (loading.checking) ". Checking it against the model list." else ". Large models can take a minute.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            is ModelState.Failed -> ModelBar {
                val failed = model as ModelState.Failed
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text("Couldn't load ${File(failed.path).name}", style = MaterialTheme.typography.titleSmall)
                    Text(failed.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(Space.l))
                if (failed.canForce) {
                    OutlinedButton(onClick = { controller.loadModel(failed.path, force = true) }) { Text("Load anyway") }
                    Spacer(Modifier.width(Space.s))
                }
                Button(onClick = onPickModel) { Text("Choose another file") }
            }
            ModelState.None -> ModelBar {
                Text("No model is loaded.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Button(onClick = onPickModel) {
                    Icon(AlalIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Space.s))
                    Text("Choose a model file")
                }
            }
        }
    }
}

/** In place of the first message while there is no model: the recommended one, to download or load here. */
@Composable
private fun ChatModelOffer(state: ChatState, session: Session, downloads: Map<String, DownloadState>, networkAllowed: Boolean, onOpenModels: () -> Unit) {
    val entry = ChatModels.offered.firstOrNull() ?: return
    val offer = remember(entry) { session.offers.chat(entry) }
    val file = session.modelFile(entry)
    val here = remember(downloads[offer.id] == null, session.filesVersion) { file.isFile }
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(
            "Chat needs a model. It runs on this computer and nothing you write leaves it.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OfferRow(
            offer, session, downloads, networkAllowed,
            here = if (!here) null else ({ OutlinedButton(onClick = { session.chat.loadModel(file.path, check = true) }, enabled = !state.busy) { Text("Load this model") } }),
        )
        TextButton(onClick = onOpenModels) { Text("See all ${ChatModels.offered.size} models") }
    }
}

/** Takes the composer's place while there is no model to write to. */
@Composable
private fun ModelBar(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.l),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(Space.l), content = content)
    }
}

@Composable
private fun MessageList(messages: List<ChatMessage>, voice: ChatVoice) {
    val list = rememberLazyListState()
    val last = messages.last()
    // Follow the reply as it is written.
    LaunchedEffect(messages.size, last.id, last.text.length, last.thought?.length) {
        list.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2)
    }
    SelectionContainer {
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(horizontal = Space.xl, vertical = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.l),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(messages, key = { it.id }) { message ->
                when (message.role) {
                    Role.User -> UserMessage(message)
                    Role.Assistant -> AssistantMessage(message, voice)
                }
            }
        }
    }
}

@Composable
private fun UserMessage(message: ChatMessage) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.widthIn(max = 620.dp),
        ) {
            Text(
                message.text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m),
            )
        }
    }
}

@Composable
private fun AssistantMessage(message: ChatMessage, voice: ChatVoice) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.widthIn(max = 760.dp)) {
        message.thought?.takeIf { it.isNotBlank() }?.let { Thought(message.id, it, message.thinking) }
        when {
            message.text.isNotEmpty() -> Text(message.text, style = MaterialTheme.typography.bodyLarge)
            message.streaming && message.thought.isNullOrBlank() ->
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        }
        if (!message.streaming && message.sources.isNotEmpty()) {
            Text(
                (if (message.sources.size == 1) "Source: " else "Sources: ") + message.sources.joinToString(", "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        message.webNote?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val notes = buildList {
            message.cloudModel?.let { add("Cloud: $it") }
            if (message.stopped) add("Stopped")
            message.stats?.let { stats ->
                stats.tokens?.let { add("$it tokens") }
                stats.tokensPerSecond?.let { add("%.1f tokens/s".format(it)) }
            }
        }
        if (!message.streaming && notes.isNotEmpty()) {
            Text(
                notes.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!message.streaming && message.text.isNotBlank() && voice.voice.output && !voice.talk.active) {
            val reading = voice.speaker.speakingId == message.id
            TextButton(
                onClick = {
                    if (reading) voice.center.speaker.stop()
                    else if (voice.voice.voice == null) voice.onNeed(VoiceNeed.ReadAloud)
                    else voice.center.speaker.speak(message.id, message.text)
                },
                contentPadding = PaddingValues(horizontal = Space.s),
            ) {
                Icon(if (reading) AlalIcons.Stop else AlalIcons.Speak, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.xs))
                Text(if (reading) "Stop reading" else "Read aloud")
            }
        }
    }
}

/**
 * The model's reasoning: closed by default, opened with a click. While it is being written it
 * is shown open, so that a model that never marks the end of its reasoning (and whose
 * "reasoning" is in fact the answer) is readable as it arrives, not only at the end.
 */
@Composable
private fun Thought(id: String, thought: String, thinking: Boolean) {
    var open by remember(id) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(onClickLabel = if (open) "Hide reasoning" else "Show reasoning") { open = !open }
                .padding(vertical = Space.xs, horizontal = Space.xs),
        ) {
            Text(
                if (thinking) "Thinking…" else "Reasoning",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                if (open || thinking) AlalIcons.ExpandLess else AlalIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        if (open || thinking) {
            Text(
                thought.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Space.xs),
            )
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.s),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = Space.l, end = Space.s)) {
            Icon(AlalIcons.Error, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.m))
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = Space.m))
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

/** One line about something going on, with one thing to do about it. */
@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.s),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = Space.l, end = Space.s)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = Space.m))
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/** What the chat screen shows of voice, and the way to act on it. */
class ChatVoice(
    val center: VoiceCenter,
    val voice: VoiceState,
    val speaker: SpeakerState,
    val dictation: DictationState,
    val talk: TalkState,
    /** Offers the pack a feature is missing. */
    val onNeed: (VoiceNeed) -> Unit,
)

/** Above the message box: voice problems, what is being heard, and conversation mode's state. */
@Composable
private fun VoiceBar(voice: ChatVoice, canStart: Boolean) {
    val center = voice.center
    (voice.talk.problem ?: voice.dictation.problem ?: voice.speaker.problem)?.let { problem ->
        ErrorBanner(problem) {
            center.conversation.dismissProblem()
            center.dictation.dismissProblem()
            center.speaker.dismissProblem()
        }
    }
    val talk = voice.talk
    when {
        talk.active -> {
            val now = talk.conversation
            val label = when {
                now.paused -> "Conversation paused"
                now.muted -> "Microphone off"
                now.phase == ConversationPhase.Listening -> "Listening"
                now.phase == ConversationPhase.Thinking -> "Thinking"
                else -> "Speaking"
            }
            val detail = when {
                now.paused || now.muted -> ""
                now.phase == ConversationPhase.Listening -> talk.heard.ifEmpty { "Say something." }
                now.phase == ConversationPhase.Speaking && talk.bargeIn -> "Start talking to interrupt."
                else -> ""
            }
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.s),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs)) {
                    Icon(AlalIcons.Voice, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Space.s))
                    Text(label, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.width(Space.m))
                    Text(detail, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.weight(1f))
                    TextButton(onClick = { center.conversation.mute(!now.muted) }) { Text(if (now.muted) "Turn microphone on" else "Turn microphone off") }
                    TextButton(onClick = { center.conversation.pause(!now.paused) }) { Text(if (now.paused) "Resume" else "Pause") }
                    TextButton(onClick = center.conversation::end) { Text("End conversation") }
                }
            }
        }
        voice.dictation.listening -> Text(
            "Listening… " + voice.dictation.heard,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            modifier = Modifier.padding(horizontal = Space.xl).padding(bottom = Space.s),
        )
        voice.voice.output && voice.voice.microphone -> Row(Modifier.fillMaxWidth().padding(horizontal = Space.xl), horizontalArrangement = Arrangement.End) {
            val complete = voice.voice.canSpeak && voice.voice.canListen
            TextButton(onClick = { if (complete) center.conversation.start() else voice.onNeed(VoiceNeed.Conversation) }, enabled = canStart || !complete) {
                Text("Start conversation mode")
            }
        }
    }
}

/** [generating]: the model is busy, nothing can be sent. [canStop]: it is busy with a reply here. */
@Composable
private fun Composer(generating: Boolean, canStop: Boolean, onSend: (String) -> Unit, onStop: () -> Unit, voice: ChatVoice) {
    var draft by remember { mutableStateOf("") }
    fun send() {
        if (generating || draft.isBlank()) return
        onSend(draft)
        draft = ""
    }
    Row(
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl).padding(bottom = Space.l),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = { Text("Message") },
            maxLines = 6,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                // Enter sends; Shift+Enter starts a new line.
                if (event.key == Key.Enter && !event.isShiftPressed) {
                    if (event.type == KeyEventType.KeyDown) send()
                    true
                } else {
                    false
                }
            },
        )
        Spacer(Modifier.width(Space.m))
        if (voice.voice.microphone && !voice.talk.active) {
            // Push to talk: one click starts listening, the next puts what was said in the box.
            val listening = voice.dictation.listening
            Tip(if (listening) "Stop listening" else "Speak a message") {
                FilledTonalIconButton(
                    onClick = {
                        if (listening) voice.center.dictation.stop()
                        else if (!voice.voice.canListen) voice.onNeed(VoiceNeed.Microphone)
                        else voice.center.dictation.start { said -> draft = SpeechText.joinDictation(draft, said) }
                    },
                    modifier = Modifier.size(Space.touch),
                ) {
                    Icon(
                        if (listening) AlalIcons.Stop else AlalIcons.Voice,
                        contentDescription = if (listening) "Stop listening" else "Speak a message",
                    )
                }
            }
            Spacer(Modifier.width(Space.m))
        }
        if (canStop) {
            Tip("Stop writing") {
                FilledIconButton(onClick = onStop, modifier = Modifier.size(Space.touch)) {
                    Icon(AlalIcons.Stop, contentDescription = "Stop writing")
                }
            }
        } else {
            Tip("Send message") {
                FilledIconButton(onClick = ::send, enabled = draft.isNotBlank() && !generating, modifier = Modifier.size(Space.touch)) {
                    Icon(AlalIcons.Send, contentDescription = "Send message")
                }
            }
        }
    }
}
