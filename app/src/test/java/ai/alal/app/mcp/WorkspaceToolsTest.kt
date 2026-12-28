package ai.alal.app.mcp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** [WorkspaceFs] over real directories, resolving paths the same way the SAF one does: child by child. */
private class DirFs(private val roots: Map<String, File>) : WorkspaceFs {
    var writes = 0

    private fun resolve(path: WsPath): File? {
        if (path.isTop) return null
        var f = roots[path.segments.first()] ?: return null
        for (s in path.segments.drop(1)) {
            f = f.listFiles()?.firstOrNull { it.name == s } ?: return null
        }
        return f
    }

    override suspend fun roots(): List<String> = roots.keys.toList()

    override suspend fun stat(path: WsPath): WsEntry? =
        resolve(path)?.let { WsEntry(it.name, it.isDirectory, it.length(), it.lastModified()) }

    override suspend fun list(path: WsPath): List<WsEntry> {
        val dir = resolve(path)?.takeIf { it.isDirectory } ?: throw WsException("no folder at $path")
        return dir.listFiles().orEmpty().map { WsEntry(it.name, it.isDirectory, it.length(), it.lastModified()) }
    }

    override suspend fun readText(path: WsPath, maxBytes: Int): WsText {
        val f = resolve(path)?.takeIf { it.isFile } ?: throw WsException("no file at $path")
        val all = f.readBytes()
        return WsTextCodec.decode(if (all.size > maxBytes) all.copyOf(maxBytes) else all, all.size > maxBytes)
    }

    override suspend fun write(path: WsPath, bytes: ByteArray): String {
        var dir = roots[path.segments.first()] ?: throw WsException("not a granted folder")
        for (s in path.segments.drop(1).dropLast(1)) dir = File(dir, s).also { it.mkdir() }
        File(dir, path.name).writeBytes(bytes)
        writes++
        return path.name
    }

    override suspend fun move(from: WsPath, to: WsPath) {
        val src = resolve(from) ?: throw WsException("nothing at $from")
        val parent = resolve(to.parent) ?: throw WsException("no folder at ${to.parent}")
        if (!src.renameTo(File(parent, to.name))) throw WsException("could not move $from")
    }

    override suspend fun delete(path: WsPath) {
        val f = resolve(path) ?: throw WsException("nothing at $path")
        if (!f.deleteRecursively()) throw WsException("could not delete $path")
    }
}

class WorkspaceToolsTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var docs: File
    private lateinit var outside: File
    private lateinit var fs: DirFs
    private lateinit var tools: McpToolRegistry

    @Before fun setUp() {
        docs = tmp.newFolder("granted", "Docs")
        outside = tmp.newFolder("private")
        File(outside, "secret.txt").writeText("top secret")
        File(docs, "notes.md").writeText("# Notes\nalpha\nbeta\ngamma\n")
        File(docs, "sub").mkdir()
        File(docs, "sub/data.csv").writeText("name,qty\napple,3\n")
        File(docs, "blob.bin").writeBytes(byteArrayOf(1, 0, 2, 3))
        fs = DirFs(mapOf("Docs" to docs))
        tools = McpToolRegistry(WorkspaceTools.all(fs))
    }

    private fun call(name: String, args: JSONObject): String = runBlocking { tools.find(name)!!.call(args) }
    private fun preview(name: String, args: JSONObject): String? = runBlocking { tools.find(name)!!.preview(args) }
    private fun args(vararg kv: Pair<String, Any>) = JSONObject().apply { kv.forEach { put(it.first, it.second) } }

    private fun argError(block: () -> Unit): String {
        try {
            block()
        } catch (e: McpArgException) {
            return e.message.orEmpty()
        }
        fail("expected McpArgException")
        return ""
    }

    // ── Paths ─────────────────────────────────────────────────────

    @Test fun pathsCannotClimbOut() {
        for (bad in listOf("Docs/../private/secret.txt", "../private", "Docs/./notes.md", "Docs\\notes.md", "Docs/a\u0000b")) {
            argError { WsPath.parse(bad) }
        }
        assertEquals("Docs/sub/data.csv", WsPath.parse("/Docs//sub/data.csv/").toString())
        assertTrue(WsPath.parse("  ").isTop)
    }

    @Test fun toolsRejectTraversalAndUngrantedFolders() {
        argError { call("read_file", args("path" to "Docs/../private/secret.txt")) }
        assertTrue(call("read_file", args("path" to "private/secret.txt")).startsWith("error:"))
        argError { preview("write_file", args("path" to "Docs/../private/x.txt", "content" to "x")) }
        argError { preview("write_file", args("path" to "Other/x.txt", "content" to "x")) }
        argError { preview("delete_file", args("path" to "Docs")) }
        assertEquals("top secret", File(outside, "secret.txt").readText())
        assertEquals(0, fs.writes)
    }

    @Test fun riskLevels() {
        val risks = tools.all().associate { it.name to it.risk }
        assertEquals(ToolRisk.READ, risks["list_dir"])
        assertEquals(ToolRisk.READ, risks["read_file"])
        assertEquals(ToolRisk.READ, risks["search_files"])
        for (w in listOf("write_file", "create_file", "edit_file", "move_file", "create_report")) assertEquals(ToolRisk.WRITE, risks[w])
        assertEquals(ToolRisk.DESTRUCTIVE, risks["delete_file"])
        assertTrue(tools.all().filter { it.risk != ToolRisk.READ }.all { it.requiresApproval })
        assertTrue(tools.all().all { it.description.length <= 160 })
    }

    // ── Read tools ────────────────────────────────────────────────

    @Test fun listDir() {
        assertEquals("Granted folders:\nDocs/", call("list_dir", JSONObject()))
        val out = call("list_dir", args("path" to "Docs"))
        assertTrue(out, out.contains("sub/") && out.contains("notes.md (") && out.indexOf("sub/") < out.indexOf("blob.bin"))
        assertTrue(call("list_dir", args("path" to "Docs/nope")).startsWith("error:"))
    }

    @Test fun readFileInParts() {
        val first = call("read_file", args("path" to "Docs/notes.md", "max_chars" to 8))
        assertTrue(first, first.contains("characters 0-8 of 25") && first.contains("offset=8") && first.endsWith("# Notes\n"))
        val rest = call("read_file", args("path" to "Docs/notes.md", "offset" to 8))
        assertTrue(rest, rest.endsWith("alpha\nbeta\ngamma\n") && !rest.contains("continue"))
        assertTrue(call("read_file", args("path" to "Docs/blob.bin")).contains("binary"))
        assertTrue(call("read_file", args("path" to "Docs/sub")).startsWith("error:"))
    }

    @Test fun searchByNameAndContent() {
        val byContent = call("search_files", args("query" to "APPLE"))
        assertTrue(byContent, byContent.contains("Docs/sub/data.csv:2: apple,3"))
        val byName = call("search_files", args("query" to "notes", "content" to false))
        assertTrue(byName, byName.contains("Docs/notes.md (file name)"))
        assertTrue(call("search_files", args("query" to "secret")).startsWith("No matches"))
        assertTrue(call("search_files", args("query" to "beta", "path" to "Docs/sub")).startsWith("No matches"))
    }

    // ── Write tools ───────────────────────────────────────────────

    @Test fun createFileNeverOverwrites() {
        val a = args("path" to "Docs/new/a.txt", "content" to "hello\n")
        assertTrue(preview("create_file", a)!!.startsWith("Create Docs/new/a.txt (6 characters)\n+ hello"))
        assertFalse(File(docs, "new").exists())
        assertEquals("Created Docs/new/a.txt (6 characters).", call("create_file", a))
        assertEquals("hello\n", File(docs, "new/a.txt").readText())
        assertTrue(call("create_file", a).contains("already exists"))
        argError { preview("create_file", a) }
    }

    @Test fun writeFileReplaceAndAppend() {
        val replace = args("path" to "Docs/notes.md", "content" to "# Notes\nalpha\nBETA\ngamma\n")
        val diff = preview("write_file", replace)!!
        assertTrue(diff, diff.startsWith("Replace Docs/notes.md") && diff.contains("- beta") && diff.contains("+ BETA"))
        assertEquals("# Notes\nalpha\nbeta\ngamma\n", File(docs, "notes.md").readText())
        call("write_file", replace)
        assertTrue(File(docs, "notes.md").readText().contains("BETA"))

        File(docs, "log.txt").writeText("one")
        assertTrue(call("write_file", args("path" to "Docs/log.txt", "content" to "two\n", "append" to true)).startsWith("Appended"))
        assertEquals("one\ntwo\n", File(docs, "log.txt").readText())
        assertTrue(call("write_file", args("path" to "Docs/sub", "content" to "x")).startsWith("error:"))
    }

    @Test fun editFileShowsDiffAndReplacesExactly() {
        val a = args("path" to "Docs/notes.md", "find" to "beta", "replace" to "delta")
        val diff = preview("edit_file", a)!!
        assertEquals("Edit Docs/notes.md (1 replacement)\n@@ line 1 @@\n  # Notes\n  alpha\n- beta\n+ delta\n  gamma", diff)
        assertEquals("Edited Docs/notes.md: 1 replacement.", call("edit_file", a))
        assertEquals("# Notes\nalpha\ndelta\ngamma\n", File(docs, "notes.md").readText())

        assertTrue(call("edit_file", a).contains("not in Docs/notes.md"))
        argError { preview("edit_file", a) }
        val many = args("path" to "Docs/notes.md", "find" to "a", "replace" to "A")
        assertTrue(call("edit_file", many).contains("occurs"))
        call("edit_file", many.put("replace_all", true))
        assertEquals("# Notes\nAlphA\ndeltA\ngAmmA\n", File(docs, "notes.md").readText())
    }

    @Test fun editKeepsWindowsLineEndings() {
        File(docs, "w.txt").writeText("a\r\nb\r\nc\r\n")
        call("edit_file", args("path" to "Docs/w.txt", "find" to "a\nb", "replace" to "x\ny"))
        assertEquals("x\r\ny\r\nc\r\n", File(docs, "w.txt").readText())
    }

    @Test fun moveAndRename() {
        val a = args("from" to "Docs/notes.md", "to" to "Docs/sub/renamed.md")
        assertEquals("Move\n- Docs/notes.md\n+ Docs/sub/renamed.md", preview("move_file", a))
        assertEquals("Moved Docs/notes.md to Docs/sub/renamed.md.", call("move_file", a))
        assertTrue(File(docs, "sub/renamed.md").isFile && !File(docs, "notes.md").exists())
        assertTrue(call("move_file", args("from" to "Docs/sub/renamed.md", "to" to "Docs/sub/data.csv")).contains("already exists"))
        assertTrue(call("move_file", args("from" to "Docs/sub", "to" to "Docs/sub/inner")).contains("into itself"))
        argError { call("move_file", args("from" to "Docs", "to" to "Docs/x")) }
    }

    @Test fun deleteNeedsRecursiveForFolders() {
        assertTrue(preview("delete_file", args("path" to "Docs/notes.md"))!!.startsWith("Delete permanently: file"))
        assertTrue(call("delete_file", args("path" to "Docs/sub")).contains("recursive=true"))
        assertTrue(File(docs, "sub/data.csv").exists())
        val all = args("path" to "Docs/sub", "recursive" to true)
        assertTrue(preview("delete_file", all)!!.contains("folder and the 1 items"))
        assertEquals("Deleted Docs/sub.", call("delete_file", all))
        assertFalse(File(docs, "sub").exists())
        assertTrue(call("delete_file", all).startsWith("error:"))
    }

    // ── Reports ───────────────────────────────────────────────────

    @Test fun reportsInThreeFormats() {
        val md = call("create_report", args("folder" to "Docs/out", "name" to "summary.md", "format" to "markdown", "title" to "Summary", "content" to "Body text"))
        assertEquals("Saved markdown report Docs/out/summary.md (21 characters).", md)
        assertEquals("# Summary\n\nBody text\n", File(docs, "out/summary.md").readText())

        val rows = JSONArray().put(JSONArray().put("name").put("note")).put(JSONArray().put("a,b").put("=SUM(A1)")).put(JSONArray().put(-5).put("say \"hi\""))
        call("create_report", args("folder" to "Docs/out", "name" to "table", "format" to "csv", "rows" to rows))
        assertEquals("name,note\n\"a,b\",'=SUM(A1)\n-5,\"say \"\"hi\"\"\"\n", File(docs, "out/table.csv").readText())

        call("create_report", args("folder" to "Docs/out", "name" to "page", "format" to "html", "title" to "T <1>",
            "content" to "## Head\n- one\n- **two**\n\n| a | b |\n|---|---|\n| 1 | <script>x</script> |\n\nplain"))
        val html = File(docs, "out/page.html").readText()
        assertTrue(html, html.contains("<h1>T &lt;1&gt;</h1>") && html.contains("<h3>Head</h3>") && html.contains("<li><strong>two</strong></li>"))
        assertTrue(html, html.contains("<tr><th>a</th><th>b</th></tr>") && html.contains("<td>&lt;script&gt;x&lt;/script&gt;</td>") && html.contains("<p>plain</p>"))
        assertFalse(html.contains("<script") || html.contains("http://") || html.contains("https://"))
        assertTrue(html.contains("default-src 'none'"))
    }

    @Test fun reportsNeverReplaceAFile() {
        val a = args("folder" to "Docs", "name" to "notes", "format" to "markdown", "content" to "x")
        assertTrue(preview("create_report", a)!!.startsWith("Create markdown report Docs/notes-2.md"))
        assertTrue(call("create_report", a).contains("Docs/notes-2.md"))
        assertTrue(call("create_report", a).contains("Docs/notes-3.md"))
        assertEquals("# Notes\nalpha\nbeta\ngamma\n", File(docs, "notes.md").readText())
        argError { call("create_report", args("folder" to "Docs", "name" to "a/b", "format" to "csv", "content" to "x")) }
        argError { call("create_report", args("folder" to "Docs", "name" to "a", "format" to "pdf", "content" to "x")) }
    }

    @Test fun diffCollapsesLongUnchangedRuns() {
        val old = (1..40).joinToString("\n") { "line $it" }
        val new = old.replace("line 3\n", "line three\n").replace("line 30\n", "line thirty\n")
        val d = TextDiff.unified(old, new)
        assertTrue(d, d.startsWith("@@ line 1 @@\n  line 1\n  line 2\n- line 3\n+ line three\n  line 4\n  line 5\n@@ 22 unchanged lines @@"))
        assertTrue(d, d.contains("- line 30\n+ line thirty\n  line 31\n  line 32") && !d.contains("line 33"))
        assertEquals("(no changes)", TextDiff.unified("a", "a"))
    }

    // ── Approval gate ─────────────────────────────────────────────

    private class Host(private val replies: MutableList<String>, private val decision: ApprovalDecision) : AgentHost {
        val asked = ArrayList<AgentStep>()
        val steps = ArrayList<AgentStep>()
        override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> = flowOf(replies.removeAt(0))
        override suspend fun onStep(step: AgentStep) { steps += step }
        override suspend fun awaitApproval(step: AgentStep): ApprovalDecision { asked += step; return decision }
        override fun takeRedirects(): List<String> = emptyList()
    }

    private fun toolCall(name: String, a: JSONObject) =
        "<tool_call>" + JSONObject().put("name", name).put("arguments", a) + "</tool_call>"

    @Test fun editWaitsForApprovalWithDiff() = runBlocking {
        val edit = toolCall("edit_file", args("path" to "Docs/notes.md", "find" to "beta", "replace" to "delta"))
        val rejected = Host(mutableListOf(edit, "done"), ApprovalDecision.Reject)
        AgentRuntime(tools).run("fix it", AgentConfig(), rejected)
        assertEquals(1, rejected.asked.size)
        assertTrue(rejected.asked[0].preview!!.contains("- beta\n+ delta"))
        assertEquals(0, fs.writes)
        assertEquals(AgentStepStatus.REJECTED, rejected.steps.last { it.kind == AgentStepKind.TOOL }.status)
        assertNull(rejected.steps.last { it.kind == AgentStepKind.TOOL }.preview)

        val approved = Host(mutableListOf(edit, "done"), ApprovalDecision.Approve)
        AgentRuntime(tools).run("fix it", AgentConfig(), approved)
        assertEquals(1, fs.writes)
        assertTrue(File(docs, "notes.md").readText().contains("delta"))
    }

    @Test fun impossibleActionIsNotOfferedForApproval() = runBlocking {
        val bad = toolCall("delete_file", args("path" to "Docs/missing.txt"))
        val host = Host(mutableListOf(bad, "done"), ApprovalDecision.Approve)
        AgentRuntime(tools).run("clean up", AgentConfig(), host)
        assertTrue(host.asked.isEmpty())
        val step = host.steps.last { it.kind == AgentStepKind.TOOL }
        assertEquals(AgentStepStatus.FAILED, step.status)
        assertNotNull(step.resultSnippet)
    }

    @Test fun readToolsRunWithoutApproval() = runBlocking {
        val host = Host(mutableListOf(toolCall("read_file", args("path" to "Docs/notes.md")), "done"), ApprovalDecision.Reject)
        AgentRuntime(tools).run("read it", AgentConfig(), host)
        assertTrue(host.asked.isEmpty())
        assertTrue(host.steps.last { it.kind == AgentStepKind.TOOL }.resultSnippet!!.contains("alpha"))
    }

    @Test fun filesThatAreNotUtf8AreNeverChanged() {
        val latin1 = "caf\u00E9 beta\n".toByteArray(Charsets.ISO_8859_1)
        val f = File(docs, "old.txt").apply { writeBytes(latin1) }
        assertTrue(call("edit_file", args("path" to "Docs/old.txt", "find" to "beta", "replace" to "x")).contains("UTF-8"))
        assertTrue(call("write_file", args("path" to "Docs/old.txt", "content" to "x", "append" to true)).contains("UTF-8"))
        assertTrue(latin1.contentEquals(f.readBytes()))
        // Reading it is still fine.
        assertTrue(call("read_file", args("path" to "Docs/old.txt")).contains("beta"))
    }

    @Test fun editAndAppendKeepTheByteOrderMark() {
        val f = File(docs, "bom.csv").apply { writeText("\uFEFFname\nana\n") }
        call("edit_file", args("path" to "Docs/bom.csv", "find" to "ana", "replace" to "eva"))
        assertEquals("\uFEFFname\neva\n", f.readText())
        call("write_file", args("path" to "Docs/bom.csv", "content" to "bob\n", "append" to true))
        assertEquals("\uFEFFname\neva\nbob\n", f.readText())
    }
}
