package ai.alal.desktop.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.TargetDataLine

private fun format(sampleRate: Int) = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)

/** Plays sound through the JVM's own sound API. Nothing is written to a file. */
class JavaSoundOut : AudioOut {
    @Volatile
    private var line: SourceDataLine? = null

    @Volatile
    private var stopped = false

    override val available: Boolean
        get() = try {
            AudioSystem.isLineSupported(DataLine.Info(SourceDataLine::class.java, format(22_050)))
        } catch (_: Throwable) {
            false
        }

    override suspend fun play(audio: Audio) = withContext(Dispatchers.IO) {
        if (audio.samples.isEmpty() || audio.sampleRate <= 0) return@withContext
        stopped = false
        val bytes = ByteArray(audio.samples.size * 2)
        for ((i, sample) in audio.samples.withIndex()) {
            val value = (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
            bytes[2 * i] = value.toByte()
            bytes[2 * i + 1] = (value shr 8).toByte()
        }
        val out = AudioSystem.getSourceDataLine(format(audio.sampleRate))
        try {
            out.open()
            line = out
            out.start()
            var at = 0
            while (at < bytes.size && !stopped) {
                at += out.write(bytes, at, minOf(CHUNK, bytes.size - at))
            }
            if (!stopped) out.drain()
        } finally {
            line = null
            runCatching { out.stop(); out.close() }
        }
    }

    override fun stop() {
        stopped = true
        runCatching { line?.let { it.stop(); it.flush() } }
    }

    private companion object {
        const val CHUNK = 4096
    }
}

/** Reads the microphone through the JVM's own sound API: 16 kHz, mono, straight into memory. */
class JavaSoundMic : Microphone {
    private val wanted = format(Microphone.SAMPLE_RATE)

    override val available: Boolean
        get() = try {
            AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, wanted))
        } catch (_: Throwable) {
            false
        }

    override fun open(): MicStream {
        val line = try {
            AudioSystem.getTargetDataLine(wanted).also { it.open(wanted); it.start() }
        } catch (e: Exception) {
            throw IllegalStateException("The microphone could not be opened. Check that one is connected and not in use by another app.")
        }
        return object : MicStream {
            private val bytes = ByteArray(Microphone.FRAME * 2)

            override fun read(frame: FloatArray): Int {
                val want = minOf(frame.size, Microphone.FRAME) * 2
                var got = 0
                while (got < want) {
                    val n = line.read(bytes, got, want - got)
                    if (n <= 0) return if (got == 0) -1 else got / 2
                    got += n
                }
                for (i in 0 until got / 2) {
                    val value = (bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)
                    frame[i] = value.toShort() / 32768f
                }
                return got / 2
            }

            override fun close() {
                runCatching { line.stop(); line.close() }
            }
        }
    }
}
