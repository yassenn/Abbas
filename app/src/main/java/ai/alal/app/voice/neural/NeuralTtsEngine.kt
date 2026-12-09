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
class NeuralTtsEngine {
    private val mutex = Mutex()
    private val idleScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
    @Volatile private var idleJob: kotlinx.coroutines.Job? = null

    private fun touch() {
        idleJob?.cancel()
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
        val threads = minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)
        val onnx = dir.listFiles { f -> f.isFile && f.name.endsWith(".onnx") }
            ?.minByOrNull { it.name.length }
            ?: throw IllegalStateException("Voice pack is missing its model file")
        val tokens = File(dir, "tokens.txt").path
        val espeak = File(dir, "espeak-ng-data").path
        val model = when (pack.engine) {
            NeuralEngineType.KOKORO -> {
                val lexicons = dir.listFiles { f -> f.isFile && f.name.startsWith("lexicon") && f.name.endsWith(".txt") }
                    ?.map { it.path }?.sorted()?.joinToString(",") ?: ""
                val dict = File(dir, "dict")
                OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = onnx.path,
                        voices = File(dir, "voices.bin").path,
                        tokens = tokens,
                        dataDir = espeak,
                        lexicon = lexicons,
                        dictDir = if (dict.isDirectory) dict.path else "",
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu",
                )
            }
            NeuralEngineType.PIPER -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = onnx.path,
                    tokens = tokens,
                    dataDir = espeak,
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu",
            )
        }
        return OfflineTtsConfig(model = model)
    }
}
