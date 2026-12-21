package ai.alal.app.voice

/** Shared bits of the on-device Darija test. */
object AsrDeviceFiles {
    const val SENTENCE = "اليوم الجو زوين بزاف، بغيت نمشي للبحر مع صحابي."

    /** Linear resampling: good enough to hand synthesized speech to the recognizer. */
    fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        val n = (input.size.toLong() * to / from).toInt()
        val out = FloatArray(n)
        for (i in 0 until n) {
            val pos = i.toDouble() * from / to
            val a = pos.toInt().coerceAtMost(input.size - 1)
            val b = (a + 1).coerceAtMost(input.size - 1)
            val t = (pos - a).toFloat()
            out[i] = input[a] * (1 - t) + input[b] * t
        }
        return out
    }
}
