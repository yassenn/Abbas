package ai.alal.app.inference

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class GgufFileTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(start: String, size: Long): File {
        val f = folder.newFile()
        RandomAccessFile(f, "rw").use { it.write(start.toByteArray()); it.setLength(size) }
        return f
    }

    @Test fun aSmallModelCountsAsDownloaded() = assertTrue(isGgufFile(file("GGUF", 60L * 1024 * 1024)))

    @Test fun otherFilesDoNot() {
        assertFalse(isGgufFile(file("GGUF", 1024)))
        assertFalse(isGgufFile(file("<!DOCTYPE html>", 60L * 1024 * 1024)))
        assertFalse(isGgufFile(File(folder.root, "missing.gguf")))
        assertFalse(isGgufFile(folder.root, minBytes = 0))
        assertFalse(isGgufFile(file("GG", 2), minBytes = 0))
    }
}
