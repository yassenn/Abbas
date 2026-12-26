package ai.alal.desktop.voice

import ai.alal.app.voice.stt.AsrOutput
import ai.alal.app.voice.stt.SpeechSegmenter
import ai.alal.app.voice.stt.SttPacks
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.llama.AsrJni
import java.io.File

/**
 * Speech recognition with an audio language model (two GGUF files, run by the bundled
 * llama.cpp). The desktop counterpart of the Android app's AudioLlmRecognizer, with the same
 * steps and limits: the voice activity model finds where a turn starts and ends, and the
 * whole turn is then written out in one go. Neither sound nor text is kept or logged.
 */
class AudioRecognizer(dir: File) : TurnRecognizer {
    override val streaming: Boolean = false

    private val vad: SpeechDetector
    private var segmenter = SpeechSegmenter()
    private var audio = FloatArray(Microphone.SAMPLE_RATE * 8)
    private var length = 0
    private val frame = FloatArray(Microphone.FRAME)
    private var framed = 0

    init {
        val model = File(dir, SttPacks.MODEL_FILE)
        val projector = File(dir, SttPacks.MMPROJ_FILE)
        if (!model.isFile || !projector.isFile) throw IllegalStateException("The speech recognition pack is incomplete.")
        vad = SherpaVad.orNull() ?: throw IllegalStateException("The voice activity model is missing from this copy of Alal. Install Alal again.")
        try {
            AsrJni.init(NativeLibs.loadLlama().absolutePath)
            synchronized(LOCK) {
                if (AsrJni.load(model.path, projector.path, threads()) != 0) throw IllegalStateException("The speech recognition pack could not be loaded.")
                // Reads the whole model once now, on silence, instead of during the first sentence.
                AsrJni.transcribe(FloatArray(Microphone.SAMPLE_RATE / 2), Microphone.SAMPLE_RATE / 2, 1)
            }
        } catch (e: Throwable) {
            vad.release()
            throw e
        }
    }

    /** For push to talk: a pause does not end it, the person does (or the length limit). */
    fun untilStopped() {
        segmenter = SpeechSegmenter(endSilenceMs = Int.MAX_VALUE)
    }

    override fun accept(samples: FloatArray, count: Int): String {
        var i = 0
        while (i < count) {
            val take = minOf(count - i, frame.size - framed)
            System.arraycopy(samples, i, frame, framed, take)
            framed += take
            i += take
            if (framed == frame.size) {
                framed = 0
                onFrame()
            }
        }
        return ""
    }

    private fun onFrame() {
        if (segmenter.state == SpeechSegmenter.State.Ended) return
        val before = segmenter.state
        val now = segmenter.onFrame(vad.speech(frame, frame.size), Microphone.FRAME_MS)
        append()
        if (before == SpeechSegmenter.State.Waiting && now == SpeechSegmenter.State.Waiting && length > LEAD_IN) {
            // Not a turn yet: keep only the last moments, so the first syllable is not lost.
            System.arraycopy(audio, length - LEAD_IN, audio, 0, LEAD_IN)
            length = LEAD_IN
        }
    }

    private fun append() {
        if (length + frame.size > audio.size) audio = audio.copyOf(minOf(audio.size * 2, MAX_SAMPLES))
        if (length + frame.size > audio.size) return
        System.arraycopy(frame, 0, audio, length, frame.size)
        length += frame.size
    }

    override fun turnEnded(): Boolean = segmenter.state == SpeechSegmenter.State.Ended

    override fun finish(): String {
        // Only silence so far: nothing to write out, and the model would make words up.
        val raw = if (segmenter.state != SpeechSegmenter.State.Waiting && length >= MIN_SAMPLES) {
            synchronized(LOCK) { AsrJni.transcribe(audio, length, MAX_TOKENS) }
        } else null
        reset()
        return if (raw == null) "" else AsrOutput.parse(String(raw, Charsets.UTF_8))
    }

    override fun reset() {
        segmenter.reset()
        vad.reset()
        audio.fill(0f)
        length = 0
        framed = 0
    }

    override fun cancel() = AsrJni.stop()

    override fun release() {
        try {
            AsrJni.stop()
            synchronized(LOCK) { AsrJni.unload() }
        } finally {
            vad.release()
        }
    }

    companion object {
        /** True when the pack in [dir] is of this kind. */
        fun handles(dir: File): Boolean = File(dir, SttPacks.MODEL_FILE).isFile

        private fun threads(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return if (cores >= 8) 6 else (cores / 2).coerceIn(2, 4)
        }

        /** The native side holds one model: two users of it take turns. */
        private val LOCK = Any()
        private const val LEAD_IN = Microphone.SAMPLE_RATE * 4 / 10
        private const val MIN_SAMPLES = Microphone.SAMPLE_RATE * 3 / 10
        private const val MAX_SAMPLES = Microphone.SAMPLE_RATE * 30
        private const val MAX_TOKENS = 256
    }
}
