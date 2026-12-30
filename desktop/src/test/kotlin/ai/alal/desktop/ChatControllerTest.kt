package ai.alal.desktop

import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.Excerpt
import ai.alal.desktop.chat.KnowledgeSource
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.AppSettings
import ai.alal.app.data.ModelConfig
import java.io.File
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.Role
import ai.alal.desktop.chat.ThinkingMarkers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chat screen's logic, driven by a stand-in engine: no model and no native code. */
class ChatControllerTest {

    private val open = "<" + "think" + ">"
    private val close = "<" + "/think" + ">"

    private class FakeEngine : ChatEngine {
        var loadError: String? = null
        var replyError: String? = null
        var pieces: List<String> = listOf("Hello", " there")
        var markers = ThinkingMarkers.NONE
        var afterFirstPiece: () -> Unit = {}
        var stopped = false
        var resets = 0
        val seen = mutableListOf<List<Pair<String, String>>>()
        var options: EngineOptions? = null
        var temperature = 0f

        override suspend fun load(path: String, options: EngineOptions): LoadedModel {
            loadError?.let { throw IllegalStateException(it) }
            this.options = options
            return LoadedModel("tiny", path, 1024, threads = 4, contextTokens = options.contextTokens)
        }

        override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> = flow {
            seen += messages
            this@FakeEngine.temperature = temperature
            stopped = false
            replyError?.let { throw IllegalStateException(it) }
            for ((i, piece) in pieces.withIndex()) {
                if (stopped) break
                emit(piece)
                if (i == 0) afterFirstPiece()
            }
        }

        override fun thinkingMarkers() = markers
        override fun stop() { stopped = true }
        override suspend fun reset() { resets++ }
    }

    private val dbFile = File(tempDir(), "alal.db")
    private val key = randomKey()
    private var db = AlalDatabase.open(dbFile, key)
    private var settings = AppSettings()
    private var catalogue = emptyList<ModelConfig>()
    private var knowledge: KnowledgeSource? = null

    // Unconfined: everything a call starts has finished when the call returns.
    private fun controller(engine: FakeEngine, clock: () -> Long = System::nanoTime) = ChatController(
        engine, db.messages, CoroutineScope(Dispatchers.Unconfined), io = Dispatchers.Unconfined,
        settings = { settings }, catalogue = { catalogue }, knowledge = knowledge, nanoTime = clock,
    )

    private fun ready(engine: FakeEngine = FakeEngine(), clock: () -> Long = System::nanoTime) =
        controller(engine, clock).also { it.loadModel("/models/tiny.gguf") }

    @Test
    fun `nothing is sent before a model is loaded`() {
        val engine = FakeEngine()
        val chat = controller(engine)
        chat.send("hello")
        assertTrue(chat.state.value.messages.isEmpty())
        assertTrue(engine.seen.isEmpty())
    }

    @Test
    fun `loading a model makes the chat ready`() {
        val chat = ready()
        val model = chat.state.value.model as ModelState.Ready
        assertEquals("/models/tiny.gguf", model.model.path)
        assertTrue(chat.state.value.canSend)
    }

    @Test
    fun `a model that fails to load says why`() {
        val engine = FakeEngine().apply { loadError = "That is not a GGUF model file." }
        val chat = controller(engine).also { it.loadModel("/tmp/notes.txt") }
        val failed = chat.state.value.model as ModelState.Failed
        assertEquals("That is not a GGUF model file.", failed.reason)
        assertFalse(chat.state.value.canSend)
    }

    @Test
    fun `a reply is streamed into one assistant message`() {
        val chat = ready()
        chat.send("  hi  ")
        val messages = chat.state.value.messages
        assertEquals(listOf(Role.User, Role.Assistant), messages.map { it.role })
        assertEquals("hi", messages[0].text)
        assertEquals("Hello there", messages[1].text)
        assertFalse(messages[1].streaming)
        assertEquals(2, messages[1].stats?.tokens)
        assertFalse(chat.state.value.generating)
    }

    @Test
    fun `the model gets the whole conversation, oldest first, without reasoning`() {
        val engine = FakeEngine().apply {
            markers = ThinkingMarkers(true, open, listOf(close))
            pieces = listOf(open, "plan", close, "First answer")
        }
        val chat = ready(engine)
        chat.send("one")
        chat.send("two")
        assertEquals(
            listOf("user" to "one", "assistant" to "First answer", "user" to "two"),
            engine.seen.last(),
        )
    }

