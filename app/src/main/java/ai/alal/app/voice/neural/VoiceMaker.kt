package ai.alal.app.voice.neural

import ai.alal.app.voice.ArabicScript
import ai.alal.app.voice.ArabicSpeech
import ai.alal.app.voice.stt.AudioLlmRecognizer
import ai.alal.app.voice.stt.SttPackManager
import ai.alal.app.voice.stt.SttPacks
import ai.alal.llama.TtsJni
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer

/**
 * Turns a recording into a NeuTTS voice, entirely on this phone: the Darija recognizer writes
 * down what is said, and the codec's encoder turns the sound into tokens. Neither the sound
 * nor the text is logged or stored.
 */
class VoiceMaker(context: Context, packDir: File? = null) {
    private val app = context.applicationContext
    private val packDir = packDir ?: VoicePackManager(app).packDir(NeuTtsPack.pack)
    private val stt = SttPackManager(app)

    /** False for a voice installed before voices could be added: its folder has no encoder. */
    val available: Boolean get() = File(packDir, NeuTtsPack.ENCODER).isFile

    val canTranscribe: Boolean get() = stt.isInstalled(SttPacks.darija)

    /** What the recording says, or "" when nothing was understood. */
    suspend fun transcribe(clip: FloatArray): String = withContext(Dispatchers.IO) {
        AudioLlmRecognizer.transcribeClips(app, stt.packDir(SttPacks.darija), listOf(clip)).single()
    }

    /** Judges a voice by what it made of [VoiceCheck.SENTENCES] (24 kHz, one sound per sentence). */
    suspend fun check(spoken: List<FloatArray>): VoiceVerdict = withContext(Dispatchers.IO) {
        val clips = spoken.map { VoiceClip.resample(it, NeuTtsSpeech.SAMPLE_RATE) }
        VoiceCheck.verdict(AudioLlmRecognizer.transcribeClips(app, stt.packDir(SttPacks.darija), clips))
    }

    /** Makes the voice. [text] must be what the recording says, in Arabic letters. */
    suspend fun make(name: String, text: String, clip: FloatArray): NeuTtsVoice = withContext(Dispatchers.Default) {
        System.loadLibrary("alal-llama")
        val rc = TtsJni.loadPhonemes(File(packDir, NeuTtsPack.ESPEAK_DIR).path)
        check(rc == 0) { "The pronunciation data could not load (code $rc)" }
        val spoken = ArabicSpeech.normalize(text)
        val phonemes = TtsJni.phonemize(spoken.toByteArray(Charsets.UTF_8))?.toString(Charsets.UTF_8).orEmpty()
        NeuTtsVoice(CustomVoices.cleanName(name), "", phonemes, encode(clip))
    }

    private fun encode(clip: FloatArray): IntArray {
        val sound = padded(clip)
        val environment = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(4)
            environment.createSession(File(packDir, NeuTtsPack.ENCODER).path, options).use { session ->
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(sound), longArrayOf(1, 1, sound.size.toLong())).use { input ->
                    session.run(mapOf(session.inputNames.first() to input)).use { result ->
                        val buffer = (result[0] as OnnxTensor).intBuffer
                        // The rest are tokens for the silence that was added.
                        return IntArray(minOf(buffer.remaining(), clip.size / FRAME)).also { buffer.get(it) }
                    }
                }
            }
        }
    }

    companion object {
        private const val FRAME = 320

        /** The encoder always takes this much sound: 8.32 seconds. */
        const val INPUT = 416 * FRAME

        /** [clip] followed by silence, at the length the encoder takes. */
        fun padded(clip: FloatArray): FloatArray = clip.copyOf(INPUT)

        /** Null when [text] can belong to [seconds] of speech, otherwise what is wrong with it. */
        fun textProblem(text: String, seconds: Float): String? {
            val letters = text.count { it.isLetter() }
            return when {
                letters == 0 -> "Write down what the recording says."
                !ArabicScript.isMostlyArabic(text) -> "Write it in Arabic letters, the way it is said in Darija."
                letters < seconds * 4 -> "The text is too short for this recording. Some words are missing."
                letters > seconds * 24 -> "The text is too long for this recording. Remove what is not said."
                else -> null
            }
        }
    }
}
