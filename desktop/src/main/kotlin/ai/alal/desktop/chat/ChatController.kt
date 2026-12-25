package ai.alal.desktop.chat

import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.app.data.ModelConfig
import ai.alal.app.viewmodel.splitThinking
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.data.DesktopMessageDao
import ai.alal.desktop.models.ImportCheck
import ai.alal.desktop.models.ModelFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class Role(val wire: String) { User("user"), Assistant("assistant") }

/** Speed of one reply. Numbers only. [tokens] is unknown for replies read back from storage. */
data class TurnStats(val tokens: Int?, val tokensPerSecond: Double?)

data class ChatMessage(
    val id: String,
    val role: Role,
    /** What is shown as the message: for the assistant, the answer without its reasoning. */
    val text: String,
    /** The model's reasoning, when it wrote any. */
    val thought: String? = null,
    /** The model is still reasoning and has not started the answer. */
    val thinking: Boolean = false,
    val streaming: Boolean = false,
    /** The person pressed Stop before the reply ended. */
    val stopped: Boolean = false,
    val stats: TurnStats? = null,
)

/** A saved conversation, as shown in the list. */
data class Conversation(val id: String, val title: String, val lastMessage: String, val timestamp: Long)

sealed interface ModelState {
    data object None : ModelState

    /** [checking] is true while the file's checksum is compared with the model list. */
    data class Loading(val path: String, val checking: Boolean = false) : ModelState

    /** [listed] is the model-list entry the file's checksum was verified against, if any. */
    data class Ready(val model: LoadedModel, val listed: ModelConfig? = null) : ModelState

    data class Failed(val path: String, val reason: String) : ModelState
}

data class ChatState(
    val model: ModelState = ModelState.None,
    /** Saved conversations, newest first. */
    val conversations: List<Conversation> = emptyList(),
    /** The open conversation, or null for a new one that has no messages yet. */
    val currentId: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val generating: Boolean = false,
    /** Why the last message got no reply, in words for the person. */
    val error: String? = null,
) {
    val canSend: Boolean get() = model is ModelState.Ready && !generating
}

/**
 * Everything the chat screen does, without any UI: load a model, keep the list of
 * conversations, send, stream the reply, stop. Conversations and messages are saved in the
 * encrypted database through the Android app's own DAO interface and entities.
 */