    @Test
    fun `reasoning is kept apart from the answer`() {
        val engine = FakeEngine().apply {
            markers = ThinkingMarkers(true, open, listOf(close))
            pieces = listOf(open, "Let me think", close, "It is 4.")
        }
        val chat = ready(engine)
        chat.send("2 + 2?")
        val reply = chat.state.value.messages.last()
        assertEquals("Let me think", reply.thought)
        assertEquals("It is 4.", reply.text)
        assertFalse(reply.thinking)
    }

    @Test
    fun `stop keeps what was written and marks the reply as stopped`() {
        val engine = FakeEngine().apply { pieces = listOf("One", " two", " three") }
        val chat = ready(engine)
        engine.afterFirstPiece = { chat.stop() }
        chat.send("count")
        val reply = chat.state.value.messages.last()
        assertEquals("One", reply.text)
        assertTrue(reply.stopped)
        assertFalse(chat.state.value.generating)
    }

    @Test
    fun `a failed reply shows the reason and leaves no empty message`() {
        val engine = FakeEngine().apply { replyError = "This conversation is too long for the model." }
        val chat = ready(engine)
        chat.send("hello")
        val state = chat.state.value
        assertEquals("This conversation is too long for the model.", state.error)
        assertEquals(listOf(Role.User), state.messages.map { it.role })
        assertFalse(state.generating)
        chat.dismissError()
        assertNull(chat.state.value.error)
    }

    @Test
    fun `new chat clears the conversation and the model's memory`() {
        val engine = FakeEngine()
        val chat = ready(engine)
        chat.send("hello")
        chat.newChat()
        assertTrue(chat.state.value.messages.isEmpty())
        assertEquals(1, engine.resets)
        chat.send("again")
        assertEquals(listOf("user" to "again"), engine.seen.last())
        assertEquals(2, chat.state.value.conversations.size)
    }

    @Test
    fun `a conversation is saved and comes back after a restart`() {
        val engine = FakeEngine().apply {
            markers = ThinkingMarkers(true, open, listOf(close))
            pieces = listOf(open, "plan", close, "Saved answer")
        }
        ready(engine).send("Remember this question")
        db.close()
        db = AlalDatabase.open(dbFile, key)

        val chat = ready()
        val saved = chat.state.value.conversations.single()
        assertEquals("Remember this question", saved.title)
        assertTrue(chat.state.value.messages.isEmpty())
        chat.open(saved.id)
        val messages = chat.state.value.messages
        assertEquals(listOf("Remember this question", "Saved answer"), messages.map { it.text })
        assertEquals(listOf(Role.User, Role.Assistant), messages.map { it.role })
        assertEquals("plan", messages[1].thought)
    }

    @Test
    fun `a model that needs more memory than is free is refused before it is loaded, unless the person insists`() {
        // A sparse file: 4 GB in name, nothing on the disk.
        val big = java.io.File(tempDir(), "big.gguf").also { f -> java.io.RandomAccessFile(f, "rw").use { it.setLength(4_000_000_000L) } }
        val engine = FakeEngine()
        var free = 3_000_000_000L
        val chat = ChatController(
            engine, db.messages, CoroutineScope(Dispatchers.Unconfined), io = Dispatchers.Unconfined, availableMemory = { free },
        )
        chat.loadModel(big.path)
        val refused = chat.state.value.model as ModelState.Failed
        assertTrue(refused.canForce)
        assertTrue(refused.reason, "about 5.0 GB" in refused.reason && "3.0 GB is free" in refused.reason)
        assertNull("the engine was never asked", engine.options)

        chat.loadModel(big.path, force = true)
        assertTrue(chat.state.value.model is ModelState.Ready)

        // With room for it, or when the free memory is not known, it is simply loaded.
        for (enough in listOf(6_000_000_000L, 0L)) {
            free = enough
            val other = ChatController(FakeEngine(), db.messages, CoroutineScope(Dispatchers.Unconfined), io = Dispatchers.Unconfined, availableMemory = { free })
            other.loadModel(big.path)
            assertTrue(other.state.value.model is ModelState.Ready)
        }
    }

    @Test
    fun `conversations are listed newest first and can be renamed`() {
        var now = 1_000L
        val engine = FakeEngine()
        val chat = ChatController(
            engine, db.messages, CoroutineScope(Dispatchers.Unconfined), io = Dispatchers.Unconfined, clock = { now },
        ).also { it.loadModel("/models/tiny.gguf") }
        chat.send("first topic")
        now = 5_000L
        chat.newChat()
        chat.send("second topic")
        assertEquals(listOf("second topic", "first topic"), chat.state.value.conversations.map { it.title })

        val first = chat.state.value.conversations.last()
        chat.rename(first.id, "  Holiday   plans ")
        assertEquals(listOf("second topic", "Holiday plans"), chat.state.value.conversations.map { it.title })
        chat.rename(first.id, "   ")
        assertEquals("Holiday plans", chat.state.value.conversations.last().title)
    }

