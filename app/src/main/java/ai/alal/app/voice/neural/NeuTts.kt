package ai.alal.app.voice.neural

import ai.alal.llama.TtsJni
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.IntBuffer

/**
 * The NeuTTS Darija voice, loaded: text to phonemes to codec tokens (llama.cpp) to sound
 * (ONNX decoder). Everything runs on this phone; text is never logged. Use from one thread.
 */
class NeuTts(
    nativeLibDir: String,
    dir: File,
    private val threads: Int,
    /** Looks up a voice the person added; ids below [CustomVoices.DRAFT_ID] are the built-in ones. */
    private val addedVoice: (Int) -> NeuTtsVoice? = { null },
) {
    val voices: List<NeuTtsVoice> = NeuTtsVoices.parse(File(dir, NeuTtsPack.VOICES).readText())
    private val environment = OrtEnvironment.getEnvironment()
    private val decoder: OrtSession

    init {
        System.loadLibrary("alal-llama")
        check(TtsJni.available()) { "this build does not include the high quality Darija voice" }
        TtsJni.init(nativeLibDir)
        val rc = TtsJni.load(File(dir, NeuTtsPack.MODEL).path, File(dir, NeuTtsPack.ESPEAK_DIR).path, threads)
        check(rc == 0) { "the speech model could not load (code $rc)" }
        decoder = try {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                environment.createSession(File(dir, NeuTtsPack.DECODER).path, options)
            }
        } catch (t: Throwable) {
            TtsJni.unload()
            throw t
        }
    }

    /** What the last [synthesize] took, for speed checks. */
    data class Timing(val takes: Int, val codes: Int, val modelMs: Long, val decodeMs: Long)

    var lastTiming = Timing(0, 0, 0, 0)
        private set

    /** Mono PCM at 24 kHz; empty when there is nothing to say; null when stopped. */
    fun synthesize(text: String, voice: Int): FloatArray? {
        val ref = (if (voice >= CustomVoices.DRAFT_ID) addedVoice(voice) else voices.getOrNull(voice)) ?: voices.first()
        val phonemes = TtsJni.phonemize(text.toByteArray(Charsets.UTF_8))?.toString(Charsets.UTF_8).orEmpty()
        if (NeuTtsSpeech.sounds(phonemes) == 0) return FloatArray(0)
        val limit = NeuTtsSpeech.maxCodes(phonemes)
        var best: FloatArray? = null
        var bestVoiced = 0f
        var modelMs = 0L
        var decodeMs = 0L
        for (take in 1..NeuTtsSpeech.MAX_TAKES) {
            val t0 = System.nanoTime()
            val codes = TtsJni.speak(
                ref.phonemes.toByteArray(Charsets.UTF_8), ref.codes, phonemes.toByteArray(Charsets.UTF_8), limit, SEED + take,
            ) ?: return null
            val t1 = System.nanoTime()
            val pcm = decode(codes)
            modelMs += (t1 - t0) / 1_000_000
            decodeMs += (System.nanoTime() - t1) / 1_000_000
            lastTiming = Timing(take, codes.size, modelMs, decodeMs)
            val voiced = NeuTtsSpeech.voicedSeconds(pcm)
            if (NeuTtsSpeech.isUsable(voiced, codes.size, phonemes)) return pcm
            if (voiced > bestVoiced) {
                best = pcm
                bestVoiced = voiced
            }
        }
        // An imperfect take still says something. Nothing at all is reported, never swallowed.
        return best ?: throw IllegalStateException("the high quality Darija voice produced no sound")
    }

    private fun decode(codes: IntArray): FloatArray {
        if (codes.size < 2) return FloatArray(0)
        val shape = longArrayOf(1, 1, codes.size.toLong())
        OnnxTensor.createTensor(environment, IntBuffer.wrap(codes), shape).use { input ->
            decoder.run(mapOf(decoder.inputNames.first() to input)).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }

    fun release() {
        TtsJni.unload()
        decoder.close()
    }

    companion object {
        private const val SEED = 20_260

        /** Ends a sentence that is being made; called from another thread. */
        fun interrupt() {
            try {
                TtsJni.stop()
            } catch (_: UnsatisfiedLinkError) {
                // The library is not loaded, so nothing is running.
            }
        }
    }
}
