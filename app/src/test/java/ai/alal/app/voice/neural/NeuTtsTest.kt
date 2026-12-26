package ai.alal.app.voice.neural

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

class NeuTtsTest {
    @get:Rule val folder = TemporaryFolder()

    private val hello = "ʔassalˈaːm ʕlˈiːkm. kˈajfa dˈaːjr ʔaljˈawm?"

    private fun tone(seconds: Float, level: Float = 0.2f) =
        FloatArray((seconds * NeuTtsSpeech.SAMPLE_RATE).toInt()) { (level * sin(2 * PI * 200 * it / NeuTtsSpeech.SAMPLE_RATE)).toFloat() }

    @Test fun soundsLeaveOutStressLengthAndPunctuation() {
        assertEquals(2, NeuTtsSpeech.sounds("ˈaːˌb, .?"))
        assertEquals(0, NeuTtsSpeech.sounds("... !"))
    }

    @Test fun silentTakesAreRefused() {
        val silent = FloatArray(NeuTtsSpeech.SAMPLE_RATE * 3)
        assertEquals(0f, NeuTtsSpeech.voicedSeconds(silent), 0f)
        assertFalse(NeuTtsSpeech.isUsable(0f, 150, hello))
        assertTrue(NeuTtsSpeech.voicedSeconds(tone(3f, level = 0.001f)) == 0f)
    }

    @Test fun ordinaryTakesAreKept() {
        val voiced = NeuTtsSpeech.voicedSeconds(tone(2f) + FloatArray(NeuTtsSpeech.SAMPLE_RATE))
        assertEquals(2f, voiced, 0.05f)
        assertTrue(NeuTtsSpeech.isUsable(voiced, 150, hello))
    }

    @Test fun takesThatNeverEndOrAreCutShortAreRefused() {
        assertFalse(NeuTtsSpeech.isUsable(5f, NeuTtsSpeech.maxCodes(hello), hello))
        assertFalse(NeuTtsSpeech.isUsable(0.3f, 20, hello))
    }

    @Test fun theLimitGrowsWithTheSentenceAndHasABound() {
        assertEquals(100, NeuTtsSpeech.maxCodes("a"))
        assertTrue(NeuTtsSpeech.maxCodes(hello) in 200..400)
        assertEquals(1_500, NeuTtsSpeech.maxCodes("a".repeat(5_000)))
    }

    @Test fun voicesAreReadAndDamagedOnesRefused() {
        val v = NeuTtsVoices.parse("""{"voices":[{"name":"F1","tag":"MA F","phonemes":"ˈa","codes":[0,65535]}]}""").single()
        assertEquals("F1", v.name)
        assertArrayEquals(intArrayOf(0, 65535), v.codes)
        for (bad in listOf("""{"name":"x","phonemes":"a","codes":[65536]}""", """{"name":"x","phonemes":"a","codes":[]}""")) {
            assertThrows(IllegalArgumentException::class.java) { NeuTtsVoices.parse("""{"voices":[$bad]}""") }
        }
    }

    @Test fun theVoiceIsNeverADefaultOrADownload() {
        assertFalse(NeuTtsPack.pack in VoicePacks.all)
        assertNull(VoicePacks.byId(NeuTtsPack.pack.id))
        assertEquals(NeuralEngineType.PIPER, VoicePacks.forLanguage("ary")!!.engine)
        assertFalse(NeuTtsPack.pack.downloadable)
    }

    @Test fun everyFileIsPinnedAndMissingOnesAreNamed() {
        for (item in NeuTtsPack.items) {
            assertTrue(item.name, item.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(item.name, item.sizeBytes > 0)
        }
        assertEquals(listOf(NeuTtsPack.VOICES), NeuTtsPack.missing(NeuTtsPack.items.map { it.name } - NeuTtsPack.VOICES))
    }

    @Test fun copiesAreHashed() = runBlocking {
        val out = File(folder.root, "copy")
        var copied = 0L
        val sha = NeuTtsPack.copyHashed(ByteArrayInputStream("abc".toByteArray()), out) { copied += it }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha)
        assertEquals("abc", out.readText())
        assertEquals(3L, copied)
    }

    @Test fun thePhonemeDataUnpacksOnlyInsideItsFolder() {
        fun zip(name: String) = File(folder.root, "z.zip").also { f ->
            ZipOutputStream(f.outputStream()).use { it.putNextEntry(ZipEntry(name)); it.write(1); it.closeEntry() }
        }
        val dest = File(folder.root, "data")
        NeuTtsPack.unzip(zip("lang/sem/ar"), dest)
        assertTrue(File(dest, "lang/sem/ar").isFile)
        assertThrows(IOException::class.java) { NeuTtsPack.unzip(zip("../evil"), dest) }
        assertFalse(File(folder.root, "evil").exists())
    }
}