    @Test
    fun `deleting a conversation removes it and its messages`() {
        val chat = ready()
        chat.send("to be deleted")
        val id = chat.state.value.currentId!!
        chat.newChat()
        chat.send("to be kept")
        chat.delete(id)
        assertEquals(listOf("to be kept"), chat.state.value.conversations.map { it.title })
        assertTrue(db.messages.messages(id).isEmpty())
        assertEquals(2, chat.state.value.messages.size)

        chat.delete(chat.state.value.currentId!!)
        assertTrue(chat.state.value.conversations.isEmpty())
        assertTrue(chat.state.value.messages.isEmpty())
        assertNull(chat.state.value.currentId)
    }

    @Test
    fun `a long first message becomes a short one-line title`() {
        val title = ChatController.titleFrom("Please explain,\nin detail, how tides work and why there are two of them every day")
        assertTrue(title.length <= 48)
        assertFalse(title.contains("\n"))
        assertTrue(title.endsWith("…"))
    }

    @Test
    fun `settings reach the engine`() {
        settings = AppSettings(threads = 6, contextTokens = 16384, temperature = 0.2f, systemPrompt = " Answer in French. ")
        val engine = FakeEngine()
        val chat = ready(engine)
        assertEquals(EngineOptions(threads = 6, contextTokens = 16384), engine.options)
        chat.send("hello")
        assertEquals(listOf("system" to "Answer in French.", "user" to "hello"), engine.seen.last())
        assertEquals(0.2f, engine.temperature)
    }

    @Test
    fun `a file named like a listed model with other contents is refused`() {
        val file = File(tempDir(), "Listed-Q4.gguf").apply { writeText("GGUF changed contents") }
        catalogue = listOf(
            ModelConfig(id = "listed", name = "Listed", ggufFile = "Listed-Q4.gguf", baseUrl = "https://huggingface.co/x/",
                estimatedRamBytes = 1_000_000_000L, sha256 = "0".repeat(64))
        )
        val engine = FakeEngine()
        val chat = controller(engine).also { it.loadModel(file.path) }
        assertTrue(chat.state.value.model is ModelState.Failed)
        assertNull(engine.options)
    }

    @Test
    fun `speed is measured from the first token to the last`() {
        var now = 0L
        val engine = FakeEngine().apply { pieces = List(11) { "x" } }
        // Each token arrives 100 ms after the one before: 10 tokens in 1 s after the first.
        val chat = ready(engine) { now += 100_000_000L; now }
        chat.send("go")
        assertEquals(10.0, chat.state.value.messages.last().stats?.tokensPerSecond ?: 0.0, 0.001)
    }

    @Test
    fun `a reply is kept when another conversation is opened while it is written`() {
        val engine = FakeEngine()
        val chat = ready(engine)
        chat.send("first conversation")
        val first = chat.state.value.currentId!!
        chat.newChat()
        chat.send("second conversation")
        val second = chat.state.value.currentId!!

        // Half-way through the reply in the first conversation, the person opens the second one.
        chat.open(first)
        engine.pieces = listOf("Half", " and the rest")
        var seenElsewhere = false
        engine.afterFirstPiece = {
            chat.open(second)
            seenElsewhere = chat.state.value.generatingElsewhere
            assertTrue("the half-written reply is not shown in the other conversation", chat.state.value.messages.none { it.streaming })
            assertFalse("nothing else can be sent while the model writes", chat.state.value.canSend)
        }
        chat.send("a question")

        assertTrue(seenElsewhere)
        val after = chat.state.value
        assertEquals(second, after.currentId)
        assertFalse(after.generating)
        assertEquals(listOf("second conversation", "Hello there"), after.messages.map { it.text })
        // The whole reply is in the database, in the conversation it belongs to.
        assertEquals(
            listOf("first conversation", "Hello there", "a question", "Half and the rest"),
            db.messages.messages(first).map { it.text },
        )
        assertEquals(2, db.messages.messages(second).size)
        chat.open(first)
        assertEquals("Half and the rest", chat.state.value.messages.last().text)
        assertFalse(chat.state.value.messages.last().streaming)
    }

