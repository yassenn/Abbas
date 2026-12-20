package ai.alal.app.voice.neural

import ai.alal.app.voice.SpeechText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NeuralPackFilesTest {
    private fun tmp(): File = Files.createTempDirectory("pack").toFile().also { it.deleteOnExit() }

    private fun File.touch(vararg names: String) = names.forEach { File(this, it).apply { parentFile?.mkdirs() }.writeText("x") }

    @Test fun kokoroMultiLangDiscovery() {
        val d = tmp()
        d.touch("model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-us-en.txt", "lexicon-zh.txt", "espeak-ng-data/a", "dict/b")
        val f = NeuralPackFiles.discover(d, NeuralEngineType.KOKORO)
        assertTrue(f.model.endsWith("model.int8.onnx"))
        assertTrue(f.voices!!.endsWith("voices.bin"))
        assertEquals(2, f.lexicons.size)
        assertTrue(f.dictDir!!.endsWith("dict"))
        assertTrue(f.espeakData.endsWith("espeak-ng-data"))
    }

    @Test fun piperNeedsNoVoicesAndToleratesKeptTopFolder() {
        val d = tmp()
        d.touch("vits-piper/en_US-lessac-medium.onnx", "vits-piper/tokens.txt", "vits-piper/espeak-ng-data/a")
        val f = NeuralPackFiles.discover(d, NeuralEngineType.PIPER)
        assertTrue(f.model.endsWith("en_US-lessac-medium.onnx"))
        assertEquals(null, f.voices)
        assertEquals(null, f.dictDir)
    }

    @Test fun kittenNeedsVoices() {
        val d = tmp()
        d.touch("model.onnx", "voices.bin", "tokens.txt", "espeak-ng-data/a")
        assertTrue(NeuralPackFiles.discover(d, NeuralEngineType.KITTEN).voices!!.endsWith("voices.bin"))
        File(d, "voices.bin").delete()
        try {
            NeuralPackFiles.discover(d, NeuralEngineType.KITTEN)
            fail("expected failure")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("voices.bin"))
        }
    }

    @Test fun matchaSeparatesTheVocoderFromTheVoice() {
        val d = tmp()
        d.touch("model-steps-3.onnx", "vocos-22khz-univ.onnx", "tokens.txt", "espeak-ng-data/a")
        val f = NeuralPackFiles.discover(d, NeuralEngineType.MATCHA)
        assertTrue(f.model.endsWith("model-steps-3.onnx"))
        assertTrue(f.vocoder!!.endsWith("vocos-22khz-univ.onnx"))
        File(d, "vocos-22khz-univ.onnx").delete()
        try {
            NeuralPackFiles.discover(d, NeuralEngineType.MATCHA)
            fail("expected failure")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("vocoder"))
        }
    }

    @Test fun supertonicFindsItsPartsWithoutTokensOrEspeak() {
        val d = tmp()
        d.touch(
            "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
            "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin",
        )
        val f = NeuralPackFiles.discover(d, NeuralEngineType.SUPERTONIC)
        assertEquals(7, f.parts.size)
        assertTrue(f.parts.getValue("vector").endsWith("vector_estimator.int8.onnx"))
        File(d, "tts.json").delete()
        try {
            NeuralPackFiles.discover(d, NeuralEngineType.SUPERTONIC)
            fail("expected failure")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("json"))
        }
    }

    @Test fun missingFilesGiveReadableError() {
        val d = tmp()
        d.touch("model.onnx", "tokens.txt")
        try {
            NeuralPackFiles.discover(d, NeuralEngineType.KOKORO)
            fail("expected failure")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("espeak-ng-data"))
            assertTrue(e.message!!.contains("voices.bin"))
            assertTrue(e.message!!.contains("found:"))
        }
    }

    @Test fun cleaningKeepsPunctuationAndNumbers() {
        val out = SpeechText.clean("**Hello**, world! Is 3.5 ok? See `x` (yes); [link](http://a.b) https://c.d done.")
        assertEquals("Hello, world! Is 3.5 ok? See x (yes); link done.", out)
    }

    @Test fun speakerListMapping() {
        val pack = VoicePacks.byId("kokoro-en-v0_19")!!
        val sp = VoiceSpeakers.forPack(pack, null)
        assertEquals(11, sp.size)
        assertEquals("Bella", sp[1].name)
        assertEquals("UK M", sp[10].tag)
        val multi = VoicePacks.byId("kokoro-int8-multi-lang-v1_1")!!
        val numbered = VoiceSpeakers.forPack(multi, null)
        assertEquals(103, numbered.size)
        assertEquals("Voice 7", numbered[7].name)
        val d = tmp()
        File(d, "speakers.txt").writeText("0 af_maple\n1 bm_lewis\n")
        val named = VoiceSpeakers.forPack(multi, d)
        assertEquals(VoiceSpeaker(0, "Maple", "US F"), named[0])
        assertEquals("UK M", named[1].tag)
        assertEquals("Hi, I'm Bella. This is how I'll read your replies.", VoiceSpeakers.sample("Bella"))
    }

    @Test fun sentencesStaySeparateWithPunctuation() {
        val s = ai.alal.app.voice.SpeechPlan.plan("This is the first sentence, with a comma. Here is the second one! And a third?")
        assertEquals(3, s.size)
        assertTrue(s[0].text.endsWith("comma."))
    }
}
