package ai.alal.desktop.voice

import ai.alal.app.voice.conversation.BargeInDetector
import ai.alal.app.voice.conversation.ConversationEffect
import ai.alal.app.voice.conversation.ConversationEvent
import ai.alal.app.voice.conversation.ConversationMachine
import ai.alal.app.voice.conversation.ConversationState
import ai.alal.app.voice.conversation.TranscriptText
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DictationState(
    val listening: Boolean = false,
    /** What has been heard so far. Shown while listening; kept in memory only. */
    val heard: String = "",
    val problem: String? = null,
)

/**
 * Push-to-talk: listens from [start] to [stop] and hands back what was said. The sound goes
 * from the microphone straight to the recogniser, in memory; none of it is kept.
 */
class Dictation(
    private val scope: CoroutineScope,
    private val microphone: Microphone,
    /** A recogniser for the installed pack, or null when there is none. */
    private val recognizer: () -> TurnRecognizer?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(DictationState())
    val state: StateFlow<DictationState> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var wanted = false

    /** Starts listening. [onText] gets what was said once [stop] is called. */
    fun start(onText: (String) -> Unit) {
        if (_state.value.listening) return
        wanted = true
        _state.value = DictationState(listening = true)
        job = scope.launch {
            var said = ""
            var problem: String? = null
            try {
                said = withContext(io) { listen() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                problem = e.message ?: "Listening failed."
            } finally {
                _state.value = DictationState(problem = problem)
            }
            if (TranscriptText.hasWords(said)) onText(said)
        }
    }

    /** Ends listening; the text arrives through the callback given to [start]. */
    fun stop() {
        wanted = false
    }

    /** Ends listening and throws away what was heard. */
    fun cancel() {
        wanted = false
        job?.cancel()
        job = null
        _state.value = DictationState()
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    private fun listen(): String {
        val recognizer = recognizer()
            ?: throw IllegalStateException("No speech recognition pack is installed. Get one on the Voice screen.")
        val said = StringBuilder()
        try {
            microphone.open().use { mic ->
                val frame = FloatArray(Microphone.FRAME)
                while (wanted) {
                    val n = mic.read(frame)
                    if (n < 0) break
                    if (n == 0) continue
                    val heard = TranscriptText.tidy(recognizer.accept(frame, n))
                    _state.update { if (it.listening) it.copy(heard = heard) else it }
                    // This kind stops hearing at its length limit: write that part down and go on.
                    if (!recognizer.streaming && recognizer.turnEnded()) said.append(' ').append(recognizer.finish())
                }
            }
            return TranscriptText.tidy(said.append(' ').append(recognizer.finish()).toString().trim())
        } finally {
            recognizer.release()
        }
    }
}

data class TalkState(
    /** Conversation mode is on. */
    val active: Boolean = false,
    /** Listening, thinking or speaking, muted, paused: the shared conversation state. */
    val conversation: ConversationState = ConversationState(),
    /** What is being heard in this turn. In memory only. */
    val heard: String = "",
    /** Someone starting to speak ends the reply. False when the voice activity model is missing. */
    val bargeIn: Boolean = false,
    val problem: String? = null,
)

/**
 * Hands-free conversation: listen, send what was said, read the reply aloud, listen again.
 * Every decision is made by the Android app's shared ConversationMachine; this class only
 * feeds it what happens (something was heard, the reply's progress, someone speaking over
 * the reply) and carries out what it asks for.
 */
class ConversationLoop(
    private val scope: CoroutineScope,
    private val chat: ChatController,
    private val speaker: Speaker,
    private val microphone: Microphone,
    private val recognizer: () -> TurnRecognizer?,
    private val detector: () -> SpeechDetector?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val replyTimeoutMs: Long = 8_000,
) {
    private val _state = MutableStateFlow(TalkState())
    val state: StateFlow<TalkState> = _state.asStateFlow()

    private var micJob: Job? = null
    private var watchJob: Job? = null
    private var timeoutJob: Job? = null
    private var pending: String? = null
    @Volatile
    private var reading = false

    /** The newest reply there was when this turn was sent: only a newer one is this turn's reply. */
    @Volatile
    private var replyBefore: String? = null

    /** The model has begun this turn's reply. Until then there is nothing to finish reading. */
    @Volatile
    private var replyStarted = false

    @Volatile
    private var freshTurn = false

    fun start() {
        if (_state.value.active) return
        if (!chat.state.value.canSend) {
            _state.value = TalkState(problem = "Conversation mode needs a loaded model that is not busy.")
            return
        }
        _state.value = TalkState(active = true)
        watchJob = scope.launch {
            combine(chat.state, speaker.state) { c, s -> c to s }.collect { (c, s) ->
                if (!_state.value.active) return@collect
                // The reply being written in the open conversation is read as it grows.
                val reply = c.messages.lastOrNull()?.takeIf { it.role == Role.Assistant }
                // What is said is sent from another thread, and the speaker's own state wakes this collector
                // before the model has started: a reply is finished only once it has begun.
                val mine = reply?.takeIf { it.id != replyBefore }
                if (reading && (c.generating || mine != null)) replyStarted = true
                if (reading && mine != null && c.generatingId == c.currentId && c.generating) speaker.push(mine.text)
                if (reading && replyStarted && !c.generating) {
                    reading = false
                    speaker.finish(mine?.text.orEmpty())
                }
                val nowSpeaking = speaker.state.value.speakingId != null && (speaker.state.value.audible || !c.generating)
                dispatch(ConversationEvent.Reply(generating = c.generating, speaking = nowSpeaking))
                if (s.problem != null) fail(s.problem)
            }
        }
        micJob = scope.launch {
            try {
                withContext(io) { listen() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                fail(e.message ?: "Listening failed.")
            }
        }
    }

    /** Leaves conversation mode. A reply being written goes on; reading it aloud stops. */
    fun end() {
        micJob?.cancel()
        watchJob?.cancel()
        timeoutJob?.cancel()
        micJob = null
        watchJob = null
        timeoutJob = null
        reading = false
        pending = null
        speaker.stop()
        _state.update { TalkState(problem = it.problem) }
    }

    fun mute(on: Boolean) = dispatch(ConversationEvent.Mute(on, _state.value.heard))

    fun pause(on: Boolean) = dispatch(ConversationEvent.Pause(on))

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    private fun fail(reason: String) {
        _state.update { it.copy(problem = reason) }
        end()
    }

    /** Gives the shared machine an event and does what it asks. */
    @Synchronized
    private fun dispatch(event: ConversationEvent) {
        val before = _state.value
        if (!before.active) return
        if (event is ConversationEvent.Mute && event.on) pending = event.heard
        val step = ConversationMachine.reduce(before.conversation, event)
        _state.update { it.copy(conversation = step.state) }
        for (effect in step.effects) {
            when (effect) {
                ConversationEffect.Send -> {
                    val text = pending.orEmpty()
                    pending = null
                    scope.launch { send(text) }
                }
                ConversationEffect.StopReply -> scope.launch {
                    reading = false
                    chat.stop()
                    speaker.stop()
                }
                ConversationEffect.FreshTurn -> {
                    freshTurn = true
                    _state.update { it.copy(heard = "") }
                }
            }
        }
    }

    private fun send(text: String) {
        if (!_state.value.active) return
        if (!chat.state.value.canSend) {
            fail("The model is busy or not loaded, so what you said was not sent.")
            return
        }
        replyBefore = chat.state.value.messages.lastOrNull { it.role == Role.Assistant }?.id
        replyStarted = false
        reading = true
        speaker.startStream(SPEAKING_ID)
        chat.send(text)
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(replyTimeoutMs)
            // No reply began: there is nothing to read, so the speaker is released.
            if (reading && !replyStarted) {
                reading = false
                speaker.finish("")
            }
            dispatch(ConversationEvent.ReplyTimeout)
        }
    }

    private fun listen() {
        val recognizer = recognizer()
            ?: throw IllegalStateException("No speech recognition pack is installed. Get one on the Voice screen.")
        val speech = detector()
        _state.update { it.copy(bargeIn = speech != null) }
        // Speakers, not a headset, are assumed: more speech is needed before a reply is cut off.
        val bargeIn = BargeInDetector(BargeInDetector.SPEAKER_MS)
        try {
            microphone.open().use { mic ->
                val frame = FloatArray(Microphone.FRAME)
                while (_state.value.active) {
                    val n = mic.read(frame)
                    if (n < 0) break
                    if (n == 0) continue
                    if (freshTurn) {
                        freshTurn = false
                        recognizer.reset()
                        speech?.reset()
                        bargeIn.reset()
                    }
                    val now = _state.value.conversation
                    if (now.transcribing) {
                        val heard = TranscriptText.tidy(recognizer.accept(frame, n))
                        _state.update { it.copy(heard = heard) }
                        if (recognizer.turnEnded()) {
                            val said = TranscriptText.tidy(recognizer.finish())
                            if (TranscriptText.hasWords(said)) {
                                pending = said
                                dispatch(ConversationEvent.Heard(said))
                            }
                        }
                    } else if (now.watchingForBargeIn && speech != null) {
                        if (bargeIn.onFrame(speech.speech(frame, n), Microphone.FRAME_MS)) {
                            bargeIn.reset()
                            dispatch(ConversationEvent.BargeIn)
                        }
                    }
                }
            }
        } finally {
            recognizer.release()
            speech?.release()
        }
    }

    companion object {
        /** What the speaker is reading in conversation mode. */
        const val SPEAKING_ID = "conversation"
    }
}
