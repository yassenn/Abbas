package ai.alal.app.voice.stt

import ai.alal.app.voice.conversation.MicCapture
import ai.alal.llama.AsrJni
import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * Speech recognition with an audio language model (two GGUF files, run by llama.cpp on this
 * phone). The bundled voice detector finds where a turn starts and ends; the whole turn is
 * then transcribed in one go, so there is no text while the person is still talking.
 * Nothing leaves the phone, and neither audio nor text is logged. Use from one thread.
 */
class AudioLlmRecognizer(context: Context, dir: File, vadAsset: String) : TurnRecognizer {
    override val streaming: Boolean = false

    private val vad: Vad
    private val segmenter = SpeechSegmenter()
    private var audio = FloatArray(MicCapture.SAMPLE_RATE * 8)
    private var length = 0
    private val frame = FloatArray(MicCapture.FRAME)
    private var framed = 0

    init {
        val model = File(dir, SttPacks.MODEL_FILE)
        val mmproj = File(dir, SttPacks.MMPROJ_FILE)
        if (!model.isFile || !mmproj.isFile) throw IllegalStateException("Speech recognition pack is incomplete")
        System.loadLibrary("alal-llama")
        AsrJni.init(context.applicationInfo.nativeLibraryDir)
        val rc = synchronized(LOCK) { AsrJni.load(model.path, mmproj.path, threads()) }
        if (rc != 0) throw IllegalStateException("Speech recognition could not load (code $rc)")
        // The first run reads the whole model from storage: do it now, on half a second of
        // silence, instead of making the person's first sentence wait for it.
        synchronized(LOCK) { AsrJni.transcribe(FloatArray(MicCapture.SAMPLE_RATE / 2), MicCapture.SAMPLE_RATE / 2, 1) }
        vad = Vad(
            assetManager = context.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadAsset, threshold = 0.5f, minSilenceDuration = 0.1f,
                    minSpeechDuration = 0.1f, windowSize = MicCapture.FRAME, maxSpeechDuration = 30f,
                ),
                sampleRate = MicCapture.SAMPLE_RATE, numThreads = 1, provider = "cpu", debug = false,
            ),
        )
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
        vad.acceptWaveform(frame)
        while (!vad.empty()) vad.pop()
        val before = segmenter.state
        val now = segmenter.onFrame(vad.isSpeechDetected(), MicCapture.FRAME_MS)
        if (before == SpeechSegmenter.State.Waiting && now == SpeechSegmenter.State.Waiting) {
            // Not a turn yet: keep only the last moments, so the first syllable is not lost.
            append(frame)
            if (length > LEAD_IN) {
                System.arraycopy(audio, length - LEAD_IN, audio, 0, LEAD_IN)
                length = LEAD_IN
            }
        } else {
            append(frame)
        }
    }

    private fun append(samples: FloatArray) {
        if (length + samples.size > audio.size) {
            if (audio.size >= MAX_SAMPLES) return
            audio = audio.copyOf(minOf(audio.size * 2, MAX_SAMPLES))
            if (length + samples.size > audio.size) return
        }
        System.arraycopy(samples, 0, audio, length, samples.size)
        length += samples.size
    }

    override fun turnEnded(): Boolean = segmenter.state == SpeechSegmenter.State.Ended

    override fun finish(): String {
        val n = length
        val raw = if (n >= MIN_SAMPLES) synchronized(LOCK) { AsrJni.transcribe(audio, n, MAX_TOKENS) } else null
        reset()
        return if (raw == null) "" else AsrOutput.parse(String(raw, Charsets.UTF_8))
    }

    override fun reset() {
        segmenter.reset()
        vad.reset()
        length = 0
        framed = 0
    }

    override fun cancel() = AsrJni.stop()

    override fun release() {
        try {
            AsrJni.stop()
            synchronized(LOCK) { AsrJni.unload() }
            vad.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        /**
         * The chat model is idle while the person talks, so most cores are free. Measured on a
         * Galaxy S25 (8 big cores) on a 9.5 s recording: 2 threads 17 s, 4 threads 12.5 s,
         * 6 threads 7.5 s, 8 threads 10 s.
         */
        fun threads(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return if (cores >= 8) 6 else (cores / 2).coerceIn(2, 4)
        }

        /**
         * Writes down recordings (16 kHz mono) and lets the model go again. Blocks; must not
         * be used while a voice conversation is open, which holds the same recognizer.
         */
        fun transcribeClips(context: Context, dir: File, clips: List<FloatArray>): List<String> = synchronized(LOCK) {
            System.loadLibrary("alal-llama")
            AsrJni.init(context.applicationInfo.nativeLibraryDir)
            val rc = AsrJni.load(File(dir, SttPacks.MODEL_FILE).path, File(dir, SttPacks.MMPROJ_FILE).path, threads())
            if (rc != 0) throw IllegalStateException("Speech recognition could not load (code $rc)")
            try {
                clips.map { pcm ->
                    AsrJni.transcribe(pcm, pcm.size, MAX_TOKENS)?.let { AsrOutput.parse(String(it, Charsets.UTF_8)) }.orEmpty()
                }
            } finally {
                AsrJni.unload()
            }
        }

        /** The native side holds one model: sessions that overlap for a moment take turns. */
        private val LOCK = Any()
        private const val LEAD_IN = MicCapture.SAMPLE_RATE * 4 / 10
        private const val MIN_SAMPLES = MicCapture.SAMPLE_RATE * 3 / 10
        private const val MAX_SAMPLES = MicCapture.SAMPLE_RATE * 30
        private const val MAX_TOKENS = 256
    }
}