    @Test
    fun `a reply is kept when a new chat is started while it is written, and can be reopened half-way`() {
        val engine = FakeEngine().apply { pieces = listOf("One", " two", " three") }
        val chat = ready(engine)
        var halfWay = emptyList<String>()
        var id: String? = null
        engine.afterFirstPiece = {
            id = chat.state.value.currentId
            chat.newChat()
            assertTrue(chat.state.value.messages.isEmpty())
            chat.open(id!!)
            halfWay = chat.state.value.messages.map { it.text }
            chat.newChat()
        }
        chat.send("count")

        assertEquals("going back shows the reply as far as it is written", listOf("count", "One"), halfWay)
        assertNull(chat.state.value.currentId)
        assertTrue(chat.state.value.messages.isEmpty())
        assertEquals(listOf("count", "One two three"), db.messages.messages(id!!).map { it.text })
        assertTrue("the model's memory is cleared for the new chat once the reply is done", engine.resets > 0)
    }

    @Test
    fun `deleting the conversation being replied to gives the reply up`() {
        val engine = FakeEngine().apply { pieces = listOf("One", " two") }
        val chat = ready(engine)
        var id: String? = null
        engine.afterFirstPiece = { id = chat.state.value.currentId; chat.delete(id!!) }
        chat.send("count")
        assertFalse(chat.state.value.generating)
        assertTrue(db.messages.messages(id!!).isEmpty())
        assertTrue(db.messages.sessions().isEmpty())
    }

    @Test
    fun `chat answers from documents and shows their names under the reply`() {
        val asked = mutableListOf<Pair<String, Int>>()
        knowledge = KnowledgeSource { query, topK ->
            asked += query to topK
            listOf(Excerpt("garden.txt", "The heater is serviced in October."), Excerpt("garden.txt", "Vents open at noon."), Excerpt("boat.txt", "The chain is long."))
        }
        settings = AppSettings(systemPrompt = "Be brief.")
        val engine = FakeEngine()
        val chat = ready(engine)
        chat.send("When is the heater serviced?")

        assertEquals("When is the heater serviced?", asked.single().first)
        val (role, system) = engine.seen.single().first()
        assertEquals("system", role)
        assertTrue(system.startsWith("Be brief."))
        assertTrue(system.contains("Excerpts from the user's documents, labelled [document name]"))
        assertTrue(system.contains("[garden.txt] The heater is serviced in October."))
        assertTrue(system.contains("[boat.txt] The chain is long."))
        assertEquals(listOf("garden.txt", "boat.txt"), chat.state.value.messages.last().sources)

        // The names come back with the conversation after a restart.
        val id = chat.state.value.currentId!!
        chat.newChat()
        chat.open(id)
        assertEquals(listOf("garden.txt", "boat.txt"), chat.state.value.messages.last().sources)
        assertTrue(chat.state.value.messages.first().sources.isEmpty())
    }

    @Test
    fun `documents can be turned off for one conversation`() {
        var searches = 0
        knowledge = KnowledgeSource { _, _ -> searches++; listOf(Excerpt("a.txt", "text")) }
        val engine = FakeEngine()
        val chat = ready(engine)
        assertTrue(chat.state.value.useDocuments)
        chat.setUseDocuments(false)
        chat.send("hello")
        assertEquals(0, searches)
        assertEquals(listOf("user" to "hello"), engine.seen.single())
        assertTrue(chat.state.value.messages.last().sources.isEmpty())

        // The choice belongs to that conversation: a new one answers from documents again.
        val quiet = chat.state.value.currentId!!
        chat.newChat()
        assertTrue(chat.state.value.useDocuments)
        chat.send("hello again")
        assertEquals(1, searches)
        chat.open(quiet)
        assertFalse(chat.state.value.useDocuments)
    }

    @Test
    fun `other work for the model makes chat wait and can be stopped`() {
        val engine = FakeEngine()
        val chat = ready(engine)
        var during: String? = null
        assertTrue(chat.runTask("Summarizing") { _, model ->
            during = chat.state.value.task
            assertFalse(chat.state.value.canSend)
            assertEquals("tiny", model.name)
        })
        assertEquals("Summarizing", during)
        assertNull(chat.state.value.task)
        assertTrue(chat.state.value.canSend)

        assertTrue(chat.runTask("Summarizing") { _, _ -> throw IllegalStateException("The model wrote nothing.") })
        assertEquals("The model wrote nothing.", chat.state.value.error)

        val idle = controller(FakeEngine())
        assertFalse("no model, no task", idle.runTask("Summarizing") { _, _ -> })
    }

    @Test
    fun `a reply that never ends its reasoning is shown as the answer`() {
        val engine = FakeEngine().apply {
            markers = ThinkingMarkers(supported = true, start = "", ends = listOf(close))
            pieces = listOf("The code", " is 7421.")
        }
        val chat = ready(engine)
        chat.send("What is the code?")
        val reply = chat.state.value.messages.last()
        assertEquals("The code is 7421.", reply.text)
        assertNull(reply.thought)
        assertEquals("The code is 7421.", db.messages.messages(chat.state.value.currentId!!).last().text)
    }
}
