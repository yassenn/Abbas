package ai.alal.app.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CodeSandboxTest {
    private fun run(code: String, files: Map<String, String> = emptyMap(), limits: CodeSandbox.Limits = CodeSandbox.Limits()) =
        runBlocking { CodeSandbox.run(code, files, "in", limits) }

    @Test fun runsJavaScriptAndReturnsOutput() {
        assertEquals("3", run("1 + 2").output)
        assertEquals("a b\n42", run("print('a', 'b'); console.log(6 * 7);").output)
        assertEquals("[\n  1,\n  4,\n  9\n]", run("[1, 2, 3].map(x => x * x)").output)
        assertEquals("in", run("input").output)
        val csv = run("const rows = files['Docs/a.csv'].trim().split('\\n').slice(1); rows.map(r => Number(r.split(',')[1])).reduce((a, b) => a + b, 0)", mapOf("Docs/a.csv" to "n,q\na,3\nb,4\n"))
        assertTrue(csv.ok)
        assertEquals("7", csv.output)
    }

    @Test fun noJavaNoFilesNoNetwork() {
        for (code in listOf(
            "java.lang.System.exit(1)", "Packages.java.io.File('/').list()", "new java.net.URL('http://example.com')",
            "importPackage(java.io)", "getClass()", "JavaAdapter", "require('fs')", "fetch('http://example.com')",
            "XMLHttpRequest", "setTimeout(function(){}, 1)", "load('x.js')", "readFile('x')", "this.constructor.constructor('return java')().lang",
            "''.getClass()", "print.getClass()"
        )) {
            val r = run(code)
            assertFalse("should fail: $code -> ${r.output}", r.ok)
        }
        // The global object holds only the language, plus what the sandbox handed in.
        val names = run("Object.getOwnPropertyNames(this).filter(function(n){ return /java|Packages|adapter|load|read|write|spawn|runCommand|quit|exit|sync|environment/i.test(n) && n !== 'JavaException' }).join(',')")
        assertEquals("", names.output)
        // JavaException is only an error type name; it gives no way to reach Java.
        assertFalse(run("new JavaException().getClass()").ok)
        assertFalse(run("JavaException.prototype.constructor.constructor('return this')().java.lang.System").ok)
    }

    @Test fun stopsEndlessLoopsEvenInsideTryCatch() {
        val limits = CodeSandbox.Limits(timeoutMs = 400)
        val started = System.currentTimeMillis()
        val r = run("while (true) { try { while (true) {} } catch (e) {} finally {} }", limits = limits)
        assertFalse(r.ok)
        assertTrue(r.error!!.contains("too long"))
        assertTrue(System.currentTimeMillis() - started < 3_000)
        // The engine is usable again afterwards.
        assertEquals("2", run("1 + 1").output)
    }

    @Test fun stopsMemoryHogsAndDeepRecursion() {
        val hog = run("var a = []; while (true) { a.push(new Array(10000).join('x')); }", limits = CodeSandbox.Limits(timeoutMs = 4_000, memoryBytes = 8L * 1024 * 1024))
        assertFalse(hog.ok)
        assertTrue(hog.error, hog.error!!.contains("memory") || hog.error!!.contains("too long"))
        val deep = run("function f(n) { return f(n + 1) + 1 } f(0)")
        assertFalse(deep.ok)
        assertEquals("2", run("1 + 1").output)
    }

    @Test fun capsOutputAndReportsScriptErrors() {
        val big = run("for (var i = 0; i < 100000; i++) print('line ' + i)", limits = CodeSandbox.Limits(outputChars = 200))
        assertTrue(big.ok)
        assertTrue(big.output.length < 260 && big.output.endsWith("[output cut at 200 characters]"))
        val err = run("print('before');\nnope()")
        assertFalse(err.ok)
        assertEquals("before", err.output)
        assertTrue(err.error, err.error!!.contains("nope") && err.error!!.contains("line 2"))
        assertFalse(run("var x = ;").ok)
    }

    @Test fun toolIsGatedAndPreviewsTheCode() = runBlocking {
        val tool = RunCodeTool(null)
        assertEquals(ToolRisk.WRITE, tool.risk)
        assertTrue(tool.requiresApproval && !tool.preApproved)
        assertTrue(tool.description.length <= 160)
        val args = JSONObject().put("code", "print(2 * 21)")
        assertEquals("Run this JavaScript in the sandbox (no file or network access)\n  print(2 * 21)", tool.preview(args))
        assertEquals("42", tool.call(args))
        assertTrue(tool.call(JSONObject().put("code", "nope()")).startsWith("error:"))
        assertTrue(tool.call(JSONObject().put("code", "var a = 1")).startsWith("The script ran and printed nothing"))
        for (bad in listOf(JSONObject(), JSONObject().put("code", "1").put("files", JSONArray().put("Docs/a.txt")), JSONObject().put("code", "1").put("shell", "x"))) {
            try { tool.call(bad); fail("expected an argument error") } catch (e: McpArgException) { }
        }
        // Never offered to an unattended run unless ticked, like any write tool.
        assertTrue(UnattendedPolicy.tools(listOf(tool), emptySet()).isEmpty())
    }

    // ── Task summary ──────────────────────────────────────────────

    private var n = 0
    private fun tool(name: String, args: JSONObject, result: String = "ok", status: AgentStepStatus = AgentStepStatus.DONE) =
        AgentStep(n++, AgentStepKind.TOOL, "", name, args.toString(), ToolRisk.READ, result, status)

    @Test fun summaryTracksPlanSourcesAndArtifacts() {
        val plan = AgentStep(n++, AgentStepKind.PLAN, "1. Look around with list_dir\n2. Read the notes using read_file\n3. Think about it\n4. Save with create_report\n5. Tidy up with delete_file", status = AgentStepStatus.DONE)
        val steps = listOf(
            plan,
            tool("list_dir", JSONObject().put("path", "Docs")),
            tool("read_file", JSONObject().put("path", "Docs/notes.md")),
            tool("read_file", JSONObject().put("path", "Docs/missing.md"), "error: no file", AgentStepStatus.FAILED),
            tool("personal_search", JSONObject().put("query", "x")),
            tool("write_file", JSONObject().put("path", "Docs/tmp.txt").put("content", "x")),
            tool("move_file", JSONObject().put("from", "Docs/tmp.txt").put("to", "Docs/final.txt")),
            tool("create_report", JSONObject().put("folder", "Docs").put("name", "r"), "Saved html report Docs/r-2.html (120 characters).")
        )
        val live = TaskSummarizer.from(steps, finished = false)
        assertEquals(listOf(true, true, true, true, false), live.plan.map { it.done })
        assertEquals("Look around with list_dir", live.plan[0].text)
        assertEquals(listOf("Docs", "Docs/notes.md", "Phone data (personal_search)"), live.sources)
        assertEquals(listOf("Docs/final.txt", "Docs/r-2.html"), live.artifacts)

        val early = TaskSummarizer.from(steps.take(2), finished = false)
        assertEquals(listOf(true, false, false, false, false), early.plan.map { it.done })
        // A finished task ticks the lines that name no tool, but not a tool step that never ran.
        assertEquals(listOf(true, true, true, true, false), TaskSummarizer.from(steps, finished = true).plan.map { it.done })
        assertTrue(TaskSummarizer.from(emptyList(), finished = true).isEmpty)
    }
}
