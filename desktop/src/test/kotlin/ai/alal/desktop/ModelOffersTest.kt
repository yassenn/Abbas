package ai.alal.desktop

import ai.alal.app.inference.ModelCatalog
import ai.alal.app.voice.neural.Sha256Verify
import ai.alal.app.voice.stt.PackFile
import ai.alal.app.voice.stt.SttKind
import ai.alal.app.voice.stt.SttPacks
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.ThinkingMarkers
import ai.alal.desktop.data.Vault
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.models.ChatModels
import ai.alal.desktop.models.objects
import ai.alal.desktop.net.DownloadState
import ai.alal.desktop.net.Remote
import ai.alal.desktop.ui.AppModel
import ai.alal.desktop.ui.DownloadAction
import ai.alal.desktop.ui.Offers
import ai.alal.desktop.ui.Session
import ai.alal.desktop.ui.downloadActions
import ai.alal.desktop.ui.downloadProgress
import ai.alal.desktop.ui.openInBrowser
import ai.alal.desktop.voice.PackDownload
import ai.alal.desktop.voice.PackImportException
import ai.alal.desktop.voice.PackKind
import ai.alal.desktop.voice.VoiceLibrary
import ai.alal.desktop.voice.VoiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** What Alal offers to download, and the buttons that do it. */
class ModelOffersTest {
    private fun waitFor(what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!done()) {
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for $what")
            Thread.sleep(20)
        }
    }

    // ── The lists ────────────────────────────────────────────────────

    @Test
    fun `every download is https on a listed host with an exact size, a checksum, a licence and a page`() {
        assertTrue(ModelCatalog.loadBundled())
        val offers = Offers(tempDir()).all()
        for (offer in offers) {
            assertTrue(offer.id, offer.licence.isNotBlank() && !offer.licence.startsWith("Licence:"))
            assertTrue(offer.id, offer.page.startsWith("https://"))
            assertTrue(offer.id, offer.items.isNotEmpty() && offer.sizeBytes > 0)
            for (item in offer.items) {
                assertTrue(item.url, item.feature.hosts.any { item.url.startsWith("https://$it/") })
                assertTrue(item.url, item.sizeBytes > 0)
                assertTrue(item.url, Regex("[0-9a-f]{64}").matches(item.sha256))
                assertEquals(item.url, item.target.name, File(item.target.name).name)
            }
        }
        // Nothing twice, by id, name, address, checksum or place on disk. (Voices may share the phoneme data.)
        assertEquals(offers.size, offers.map { it.id }.toSet().size)
        assertEquals(offers.size, offers.map { it.name }.toSet().size)
        val files = offers.flatMap { it.items }
        assertEquals(files.size, files.map { it.url }.toSet().size)
        assertEquals(files.size, files.map { it.sha256 }.toSet().size)
        assertEquals(files.size, files.map { it.target.path }.toSet().size)
    }

    @Test
    fun `the added models pass the signed list's content checks, are pinned to a revision and say why they are here`() {
        assertTrue(ModelCatalog.loadBundled())
        val written = ChatModels.document.getJSONArray("models").objects()
        assertEquals("no entry was left out by a check", written.size, ChatModels.extra.size)
        for (entry in ChatModels.extra) {
            assertTrue(ModelCatalog.acceptable(entry))
            assertTrue(entry.id, Regex("https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/").matches(entry.baseUrl))
        }
        for (entry in ChatModels.offered) {
            val facts = ChatModels.facts(entry)
            assertNotNull("what is known of ${entry.id} fits the signed list's checksum", facts)
            assertTrue(entry.id, facts!!.sizeBytes in 1..7_000_000_000L)
            assertTrue(entry.id, facts.purpose.isNotEmpty() && facts.claim.isNotEmpty() && facts.claimSource.startsWith("https://"))
        }
        assertTrue(ChatModels.offered.size in 8..14)
        assertTrue(ChatModels.offered.any { ChatModels.facts(it)!!.sizeBytes < 1_500_000_000L })
        assertEquals(ChatModels.RECOMMENDED, ChatModels.offered.first().id)
        // A broken entry is refused, not shown.
        for ((key, value) in listOf("sha256" to "12", "file" to "../x.gguf", "ram" to 5L)) {
            val broken = org.json.JSONObject(written.first().toString()).put(key, value)
            assertNull(key, ChatModels.toModel(broken))
        }
    }

    @Test
    fun `older models are no longer offered but a file of one is still checked`() {
        assertTrue(ModelCatalog.loadBundled())
        assertTrue(ChatModels.legacy.isNotEmpty())
        assertTrue(ChatModels.legacy.none { it in ChatModels.offered })
        assertTrue(ChatModels.all.containsAll(ModelCatalog.models))
    }

    @Test
    fun `a pack that was replaced on its host is not offered`() {
        assertTrue(Offers(tempDir()).packs().none { it.id in PackDownload.WITHDRAWN })
        assertTrue("the name is still one in the list", ai.alal.app.voice.neural.VoicePacks.all.map { it.id }.containsAll(PackDownload.WITHDRAWN))
    }

    @Test
    fun `each feature has exactly one recommended download`() {
        val offers = Offers(tempDir())
        assertTrue(ModelCatalog.loadBundled())
        assertEquals(1, ChatModels.offered.map(offers::chat).count { it.recommended })
        assertEquals(1, ImageModels.choices.map(offers::image).count { it.recommended })
        for (kind in PackKind.entries) assertEquals(kind.name, 1, offers.packs().filter { it.kind == kind }.count { it.recommended })
    }

    @Test
    fun `the image models use their own settings and keep the old file names`() {
        for (choice in ImageModels.choices) {
            assertEquals(choice.preset, ImageModels.preset(File("/x/${choice.file}")))
            assertEquals(choice.name, ImageModels.displayName(File("/x/${choice.file}")))
        }
        assertEquals(ImageModels.BUILTIN_FILE, ImageModels.choices.first().file)
    }

    // ── The buttons ──────────────────────────────────────────────────

    @Test
    fun `the buttons fit the state of the download`() {
        assertEquals(listOf(DownloadAction.Download), downloadActions(null))
        assertEquals(listOf(DownloadAction.Pause, DownloadAction.Cancel), downloadActions(DownloadState("m")))
        assertEquals(listOf(DownloadAction.Pause, DownloadAction.Cancel), downloadActions(DownloadState("m", 5, 10)))
        assertEquals(listOf(DownloadAction.Resume, DownloadAction.Cancel), downloadActions(DownloadState("m", 5, 10, paused = true)))
        assertEquals(listOf(DownloadAction.Retry, DownloadAction.Cancel), downloadActions(DownloadState("m", 5, 10, problem = "no")))
        assertEquals("nothing to press while the file is checked", emptyList<DownloadAction>(), downloadActions(DownloadState("m", 10, 10)))
        assertTrue(downloadProgress(DownloadState("m", 5_000_000, 10_000_000, paused = true)).startsWith("Paused at 5 MB of 10 MB"))
    }

    private class IdleEngine : ChatEngine {
        override suspend fun load(path: String, options: EngineOptions) = LoadedModel("tiny", path, 1, threads = 1, contextTokens = options.contextTokens)
        override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> = emptyFlow()
        override fun thinkingMarkers() = ThinkingMarkers.NONE
        override fun stop() = Unit
        override suspend fun reset() = Unit
    }

    private fun session(fetch: suspend (Remote, (Long, Long) -> Unit) -> Unit): Session {
        val model = AppModel(Vault(tempDir(), FakeKeyring()), IdleEngine(), CoroutineScope(Dispatchers.Default), fetch = fetch)
        model.start()
        waitFor("the store") { model.session != null }
        return model.session!!
    }

    @Test
    fun `with the network off a download only asks, and nothing turns the network on by itself`() {
        ModelCatalog.loadBundled()
        val asked = CopyOnWriteArrayList<String>()
        val session = session { item, _ -> asked += item.url; awaitCancellation() }
        assertFalse("the network is off to begin with", session.settings.settings.value.networkAllowed)
        val offer = session.offers.chat(ChatModels.offered.first())

        session.ask(offer, session.settings.settings.value.networkAllowed)
        Thread.sleep(200)
        assertEquals(offer, session.asked)
        assertTrue(session.downloads.state.value.isEmpty())
        assertTrue(asked.isEmpty())
        assertFalse(session.settings.settings.value.networkAllowed)

        // The person's own switch, then the button.
        session.allowNetwork(true)
        assertTrue(session.settings.settings.value.networkAllowed)
        session.ask(offer, true)
        waitFor("the download to start") { asked.isNotEmpty() }
        assertEquals(listOf(offer.items.single().url), asked.toList())
        session.downloads.cancel(offer.id)
        session.allowNetwork(false)
    }

    @Test
    fun `a downloaded chat model is loaded when there is none, and can be deleted`() {
        ModelCatalog.loadBundled()
        val session = session { item, _ -> item.target.parentFile.mkdirs(); item.target.writeText("GGUF stand-in") }
        val entry = ChatModels.offered.first()
        session.get(session.offers.chat(entry))
        val file = session.modelFile(entry)
        // The stand-in does not have the listed checksum, so it is refused: the check runs on this path too.
        waitFor("the check") { session.chat.state.value.model is ModelState.Failed }
        assertTrue(file.isFile)
        session.askDeleteModel(entry)
        assertTrue("nothing is deleted before the answer", file.isFile)
        session.deleting!!.delete()
        waitFor("the file to go") { !file.exists() }
    }

    @Test
    fun `only https pages are handed to the browser`() {
        for (url in listOf("http://example.org", "file:///etc/passwd", "javascript:alert(1)", "")) assertFalse(url, openInBrowser(url))
    }

    // ── Packs of several files ───────────────────────────────────────

    private fun audioPack(folder: File) = SttPacks.darija.copy(
        files = listOf(SttPacks.MODEL_FILE to "model", SttPacks.MMPROJ_FILE to "projector").map { (name, text) ->
            val file = File(folder, name).apply { writeText(text) }
            PackFile(name, "https://huggingface.co/a/b/resolve/c/$name", Sha256Verify.hex(file), file.length())
        },
    )

    @Test
    fun `a two-file recognition pack is installed only when both files match the list`() {
        val root = tempDir()
        val folder = File(tempDir(), "download").apply { mkdirs() }
        val pack = audioPack(folder)
        val library = VoiceLibrary(root, voices = emptyList(), recognition = listOf(pack))
        assertEquals(listOf(pack.id), library.recognitionNotInstalled().map { it.id })

        val wrong = File(tempDir(), "wrong").apply { mkdirs() }
        File(wrong, SttPacks.MODEL_FILE).writeText("model")
        File(wrong, SttPacks.MMPROJ_FILE).writeText("something else")
        try {
            library.import(wrong)
            fail("the wrong file was taken")
        } catch (e: PackImportException) {
            assertTrue(library.installed().isEmpty())
        }

        val installed = library.install(PackDownload.of(pack), folder)
        assertEquals(PackKind.Recognition, installed.kind)
        assertEquals(pack.id, installed.id)
        assertTrue(installed.verified && installed.listed)
        assertEquals(SttKind.AUDIO_LLM, pack.kind)
        assertTrue(library.recognitionNotInstalled().isEmpty())
    }

    @Test
    fun `a second recognition pack does not take over by itself`() {
        fun pack(id: String) = ai.alal.desktop.voice.InstalledPack(id, id, PackKind.Recognition, File("/"), null, true, true, 1)
        val both = VoiceState(packs = listOf(pack(SttPacks.darija.id), pack(SttPacks.english.id)))
        assertEquals(SttPacks.english.id, both.recognition?.id)
        assertEquals(SttPacks.darija.id, both.copy(recognitionId = SttPacks.darija.id).recognition?.id)
        assertEquals("a deleted choice falls back", SttPacks.english.id, both.copy(recognitionId = "gone").recognition?.id)
    }
}
