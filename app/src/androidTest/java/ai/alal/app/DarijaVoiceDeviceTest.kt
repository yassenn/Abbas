package ai.alal.app

import ai.alal.app.voice.AsrDeviceFiles
import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.NeuralPackFiles
import ai.alal.app.voice.neural.PiperVoiceAssembler
import ai.alal.app.voice.stt.AsrOutput
import ai.alal.app.voice.stt.AudioLlmRecognizer
import ai.alal.llama.AsrJni
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the Darija recognizer and the Darija voice on a real phone, with the real native
 * libraries. Needs the model files pushed to the app's files folder first (see
 * scripts/darija-device-test.sh); skipped when they are not there. Reports timings only.
 */
@RunWith(AndroidJUnit4::class)
class DarijaVoiceDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, "darija-test")

    private fun report(key: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })
    }

    private fun readPcm(file: File): FloatArray {
        val bytes = file.readBytes()
        val out = FloatArray(bytes.size / 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    @Test
    fun recognizerAndVoiceWorkOnThisPhone() {
        val model = File(dir, "model.gguf")
        val mmproj = File(dir, "mmproj.gguf")
        val clip = File(dir, "clip.f32")
        val voiceRaw = File(dir, "voice-raw")
        assumeTrue("model files not pushed", model.isFile && mmproj.isFile && clip.isFile && voiceRaw.isDirectory)

        // 1. Recognizer: a recorded Darija sentence.
        System.loadLibrary("alal-llama")
        AsrJni.init(context.applicationInfo.nativeLibraryDir)
        val threads = InstrumentationRegistry.getArguments().getString("asr_threads")?.toIntOrNull()
            ?: AudioLlmRecognizer.threads()
        report("asr_threads", threads.toString())
        var t0 = System.nanoTime()
        assertEquals(0, AsrJni.load(model.path, mmproj.path, threads))
        report("asr_load_ms", ((System.nanoTime() - t0) / 1_000_000).toString())
        assertEquals(16_000, AsrJni.sampleRate())
        t0 = System.nanoTime()
        AsrJni.transcribe(FloatArray(8_000), 8_000, 1)
        report("asr_warmup_ms", ((System.nanoTime() - t0) / 1_000_000).toString())

        val pcm = readPcm(clip)
        t0 = System.nanoTime()
        val heard = AsrOutput.parse(String(AsrJni.transcribe(pcm, pcm.size, 256)!!, Charsets.UTF_8))
        val ms = (System.nanoTime() - t0) / 1_000_000
        report("asr_clip_audio_ms", (pcm.size / 16).toString())
        report("asr_clip_ms", ms.toString())
        val expected = File(dir, "clip.expect").readText().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val found = expected.count { heard.contains(it) }
        report("asr_clip_words_found", "$found/${expected.size}")
        assertTrue("recognized $found of ${expected.size} expected words", found * 10 >= expected.size * 7)

        // 2. Voice: put the pack together on the phone, exactly as an install does, and speak.
        val pack = File(context.cacheDir, "darija-voice-test")
        pack.deleteRecursively()
        voiceRaw.copyRecursively(pack)
        PiperVoiceAssembler.assemble(pack)
        val f = NeuralPackFiles.discover(pack, NeuralEngineType.PIPER)
        val tts = OfflineTts(
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(model = f.model, tokens = f.tokens, dataDir = f.espeakData),
                    numThreads = 2, debug = false, provider = "cpu",
                )
            )
        )
        assertEquals(22_050, tts.sampleRate())
        t0 = System.nanoTime()
        val spoken = tts.generate(text = AsrDeviceFiles.SENTENCE, sid = 0, speed = 1.0f).samples
        val ttsMs = (System.nanoTime() - t0) / 1_000_000
        tts.release()
        report("tts_audio_ms", (spoken.size * 1000L / 22_050).toString())
        report("tts_ms", ttsMs.toString())
        assertTrue("the voice produced audio", spoken.size > 22_050)

        // 3. Round trip: the recognizer has to understand what the voice said.
        val resampled = AsrDeviceFiles.resample(spoken, 22_050, 16_000)
        t0 = System.nanoTime()
        val back = AsrOutput.parse(String(AsrJni.transcribe(resampled, resampled.size, 256)!!, Charsets.UTF_8))
        report("roundtrip_ms", ((System.nanoTime() - t0) / 1_000_000).toString())
        val words = AsrDeviceFiles.SENTENCE.split(Regex("[\\s،؟.]+")).filter { it.isNotEmpty() }
        val got = words.count { back.contains(it) }
        report("roundtrip_words_found", "$got/${words.size}")
        assertTrue("recognized $got of ${words.size} spoken words", got * 10 >= words.size * 7)

        AsrJni.unload()
        pack.deleteRecursively()
    }
}
