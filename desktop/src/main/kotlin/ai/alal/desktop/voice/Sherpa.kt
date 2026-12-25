package ai.alal.desktop.voice

import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.NeuralPackFiles
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.stt.SttPackFiles
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.nativelib.Stderr
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsCallback
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.k2fsa.sherpa.onnx.VersionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Finds the speech engine's native code inside the app, so it is never unpacked into a temp folder. */
object SherpaLib {
    /** Call before the first use of the engine. */
    @Synchronized
    fun prepare() {
        val dir = NativeLibs.dir ?: return
        if (System.getProperty(PROPERTY).isNullOrEmpty() && File(dir, System.mapLibraryName("sherpa-onnx-jni")).isFile) {
            System.setProperty(PROPERTY, dir.absolutePath)
        }
    }

    /** The engine's version, read from its native code: proves that it loads. */
    fun version(): String {
        prepare()
        return VersionInfo.getVersion()
    }

    /** The voice activity model shipped with the app, or null. */
    fun vadModel(): File? = NativeLibs.dir?.resolve("silero_vad.onnx")?.takeIf { it.isFile }

    private const val PROPERTY = "sherpa_onnx.native.path"
}

/**
 * Speech synthesis with sherpa-onnx. The desktop counterpart of the Android app's
 * NeuralTtsEngine: the same pack layout (shared NeuralPackFiles), the same model settings.
 */
class SherpaSynthesizer : Synthesizer {
    private val mutex = Mutex()
    private var tts: OfflineTts? = null
    private var loadedId: String? = null
    private var supertonic = false

    override suspend fun load(pack: VoicePack, dir: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loadedId == pack.id && tts != null) return@withLock
            tts?.release()
            tts = null
            loadedId = null
            SherpaLib.prepare()
            tts = Stderr.quiet { OfflineTts(config(pack, dir)) }
            supertonic = pack.engine == NeuralEngineType.SUPERTONIC
            loadedId = pack.id
        }
    }

    override suspend fun synthesize(text: String, speakerId: Int, speed: Float): Audio? = withContext(Dispatchers.Default) {
        mutex.withLock {
            val engine = tts ?: return@withLock null
            val rate = speed.coerceIn(0.5f, 2.0f)
            val made = if (supertonic) {
                val how = GenerationConfig()
                how.sid = speakerId
                how.speed = rate
                how.numSteps = SUPERTONIC_STEPS
                how.extra = mapOf("lang" to "en")
                engine.generateWithConfigAndCallback(text, how, OfflineTtsCallback { 1 })
            } else {
                engine.generate(text, speakerId, rate)
            }
            Audio(made.samples, made.sampleRate)
        }
    }

    override fun release() {
        // Not under the mutex: called when the app closes or a pack is deleted, never mid-sentence.
        runCatching { tts?.release() }
        tts = null
        loadedId = null
    }

    private fun config(pack: VoicePack, dir: File): OfflineTtsConfig {
        val cores = Runtime.getRuntime().availableProcessors()
        val light = pack.engine == NeuralEngineType.PIPER || pack.engine == NeuralEngineType.MATCHA
        val threads = (if (light) 2 else 4).coerceAtMost(cores).coerceAtLeast(1)
        val f = NeuralPackFiles.discover(dir, pack.engine)
        val model = OfflineTtsModelConfig.builder().setNumThreads(threads).setDebug(false).setProvider("cpu")
        when (pack.engine) {
            NeuralEngineType.KOKORO -> model.setKokoro(
                OfflineTtsKokoroModelConfig.builder()
                    .setModel(f.model).setVoices(f.voices.orEmpty()).setTokens(f.tokens).setDataDir(f.espeakData)
                    .setLexicon(f.lexicons.joinToString(",")).setDictDir(f.dictDir.orEmpty()).build()
            )
            NeuralEngineType.KITTEN -> model.setKitten(
                OfflineTtsKittenModelConfig.builder()
                    .setModel(f.model).setVoices(f.voices.orEmpty()).setTokens(f.tokens).setDataDir(f.espeakData).build()
            )
            NeuralEngineType.MATCHA -> model.setMatcha(
                OfflineTtsMatchaModelConfig.builder()
                    .setAcousticModel(f.model).setVocoder(f.vocoder.orEmpty()).setTokens(f.tokens).setDataDir(f.espeakData).build()
            )
            NeuralEngineType.SUPERTONIC -> model.setSupertonic(
                OfflineTtsSupertonicModelConfig.builder()
                    .setDurationPredictor(f.parts.getValue("duration")).setTextEncoder(f.parts.getValue("text"))
                    .setVectorEstimator(f.parts.getValue("vector")).setVocoder(f.parts.getValue("vocoder"))
                    .setTtsJson(f.parts.getValue("json")).setUnicodeIndexer(f.parts.getValue("indexer"))
                    .setVoiceStyle(f.parts.getValue("voice")).build()
            )
            NeuralEngineType.PIPER -> model.setVits(
                OfflineTtsVitsModelConfig.builder().setModel(f.model).setTokens(f.tokens).setDataDir(f.espeakData).build()
            )
        }
        return OfflineTtsConfig.builder().setModel(model.build()).build()
    }

    private companion object {
        const val SUPERTONIC_STEPS = 5
    }
}

