package ai.alal.desktop.computer

import ai.alal.app.voice.conversation.TranscriptText
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.agent.AgentCenter
import ai.alal.desktop.voice.Microphone
import ai.alal.desktop.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ControlPhase { Idle, Listening, Working, Speaking }

data class ControlState(
    /** Hands-free listening is on. */
    val listening: Boolean = false,
    val phase: ControlPhase = ControlPhase.Idle,
    /** What is being heard for the next command. In memory only. */
    val heard: String = "",
    /** The command being carried out, or the last one. In memory only. */
    val command: String = "",
    val problem: String? = null,
)

/**
 * Control: the person says (or types) what they want done on the computer, Alal does it in
 * the programs they allowed, says what happened, and listens again. Everything runs on this
 * computer: the microphone's sound goes straight to the recogniser in memory, the model is
 * the loaded local one, and the windows are read through the accessibility service.
 * Moving the mouse stops Alal at once (the agent centre watches for that).
 */
class ControlLoop(
    private val scope: CoroutineScope,
    private val agent: AgentCenter,
    private val speaker: Speaker,
    private val microphone: Microphone,
    private val recognizer: () -> TurnRecognizer?,
    private val canSpeak: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(ControlState())
    val state: StateFlow<ControlState> = _state.asStateFlow()

    private var micJob: Job? = null
    private var workJob: Job? = null

    /** Called when the Control screen is shown or listening starts: the model reads its instructions before the first command. */
    fun prepare() = agent.warmControl()

    /** Carries out one command. Returns false, with the reason in [ControlState.problem], when it cannot start. */
    fun run(command: String): Boolean {
        val text = command.trim()
        if (text.isEmpty() || _state.value.phase == ControlPhase.Working) return false
        agent.controlProblem()?.let { why ->
            _state.update { it.copy(problem = why) }
            return false
        }
        speaker.stop()
        _state.update { it.copy(phase = ControlPhase.Working, command = text, heard = "", problem = null) }
        agent.startControl(text)
        workJob = scope.launch {
            // The task is this command's once the agent centre shows it running or refused.
            val begun = agent.state.first { it.goal == text && (it.running || it.notice != null || it.outcome != null) }
            val done = if (begun.running) agent.state.first { !it.running } else begun
            val answer = done.answer
            val notice = done.notice
            if (notice != null && done.outcome == null) _state.update { it.copy(problem = notice) }
            if (answer != null && notice == null && canSpeak()) {
                _state.update { it.copy(phase = ControlPhase.Speaking) }
                speaker.speak(SPEAKING_ID, answer)
                speaker.state.first { it.speakingId == SPEAKING_ID }
                speaker.state.first { it.speakingId != SPEAKING_ID }
            }
            _state.update { it.copy(phase = if (it.listening) ControlPhase.Listening else ControlPhase.Idle) }
        }
        return true
    }

    /** Starts listening for commands, one after another, until [stopListening]. */
    fun startListening() {
        if (_state.value.listening) return
        agent.controlProblem()?.let { why ->
            _state.update { it.copy(problem = why) }
            return
        }
        prepare()
        _state.update { it.copy(listening = true, phase = if (it.phase == ControlPhase.Idle) ControlPhase.Listening else it.phase, heard = "", problem = null) }
        micJob = scope.launch {
            try {
                withContext(io) { listen() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(problem = e.message ?: "Listening failed.") }
            } finally {
                _state.update { it.copy(listening = false, heard = "", phase = if (it.phase == ControlPhase.Listening) ControlPhase.Idle else it.phase) }
            }
        }
    }

    fun stopListening() {
        micJob?.cancel()
        micJob = null
        _state.update { it.copy(listening = false, heard = "", phase = if (it.phase == ControlPhase.Listening) ControlPhase.Idle else it.phase) }
    }

    /** Stops what is being done and what is being said. Listening, when on, goes on. */
    fun stopWork() {
        agent.stop()
        speaker.stop()
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    private fun listen() {
        val recognizer = recognizer() ?: throw IllegalStateException("No speech recognition pack is installed. Get one on the Voice screen.")
        try {
            microphone.open().use { mic ->
                val frame = FloatArray(Microphone.FRAME)
                var wasListening = false
                while (_state.value.listening) {
                    val n = mic.read(frame)
                    if (n < 0) break
                    if (n == 0) continue
                    // While Alal works or speaks nothing is written down: its own voice is not a command.
                    if (_state.value.phase != ControlPhase.Listening) {
                        wasListening = false
                        continue
                    }
                    if (!wasListening) {
                        recognizer.reset()
                        wasListening = true
                    }
                    val heard = TranscriptText.tidy(recognizer.accept(frame, n))
                    _state.update { if (it.phase == ControlPhase.Listening) it.copy(heard = heard) else it }
                    if (recognizer.turnEnded()) {
                        val said = TranscriptText.tidy(recognizer.finish())
                        if (TranscriptText.hasWords(said)) run(said)
                    }
                }
            }
        } finally {
            recognizer.release()
        }
    }

    companion object {
        const val SPEAKING_ID = "control"
    }
}
