package ai.alal.app.voice.conversation

enum class ConversationPhase { Listening, Thinking, Speaking }

data class ConversationState(
    val phase: ConversationPhase = ConversationPhase.Listening,
    /** The person turned the microphone off. */
    val muted: Boolean = false,
    /** Something outside took over: a phone call, another app's audio, the screen going off. */
    val paused: Boolean = false,
    /** A reply to the last thing said has started. */
    val sawReply: Boolean = false,
    /** A reply was just cut off; ignore its last signs of life until it has really stopped. */
    val settling: Boolean = false,
) {
    val micOpen: Boolean get() = !muted && !paused

    /** The recognizer runs only while it is the person's turn. */
    val transcribing: Boolean get() = micOpen && phase == ConversationPhase.Listening

    /** While Alal thinks or speaks, the microphone only watches for the person cutting in. */
    val watchingForBargeIn: Boolean get() = micOpen && phase != ConversationPhase.Listening
}

sealed interface ConversationEvent {
    /** The person finished saying something. */
    data class Heard(val text: String) : ConversationEvent
    /** What the reply is doing right now. */
    data class Reply(val generating: Boolean, val speaking: Boolean) : ConversationEvent
    /** The person spoke over Alal, or tapped to cut in. */
    object BargeIn : ConversationEvent
    /** No reply started in time after something was said. */
    object ReplyTimeout : ConversationEvent
    /** [heard] is what the person had said so far in this turn when they muted. */
    data class Mute(val on: Boolean, val heard: String = "") : ConversationEvent
    data class Pause(val on: Boolean) : ConversationEvent
}

enum class ConversationEffect {
    /** Send what was heard to the model. */
    Send,
    /** Stop the voice and the generation. */
    StopReply,
    /** Start the recognizer on a fresh turn. */
    FreshTurn,
}

/** The turn-taking rules of a voice conversation. Pure: no audio, no Android. */
object ConversationMachine {
    data class Step(val state: ConversationState, val effects: List<ConversationEffect> = emptyList())

    fun reduce(s: ConversationState, e: ConversationEvent): Step = when (e) {
        is ConversationEvent.Heard ->
            if (!s.transcribing || !TranscriptText.hasWords(e.text)) Step(s)
            else Step(
                s.copy(phase = ConversationPhase.Thinking, sawReply = false, settling = false),
                listOf(ConversationEffect.Send),
            )

        is ConversationEvent.Reply -> {
            val busy = e.generating || e.speaking
            when {
                !busy && s.settling -> Step(s.copy(settling = false))
                !busy && s.phase != ConversationPhase.Listening && s.sawReply ->
                    Step(s.copy(phase = ConversationPhase.Listening, sawReply = false), listOf(ConversationEffect.FreshTurn))
                !busy -> Step(s)
                s.settling || s.paused -> Step(s)
                else -> Step(
                    s.copy(
                        phase = if (e.speaking) ConversationPhase.Speaking else ConversationPhase.Thinking,
                        sawReply = true,
                    )
                )
            }
        }

        ConversationEvent.BargeIn ->
            if (s.phase == ConversationPhase.Listening) Step(s)
            else Step(
                s.copy(phase = ConversationPhase.Listening, sawReply = false, settling = true),
                listOf(ConversationEffect.StopReply),
            )

        ConversationEvent.ReplyTimeout ->
            if (s.phase == ConversationPhase.Thinking && !s.sawReply)
                Step(s.copy(phase = ConversationPhase.Listening), listOf(ConversationEffect.FreshTurn))
            else Step(s)

        is ConversationEvent.Mute ->
            if (e.on == s.muted) Step(s)
            // Muting mid-turn means "that is all I have to say": answer what was heard so far.
            else if (e.on && s.transcribing && TranscriptText.hasWords(e.heard)) Step(
                s.copy(muted = true, phase = ConversationPhase.Thinking, sawReply = false, settling = false),
                listOf(ConversationEffect.Send),
            )
            else Step(s.copy(muted = e.on), if (!e.on) listOf(ConversationEffect.FreshTurn) else emptyList())

        is ConversationEvent.Pause -> when {
            e.on == s.paused -> Step(s)
            e.on -> {
                val busy = s.phase != ConversationPhase.Listening
                Step(
                    s.copy(paused = true, phase = ConversationPhase.Listening, sawReply = false, settling = busy),
                    if (busy) listOf(ConversationEffect.StopReply) else emptyList(),
                )
            }
            else -> Step(s.copy(paused = false), listOf(ConversationEffect.FreshTurn))
        }
    }
}

/** Tidies what the recognizer heard. It writes upper-case words with no punctuation. */
object TranscriptText {
    fun hasWords(text: String): Boolean = text.any { it.isLetterOrDigit() }

    /** "WHAT'S THE WEATHER I WONDER" -> "What's the weather I wonder" */
    fun tidy(raw: String): String {
        val words = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val shouting = raw.none { it.isLowerCase() }
        val out = words.mapIndexed { i, w ->
            val word = if (shouting) w.lowercase() else w
            when {
                word == "i" || word.startsWith("i'") -> word.replaceFirstChar { it.uppercase() }
                i == 0 -> word.replaceFirstChar { it.uppercase() }
                else -> word
            }
        }
        return out.joinToString(" ")
    }
}

/**
 * Decides when someone is talking over Alal. The voice detector answers many times a second;
 * a cough or a door should not stop the reply, so speech has to last [needMs].
 */
class BargeInDetector(private val needMs: Int) {
    private var speechMs = 0
    private var gapMs = 0

    /** Returns true once speech has lasted long enough. [frameMs] is the length of this frame. */
    fun onFrame(speech: Boolean, frameMs: Int): Boolean {
        if (speech) {
            speechMs += frameMs
            gapMs = 0
        } else {
            gapMs += frameMs
            if (gapMs > MAX_GAP_MS) speechMs = 0
        }
        return speechMs >= needMs
    }

    fun reset() {
        speechMs = 0
        gapMs = 0
    }

    companion object {
        const val MAX_GAP_MS = 120
        /** With a headset the microphone cannot hear Alal, so cut in quickly. */
        const val HEADSET_MS = 250
        /** On the loudspeaker echo can slip through: ask for more before stopping the reply. */
        const val SPEAKER_MS = 450
    }
}

/** Keeps the last moments of audio so the start of a sentence is not lost when someone cuts in. */
class PreRoll(capacity: Int) {
    private val buf = FloatArray(capacity)
    private var pos = 0
    private var filled = 0

    fun add(samples: FloatArray, count: Int = samples.size) {
        for (i in 0 until count) {
            buf[pos] = samples[i]
            pos = (pos + 1) % buf.size
        }
        filled = minOf(buf.size, filled + count)
    }

    /** The stored audio, oldest first; the buffer is emptied. */
    fun drain(): FloatArray {
        val out = FloatArray(filled)
        val start = (pos - filled + buf.size) % buf.size
        for (i in 0 until filled) out[i] = buf[(start + i) % buf.size]
        filled = 0
        pos = 0
        return out
    }
}
