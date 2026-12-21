package ai.alal.app.voice.stt

/**
 * Turns one person's turn of a voice conversation into text. Audio goes in frame by frame
 * (16 kHz mono, -1..1). Use from one thread.
 */
interface TurnRecognizer {
    /** False when text only exists once the turn is over, so [finish] takes a moment. */
    val streaming: Boolean

    /** Feeds audio and returns what has been understood so far ("" when not [streaming]). */
    fun accept(samples: FloatArray, count: Int = samples.size): String

    /** True once the speaker has paused long enough for the turn to be over. */
    fun turnEnded(): Boolean

    /** The text of the turn that just ended; the recognizer is then ready for the next one. */
    fun finish(): String

    /** Forgets the current turn. */
    fun reset()

    /** Asks a [finish] that is running to give up. Safe from any thread. */
    fun cancel() {}

    fun release()
}

/**
 * Cuts a stream of "is this frame speech?" answers into turns: a turn starts once speech
 * has lasted [startMs] and ends after [endSilenceMs] of silence or at [maxMs]. Pure Kotlin.
 */
class SpeechSegmenter(
    private val startMs: Int = 160,
    private val endSilenceMs: Int = 900,
    private val maxMs: Int = 28_000,
) {
    enum class State { Waiting, Speaking, Ended }

    var state = State.Waiting
        private set
    private var speechMs = 0
    private var gapMs = 0
    private var turnMs = 0

    fun onFrame(speech: Boolean, frameMs: Int): State {
        when (state) {
            State.Waiting -> {
                if (speech) {
                    speechMs += frameMs
                    gapMs = 0
                    if (speechMs >= startMs) {
                        state = State.Speaking
                        turnMs = speechMs
                    }
                } else {
                    gapMs += frameMs
                    if (gapMs > START_GAP_MS) speechMs = 0
                }
            }
            State.Speaking -> {
                turnMs += frameMs
                gapMs = if (speech) 0 else gapMs + frameMs
                if (gapMs >= endSilenceMs || turnMs >= maxMs) state = State.Ended
            }
            State.Ended -> {}
        }
        return state
    }

    fun reset() {
        state = State.Waiting
        speechMs = 0
        gapMs = 0
        turnMs = 0
    }

    private companion object {
        const val START_GAP_MS = 120
    }
}

/** Reads the answer of an audio language model: "language Darija<asr_text>the words". Pure Kotlin. */
object AsrOutput {
    private const val MARK = "<asr_text>"
    private val PREFIX = Regex("^\\s*language\\s+[A-Za-z]+\\s*")
    private val SPECIAL = Regex("<\\|[^|>]{1,40}\\|>|</?[a-z_]{1,20}>")
    private val SPACES = Regex("\\s+")

    fun parse(raw: String): String {
        val at = raw.indexOf(MARK)
        var text = if (at >= 0) raw.substring(at + MARK.length) else PREFIX.replace(raw, "")
        text = SPECIAL.replace(text, " ")
        return SPACES.replace(text, " ").trim()
    }
}
