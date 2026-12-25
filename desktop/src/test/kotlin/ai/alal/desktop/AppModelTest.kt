package ai.alal.desktop

import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.ThinkingMarkers
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.SettingsRepository
import ai.alal.desktop.data.Vault
import ai.alal.desktop.ui.AppModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What happens between opening the store and the first screen. */
class AppModelTest {
    private class CountingEngine : ChatEngine {
        var loads = 0
        override suspend fun load(path: String, options: EngineOptions): LoadedModel {
            loads++
            return LoadedModel("tiny", path, 1, threads = 1, contextTokens = options.contextTokens)
        }
        override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> = emptyFlow()
        override fun thinkingMarkers() = ThinkingMarkers.NONE
        override fun stop() = Unit
        override suspend fun reset() = Unit
    }

    private fun started(dir: File, keyring: FakeKeyring, engine: ChatEngine): AppModel {
        val model = AppModel(Vault(dir, keyring), engine, CoroutineScope(Dispatchers.Unconfined))
        model.start()
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val state = model.session?.chat?.state?.value?.model
            if (state is ModelState.Ready || state is ModelState.Failed) break
            Thread.sleep(20)
        }
        return model
    }

    private fun saveDefault(dir: File, keyring: FakeKeyring, path: String) {
        (Vault(dir, keyring).start() as LockState.Open).database.use { db ->
            SettingsRepository(db.settings).update { it.copy(defaultModelPath = path) }
        }
    }

    @Test
    fun `a default model that no longer matches the model list is not loaded at start`() {
        ModelCatalog.loadBundled()
        val listed = ModelCatalog.models.first { !it.sha256.isNullOrEmpty() }
        val file = File(tempDir(), listed.ggufFile).apply { writeText("GGUF but not the listed model") }
        val dir = tempDir()
        val keyring = FakeKeyring()
        saveDefault(dir, keyring, file.path)

        val engine = CountingEngine()
        val state = started(dir, keyring, engine).session!!.chat.state.value.model

        assertTrue("the changed file is refused", state is ModelState.Failed)
        assertTrue((state as ModelState.Failed).reason.contains("its contents are different"))
        assertEquals("the engine never saw the file", 0, engine.loads)
    }

    @Test
    fun `a default model that is not in the model list is loaded at start`() {
        ModelCatalog.loadBundled()
        val file = File(tempDir(), "my-own-model.gguf").apply { writeText("GGUF own model") }
        val dir = tempDir()
        val keyring = FakeKeyring()
        saveDefault(dir, keyring, file.path)

        val engine = CountingEngine()
        val state = started(dir, keyring, engine).session!!.chat.state.value.model

        assertTrue(state is ModelState.Ready)
        assertEquals(1, engine.loads)
    }
}
