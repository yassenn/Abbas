package ai.alal.app

import ai.alal.app.voice.SpeechPlan
import ai.alal.app.voice.conversation.BargeInDetector
import ai.alal.app.voice.conversation.ConversationSession
import ai.alal.app.voice.conversation.MicCapture
import ai.alal.app.voice.neural.NeuralSpeaker
import ai.alal.app.voice.neural.NeuralTtsEngine
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays the installed Darija voice through the phone's loudspeaker, the way a conversation
 * does, while the microphone watches for someone cutting in. Nobody speaks during the test,
 * so every "cut in" it counts is Alal hearing its own voice. Also checks that the whole
 * reply is played. Needs the Darija voice installed and the microphone permission; skipped
 * otherwise. Reports numbers only: no audio is kept and no text is logged.
 */
@RunWith(AndroidJUnit4::class)
class DarijaPlaybackDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun report(key: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value) })
    }

    @Test
    fun ownVoiceDoesNotCutIn() {
        val pack = VoicePacks.byId(VoicePacks.DARIJA_ID)!!
        val packs = VoicePackManager(context)
        assumeTrue("Darija voice not installed", packs.isInstalled(pack))
        assumeTrue(
            "no microphone permission",
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        report("play_volume", "${audio.getStreamVolume(AudioManager.STREAM_MUSIC)}/${audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
        report("play_echo_canceller", MicCapture.echoCancellerAvailable.toString())

        val engine = NeuralTtsEngine()
        val speaker = NeuralSpeaker(engine)
        val vad = Vad(
            assetManager = context.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = ConversationSession.VAD_ASSET, threshold = 0.5f, minSilenceDuration = 0.1f,
                    minSpeechDuration = 0.1f, windowSize = MicCapture.FRAME, maxSpeechDuration = 30f,
                ),
                sampleRate = MicCapture.SAMPLE_RATE, numThreads = 1, provider = "cpu", debug = false,
            ),
        )
        val mic = MicCapture()
        try {
            REPLIES.forEachIndexed { index, reply ->
                val chunks = SpeechPlan.plan(reply, english = false, arabic = true)
                val done = CountDownLatch(1)
                val playing = AtomicBoolean(true)
                // First reply: the microphone is opened fresh. Later ones: it has been open a while.
                if (!mic.isOpen) mic.open()
                vad.reset()
                val detector = BargeInDetector(BargeInDetector.SPEAKER_MS)
                var cutIns = 0
                var firstCutInMs = -1L
                var speechFrames = 0
                var frames = 0
                var levelSum = 0f
                val t0 = System.nanoTime()
                speaker.speak(pack, packs.packDir(pack), chunks, 0, 1.0f, onError = { report("play_error", it) }) {
                    playing.set(false)
                    done.countDown()
                }
                val frame = FloatArray(MicCapture.FRAME)
                while (playing.get() && System.nanoTime() - t0 < 60_000_000_000L) {
                    if (mic.read(frame) <= 0) break
                    frames++
                    levelSum += MicCapture.level(frame, MicCapture.FRAME)
                    vad.acceptWaveform(frame)
                    while (!vad.empty()) vad.pop()
                    val speech = vad.isSpeechDetected()
                    if (speech) speechFrames++
                    if (detector.onFrame(speech, MicCapture.FRAME_MS)) {
                        detector.reset()
                        cutIns++
                        if (firstCutInMs < 0) firstCutInMs = (System.nanoTime() - t0) / 1_000_000
                    }
                }
                done.await(5, TimeUnit.SECONDS)
                val tookMs = (System.nanoTime() - t0) / 1_000_000
                report(
                    "play_reply_$index",
                    "chunks=${chunks.size} took_ms=$tookMs heard_as_speech_ms=${speechFrames * MicCapture.FRAME_MS} " +
                        "own_voice_cut_ins=$cutIns first_cut_in_ms=$firstCutInMs mic_level=${"%.2f".format(levelSum / frames.coerceAtLeast(1))}",
                )
                Thread.sleep(600)
            }
        } finally {
            mic.close()
            speaker.dispose()
            try { vad.release() } catch (_: Throwable) {}
        }
    }

    private companion object {
        val REPLIES = listOf(
            "مرحبا بيك. أنا هنا باش نعاونك فأي حاجة بغيتي.",
            "المغرب بلاد زوينة وفيها بزاف ديال المدن اللي تستاهل الزيارة. الدار البيضاء هي أكبر مدينة فالمغرب، والرباط هي العاصمة.",
            "إلا بغيتي تطيب الطاجين خاصك اللحم والخضرة والزيت والعطرية. من بعد خليه يطيب على نار هادية.",
        )
    }
}
