package ai.alal.app.voice.stt

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * On-device streaming speech recognition (sherpa-onnx). Audio goes in as it is captured and
 * text comes out while the person is still talking. Nothing leaves the phone, and neither
 * audio nor text is logged. Use from one thread.
 */
class StreamingRecognizer(dir: File) : TurnRecognizer {
    override val streaming: Boolean = true

    private val recognizer: OnlineRecognizer
    private var stream: OnlineStream

    init {
        val f = SttPackFiles.discover(dir) ?: throw IllegalStateException("Speech recognition pack is incomplete")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(encoder = f.encoder, decoder = f.decoder, joiner = f.joiner),
                tokens = f.tokens,
                numThreads = threads,
                debug = false,
                provider = "cpu",
                modelType = "zipformer",
            ),
            endpointConfig = EndpointConfig(
                // Nothing said yet: start over quietly after a long silence.
                rule1 = EndpointRule(false, 6.0f, 0f),
                // Something was said and the speaker paused: that is the end of the turn.
                rule2 = EndpointRule(true, END_OF_TURN_SILENCE_S, 0f),
                // Never let one turn run on forever.
                rule3 = EndpointRule(false, 0f, 45f),
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
        )
        recognizer = OnlineRecognizer(null, config)
        stream = recognizer.createStream()
    }

    /** Feeds audio (16 kHz mono, -1..1) and returns the text heard so far in this turn. */
    override fun accept(samples: FloatArray, count: Int): String {
        stream.acceptWaveform(if (count == samples.size) samples else samples.copyOf(count), SAMPLE_RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return recognizer.getResult(stream).text
    }

    /** True once the speaker has paused long enough for the turn to be over. */
    override fun turnEnded(): Boolean = recognizer.isEndpoint(stream)

    override fun finish(): String {
        val text = recognizer.getResult(stream).text
        recognizer.reset(stream)
        return text
    }

    /** Forgets the current turn. */
    override fun reset() = recognizer.reset(stream)

    override fun release() {
        try {
            stream.release()
            recognizer.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        // The reply cannot start before this much silence has passed, so it is the floor of
        // every voice round trip. 0.7 s is past the pauses inside a normal sentence (the
        // recogniser itself adds about 0.2 s before it reports the end).
        const val END_OF_TURN_SILENCE_S = 0.7f
    }
}
