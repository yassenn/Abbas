package ai.alal.app.voice.neural

import ai.alal.app.voice.SpeechChunk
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Streams speech. Chunks can be queued while earlier ones are still playing (a reply that
 * is still being written), and chunk N+1 is synthesized while chunk N plays, so audio
 * starts after the first sentence. Spoken text is never logged.
 */
class NeuralSpeaker(private val engine: NeuralTtsEngine) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var queue: Channel<SpeechChunk>? = null

    /** Loudness of what is being played, 0..1, for a speaking indicator. 0 when silent. */
    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level

    /** Loads the voice ahead of the first reply, so that reply does not wait for it. */
    fun warmUp(pack: VoicePack, packDir: java.io.File) {
        scope.launch {
            try {
                val t0 = android.os.SystemClock.elapsedRealtime()
                engine.load(pack, packDir)
                if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "warm-up: engine ready after ${android.os.SystemClock.elapsedRealtime() - t0} ms")
            } catch (_: Throwable) {
                // The first reply loads it again and reports the failure there.
            }
        }
    }

    /** Speaks a complete list of chunks. */
    fun speak(
        pack: VoicePack,
        packDir: java.io.File,
        chunks: List<SpeechChunk>,
        speakerId: Int,
        speed: Float,
        onError: (String) -> Unit = {},
        onFinished: () -> Unit,
    ) {
        if (chunks.isEmpty()) {
            stop()
            onFinished()
            return
        }
        begin(pack, packDir, speakerId, speed, onError, onFinished)
        enqueue(chunks)
        endInput()
    }

    /** Opens a session: [enqueue] chunks as they become available, then call [endInput]. */
    fun begin(
        pack: VoicePack,
        packDir: java.io.File,
        speakerId: Int,
        speed: Float,
        onError: (String) -> Unit = {},
        onFinished: () -> Unit,
    ) {
        stop()
        val input = Channel<SpeechChunk>(Channel.UNLIMITED)
        queue = input
        job = scope.launch {
            var completed = false
            try {
                val t0 = android.os.SystemClock.elapsedRealtime()
                engine.load(pack, packDir)
                if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "engine ready after ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                val rate = engine.sampleRate
                if (rate <= 0) {
                    ai.alal.app.inference.ModelLoadLog.record("TTS (sherpa-onnx)", 0, false, "model loaded but reports no sample rate")
                    onError("model loaded but reports no sample rate")
                    return@launch
                }
                val ownSpeed = engine.setsOwnSpeed
                // One chunk synthesized ahead of the one being played.
                val audio = Channel<FloatArray>(capacity = 1)
                val producer = launch {
                    try {
                        for (chunk in input) {
                            if (!isActive) break
                            val ts = android.os.SystemClock.elapsedRealtime()
                            // Null: the idle timer freed the voice while the reply was slow to arrive.
                            val pcm = engine.synthesize(chunk.text, speakerId, speed) ?: run {
                                engine.load(pack, packDir)
                                engine.synthesize(chunk.text, speakerId, speed)
                            } ?: if (isActive) throw IllegalStateException("the voice could not say a sentence") else break
                            if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "synth ${chunk.text.length} chars in ${android.os.SystemClock.elapsedRealtime() - ts} ms -> ${pcm.size * 1000L / rate} ms of audio, since begin ${android.os.SystemClock.elapsedRealtime() - t0} ms")
                            if (pcm.isEmpty()) continue
                            audio.send(PcmShaping.shape(pcm, rate, (if (ownSpeed) chunk.pauseAfterMs / speed.coerceIn(0.5f, 2f) else chunk.pauseAfterMs.toFloat()).toInt()))
                        }
                    } finally {
                        audio.close()
                    }
                }
                val t = newTrack(rate)
                if (!ownSpeed && speed != 1f) t.playbackParams = t.playbackParams.setSpeed(speed.coerceIn(0.5f, 2f)).setPitch(1f)
                track = t
                var frames = 0L
                try {
                    t.play()
                    val slice = (rate / 20).coerceAtLeast(256) // 50 ms: Stop and the level meter react quickly
                    var trackDead = false
                    for (pcm in audio) {
                        var off = 0
                        while (off < pcm.size && isActive) {
                            val len = minOf(slice, pcm.size - off)
                            _level.value = PcmShaping.level(pcm, off, len)
                            val n = t.write(pcm, off, len, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) { trackDead = true; break }
                            off += n
                        }
                        // Count only what was really written: a dead track (route change,
                        // Bluetooth drop) would otherwise leave the wait below spinning forever.
                        frames += off
                        if (trackDead) break
                    }
                    if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "all audio written: ${frames * 1000L / rate} ms, trackDead=$trackDead")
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
                    // The counter is ahead of the loudspeaker: give the last sound time to come
                    // out before the track is released, or the end of the last word is cut.
                    if (isActive) delay(TAIL_MS)
                    completed = true
                } finally {
                    _level.value = 0f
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

    fun enqueue(chunks: List<SpeechChunk>) {
        val q = queue ?: return
        for (c in chunks) q.trySend(c)
    }

    /** No more chunks will come: playback finishes once the queue has been spoken. */
    fun endInput() {
        queue?.close()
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
            // About 300 ms (4 bytes per sample): short enough that Stop is heard at once.
            .setBufferSizeInBytes(maxOf(min, rate * 4 * 3 / 10))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun stop() {
        queue?.close()
        queue = null
        if (job != null) {
            job?.cancel()
            engine.interrupt()
        }
        job = null
        _level.value = 0f
        try { track?.pause(); track?.flush() } catch (_: Exception) {}
    }

    fun dispose() {
        stop()
        scope.cancel()
    }

    private companion object {
        const val TAIL_MS = 180L
    }
}

/** Sample-level touches that make chunked speech sound continuous. Pure Kotlin, unit tested. */
object PcmShaping {
    private const val SILENCE = 0.004f
    private const val KEEP_MS = 25
    private const val FADE_MS = 6

    /**
     * Trims the engine's own leading/trailing silence (it varies per sentence, which makes
     * the rhythm uneven), fades both edges so chunk joins do not click, and appends exactly
     * [pauseMs] of silence.
     */
    fun shape(pcm: FloatArray, rate: Int, pauseMs: Int): FloatArray {
        val keep = rate * KEEP_MS / 1000
        var first = 0
        while (first < pcm.size && kotlin.math.abs(pcm[first]) < SILENCE) first++
        if (first == pcm.size) return FloatArray((rate.toLong() * pauseMs.coerceAtLeast(0) / 1000).toInt())
        var last = pcm.size - 1
        while (last > first && kotlin.math.abs(pcm[last]) < SILENCE) last--
        val from = (first - keep).coerceAtLeast(0)
        val to = (last + 1 + keep).coerceAtMost(pcm.size)
        val voiced = to - from
        val out = FloatArray(voiced + (rate.toLong() * pauseMs.coerceAtLeast(0) / 1000).toInt())
        System.arraycopy(pcm, from, out, 0, voiced)
        val fade = minOf(rate * FADE_MS / 1000, voiced / 2)
        for (i in 0 until fade) {
            val g = i.toFloat() / fade
            out[i] *= g
            out[voiced - 1 - i] *= g
        }
        return out
    }

    /** Loudness of a slice mapped to 0..1 (RMS, speech at normal level lands around 0.5). */
    fun level(pcm: FloatArray, offset: Int, length: Int): Float {
        if (length <= 0) return 0f
        var sum = 0.0
        for (i in offset until offset + length) sum += pcm[i] * pcm[i]
        return (kotlin.math.sqrt(sum / length) * 4.0).toFloat().coerceIn(0f, 1f)
    }
}
