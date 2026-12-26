package ai.alal.app

import ai.alal.app.voice.neural.CustomVoices
import ai.alal.app.voice.neural.NeuTts
import ai.alal.app.voice.neural.NeuTtsPack
import ai.alal.app.voice.neural.NeuTtsSpeech
import ai.alal.app.voice.neural.NeuTtsVoice
import ai.alal.app.voice.neural.VoiceCheck
import ai.alal.app.voice.neural.VoiceClip
import ai.alal.app.voice.neural.VoiceMaker
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

/**
 * Runs the NeuTTS Darija voice on a real phone and reports how fast it is. Nothing is played.
 * Needs the voice's files in the app's files folder (scripts/neutts-device-test.sh pushes
 * them); skipped when they are not there. The spoken samples are left in files/neutts-out.
 */
@RunWith(AndroidJUnit4::class)
class NeuTtsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(key: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })
    }

    @Test
    fun everyVoiceSpeaksOnThisPhone() {
        val dir = File(context.filesDir, "neutts-test")
        assumeTrue("voice files not pushed", NeuTtsPack.items.all { File(dir, it.name).isFile })
        val espeak = File(dir, NeuTtsPack.ESPEAK_DIR)
        espeak.deleteRecursively()
        NeuTtsPack.unzip(File(dir, NeuTtsPack.ESPEAK_ZIP), espeak)
        val out = File(context.filesDir, "neutts-out").apply { deleteRecursively(); mkdirs() }

        val threads = InstrumentationRegistry.getArguments().getString("tts_threads")?.toIntOrNull() ?: 4
        val voices = InstrumentationRegistry.getArguments().getString("voices")?.split(",")?.map { it.toInt() }
        var t0 = System.nanoTime()
        var added: NeuTtsVoice? = null
        val voice = NeuTts(context.applicationInfo.nativeLibraryDir, dir, threads) { added }
        report("load_ms", ((System.nanoTime() - t0) / 1_000_000).toString())
        try {
            assertEquals(NeuTtsPack.pack.speakers.size, voice.voices.size)
            for (v in voices ?: voice.voices.indices.toList()) for ((i, sentence) in SENTENCES.withIndex()) {
                t0 = System.nanoTime()
                val pcm = voice.synthesize(sentence, v)!!
                val ms = (System.nanoTime() - t0) / 1_000_000
                val t = voice.lastTiming
                val voiced = NeuTtsSpeech.voicedSeconds(pcm)
                report("voice${v}_s$i", "total=${ms}ms audio=${pcm.size / 24}ms voiced=${(voiced * 1000).toInt()}ms takes=${t.takes} codes=${t.codes} model=${t.modelMs}ms decode=${t.decodeMs}ms")
                assertTrue("voice $v sentence $i can be heard", voiced > 0.3f)
                val bytes = ByteBuffer.allocate(pcm.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asFloatBuffer().put(pcm)
                File(out, "v${v}_s$i.f32").writeBytes(bytes.array())
            }
            // A voice made here from a recording (16 kHz float), if one was pushed.
            val clip = File(dir, "clip.f32")
            val said = File(dir, "clip.txt")
            if (clip.isFile && said.isFile) {
                val bytes = ByteBuffer.wrap(clip.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val found = VoiceClip.analyze(FloatArray(bytes.remaining()).also { bytes.get(it) })
                assertTrue("problems: ${found.problems}", found.usable)
                t0 = System.nanoTime()
                val made = runBlocking { VoiceMaker(context, dir).make("test", said.readText(), found.clip) }
                report("added_ms", "make=${(System.nanoTime() - t0) / 1_000_000}ms clip=${(found.seconds * 1000).toInt()}ms codes=${made.codes.size}")
                File(out, "added.json").writeText(CustomVoices.encode(made))
                added = made
                val pcm = voice.synthesize(SENTENCES[0], CustomVoices.DRAFT_ID)!!
                assertTrue("the added voice can be heard", NeuTtsSpeech.voicedSeconds(pcm) > 0.3f)
                val b = ByteBuffer.allocate(pcm.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                b.asFloatBuffer().put(pcm)
                File(out, "added_s0.f32").writeBytes(b.array())
                // The test the app gives a new voice, when the Darija recognizer is installed here.
                val maker = VoiceMaker(context, dir)
                if (maker.canTranscribe) {
                    t0 = System.nanoTime()
                    val spoken = VoiceCheck.SENTENCES.map { voice.synthesize(it, CustomVoices.DRAFT_ID)!! }
                    val spokenMs = (System.nanoTime() - t0) / 1_000_000
                    t0 = System.nanoTime()
                    val verdict = runBlocking { maker.check(spoken) }
                    report("added_check", "$verdict speak=${spokenMs}ms check=${(System.nanoTime() - t0) / 1_000_000}ms")
                } else {
                    report("added_check", "skipped: no Darija recognizer")
                }
            }
            // Stop ends a sentence that is being made.
            thread { Thread.sleep(400); NeuTts.interrupt() }
            t0 = System.nanoTime()
            assertNull(voice.synthesize(SENTENCES.joinToString(" "), 0))
            report("stop_ms", ((System.nanoTime() - t0) / 1_000_000).toString())
        } finally {
            voice.release()
        }
    }

    private companion object {
        val SENTENCES = listOf(
            "السلام عليكم, كيف داير اليوم?",
            "واخا, غادي نشرح ليك كيفاش تخدم هاد التطبيق.",
            "المغرب بلاد زوينة وفيها بزاف ديال المدن.",
        )
    }
}