class ChatController(
    private val engine: ChatEngine,
    private val dao: DesktopMessageDao,
    private val scope: CoroutineScope,
    /** Where database and file work runs. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val settings: () -> AppSettings = { AppSettings() },
    /** The model list that imported files are checked against. */
    private val catalogue: () -> List<ModelConfig> = { emptyList() },
    private val nanoTime: () -> Long = System::nanoTime,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    private var turn = 0L
    private var job: Job? = null
    private var lastStamp = 0L

    @Volatile
    private var stopRequested = false

    init {
        scope.launch { refreshConversations() }
    }

    /**
     * Loads the model file at [path]. With [check], a file whose name is in the model list
     * must also have the list's checksum, or it is refused.
     */
    fun loadModel(path: String, check: Boolean = true) {
        val now = _state.value
        if (now.generating || now.model is ModelState.Loading) return
        val file = File(path)
        val entry = if (check && file.isFile) ModelFiles.entryFor(file, catalogue()) else null
        _state.update { it.copy(model = ModelState.Loading(path, checking = entry != null), error = null) }
        scope.launch {
            val result = try {
                var listed: ModelConfig? = null
                if (entry != null) {
                    when (withContext(io) { ModelFiles.check(file, catalogue()) }) {
                        is ImportCheck.Mismatch -> throw IllegalStateException(
                            "This file has the name of a model in Alal's list, but its contents are different. " +
                                "It may be damaged, cut short or changed. Get the file again."
                        )
                        is ImportCheck.Verified -> listed = entry
                        ImportCheck.NotListed -> Unit
                    }
                    _state.update { it.copy(model = ModelState.Loading(path)) }
                }
                val s = settings()
                ModelState.Ready(engine.load(path, EngineOptions(s.threads, s.contextTokens)), listed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ModelState.Failed(path, e.message ?: "The model could not be loaded.")
            }
            _state.update { it.copy(model = result) }
        }
    }

    fun send(input: String) {
        val text = input.trim()
        val before = _state.value
        if (text.isEmpty() || !before.canSend) return

        val isNew = before.currentId == null
        val sessionId = before.currentId ?: UUID.randomUUID().toString()
        val title = before.conversations.firstOrNull { it.id == sessionId }?.title ?: titleFrom(text)
        val userId = UUID.randomUUID().toString()
        val replyId = UUID.randomUUID().toString()
        val options = settings()
        val history = buildList {
            if (options.systemPrompt.isNotBlank()) add("system" to options.systemPrompt.trim())
            before.messages.filter { it.text.isNotEmpty() }.forEach { add(it.role.wire to it.text) }
            add(Role.User.wire to text)
        }
        _state.update {
            it.copy(
                currentId = sessionId,
                messages = it.messages +
                    ChatMessage(userId, Role.User, text) +
                    ChatMessage(replyId, Role.Assistant, "", streaming = true),
                generating = true,
                error = null,
            )
        }
        val myTurn = ++turn
        stopRequested = false

        job = scope.launch {
            val sentAt = stamp()
            withContext(io) {
                if (isNew) dao.insertSession(ChatSessionEntity(sessionId, title, preview(text), sentAt))
                else dao.updateSession(sessionId, title, preview(text), sentAt)
                dao.insertMessage(MessageEntity(id = userId, sessionId = sessionId, text = text, isUser = true, timestamp = sentAt))
            }
            refreshConversations()

            val markers = engine.thinkingMarkers()
            val raw = StringBuilder()
            var pieces = 0
            val startedAt = nanoTime()
            var firstAt = 0L
            var lastAt = 0L
            var failure: String? = null
            try {
                engine.reply(history, temperature = options.temperature).collect { piece ->
                    lastAt = nanoTime()
                    if (pieces == 0) firstAt = lastAt
                    pieces++
                    raw.append(piece)
                    val split = splitThinking(raw.toString(), markers.start, markers.ends, markers.supported)
                    edit(replyId) {
                        it.copy(text = split.text, thought = split.thought, thinking = split.thought != null && !split.closed)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: "The model stopped unexpectedly."
            }
            if (turn != myTurn) return@launch

            val seconds = (lastAt - firstAt) / 1e9
            val speed = if (pieces > 1 && seconds > 0) (pieces - 1) / seconds else null
            val reply = _state.value.messages.firstOrNull { it.id == replyId }
                ?.takeIf { it.text.isNotEmpty() || !it.thought.isNullOrEmpty() }
                ?.copy(streaming = false, thinking = false, stopped = stopRequested, stats = TurnStats(pieces, speed))
            if (reply != null) {
                val doneAt = stamp()
                withContext(io) {
                    dao.insertMessage(
                        MessageEntity(
                            id = replyId, sessionId = sessionId, text = reply.text, isUser = false, timestamp = doneAt,
                            thought = reply.thought, generationTimeMs = (lastAt - startedAt) / 1_000_000, tokensPerSecond = speed,
                        )
                    )
                    if (reply.text.isNotEmpty()) dao.updateSession(sessionId, title, preview(reply.text), doneAt)
                }
            }
            if (turn != myTurn) return@launch
            _state.update { s ->
                // Nothing came back: leave no empty bubble behind.
                val finished = s.messages.mapNotNull { m -> if (m.id == replyId) reply else m }
                s.copy(messages = finished, generating = false, error = failure)
            }
            refreshConversations()
        }
    }

    /** Ends the running reply and keeps what was written so far. */
    fun stop() {
        if (!_state.value.generating) return
        stopRequested = true
        engine.stop()
    }

    /** Starts an empty conversation. It is saved when its first message is sent. */
    fun newChat() {
        interrupt()
        _state.update { it.copy(currentId = null, messages = emptyList(), error = null) }
        resetEngine()
    }

    /** Opens a saved conversation. A reply that is still being written is dropped. */
    fun open(id: String) {
        if (_state.value.currentId == id) return
        interrupt()
        _state.update { it.copy(currentId = id, messages = emptyList(), error = null) }
        scope.launch {
            val rows = withContext(io) { dao.messages(id) }
            _state.update { s -> if (s.currentId == id) s.copy(messages = rows.map(::toChat)) else s }
        }
        resetEngine()
    }

    fun rename(id: String, title: String) {
        val clean = title.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)
        val conversation = _state.value.conversations.firstOrNull { it.id == id } ?: return
        if (clean.isEmpty() || clean == conversation.title) return
        scope.launch {
            withContext(io) { dao.updateSession(id, clean, conversation.lastMessage, conversation.timestamp) }
            refreshConversations()
        }
    }

    /** Removes a conversation and all its messages from this computer. */
    fun delete(id: String) {
        if (_state.value.currentId == id) {
            interrupt()
            _state.update { it.copy(currentId = null, messages = emptyList(), error = null) }
            resetEngine()
        }
        scope.launch {
            withContext(io) {
                dao.deleteMessagesForSession(id)
                dao.deleteSession(id)
            }
            refreshConversations()
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    private fun interrupt() {
        turn++
        if (_state.value.generating) engine.stop()
        job?.cancel()
        job = null
        _state.update { it.copy(generating = false) }
    }

    private fun resetEngine() {
        scope.launch {
            try { engine.reset() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    private suspend fun refreshConversations() {
        val rows = withContext(io) { dao.sessions() }
        _state.update { s -> s.copy(conversations = rows.map { Conversation(it.id, it.title, it.lastMessage, it.timestamp) }) }
    }

    private fun toChat(row: MessageEntity) = ChatMessage(
        id = row.id,
        role = if (row.isUser) Role.User else Role.Assistant,
        text = row.text,
        thought = row.thought,
        stats = row.tokensPerSecond?.let { TurnStats(null, it) },
    )

    /** A time later than every one given before, so messages keep their order. */
    private fun stamp(): Long {
        lastStamp = maxOf(clock(), lastStamp + 1)
        return lastStamp
    }

    private inline fun edit(id: String, change: (ChatMessage) -> ChatMessage) {
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == id) change(it) else it }) }
    }

    companion object {
        const val MAX_TITLE = 80
        private const val TITLE_FROM_MESSAGE = 48
        private const val PREVIEW = 120

        /** A conversation's first title: the start of its first message, on one line. */
        fun titleFrom(message: String): String {
            val line = message.replace(Regex("\\s+"), " ").trim()
            return if (line.length <= TITLE_FROM_MESSAGE) line else line.take(TITLE_FROM_MESSAGE - 1).trimEnd() + "…"
        }

        private fun preview(text: String) = text.replace(Regex("\\s+"), " ").trim().take(PREVIEW)
    }
}
