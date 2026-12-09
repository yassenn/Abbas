package ai.alal.app.voice.neural

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

object Sha256Verify {
    fun hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** False when [expected] is blank (unpinned), the file is missing, or the digest differs. */
    fun matches(file: File, expected: String): Boolean {
        val want = expected.trim().lowercase()
        if (want.isEmpty() || !file.isFile) return false
        return hex(file) == want
    }
}
