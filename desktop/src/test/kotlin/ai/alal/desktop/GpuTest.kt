package ai.alal.desktop

import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.Gpu
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.Vault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuTest {
    private val mib = 1024L * 1024

    @Test
    fun `the graphics card is off unless switched on`() {
        assertFalse(AppSettings().useGpu)
        assertFalse(AppSettings().imagesUseGpu)
        assertFalse(EngineOptions().gpu)
    }

    @Test
    fun `a model larger than the card is shared between card and processor`() {
        // A 5 GB model with 35 blocks on a card with 4 GB free and an 8192 token conversation.
        val layers = Gpu.layers(5_335L * mib, 35, 4_000L * mib, 8192)
        assertTrue("some layers go to the card", layers in 1..35)
        val used = layers * (5_335L * mib / 36)
        assertTrue("headroom is kept", used + Gpu.reserveBytes(8192) <= 4_000L * mib)
    }

    @Test
    fun `a small model goes to the card whole`() {
        assertEquals(Gpu.ALL_LAYERS, Gpu.layers(900L * mib, 24, 4_000L * mib, 8192))
    }

    @Test
    fun `a card with too little free memory is not used`() {
        assertEquals(0, Gpu.layers(5_335L * mib, 35, 900L * mib, 8192))
        assertEquals(0, Gpu.layers(5_335L * mib, 35, 0, 8192))
    }

    @Test
    fun `a model whose layers cannot be counted goes whole or not at all`() {
        assertEquals(Gpu.ALL_LAYERS, Gpu.layers(900L * mib, 0, 4_000L * mib, 8192))
        assertEquals(0, Gpu.layers(5_335L * mib, 0, 4_000L * mib, 8192))
    }

    @Test
    fun `where a model runs is said in words`() {
        val cpu = LoadedModel("m", "/m.gguf", 1, threads = 8, contextTokens = 8192)
        assertEquals("CPU, 8 threads", cpu.runsOn)
        val shared = cpu.copy(gpu = "Test card", gpuLayers = 12, layerCount = 36)
        assertTrue(shared.runsOn.startsWith("Test card, 12 of 36 layers"))
        assertTrue(cpu.copy(gpu = "Test card", gpuLayers = 36, layerCount = 36).runsOn.contains("all layers"))
    }

    // A locked keyring is not an error: the person is shown how to go on.

    @Test
    fun `a locked keyring with no data yet offers unlocking or a passphrase`() {
        val keyring = FakeKeyring(isLocked = true)
        val vault = Vault(tempDir(), keyring)
        assertEquals(LockState.KeyringLocked(hasData = false), vault.start())
        assertTrue("nothing was written to the keyring", keyring.keys.isEmpty())
        assertEquals(LockState.NeedsPassphrase(create = true), vault.choosePassphrase())
    }

    @Test
    fun `a locked keyring that holds the key asks for it to be unlocked and opens afterwards`() {
        val keyring = FakeKeyring()
        val dir = tempDir()
        (Vault(dir, keyring).start() as LockState.Open).database.close()
        keyring.isLocked = true
        val vault = Vault(dir, keyring)
        assertEquals(LockState.KeyringLocked(hasData = true), vault.start())
        assertEquals("a passphrase cannot replace the key in the keyring", LockState.KeyringLocked(hasData = true), vault.choosePassphrase())
        keyring.isLocked = false
        (vault.start() as LockState.Open).database.close()
    }
}
