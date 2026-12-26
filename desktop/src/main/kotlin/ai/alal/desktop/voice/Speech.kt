package ai.alal.desktop.voice

import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.stt.TurnRecognizer
import java.io.Closeable
import java.io.File

/** Sound in memory: mono samples between -1 and 1. It is never written to a file. */
class Audio(val samples: FloatArray, val sampleRate: Int) {
    val seconds: Double get() = if (sampleRate <= 0) 0.0 else samples.size.toDouble() / sampleRate
}

/** Turns text into sound with a voice pack. */
interface Synthesizer {
    /** Loads [pack] from [dir]. Does nothing when it is the one already loaded. */
    suspend fun load(pack: VoicePack, dir: File)
    suspend fun synthesize(text: String, speakerId: Int, speed: Float): Audio?
    fun release()
}

/** The computer's speakers. */
interface AudioOut {
    val available: Boolean

    /** Plays [audio] and returns when it has been played, or when [stop] was called. */
    suspend fun play(audio: Audio)
    fun stop()
}

/** The computer's microphone, read at 16 kHz, mono. */
interface Microphone {
    val available: Boolean

    /** @throws IllegalStateException with words for the person when the microphone cannot be opened */
    fun open(): MicStream

    companion object {
        const val SAMPLE_RATE = 16_000

        /** Samples read at a time: the window the voice activity model works on. */
        const val FRAME = 512
        const val FRAME_MS = FRAME * 1000 / SAMPLE_RATE
    }
}

interface MicStream : Closeable {
    /** Fills [frame] and returns how many samples were read; below zero when the stream ended. */
    fun read(frame: FloatArray): Int
}

/** Says whether a frame of microphone sound has speech in it. */
interface SpeechDetector {
    fun speech(frame: FloatArray, count: Int): Boolean
    fun reset()
    fun release()
}

/** The parts of voice that touch hardware or native code, so tests can replace them. */
class VoiceParts(
    val synthesizer: Synthesizer,
    val out: AudioOut,
    val microphone: Microphone,
    /** A recogniser for the speech recognition pack in the given folder. */
    val recognizer: (File) -> TurnRecognizer,
    /** Null when the voice activity model is not there: conversation mode then has no barge-in. */
    val detector: () -> SpeechDetector?,
) {
    companion object {
        /** The recogniser that runs the kind of pack in [dir]. */
        fun recognizerFor(dir: File): TurnRecognizer = if (AudioRecognizer.handles(dir)) AudioRecognizer(dir) else SherpaRecognizer(dir)

        fun real() = VoiceParts(SherpaSynthesizer(), JavaSoundOut(), JavaSoundMic(), { recognizerFor(it) }, { SherpaVad.orNull() })
    }
}
