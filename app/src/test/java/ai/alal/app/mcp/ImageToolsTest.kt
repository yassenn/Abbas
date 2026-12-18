package ai.alal.app.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ImageToolsTest {
    /** Folders "Pics" (granted) with whatever was written. */
    private class MemFs : WorkspaceFs {
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = hashSetOf("Pics")
        override suspend fun roots() = listOf("Pics")
        override suspend fun stat(path: WsPath): WsEntry? = when (val p = path.toString()) {
            in dirs -> WsEntry(path.name, true, 0, 0)
            in files.keys -> WsEntry(path.name, false, files.getValue(p).size.toLong(), 0)
            else -> null
        }
        override suspend fun list(path: WsPath) = emptyList<WsEntry>()
        override suspend fun readText(path: WsPath, maxBytes: Int) = WsText("", false)
        override suspend fun write(path: WsPath, bytes: ByteArray): String { dirs += path.parent.toString(); files[path.toString()] = bytes; return path.name }
        override suspend fun move(from: WsPath, to: WsPath) = Unit
        override suspend fun delete(path: WsPath) = Unit
    }

    private class FakeBackend : ImageBackend {
        var reason: String? = null
        var fail: String? = null
        val seen = ArrayList<ImageRequest>()
        override fun unavailable() = reason
        override suspend fun generatePng(request: ImageRequest): ByteArray {
            seen += request
            fail?.let { throw McpArgException(it) }
            return byteArrayOf(1, 2, 3)
        }
    }

    private val fs = MemFs()
    private val backend = FakeBackend()
    private val tool = GenerateImageTool(fs, backend)
    private fun args(vararg kv: Pair<String, Any>) = JSONObject().apply { kv.forEach { put(it.first, it.second) } }
    private fun refused(vararg kv: Pair<String, Any>): String = runBlocking {
        try { tool.preview(args(*kv)); fail("expected a refusal"); "" } catch (e: McpArgException) { e.message.orEmpty() }
    }

    @Test fun limitsCatchBadRequests() {
        assertNull(ImageLimits.problem(ImageRequest("a cat")))
        assertTrue(ImageLimits.problem(ImageRequest(" "))!!.contains("prompt"))
        assertTrue(ImageLimits.problem(ImageRequest("a", width = 500))!!.contains("multiples of 64"))
        assertTrue(ImageLimits.problem(ImageRequest("a", height = 1024))!!.contains("768"))
        assertTrue(ImageLimits.problem(ImageRequest("a", steps = 0))!!.contains("steps"))
        assertTrue(ImageLimits.problem(ImageRequest("a", guidance = 99f))!!.contains("guidance"))
        assertTrue(ImageLimits.problem(ImageRequest("a".repeat(1001)))!!.contains("too long"))
        repeat(20) { assertTrue(ImageLimits.randomSeed() in 0 until Int.MAX_VALUE) }
    }

    @Test fun asksFirstAndShowsWhatItWillDo() = runBlocking {
        assertEquals(ToolRisk.WRITE, tool.risk)
        assertTrue(tool.requiresApproval && !tool.preApproved)
        assertTrue(tool.description.length <= 160)
        val preview = tool.preview(args("prompt" to "a red fox", "folder" to "Pics", "size" to 256, "steps" to 4, "negative" to "blur"))
        assertTrue(preview, preview.startsWith("Generate a 256x256 image (4 steps) and save it as Pics/image.png."))
        assertTrue(preview.contains("\n  a red fox") && preview.endsWith("Without: blur"))
        assertTrue(backend.seen.isEmpty() && fs.files.isEmpty())
    }

    @Test fun savesPngWithoutOverwriting() = runBlocking {
        val first = tool.call(args("prompt" to "a red fox", "folder" to "Pics", "seed" to 7))
        assertEquals("Saved image Pics/image.png (512x512, seed 7).", first)
        val second = tool.call(args("prompt" to "a red fox", "folder" to "Pics", "name" to "image.png", "seed" to 8))
        assertEquals("Saved image Pics/image-2.png (512x512, seed 8).", second)
        assertEquals(listOf("Pics/image.png", "Pics/image-2.png"), fs.files.keys.toList())
        assertEquals(ImageRequest("a red fox", seed = 7), backend.seen.first())
        // A new sub-folder is fine; the random seed is reported so the image can be repeated.
        val third = tool.call(args("prompt" to "x", "folder" to "Pics/new", "name" to "fox"))
        assertTrue(third, Regex("Saved image Pics/new/fox\\.png \\(512x512, seed \\d+\\)\\.").matches(third))
        // The summary lists the files as artifacts.
        val steps = listOf(first, second).mapIndexed { i, r -> AgentStep(i, AgentStepKind.TOOL, "", "generate_image", "{}", ToolRisk.WRITE, r, AgentStepStatus.DONE) }
        assertEquals(listOf("Pics/image.png", "Pics/image-2.png"), TaskSummarizer.from(steps, true).artifacts)
    }

    @Test fun refusesBadArgumentsBeforeAsking() {
        assertTrue(refused("folder" to "Pics").contains("prompt"))
        assertTrue(refused("prompt" to "x").contains("folder"))
        assertTrue(refused("prompt" to "x", "folder" to "Nope").contains("not a granted folder"))
        assertTrue(refused("prompt" to "x", "folder" to "Pics", "size" to 300).contains("multiples of 64"))
        assertTrue(refused("prompt" to "x", "folder" to "Pics", "steps" to 500).contains("steps"))
        assertTrue(refused("prompt" to "x", "folder" to "Pics", "name" to "a/b").contains("not a path"))
        assertTrue(refused("prompt" to "x", "folder" to "Pics", "seed" to -3).contains("seed"))
        assertTrue(refused("prompt" to "x", "folder" to "../etc").isNotEmpty())
        assertTrue(refused("prompt" to "x", "folder" to "Pics", "url" to "http://x").isNotEmpty())
        backend.reason = "no image model is set up."
        assertEquals("no image model is set up.", refused("prompt" to "x", "folder" to "Pics"))
        assertTrue(backend.seen.isEmpty())
    }

    @Test fun reportsGenerationFailuresWithoutSaving() = runBlocking {
        backend.fail = "image generation was cancelled"
        try {
            tool.call(args("prompt" to "x", "folder" to "Pics"))
            fail("expected the failure to surface")
        } catch (e: McpArgException) {
            assertEquals("image generation was cancelled", e.message)
        }
        assertTrue(fs.files.isEmpty())
        assertFalse(UnattendedPolicy.tools(listOf(tool), emptySet()).contains(tool))
    }
}