/**
 * Streaming speech recognition with sherpa-onnx. The desktop counterpart of the Android
 * app's StreamingRecognizer, behind the same shared [TurnRecognizer] interface and with the
 * same settings (zipformer transducer, end of turn after 0.7 s of silence).
 */
class SherpaRecognizer(dir: File) : TurnRecognizer {
    override val streaming: Boolean = true
    private val recognizer: OnlineRecognizer
    private val stream: OnlineStream

    init {
        val f = SttPackFiles.discover(dir) ?: throw IllegalStateException("The speech recognition pack is incomplete.")
        SherpaLib.prepare()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
        val config = OnlineRecognizerConfig.builder()
            .setFeatureConfig(FeatureConfig.builder().setSampleRate(Microphone.SAMPLE_RATE).setFeatureDim(80).build())
            .setOnlineModelConfig(
                OnlineModelConfig.builder()
                    .setTransducer(OnlineTransducerModelConfig.builder().setEncoder(f.encoder).setDecoder(f.decoder).setJoiner(f.joiner).build())
                    .setTokens(f.tokens).setNumThreads(threads).setDebug(false).setProvider("cpu").setModelType("zipformer").build()
            )
            .setEndpointConfig(
                EndpointConfig.builder()
                    .setRule1(rule(false, 6.0f, 0f))
                    .setRule2(rule(true, END_OF_TURN_SILENCE_S, 0f))
                    .setRule3(rule(false, 0f, 45f))
                    .build()
            )
            .setEnableEndpoint(true)
            .setDecodingMethod("greedy_search")
            .build()
        recognizer = OnlineRecognizer(config)
        stream = recognizer.createStream()
    }

    private fun rule(needsSpeech: Boolean, silence: Float, length: Float) =
        EndpointRule.builder().setMustContainNonSilence(needsSpeech).setMinTrailingSilence(silence).setMinUtteranceLength(length).build()

    override fun accept(samples: FloatArray, count: Int): String {
        stream.acceptWaveform(if (count == samples.size) samples else samples.copyOf(count), Microphone.SAMPLE_RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return recognizer.getResult(stream).text
    }

    override fun turnEnded(): Boolean = recognizer.isEndpoint(stream)

    override fun finish(): String {
        val text = recognizer.getResult(stream).text
        recognizer.reset(stream)
        return text
    }

    override fun reset() = recognizer.reset(stream)

    override fun release() {
        try {
            stream.release()
            recognizer.release()
        } catch (_: Throwable) {
        }
    }

    private companion object {
        const val END_OF_TURN_SILENCE_S = 0.7f
    }
}

/** Voice activity detection with the Silero model the Android app ships, same settings. */
class SherpaVad(model: File) : SpeechDetector {
    private val vad: Vad

    init {
        SherpaLib.prepare()
        vad = Stderr.quiet { Vad(
            VadModelConfig.builder()
                .setSileroVadModelConfig(
                    SileroVadModelConfig.builder()
                        .setModel(model.path).setThreshold(0.5f).setMinSilenceDuration(0.1f).setMinSpeechDuration(0.1f)
                        .setWindowSize(Microphone.FRAME).setMaxSpeechDuration(30f).build()
                )
                .setSampleRate(Microphone.SAMPLE_RATE).setNumThreads(1).setDebug(false).setProvider("cpu").build()
        ) }
    }

    override fun speech(frame: FloatArray, count: Int): Boolean {
        vad.acceptWaveform(if (count == frame.size) frame else frame.copyOf(count))
        while (!vad.empty()) vad.pop()
        return vad.isSpeechDetected
    }

    override fun reset() = vad.reset()

    override fun release() {
        runCatching { vad.release() }
    }

    companion object {
        fun orNull(): SherpaVad? = try {
            SherpaLib.vadModel()?.let { SherpaVad(it) }
        } catch (_: Throwable) {
            null
        }
    }
}
