package ai.alal.desktop

import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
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

    // Unconfined: everything a call starts has finished when the call returns.
    private fun controller(engine: FakeEngine, clock: () -> Long = System::nanoTime) = ChatController(
        engine, db.messages, CoroutineScope(Dispatchers.Unconfined), io = Dispatchers.Unconfined,
        settings = { settings }, catalogue = { catalogue }, nanoTime = clock,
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
}
