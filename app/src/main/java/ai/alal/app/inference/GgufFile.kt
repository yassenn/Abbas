package ai.alal.app.inference

import java.io.File

/** Smaller files are not chat models: a cut-off copy or an error page. */
internal const val MIN_GGUF_BYTES = 10L * 1024 * 1024

/**
 * True when [file] looks like a complete model. Downloads and copies get their final name only
 * when they are complete, so the size and the first four bytes are enough here.
 */
internal fun isGgufFile(file: File, minBytes: Long = MIN_GGUF_BYTES): Boolean {
    if (!file.isFile || file.length() < minBytes) return false
    return try {
        file.inputStream().use { input ->
            val magic = ByteArray(4)
            var n = 0
            while (n < 4) {
                val r = input.read(magic, n, 4 - n)
                if (r < 0) break
                n += r
            }
            n == 4 && String(magic, Charsets.US_ASCII) == "GGUF"
        }
    } catch (_: java.io.IOException) {
        false
    }
}
