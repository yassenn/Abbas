package ai.alal.desktop

import ai.alal.app.core.RustCore
import ai.alal.desktop.chat.Threads
import ai.alal.desktop.chat.Utf8Stream
import ai.alal.desktop.nativelib.NativeLibs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineSupportTest {

    @Test
    fun `physical cores are counted once per core`() {
        val cpuinfo = buildString {
            // 4 cores with 2 hardware threads each.
            for (cpu in 0 until 8) append("processor\t: $cpu\nphysical id\t: 0\ncore id\t\t: ${cpu % 4}\n\n")
        }
        assertEquals(4, Threads.physicalCores(cpuinfo))
        assertEquals(0, Threads.physicalCores("processor : 0\n"))
    }

    @Test
    fun `one thread per physical core, with sane limits`() {
        assertEquals(8, Threads.plan(logical = 16, physical = 8).generate)
        assertEquals(4, Threads.plan(logical = 8, physical = 0).generate)
        assertEquals(1, Threads.plan(logical = 1, physical = 0).generate)
        assertEquals(16, Threads.plan(logical = 128, physical = 64).generate)
    }

    @Test
    fun `a character split across two pieces is shown whole`() {
        val bytes = "né €".toByteArray(Charsets.UTF_8)
        val stream = Utf8Stream()
        val out = StringBuilder()
        // Feed one byte at a time: no piece ends on a character boundary by luck.
        for (b in bytes) out.append(stream.feed(byteArrayOf(b)))
        out.append(stream.finish())
        assertEquals("né €", out.toString())
    }

    @Test
    fun `the bundled libraries are found and the Rust core loads from them`() {
        NativeLibs.prepareCore()
        val dir = NativeLibs.dir
        assertNotNull("native libraries folder", dir)
        assertTrue(File(dir, System.mapLibraryName("alal-llama")).isFile)
        assertTrue("Rust core", RustCore.available)
    }
}
