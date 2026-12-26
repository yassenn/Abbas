package ai.alal.app.voice.neural

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Gets a recording as 16 kHz mono. The sound stays in memory: it is never written or logged. */
object ClipSource {
    /** Only the start of a long file is looked at. */
    const val MAX_FILE_SECONDS = 60
    const val MAX_RECORD_SECONDS = 15

    /** Records until [stop] says so, or [MAX_RECORD_SECONDS]. Needs the microphone permission. */
    @SuppressLint("MissingPermission")
    suspend fun record(stop: () -> Boolean, onLevel: (Float, Float) -> Unit): FloatArray = withContext(Dispatchers.IO) {
        val min = AudioRecord.getMinBufferSize(VoiceClip.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.MIC, VoiceClip.RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceClip.RATE),
        )
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone could not be opened.")
            mic.startRecording()
            if (mic.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("The microphone is in use by something else.")
            val out = FloatArray(VoiceClip.RATE * MAX_RECORD_SECONDS)
            val frame = ShortArray(VoiceClip.RATE / 20)
            var size = 0
            while (isActive && !stop() && size < out.size) {
                val n = mic.read(frame, 0, minOf(frame.size, out.size - size))
                if (n <= 0) throw IOException("The microphone stopped.")
                var sum = 0.0
                for (i in 0 until n) {
                    val v = frame[i] / 32768f
                    out[size + i] = v
                    sum += v * v
                }
                size += n
                onLevel((sqrt(sqrt(sum / n)) * 1.8).toFloat().coerceIn(0f, 1f), size / VoiceClip.RATE.toFloat())
            }
            out.copyOf(size)
        } finally {
            try { mic.stop() } catch (_: IllegalStateException) {}
            mic.release()
        }
    }

    /** Decodes an audio file the person picked. */
    suspend fun fromFile(context: Context, uri: Uri): FloatArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("There is no sound in that file.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            var out = FloatArray(rate * 10)
            var size = 0
            val info = MediaCodec.BufferInfo()
            var fed = false
            var idle = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!fed) {
                    val i = decoder.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = decoder.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    idle = 0
                    val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buffer.position(info.offset).limit(info.offset + info.size)
                    val frames = info.size / (if (float) 4 else 2) / channels
                    if (size + frames > out.size) out = out.copyOf(maxOf(out.size * 2, size + frames))
                    for (f in 0 until frames) {
                        var sum = 0f
                        for (c in 0 until channels) sum += if (float) buffer.float else buffer.short / 32768f
                        out[size++] = sum / channels
                    }
                    decoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    if (size >= rate * MAX_FILE_SECONDS) break
                } else if (fed && ++idle > 500) {
                    throw IOException("That file could not be read to the end.")
                }
            }
            VoiceClip.resample(out.copyOf(size), rate)
        } catch (e: IllegalArgumentException) {
            throw IOException("That kind of audio file is not supported.", e)
        } catch (e: IllegalStateException) {
            // CancellationException is one too: let it through.
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw IOException("That audio file is damaged.", e)
        } finally {
            try { codec?.stop() } catch (_: IllegalStateException) {}
            codec?.release()
            extractor.release()
        }
    }

    private const val WAIT_US = 10_000L
}
