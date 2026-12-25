package ai.alal.desktop

import ai.alal.app.data.ModelConfig
import ai.alal.app.mcp.ImageRequest
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.StoredImage
import ai.alal.desktop.images.ChatSlot
import ai.alal.desktop.images.ImageCancelled
import ai.alal.desktop.images.ImageController
import ai.alal.desktop.images.ImageCpu
import ai.alal.desktop.images.ImageEngine
import ai.alal.desktop.images.ImageException
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.images.ImageProgress
import ai.alal.desktop.images.MemoryPolicy
import ai.alal.desktop.images.Png
import ai.alal.desktop.models.ImportCheck
import ai.alal.desktop.models.Memory
import ai.alal.imagegen.SdImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** Image generation with a stand-in engine: no model, no native code. */
class ImagesTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val dir = tempDir()
    private val dbFile = File(dir, "alal.db")
    private val key = randomKey()
    private var db = AlalDatabase.open(dbFile, key)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!done()) {
            if (System.currentTimeMillis() > until) fail("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private class FakeEngine : ImageEngine {
        var why: String? = null
        var failWith: String? = null
        val requests = CopyOnWriteArrayList<ImageRequest>()
        val kept = CopyOnWriteArrayList<Boolean>()

        @Volatile var releases = 0

        /** When set, drawing stops after the first step until [cancel] or the latch opens. */
        @Volatile var hold: CountDownLatch? = null

        @Volatile private var cancelled = false

        override fun unavailable() = why
        override fun generate(model: File, request: ImageRequest, keepLoaded: Boolean, onProgress: (ImageProgress) -> Unit): SdImage {
            cancelled = false
            requests += request
            kept += keepLoaded
            onProgress(ImageProgress("Loading the image model"))
            failWith?.let { throw ImageException(it) }
            for (step in 1..request.steps) {
                onProgress(ImageProgress("Drawing: step $step of ${request.steps}", step, request.steps))
                if (step == 1) hold?.await(10, TimeUnit.SECONDS)
                if (cancelled) throw ImageCancelled()
            }
            return SdImage(request.width, request.height, ByteArray(request.width * request.height * 3) { (it % 251).toByte() })
        }
        override fun cancel() {
            cancelled = true
            hold?.countDown()
        }
        override fun release() { releases++ }
    }

    private class FakeChat(@Volatile var bytes: Long = 0, @Volatile var isBusy: Boolean = false) : ChatSlot {
        val unloads = CopyOnWriteArrayList<String>()
        val reloads = CopyOnWriteArrayList<String>()
        override val loadedBytes get() = bytes
        override val busy get() = isBusy
        override suspend fun unload(): String? = if (bytes > 0) "/models/chat.gguf".also { unloads += it; bytes = 0 } else null
        override fun reload(token: String) { reloads += token; bytes = 5_000_000_000 }
    }

    private val gb = 1L shl 30

    private fun modelFile(name: String = "tiny-turbo.gguf") = File(tempDir(), name).apply { writeText("not really a model") }

    private fun controller(
        engine: FakeEngine, chat: FakeChat = FakeChat(), available: Long = 64 * gb,
        checker: (File, List<ModelConfig>) -> ImportCheck = { _, _ -> ImportCheck.NotListed },
    ) = ImageController(engine, db.images, db.settings, chat, scope, availableMemory = { available }, checker = checker)

    private fun ready(engine: FakeEngine, chat: FakeChat = FakeChat(), available: Long = 64 * gb, file: File = modelFile()) =
        controller(engine, chat, available).also { images ->
            images.setModel(file)
            waitFor("the model") { images.state.value.model != null }
        }

    // The generation state machine.

    @Test
    fun `an image goes from running with step progress to the gallery`() {
        val engine = FakeEngine().apply { hold = CountDownLatch(1) }
        val images = ready(engine)
        assertTrue(images.state.value.canGenerate)
        images.generate("a lighthouse at dusk", "fog", 256, 4, seed = 42)
        waitFor("the first step") { images.state.value.progress?.step == 1 }
        val running = images.state.value
        assertTrue(running.running)
        assertFalse(running.canGenerate)
        assertEquals(4, running.progress!!.total)
        assertEquals(0.25f, running.progress!!.fraction)
        // A second request while one runs changes nothing.
        images.generate("another", "", 256, 4, seed = 1)
        engine.hold!!.countDown()
        waitFor("the image") { !images.state.value.running }

        val done = images.state.value
        assertNull(done.notice)
        assertNull(done.progress)
        assertEquals(1, done.gallery.size)
        assertEquals(1, engine.requests.size)
        val stored = done.shown!!
        assertEquals("a lighthouse at dusk", stored.prompt)
        assertEquals("fog", stored.negative)
        assertEquals(42L, stored.seed)
        assertEquals(256, stored.width)
        assertEquals(4, stored.steps)
        assertEquals("tiny-turbo.gguf", stored.model)
        // The turbo preset's guidance went to the engine.
        assertEquals(1f, engine.requests[0].guidance)
    }

    @Test
    fun `cancel ends the image and keeps nothing`() {
        val engine = FakeEngine().apply { hold = CountDownLatch(1) }
        val images = ready(engine)
        images.generate("a lighthouse", "", 256, 4, seed = null)
        waitFor("the first step") { images.state.value.progress?.step == 1 }
        images.cancel()
        waitFor("the end") { !images.state.value.running }
        assertNull(images.state.value.notice)
        assertTrue(images.state.value.gallery.isEmpty())
        assertTrue(db.images.list().isEmpty())
        assertTrue(images.state.value.canGenerate)
    }

    @Test
    fun `an engine failure is told to the person and the screen is usable again`() {
        val engine = FakeEngine().apply { failWith = "The image model could not be opened." }
        val images = ready(engine)
        images.generate("a lighthouse", "", 256, 4, seed = null)
        waitFor("the end") { !images.state.value.running && images.state.value.notice != null }
        assertEquals("The image model could not be opened.", images.state.value.notice)
        assertTrue(images.state.value.gallery.isEmpty())
        engine.failWith = null
        images.generate("a lighthouse", "", 256, 4, seed = null)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        assertNull(images.state.value.notice)
    }

    @Test
    fun `nothing is drawn without a prompt, a model or an engine`() {
        val engine = FakeEngine()
        val images = ready(engine)
        images.generate("   ", "", 256, 4, seed = null)
        assertEquals("Write what the image should show.", images.state.value.notice)
        images.generate("ok", "", 250, 4, seed = null)
        assertTrue(images.state.value.notice!!.contains("multiples of 64"))
        assertTrue(engine.requests.isEmpty())

        val none = controller(FakeEngine())
        none.generate("a lighthouse", "", 256, 4, seed = null)
        assertFalse(none.state.value.running)
        assertNotNull(none.unavailable())

        val broken = controller(FakeEngine().apply { why = "Images cannot be made on this computer." })
        waitFor("the reason") { broken.state.value.unavailable != null }
        assertFalse(broken.state.value.canGenerate)
    }

    @Test
    fun `a one-step model is always drawn in one step`() {
        val engine = FakeEngine()
        val images = ready(engine, file = modelFile("my-sdxs-model.gguf"))
        assertEquals(1, images.state.value.model!!.preset.steps)
        images.generate("a lighthouse", "", 512, 20, seed = 3)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        assertEquals(1, engine.requests[0].steps)
        assertEquals(1, images.state.value.gallery[0].steps)
    }

    // The model file.

    @Test
    fun `a file with the pinned model's name and other contents is refused`() {
        val file = modelFile(ImageModels.BUILTIN_FILE)
        val images = controller(FakeEngine(), checker = { f, list -> ai.alal.desktop.models.ModelFiles.check(f, list) })
        images.setModel(file)
        waitFor("the check") { !images.state.value.checking }
        assertNull(images.state.value.model)
        assertTrue(images.state.value.notice!!.contains("contents are different"))

        images.setModel(File(tempDir(), "notes.txt").apply { writeText("x") })
        waitFor("the check") { !images.state.value.checking && images.state.value.notice!!.contains("not an image model") }
        assertNull(images.state.value.model)
    }

    @Test
    fun `the chosen model is remembered and can be dropped`() {
        val file = modelFile()
        val first = ready(FakeEngine(), file = file)
        assertFalse(first.state.value.model!!.checked)
        val again = controller(FakeEngine())
        waitFor("the remembered model") { again.state.value.model?.path == file.absolutePath }
        again.removeModel()
        waitFor("no model") { db.settings.all()["image_model_path"] == "" }
        assertNull(again.state.value.model)
        assertTrue(file.isFile)
    }

    // Encrypted storage and export.

    @Test
    fun `images and prompts are stored encrypted, with no picture bytes in the clear on disk`() {
        val images = ready(FakeEngine())
        images.generate("a very secret lighthouse prompt", "no fog please", 256, 2, seed = 9)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        val id = images.state.value.shownId!!
        val png = runBlocking { images.png(id) }!!
        val picture = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(256, picture.width)
        assertEquals(256, picture.height)
        db.close()

        fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }
        val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val bytes = file.readBytes()
            assertFalse("${file.name} has a PNG in the clear", contains(bytes, pngSignature))
            assertFalse("${file.name} has picture bytes in the clear", contains(bytes, png.copyOfRange(40, 72)))
            assertFalse("${file.name} has the prompt in the clear", contains(bytes, "secret lighthouse".toByteArray()))
            assertFalse("${file.name} has the negative prompt in the clear", contains(bytes, "no fog please".toByteArray()))
        }
        // Only the database is in the data folder: no picture file beside it.
        assertTrue(files.all { it.name.startsWith("alal.db") })

        // With the key, it is all there again.
        db = AlalDatabase.open(dbFile, key)
        assertEquals("a very secret lighthouse prompt", db.images.list().single().prompt)
        assertArrayEquals(png, db.images.png(id))
    }

    @Test
    fun `export writes the PNG where asked, and delete removes the image`() {
        val images = ready(FakeEngine())
        images.generate("a lighthouse", "", 256, 2, seed = 9)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        val id = images.state.value.shownId!!
        val target = File(tempDir(), "out.png")
        images.export(id, target)
        waitFor("the export") { images.state.value.notice != null }
        assertTrue(images.state.value.notice!!.startsWith("Exported to"))
        assertArrayEquals(db.images.png(id), target.readBytes())
        assertEquals(256, ImageIO.read(target).width)

        images.dismissNotice()
        images.export(id, File(File(tempDir(), "no-such-folder"), "out.png"))
        waitFor("the failed export") { images.state.value.notice != null }
        assertTrue(images.state.value.notice!!.contains("could not be written"))

        images.delete(id)
        waitFor("the delete") { images.state.value.gallery.isEmpty() }
        assertNull(images.state.value.shownId)
        assertNull(db.images.png(id))
        assertTrue(target.isFile)
    }

    @Test
    fun `the dao lists newest first`() {
        fun image(id: String, at: Long) = StoredImage(id, at, "p", "", 256, 256, 4, 1f, 1, "m.gguf", 1f)
        db.images.add(image("a", 100), byteArrayOf(1))
        db.images.add(image("b", 300), byteArrayOf(2))
        db.images.add(image("c", 200), byteArrayOf(3))
        assertEquals(listOf("b", "c", "a"), db.images.list().map { it.id })
        assertArrayEquals(byteArrayOf(3), db.images.png("c"))
    }

    @Test
    fun `a PNG is made in memory from the engine's pixels`() {
        val rgb = ByteArray(2 * 1 * 3).also { it[0] = 255.toByte(); it[4] = 255.toByte() }
        val picture = ImageIO.read(ByteArrayInputStream(Png.encode(SdImage(2, 1, rgb))))
        assertEquals(0xFF0000, picture.getRGB(0, 0) and 0xFFFFFF)
        assertEquals(0x00FF00, picture.getRGB(1, 0) and 0xFFFFFF)
    }

    // The model memory policy.

    @Test
    fun `both models stay loaded only when memory clearly allows`() {
        val image = 700_000_000L
        val chat = 5 * gb
        val need = MemoryPolicy.imageNeed(image)
        assertTrue(need > image * 2)
        // Plenty free: the chat model stays.
        assertEquals(MemoryPolicy.Decision(unloadChat = false, fits = true), MemoryPolicy.decide(image, chat, 20 * gb))
        // Free memory covers the image model but not the headroom: the chat model leaves.
        assertEquals(MemoryPolicy.Decision(unloadChat = true, fits = true), MemoryPolicy.decide(image, chat, need + gb))
        // Only fits once the chat model is gone.
        assertEquals(MemoryPolicy.Decision(unloadChat = true, fits = true), MemoryPolicy.decide(image, chat, gb))
        // Does not fit even alone.
        assertEquals(MemoryPolicy.Decision(unloadChat = true, fits = false), MemoryPolicy.decide(8 * gb, chat, 2 * gb))
        assertEquals(MemoryPolicy.Decision(unloadChat = false, fits = false), MemoryPolicy.decide(8 * gb, 0, 2 * gb))
        // Free memory unknown: one heavy model at a time.
        assertEquals(MemoryPolicy.Decision(unloadChat = true, fits = true), MemoryPolicy.decide(image, chat, 0))
        assertEquals(MemoryPolicy.Decision(unloadChat = false, fits = true), MemoryPolicy.decide(image, 0, 0))
        assertEquals(19_524_200L * 1024, Memory.availableBytes("MemTotal:       32574320 kB\nMemFree:  1012524 kB\nMemAvailable:   19524200 kB\n"))
        assertEquals(0L, Memory.availableBytes("nothing"))
    }

    @Test
    fun `with plenty of memory the chat model stays loaded`() {
        val chat = FakeChat(bytes = 5 * gb)
        val images = ready(FakeEngine(), chat, available = 64 * gb)
        images.generate("a lighthouse", "", 256, 2, seed = 1)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        assertTrue(chat.unloads.isEmpty())
        assertEquals(5 * gb, chat.loadedBytes)
    }

    @Test
    fun `when memory is short the chat model makes room and comes back on leaving`() {
        val chat = FakeChat(bytes = 5 * gb)
        val engine = FakeEngine()
        val images = ready(engine, chat, available = 3 * gb)
        images.generate("a lighthouse", "", 256, 2, seed = 1)
        waitFor("the image") { images.state.value.gallery.size == 1 }
        assertEquals(1, chat.unloads.size)
        assertEquals(0L, chat.loadedBytes)
        // A second image does not load and unload the chat model again.
        images.generate("a lighthouse", "", 256, 2, seed = 2)
        waitFor("the second image") { images.state.value.gallery.size == 2 }
        assertEquals(1, chat.unloads.size)
        assertTrue(chat.reloads.isEmpty())
        assertTrue(engine.kept.all { it })

        val before = engine.releases
        images.leave()
        waitFor("the chat model again") { chat.reloads.size == 1 }
        assertEquals("/models/chat.gguf", chat.reloads[0])
        assertTrue(engine.releases > before)
    }

    @Test
    fun `a busy chat model is not unloaded, and too little memory is said plainly`() {
        val busy = FakeChat(bytes = 5 * gb, isBusy = true)
        val images = ready(FakeEngine(), busy, available = 3 * gb)
        images.generate("a lighthouse", "", 256, 2, seed = 1)
        waitFor("the notice") { !images.state.value.running && images.state.value.notice != null }
        assertTrue(images.state.value.notice!!.contains("chat model is busy"))
        assertTrue(busy.unloads.isEmpty())

        val engine = FakeEngine()
        val small = ready(engine, FakeChat(), available = 1L shl 20)
        small.generate("a lighthouse", "", 256, 2, seed = 1)
        waitFor("the notice") { !small.state.value.running && small.state.value.notice != null }
        assertTrue(small.state.value.notice!!.contains("not enough free memory"))
        assertTrue(engine.requests.isEmpty())
    }

    @Test
    fun `the image engine is offered only on processors it was built for`() {
        assertTrue(ImageCpu.supported("processor : 0\nflags\t\t: fpu sse4_2 avx avx2 fma f16c bmi1 bmi2\n"))
        assertFalse(ImageCpu.supported("processor : 0\nflags\t\t: fpu sse4_2 avx f16c\n"))
        assertFalse(ImageCpu.supported(""))
    }

    @Test
    fun `presets follow the model file's name as on Android`() {
        assertEquals(1, ImageModels.preset(File(ImageModels.BUILTIN_FILE)).steps)
        assertEquals(4, ImageModels.preset(File("sd-turbo-q8.gguf")).steps)
        assertEquals(4, ImageModels.preset(File("dreamshaper-LCM.safetensors")).steps)
        assertEquals(20, ImageModels.preset(File("v1-5-pruned.safetensors")).steps)
        assertEquals(ImageModels.BUILTIN_NAME, ImageModels.displayName(File("/x/" + ImageModels.BUILTIN_UPSTREAM_FILE)))
    }
}
