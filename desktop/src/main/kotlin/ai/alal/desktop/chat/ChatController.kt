package ai.alal.desktop.chat

import ai.alal.app.viewmodel.splitThinking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Role(val wire: String) { User("user"), Assistant("assistant") }

/** Speed of one reply. Numbers only. */
data class TurnStats(val tokens: Int, val tokensPerSecond: Double?)

data class ChatMessage(
    val id: Long,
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

sealed interface ModelState {
    data object None : ModelState
    data class Loading(val path: String) : ModelState
    data class Ready(val model: LoadedModel) : ModelState
    data class Failed(val path: String, val reason: String) : ModelState
}

data class ChatState(
    val model: ModelState = ModelState.None,
    val messages: List<ChatMessage> = emptyList(),
    val generating: Boolean = false,
    /** Why the last message got no reply, in words for the person. */
    val error: String? = null,
) {
    val canSend: Boolean get() = model is ModelState.Ready && !generating
}

/**
 * Everything the chat screen does, without any UI: load a model, send, stream the reply,
 * stop, start over. The conversation is kept in memory only.
 */
class ChatController(
    private val engine: ChatEngine,
    private val scope: CoroutineScope,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    private var nextId = 1L
    private var turn = 0L
    private var job: Job? = null

    @Volatile
    private var stopRequested = false

    fun loadModel(path: String) {
        val now = _state.value
        if (now.generating || now.model is ModelState.Loading) return
        _state.update { it.copy(model = ModelState.Loading(path), error = null) }
        scope.launch {
            val result = try {
                ModelState.Ready(engine.load(path))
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
        if (text.isEmpty() || !_state.value.canSend) return

        val replyId = nextId + 1
        val history = _state.value.messages
            .filter { it.text.isNotEmpty() }
            .map { it.role.wire to it.text } + (Role.User.wire to text)
        _state.update {
            it.copy(
                messages = it.messages +
                    ChatMessage(nextId, Role.User, text) +
                    ChatMessage(replyId, Role.Assistant, "", streaming = true),
                generating = true,
                error = null,
            )
        }
        nextId += 2
        val myTurn = ++turn
        stopRequested = false

        job = scope.launch {
            val markers = engine.thinkingMarkers()
            val raw = StringBuilder()
            var pieces = 0
            var firstAt = 0L
            var lastAt = 0L
            var failure: String? = null
            try {
                engine.reply(history).collect { piece ->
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
            val stats = if (pieces == 0) null else TurnStats(pieces, if (pieces > 1 && seconds > 0) (pieces - 1) / seconds else null)
            _state.update { s ->
                val finished = s.messages.mapNotNull { m ->
                    when {
                        m.id != replyId -> m
                        // Nothing came back: leave no empty bubble behind.
                        m.text.isEmpty() && m.thought.isNullOrEmpty() -> null
                        else -> m.copy(streaming = false, thinking = false, stopped = stopRequested, stats = stats)
                    }
                }
                s.copy(messages = finished, generating = false, error = failure)
            }
        }
    }

    /** Ends the running reply and keeps what was written so far. */
    fun stop() {
        if (!_state.value.generating) return
        stopRequested = true
        engine.stop()
    }

    fun newChat() {
        turn++
        if (_state.value.generating) engine.stop()
        job?.cancel()
        job = null
        _state.update { it.copy(messages = emptyList(), generating = false, error = null) }
        scope.launch {
            try { engine.reset() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    private inline fun edit(id: Long, change: (ChatMessage) -> ChatMessage) {
        _state.update { s -> s.copy(messages = s.messages.map { if (it.id == id) change(it) else it }) }
    }
}
