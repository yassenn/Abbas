package ai.alal.app.voice.neural

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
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
class NeuralTtsEngine(private val llmOnGpu: () -> Boolean = { false }) {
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
    private var loadedId: String? = null

    val sampleRate: Int get() = tts?.sampleRate() ?: 0

    suspend fun load(pack: VoicePack, dir: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loadedId == pack.id && tts != null) return@withLock
            tts?.release()
            tts = null
            loadedId = null
            tts = OfflineTts(config = buildConfig(pack, dir))
            loadedId = pack.id
        }
        touch()
    }

    /** Returns mono float PCM in [-1,1] at [sampleRate], or null if nothing is loaded. */
    suspend fun synthesize(text: String, speakerId: Int, speed: Float): FloatArray? =
        withContext(Dispatchers.Default) {
            mutex.withLock {
                val engine = tts ?: return@withLock null
                engine.generate(text = text, sid = speakerId, speed = speed.coerceIn(0.5f, 2.0f)).samples
            }.also { touch() }
        }

    suspend fun release() = withContext(Dispatchers.IO) {
        mutex.withLock {
            tts?.release()
            tts = null
            loadedId = null
        }
    }

    private fun buildConfig(pack: VoicePack, dir: File): OfflineTtsConfig {
        // Speech is often synthesized while the language model is still writing the reply on
        // the fast cores. Piper is faster than real time on two threads; Kokoro needs more.
        val cores = Runtime.getRuntime().availableProcessors()
        // When the language model runs on the graphics chip the processor is free for the voice.
        val kokoroThreads = if (llmOnGpu()) cores - 2 else 4
        val threads = (if (pack.engine == NeuralEngineType.PIPER) 2 else kokoroThreads).coerceAtMost(cores).coerceAtLeast(1)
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
