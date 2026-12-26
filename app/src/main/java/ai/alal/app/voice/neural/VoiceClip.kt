package ai.alal.app.voice.neural

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What is wrong with a recording, in words the person can act on. */
enum class ClipProblem(val message: String, val blocking: Boolean) {
    TOO_SHORT("There are less than 3 seconds of speech. Record one or two full sentences.", true),
    SILENT("No speech could be heard. Move closer to the microphone.", true),
    CLIPPED("The sound is distorted because it is too loud. Move back a little and try again.", true),
    NOISY("There is a lot of noise behind the voice. The new voice will pick it up; a quiet room works better.", false),
    QUIET("The recording is quiet. Moving closer to the microphone gives a better voice.", false),
}

/** The part of a recording that is used, at 16 kHz and normal loudness, and what was found. */
class ClipAnalysis(
    val clip: FloatArray,
    val seconds: Float,
    /** How far speech stands above the background, in decibels. */
    val snrDb: Int,
    val problems: List<ClipProblem>,
) {
    val usable: Boolean get() = problems.none { it.blocking }
}

/**
 * Looks at a recording and picks the stretch a voice is made from: 3 to 8 seconds of
 * continuous speech that starts and ends in a pause. Pure Kotlin, unit tested.
 */
object VoiceClip {
    const val RATE = 16_000
    const val MIN_SECONDS = 3f
    const val MAX_SECONDS = 8f

    private const val HOP = RATE / 50 // 20 ms
    private const val EDGE = RATE / 10 // silence kept at each end
    private const val PEAK = 0.7f

    fun analyze(pcm: FloatArray): ClipAnalysis {
        val n = pcm.size / HOP
        val rms = FloatArray(n) { f ->
            var sum = 0.0
            for (i in f * HOP until (f + 1) * HOP) sum += pcm[i] * pcm[i]
            sqrt(sum / HOP).toFloat()
        }
        val sorted = rms.sortedArray()
        val loud = if (n == 0) 0f else sorted[(n * 9 / 10).coerceAtMost(n - 1)]
        val floor = if (n == 0) 0f else sorted[n / 20]
        if (loud < 0.003f) return ClipAnalysis(FloatArray(0), 0f, 0, listOf(ClipProblem.SILENT))

        val snr = (20 * log10(loud / (floor + 1e-5f))).toInt()
        // Speech is what stands clearly above the background; noise must not count as speech.
        val threshold = maxOf(loud * 0.08f, min(floor * 2f, loud * 0.5f))
        val range = pick(BooleanArray(n) { rms[it] >= threshold })
        val from = (range.first * HOP - EDGE).coerceAtLeast(0)
        val to = ((range.last + 1) * HOP + EDGE).coerceAtMost(pcm.size)
        val part = if (range.isEmpty()) FloatArray(0) else pcm.copyOfRange(from, to)
        val seconds = (range.last - range.first + 1).coerceAtLeast(0) * HOP / RATE.toFloat()

        val problems = ArrayList<ClipProblem>()
        if (seconds < MIN_SECONDS) problems += ClipProblem.TOO_SHORT
        val clipped = part.count { abs(it) >= 0.985f }
        if (part.isNotEmpty() && clipped > part.size / 1_000) problems += ClipProblem.CLIPPED
        if (snr < 20) problems += ClipProblem.NOISY
        if (loud < 0.02f) problems += ClipProblem.QUIET

        val peak = part.maxOfOrNull { abs(it) } ?: 0f
        if (peak > 0f) for (i in part.indices) part[i] = part[i] * PEAK / peak
        return ClipAnalysis(part, seconds, snr, problems)
    }

    /**
     * The frames to use. Speech is cut into runs at pauses; neighbouring runs are joined while
     * they fit in [MAX_SECONDS] and no pause is long. The stretch with most speech wins. A run
     * longer than that is cut at its end.
     */
    internal fun pick(speech: BooleanArray): IntRange {
        val runs = ArrayList<IntRange>()
        var start = -1
        var gap = 0
        for (i in speech.indices) {
            if (speech[i]) {
                if (start < 0) start = i
                gap = 0
            } else if (start >= 0 && ++gap >= PAUSE) {
                runs += start..i - gap
                start = -1
                gap = 0
            }
        }
        if (start >= 0) runs += start..(speech.size - 1 - gap)
        val max = (MAX_SECONDS * RATE / HOP).toInt()
        var best = IntRange.EMPTY
        var bestSpeech = 0
        for (a in runs.indices) {
            var spoken = 0
            for (b in a until runs.size) {
                if (b > a && runs[b].first - runs[b - 1].last > LONG_PAUSE) break
                val end = min(runs[b].last, runs[a].first + max - 1)
                if (b > a && end < runs[b].last) break
                spoken += end - runs[b].first + 1
                if (spoken > bestSpeech) {
                    bestSpeech = spoken
                    best = runs[a].first..end
                }
            }
        }
        return best
    }

    private const val PAUSE = 10 // 200 ms
    private const val LONG_PAUSE = 40 // 800 ms

    /** Band-limited resampling to 16 kHz (windowed sinc). */
    fun resample(input: FloatArray, rate: Int): FloatArray {
        if (rate == RATE || input.isEmpty()) return input
        val step = rate.toDouble() / RATE
        val cutoff = min(1.0, 1.0 / step) * 0.95
        val half = (ZEROS / cutoff).toInt() + 1
        val out = FloatArray((input.size / step).toInt())
        for (i in out.indices) {
            val center = i * step
            val base = center.toInt()
            var sum = 0.0
            var weight = 0.0
            for (j in (base - half).coerceAtLeast(0)..(base + half).coerceAtMost(input.size - 1)) {
                val x = j - center
                if (abs(x) > half) continue
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x * cutoff) / (PI * x * cutoff)
                val w = sinc * (0.5 + 0.5 * cos(PI * x / half))
                sum += input[j] * w
                weight += w
            }
            out[i] = if (weight > 1e-6) (sum / weight).toFloat() else 0f
        }
        return out
    }

    private const val ZEROS = 12
}
