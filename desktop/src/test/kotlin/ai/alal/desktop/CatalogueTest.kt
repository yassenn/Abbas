package ai.alal.desktop

import ai.alal.app.data.ModelConfig
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.models.ImportCheck
import ai.alal.desktop.models.Memory
import ai.alal.desktop.models.ModelFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogueTest {
    private fun resource(path: String) = CatalogueTest::class.java.getResourceAsStream(path)!!.use { it.readBytes() }
    private val json = resource("/catalog/models.json")
    private val signature = resource("/catalog/models.json.sig").toString(Charsets.UTF_8).trim()

    @Test
    fun `the bundled model list passes its signature check`() {
        val parsed = ModelCatalog.parseVerified(json, signature)
        assertNotNull(parsed)
        assertTrue(parsed!!.second.isNotEmpty())
        assertTrue(parsed.second.all { !it.sha256.isNullOrEmpty() })
        assertTrue(ModelCatalog.loadBundled())
        assertTrue(ModelCatalog.verified)
        assertEquals(parsed.first, ModelCatalog.version)
    }

    @Test
    fun `a list changed by one character is rejected`() {
        val tampered = json.toString(Charsets.UTF_8).replaceFirst("huggingface.co", "huggingface.cc").toByteArray()
        assertFalse(tampered.contentEquals(json))
        assertNull(ModelCatalog.parseVerified(tampered, signature))
    }

    @Test
    fun `a list with a signature that is not ours is rejected`() {
        val other = signature.reversed()
        assertNull(ModelCatalog.parseVerified(json, other))
        assertNull(ModelCatalog.parseVerified(json, ""))
        assertNull(ModelCatalog.parseVerified(json, "not base64 at all !!"))
    }

    private fun entry(file: String, sha: String, ram: Long = 4_000_000_000L) =
        ModelConfig(id = "test", name = "Test", ggufFile = file, baseUrl = "https://huggingface.co/x/", estimatedRamBytes = ram, sha256 = sha)

    @Test
    fun `an imported file is checked against the list by name and checksum`() {
        val file = File(tempDir(), "Tiny-Q4.gguf").apply { writeText("GGUF not really a model") }
        val sha = ModelFiles.sha256(file)
        assertEquals(64, sha.length)
        assertTrue(ModelFiles.check(file, listOf(entry("tiny-q4.gguf", sha))) is ImportCheck.Verified)
        assertTrue(ModelFiles.check(file, listOf(entry("Tiny-Q4.gguf", "0".repeat(64)))) is ImportCheck.Mismatch)
        assertEquals(ImportCheck.NotListed, ModelFiles.check(file, listOf(entry("Other.gguf", sha))))
    }

    @Test
    fun `a model fits when its memory plus headroom is within this computer's RAM`() {
        val total = Memory.totalBytes("MemTotal:       32000000 kB\nMemFree:        1000 kB\n")
        assertEquals(32_000_000L * 1024, total)
        assertEquals(true, Memory.fits(entry("a.gguf", "", ram = 9_500_000_000L), total))
        assertEquals(false, Memory.fits(entry("a.gguf", "", ram = 32_000_000_000L), total))
        assertNull(Memory.fits(entry("a.gguf", ""), 0))
    }
}
