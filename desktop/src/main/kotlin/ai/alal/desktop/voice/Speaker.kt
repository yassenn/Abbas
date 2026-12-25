package ai.alal.desktop.voice

import ai.alal.app.voice.SpeechChunk
import ai.alal.app.voice.SpeechPlan
import ai.alal.app.voice.SpeechStream
import ai.alal.app.voice.neural.VoicePack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** The voice replies are read with. */
data class ActiveVoice(val pack: VoicePack, val dir: File, val speakerId: Int, val speed: Float)

data class SpeakerState(
    /** What is being read aloud: a message's id, or another name for it. Null when silent. */
    val speakingId: String? = null,
    /** Sound has started coming out. */
    val audible: Boolean = false,
    /** Why nothing was read, in words for the person. */
    val problem: String? = null,
)

/**
 * Reads text aloud, sentence by sentence: the shared SpeechPlan cuts the text and sets the
 * pauses, each piece is synthesized in memory while the one before it plays. A reply that
 * is still being written can be fed in as it grows (shared SpeechStream), so speech starts
 * after the first sentence.
 */
class Speaker(
    private val scope: CoroutineScope,
    private val synthesizer: Synthesizer,
    private val out: AudioOut,
    private val voice: () -> ActiveVoice?,
) {
    private val _state = MutableStateFlow(SpeakerState())
    val state: StateFlow<SpeakerState> = _state.asStateFlow()

    private var job: Job? = null
    private var pieces: Channel<SpeechChunk>? = null
    private var stream: SpeechStream? = null
    private var run = 0L

    /** Reads [text] aloud. Anything being read is stopped first. */
    fun speak(id: String, text: String) {
        val active = begin(id) ?: return
        SpeechPlan.plan(text, english = active.english, arabic = active.arabic).forEach { pieces?.trySend(it) }
        pieces?.close()
    }

    /** Starts reading a reply that is still being written. Follow with [push], then [finish]. */
    fun startStream(id: String) {
        val active = begin(id) ?: return
        stream = SpeechStream(english = active.english, arabic = active.arabic)
    }

    /** [fullText] is the whole reply so far. Sentences that are complete are read. */
    fun push(fullText: String) {
        stream?.push(fullText)?.forEach { pieces?.trySend(it) }
    }

    /** [fullText] is the whole reply. What is left of it is read, then the speaker falls silent. */
    fun finish(fullText: String) {
        val s = stream ?: return
        stream = null
        s.finish(fullText).forEach { pieces?.trySend(it) }
        pieces?.close()
    }

    fun stop() {
        run++
        stream = null
        pieces?.close()
        pieces = null
        job?.cancel()
        job = null
        out.stop()
        _state.update { it.copy(speakingId = null, audible = false) }
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    private val ActiveVoice.arabic: Boolean get() = pack.language.startsWith("ar")
    private val ActiveVoice.english: Boolean get() = pack.language.isEmpty() || pack.language.startsWith("en")

    private fun begin(id: String): ActiveVoice? {
        stop()
        val active = voice()
        if (active == null) {
            _state.update { it.copy(problem = "No voice is installed. Import a voice pack on the Voice screen.") }
            return null
        }
        if (!out.available) {
            _state.update { it.copy(problem = "No sound output was found on this computer.") }
            return null
        }
        val queue = Channel<SpeechChunk>(Channel.UNLIMITED)
        pieces = queue
        val mine = run
        _state.update { SpeakerState(speakingId = id) }
        job = scope.launch {
            // Synthesized a piece ahead, so the next sentence is ready when this one ends.
            val ready = Channel<Pair<Audio, Int>>(1)
            val maker = launch {
                try {
                    synthesizer.load(active.pack, active.dir)
                    for (piece in queue) {
                        val audio = synthesizer.synthesize(piece.text, active.speakerId, active.speed) ?: continue
                        ready.send(audio to piece.pauseAfterMs)
                    }
                } finally {
                    ready.close()
                }
            }
            var problem: String? = null
            try {
                for ((audio, pause) in ready) {
                    _state.update { if (run == mine) it.copy(audible = true) else it }
                    out.play(audio)
                    if (pause > 0) delay(pause.toLong())
                }
                maker.join()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Loading a pack or opening the sound device failed. Never the text.
                problem = "The voice could not speak: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                maker.cancel()
                if (run == mine) {
                    pieces = null
                    stream = null
                    _state.update { it.copy(speakingId = null, audible = false, problem = problem ?: it.problem) }
                }
            }
        }
        return active
    }
}
