package ai.alal.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.Role
import java.io.File

@Composable
fun ChatScreen(state: ChatState, controller: ChatController, onPickModel: () -> Unit) {
    when (val model = state.model) {
        ModelState.None -> ModelPrompt(
            AlalIcons.Chat, "Load a model to start",
            "Choose a GGUF model file on this computer. The model runs here and nothing you write leaves it.",
            "Choose a model file", onPickModel,
        )
        is ModelState.Loading -> LoadingModel(model.path)
        is ModelState.Failed -> ModelPrompt(
            AlalIcons.Error, "Couldn't load ${File(model.path).name}", model.reason,
            "Choose another file", onPickModel,
        )
        is ModelState.Ready -> Conversation(state, model.model.name, controller)
    }
}

@Composable
private fun Conversation(state: ChatState, modelName: String, controller: ChatController) {
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl),
        ) {
            Text(
                modelName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = controller::newChat, enabled = state.messages.isNotEmpty()) {
                Icon(AlalIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.s))
                Text("New chat")
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.messages.isEmpty()) {
                Text(
                    "Ask anything. The reply is written on this computer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(Space.xl),
                )
            } else {
                MessageList(state.messages)
            }
        }

        state.error?.let { ErrorBanner(it, controller::dismissError) }
        Composer(state.generating, onSend = controller::send, onStop = controller::stop)
    }
}

@Composable
private fun MessageList(messages: List<ChatMessage>) {
    val list = rememberLazyListState()
    val last = messages.last()
    // Follow the reply as it is written.
    LaunchedEffect(messages.size, last.text.length, last.thought?.length) {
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
                    Role.Assistant -> AssistantMessage(message)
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
private fun AssistantMessage(message: ChatMessage) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.widthIn(max = 760.dp)) {
        message.thought?.takeIf { it.isNotBlank() }?.let { Thought(message.id, it, message.thinking) }
        when {
            message.text.isNotEmpty() -> Text(message.text, style = MaterialTheme.typography.bodyLarge)
            message.streaming && message.thought.isNullOrBlank() ->
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        }
        val notes = buildList {
            if (message.stopped) add("Stopped")
            message.stats?.let { stats ->
                add("${stats.tokens} tokens")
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
    }
}

/** The model's reasoning: closed by default, opened with a click. */
@Composable
private fun Thought(id: Long, thought: String, thinking: Boolean) {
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
                if (open) AlalIcons.ExpandLess else AlalIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        if (open) {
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

@Composable
private fun Composer(generating: Boolean, onSend: (String) -> Unit, onStop: () -> Unit) {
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
        if (generating) {
            FilledIconButton(onClick = onStop, modifier = Modifier.size(Space.touch)) {
                Icon(AlalIcons.Stop, contentDescription = "Stop")
            }
        } else {
            FilledIconButton(onClick = ::send, enabled = draft.isNotBlank(), modifier = Modifier.size(Space.touch)) {
                Icon(AlalIcons.Send, contentDescription = "Send")
            }
        }
    }
}
