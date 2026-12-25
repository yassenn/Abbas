package ai.alal.desktop.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Changes the sample rate of sound with a windowed-sinc filter. Going down in rate, everything
 * above the new rate's half is filtered out first; without that, the high parts of speech fold
 * back over the low ones and a recogniser hears noise where there were consonants.
 */
object Resample {
    private const val HALF_WIDTH = 16

    fun to(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || samples.isEmpty()) return samples.copyOf()
        val count = (samples.size.toLong() * toRate / fromRate).toInt()
        val step = fromRate.toDouble() / toRate
        // Relative to the input rate: 1 when going up, toRate / fromRate when going down.
        val cutoff = min(1.0, toRate.toDouble() / fromRate) * 0.95
        val reach = HALF_WIDTH / cutoff
        val out = FloatArray(count)
        for (i in 0 until count) {
            val center = i * step
            val first = maxOf(0, (center - reach).toInt())
            val last = minOf(samples.size - 1, (center + reach).toInt() + 1)
            var sum = 0.0
            var weight = 0.0
            for (j in first..last) {
                val x = (j - center) * cutoff
                val window = 0.5 + 0.5 * cos(PI * x / HALF_WIDTH)
                if (x <= -HALF_WIDTH || x >= HALF_WIDTH) continue
                val w = (if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)) * window
                sum += samples[j] * w
                weight += w
            }
            out[i] = if (weight != 0.0) (sum / weight).toFloat() else 0f
        }
        return out
    }
}

/** How far what was heard is from what was said, counted in words. */
object WordErrors {
    private val numbers = mapOf(
        "0" to "zero", "1" to "one", "2" to "two", "3" to "three", "4" to "four", "5" to "five",
        "6" to "six", "7" to "seven", "8" to "eight", "9" to "nine", "10" to "ten",
    )

    fun words(text: String): List<String> =
        text.lowercase().replace(Regex("[^a-z0-9' ]"), " ").split(' ').map { it.trim('\'') }.filter { it.isNotEmpty() }.map { numbers[it] ?: it }

    /** Word error rate: words changed, missing or added, over the words that were said. 0 is a perfect match. */
    fun rate(said: String, heard: String): Double {
        val a = words(said)
        // A recogniser that writes one said word as two ("to morrow") heard it right.
        val wanted = a.toSet()
        val b = ArrayList<String>()
        val raw = words(heard)
        var k = 0
        while (k < raw.size) {
            if (k + 1 < raw.size && raw[k] + raw[k + 1] in wanted && !(raw[k] in wanted && raw[k + 1] in wanted)) {
                b += raw[k] + raw[k + 1]
                k += 2
            } else {
                b += raw[k]
                k++
            }
        }
        if (a.isEmpty()) return if (b.isEmpty()) 0.0 else 1.0
        var row = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            val next = IntArray(b.size + 1)
            next[0] = i
            for (j in 1..b.size) {
                next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            row = next
        }
        return row[b.size].toDouble() / a.size
    }
}
