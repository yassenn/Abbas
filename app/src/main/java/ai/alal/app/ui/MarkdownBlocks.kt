package ai.alal.app.ui

/**
 * Splits a markdown answer into top-level blocks so a streaming reply only re-parses and
 * re-lays-out the block still being written. Finished blocks keep the same text, so
 * Compose skips them.
 *
 * A block ends at a blank line outside a code fence. Lines that continue a list item or
 * an indented block stay with the block before them, so nested content is not torn off
 * its parent. Pure Kotlin, unit tested.
 */
object MarkdownBlocks {

    fun split(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val blocks = ArrayList<String>()
        val current = StringBuilder()
        var fence: String? = null // the marker that opened the current code fence
        var blankPending = false

        fun flush() {
            val b = current.toString().trimEnd('\n')
            if (b.isNotBlank()) blocks.add(b)
            current.setLength(0)
        }

        for (line in text.split('\n')) {
            val trimmed = line.trimStart()
            val marker = fenceMarker(trimmed)
            val open = fence
            if (open != null) {
                current.append(line).append('\n')
                // A fence closes on a line holding only the same marker (or a longer one).
                if (marker != null && marker[0] == open[0] && marker.length >= open.length &&
                    trimmed.trim().all { it == open[0] }
                ) fence = null
                continue
            }
            if (line.isBlank()) {
                if (current.isNotEmpty()) blankPending = true
                continue
            }
            if (blankPending) {
                // Indented text after a blank line belongs to the list item or block above.
                val continues = line.startsWith("  ") || line.startsWith("\t")
                if (continues) current.append('\n') else flush()
                blankPending = false
            }
            current.append(line).append('\n')
            if (marker != null) fence = marker
        }
        flush()
        return blocks
    }

    /** The run of backticks or tildes (3+) that starts [trimmed], or null. */
    private fun fenceMarker(trimmed: String): String? {
        if (trimmed.isEmpty()) return null
        val c = trimmed[0]
        if (c != '`' && c != '~') return null
        var n = 0
        while (n < trimmed.length && trimmed[n] == c) n++
        return if (n >= 3) trimmed.substring(0, n) else null
    }
}
