package ai.alal.app.voice.neural

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private const val IDLE_RELEASE_MS = 60_000L

/**
 * Wraps sherpa-onnx OfflineTts. Loaded lazily on first speak (never at app start) on a background thread,
 * and released after [IDLE_RELEASE_MS] idle so the voice model does not hold RAM the LLM needs.
 */
class NeuralTtsEngine(
    private val llmOnGpu: () -> Boolean = { false },
    /** Where the app's native libraries are; the NeuTTS voice loads its compute backends from there. */
    private val nativeLibDir: String = "",
    private val addedVoice: (Int) -> NeuTtsVoice? = { null },
) {
    companion object {
        /** Set by the on-device speed benchmark to try other thread counts; null in normal use. */
        @Volatile var threadOverride: Int? = null

        /** Denoising steps for Supertonic: more is cleaner and slower. */
        const val SUPERTONIC_STEPS = 5
    }

    private val mutex = Mutex()
    private val idleScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
    @Volatile private var idleJob: kotlinx.coroutines.Job? = null

    /** While held (a voice conversation is open) the voice stays loaded between replies. */
    @Volatile private var held = false

    fun hold(on: Boolean) {
        held = on
        touch()
    }

    private fun touch() {
        idleJob?.cancel()
        if (held) return
        idleJob = idleScope.launch(Dispatchers.Default) { kotlinx.coroutines.delay(IDLE_RELEASE_MS); release() }
    }
    private var tts: OfflineTts? = null
    private var neuTts: NeuTts? = null
    private var loadedId: String? = null
    private var supertonic = false

    /** Voices in the loaded pack, or 0 when nothing is loaded. */
    val speakerCount: Int get() = tts?.numSpeakers() ?: 0

    val sampleRate: Int get() = if (neuTts != null) NeuTtsSpeech.SAMPLE_RATE else tts?.sampleRate() ?: 0

    /** False when the loaded voice ignores the speed it is asked for: the player then changes it. */
    val setsOwnSpeed: Boolean get() = neuTts == null

    /** Ends a sentence the NeuTTS voice is making, so Stop does not leave it running. */
    fun interrupt() {
        if (neuTts != null) NeuTts.interrupt()
    }

    suspend fun load(pack: VoicePack, dir: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loadedId == pack.id && (tts != null || neuTts != null)) return@withLock
            unload()
            if (pack.engine == NeuralEngineType.NEUTTS) {
                val cores = Runtime.getRuntime().availableProcessors()
                // Like the other heavy voices: four threads, so it does not fight the language model
                // for the processor while a reply is still being written.
                neuTts = NeuTts(nativeLibDir, dir, (threadOverride ?: if (llmOnGpu()) cores - 2 else 4).coerceIn(1, cores), addedVoice)
            } else {
                tts = OfflineTts(config = buildConfig(pack, dir))
            }
            supertonic = pack.engine == NeuralEngineType.SUPERTONIC
            loadedId = pack.id
        }
        touch()
    }

    /** Returns mono float PCM in [-1,1] at [sampleRate], or null if nothing is loaded. */
    suspend fun synthesize(text: String, speakerId: Int, speed: Float): FloatArray? =
        withContext(Dispatchers.Default) {
            mutex.withLock {
                neuTts?.let { return@withLock it.synthesize(text, speakerId) }
                val engine = tts ?: return@withLock null
                val rate = speed.coerceIn(0.5f, 2.0f)
                if (supertonic) {
                    // Supertonic takes its language and step count per request.
                    engine.generateWithConfig(
                        text,
                        GenerationConfig(sid = speakerId, speed = rate, numSteps = SUPERTONIC_STEPS, extra = mapOf("lang" to "en")),
                    ).samples
                } else {
                    engine.generate(text = text, sid = speakerId, speed = rate).samples
                }
            }.also { touch() }
        }

    suspend fun release() = withContext(Dispatchers.IO) {
        mutex.withLock { unload() }
    }

    private fun unload() {
        tts?.release()
        tts = null
        neuTts?.release()
        neuTts = null
        loadedId = null
    }

    private fun buildConfig(pack: VoicePack, dir: File): OfflineTtsConfig {
        // Speech is often synthesized while the language model is still writing the reply on
        // the fast cores. Piper is faster than real time on two threads; Kokoro needs more.
        val cores = Runtime.getRuntime().availableProcessors()
        // Measured on a Galaxy S25: Piper, Kitten and Matcha are far faster than real time on
        // two threads; Kokoro and Supertonic use four, or more when the language model runs on
        // the graphics chip and leaves the processor free for the voice.
        val light = pack.engine == NeuralEngineType.PIPER || pack.engine == NeuralEngineType.MATCHA
        val heavyThreads = if (llmOnGpu()) cores - 2 else 4
        val threads = (threadOverride ?: if (light) 2 else heavyThreads).coerceAtMost(cores).coerceAtLeast(1)
        if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "voice engine threads=$threads")
        val f = NeuralPackFiles.discover(dir, pack.engine)
        val model = when (pack.engine) {
            NeuralEngineType.KOKORO -> {
                OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = f.model,
                        voices = f.voices.orEmpty(),
                        tokens = f.tokens,
                        dataDir = f.espeakData,
                        lexicon = f.lexicons.joinToString(","),
                        dictDir = f.dictDir.orEmpty(),
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu",
                )
            }
            NeuralEngineType.KITTEN -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = f.model,
                    voices = f.voices.orEmpty(),
                    tokens = f.tokens,
                    dataDir = f.espeakData,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            NeuralEngineType.MATCHA -> OfflineTtsModelConfig(
                matcha = OfflineTtsMatchaModelConfig(
                    acousticModel = f.model,
                    vocoder = f.vocoder.orEmpty(),
                    tokens = f.tokens,
                    dataDir = f.espeakData,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            NeuralEngineType.SUPERTONIC -> OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = f.parts.getValue("duration"),
                    textEncoder = f.parts.getValue("text"),
                    vectorEstimator = f.parts.getValue("vector"),
                    vocoder = f.parts.getValue("vocoder"),
                    ttsJson = f.parts.getValue("json"),
                    unicodeIndexer = f.parts.getValue("indexer"),
                    voiceStyle = f.parts.getValue("voice"),
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
            NeuralEngineType.NEUTTS -> throw IllegalArgumentException("NeuTTS does not run on sherpa-onnx")
            NeuralEngineType.PIPER -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = f.model,
                    tokens = f.tokens,
                    dataDir = f.espeakData,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
        }
        return OfflineTtsConfig(model = model)
    }
}
