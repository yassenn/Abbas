package ai.alal.app.voice.neural

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Streams speech: sentence N+1 is synthesized while sentence N plays, so audio starts after the
 * first sentence. Spoken text is never logged.
 */
private const val PAUSE_MS = 150

class NeuralSpeaker(private val engine: NeuralTtsEngine) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null
    @Volatile private var track: AudioTrack? = null

    fun speak(
        pack: VoicePack,
        packDir: java.io.File,
        sentences: List<String>,
        speakerId: Int,
        speed: Float,
        onError: (String) -> Unit = {},
        onFinished: () -> Unit,
    ) {
        stop()
        if (sentences.isEmpty()) {
            onFinished()
            return
        }
        job = scope.launch {
            var completed = false
            try {
                engine.load(pack, packDir)
                val rate = engine.sampleRate
                if (rate <= 0) {
                    ai.alal.app.inference.ModelLoadLog.record("TTS (sherpa-onnx)", 0, false, "model loaded but reports no sample rate")
                    onError("model loaded but reports no sample rate")
                    return@launch
                }
                val audio = Channel<FloatArray>(capacity = 1)
                val producer = launch {
                    try {
                        val gap = FloatArray((rate * PAUSE_MS / 1000).toInt())
                        for ((i, s) in sentences.withIndex()) {
                            if (!isActive) break
                            val pcm = engine.synthesize(s, speakerId, speed)
                            if (pcm != null && pcm.isNotEmpty()) {
                                audio.send(pcm)
                                if (i < sentences.size - 1) audio.send(gap) // short natural pause between sentences
                            }
                        }
                    } finally {
                        audio.close()
                    }
                }
                val t = newTrack(rate)
                track = t
                var frames = 0L
                try {
                    t.play()
                    var trackDead = false
                    for (pcm in audio) {
                        var off = 0
                        while (off < pcm.size && isActive) {
                            val n = t.write(pcm, off, pcm.size - off, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) { trackDead = true; break }
                            off += n
                        }
                        // Count only what was really written: a dead track (route change,
                        // Bluetooth drop) would otherwise leave the wait below spinning forever.
                        frames += off
                        if (trackDead) break
                    }
                    t.stop() // stream mode: plays out what is buffered
                    var lastHead = -1
                    var stalled = 0
                    while (isActive && t.playbackHeadPosition < frames) {
                        val head = t.playbackHeadPosition
                        stalled = if (head == lastHead) stalled + 1 else 0
                        lastHead = head
                        if (stalled > 50) break // 2 s without progress: the track is not playing
                        delay(40)
                    }
                    completed = true
                } finally {
                    producer.cancel()
                    try { t.pause(); t.flush() } catch (_: Exception) {}
                    t.release()
                    if (track === t) track = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Synthesis/playback failure, including UnsatisfiedLinkError from the sherpa JNI lib
                // (an Error, which would otherwise crash the app): record it and report finished.
                ai.alal.app.inference.ModelLoadLog.record("TTS (sherpa-onnx)", 0, false, "${t.javaClass.name}: ${t.message}")
                onError("${t.javaClass.simpleName}: ${t.message}")
            } finally {
                if (completed || isActive) onFinished()
            }
        }
    }

    private fun newTrack(rate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, rate * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun stop() {
        job?.cancel()
        job = null
        try { track?.pause(); track?.flush() } catch (_: Exception) {}
    }

    fun dispose() {
        stop()
        scope.cancel()
    }
}
