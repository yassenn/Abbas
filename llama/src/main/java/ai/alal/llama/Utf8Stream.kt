package ai.alal.llama

/**
 * Turns pieces of a UTF-8 byte stream into text. A character whose last bytes have not arrived
 * yet waits for the next piece; bytes that can never become a character are shown as U+FFFD, so
 * one bad byte does not hold back everything after it. Pure (no Android).
 */
class Utf8Stream {
    private var waiting = ByteArray(0)

    /** The text that is complete after [bytes]. */
    fun push(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val all = if (waiting.isEmpty()) bytes else waiting + bytes
        val end = all.size - openTail(all)
        waiting = all.copyOfRange(end, all.size)
        return String(all, 0, end, Charsets.UTF_8)
    }

    /** What is left at the end of the stream. */
    fun flush(): String {
        val rest = String(waiting, Charsets.UTF_8)
        waiting = ByteArray(0)
        return rest
    }

    /** How many bytes at the end of [b] are the start of a character that is not complete yet. */
    private fun openTail(b: ByteArray): Int {
        for (back in 1..minOf(3, b.size)) {
            val v = b[b.size - back].toInt() and 0xFF
            if (v in 0x80..0xBF) continue // a later byte of a character: look further back
            val length = when (v) {
                in 0xC2..0xDF -> 2
                in 0xE0..0xEF -> 3
                in 0xF0..0xF4 -> 4
                else -> 1
            }
            return if (length > back) back else 0
        }
        return 0
    }
}
