package ai.alal.app.voice.conversation

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlin.math.sqrt

/**
 * The microphone, as 16 kHz mono frames. Opened with the phone's echo canceller so that
 * Alal's own voice from the loudspeaker is removed before anything listens to it.
 * Audio is processed in memory and never written anywhere.
 */
class MicCapture {
    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private val pcm = ShortArray(FRAME)

    val isOpen: Boolean get() = record != null

    /** Throws when the microphone cannot be opened (no permission, or held by a call). */
    @SuppressLint("MissingPermission")
    fun open() {
        if (record != null) return
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = maxOf(min, FRAME * 2 * 8)
        val r = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size,
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            throw IllegalStateException("The microphone could not be opened.")
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(r.audioSessionId)?.also { it.enabled = true }
            if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true }
        } catch (_: Throwable) {
        }
        r.startRecording()
        if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            r.release()
            throw IllegalStateException("The microphone is in use by something else.")
        }
        record = r
    }

    /** Blocks for one frame (32 ms). Returns the number of samples written to [out], or -1 on failure. */
    fun read(out: FloatArray): Int {
        val r = record ?: return -1
        var got = 0
        while (got < FRAME) {
            val n = r.read(pcm, got, FRAME - got)
            if (n <= 0) return -1
            got += n
        }
        for (i in 0 until FRAME) out[i] = pcm[i] / 32768f
        return FRAME
    }

    fun close() {
        try {
            aec?.release()
            ns?.release()
            record?.stop()
        } catch (_: Throwable) {
        }
        try {
            record?.release()
        } catch (_: Throwable) {
        }
        aec = null
        ns = null
        record = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        /** 512 samples: the window the voice detector works on. */
        const val FRAME = 512
        const val FRAME_MS = FRAME * 1000 / SAMPLE_RATE

        val echoCancellerAvailable: Boolean
            get() = try {
                AcousticEchoCanceler.isAvailable()
            } catch (_: Throwable) {
                false
            }

        /** Loudness of a frame, 0..1, shaped so normal speech sits around the middle. */
        fun level(samples: FloatArray, count: Int): Float {
            if (count <= 0) return 0f
            var sum = 0.0
            for (i in 0 until count) sum += samples[i] * samples[i]
            val rms = sqrt(sum / count).toFloat()
            return (sqrt(rms) * 1.8f).coerceIn(0f, 1f)
        }
    }
}
