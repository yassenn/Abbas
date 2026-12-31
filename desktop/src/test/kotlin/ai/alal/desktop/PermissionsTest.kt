package ai.alal.desktop

import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.desktop.agent.AgentCenter
import ai.alal.desktop.agent.AgentModel
import ai.alal.desktop.agent.DesktopWorkspaceFs
import ai.alal.desktop.agent.HomeGrant
import ai.alal.desktop.agent.Replier
import ai.alal.desktop.computer.DesktopApp
import ai.alal.desktop.computer.DesktopApps
import ai.alal.desktop.computer.DesktopComputerPolicy
import ai.alal.desktop.computer.DesktopComputerTools
import ai.alal.desktop.computer.DesktopScreen
import ai.alal.desktop.computer.PressKeyTool
import ai.alal.desktop.computer.ScreenBackend
import ai.alal.desktop.data.AlalDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

/** What the agent may reach outside its own folder: the home folder and other programs, each behind a switch that starts off. */
class PermissionsTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val db = AlalDatabase.open(File(tempDir(), "alal.db"), randomKey())
    private val workspace = File(tempDir(), "workspace").apply { mkdirs() }
    private val home = tempDir().apply {
        File(this, "Documents").mkdirs()
        File(this, "Documents/plan.txt").writeText("Plant the beans in May.")
        File(this, ".ssh").mkdirs()
        File(this, ".ssh/id_ed25519").writeText("a private key")
        File(this, "notes.txt").writeText("top note")
    }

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

    private fun p(path: String) = WsPath.parse(path)
    private fun refused(work: suspend () -> Any?): String = try {
        runBlocking { work() }
        fail("was not refused")
        ""
    } catch (e: WsException) {
        e.message.orEmpty()
    }

    // The home folder.

    private var read = false
    private var write = false
    private val fs get() = DesktopWorkspaceFs(workspace).withHome(HomeGrant(home, { read }, { write }))

    @Test
    fun `the home folder is not there until reading is switched on`() = runBlocking {
        assertEquals(listOf("Workspace"), fs.roots())
        assertNull(fs.stat(p("Home/notes.txt")))
        assertTrue("switched off" in refused { fs.readText(p("Home/notes.txt"), 1000) })
        assertTrue("switched off" in refused { fs.list(p("Home")) })
        assertEquals(listOf("Workspace"), fs.list(p("")).map { it.name })

        read = true
        assertEquals(listOf("Workspace", "Home"), fs.roots())
        assertEquals("top note", fs.readText(p("Home/notes.txt"), 1000).text)
        assertEquals("Plant the beans in May.", fs.readText(p("Home/Documents/plan.txt"), 1000).text)
        assertEquals(listOf("Documents", "notes.txt"), fs.list(p("Home")).map { it.name })
    }

    @Test
    fun `reading alone changes nothing`() {
        read = true
        assertTrue("switched off" in refused { fs.write(p("Home/new.txt"), "x".toByteArray()) })
        assertTrue("switched off" in refused { fs.delete(p("Home/notes.txt")) })
        assertTrue("switched off" in refused { fs.move(p("Home/notes.txt"), p("Home/other.txt")) })
        // Not even out of the home folder into the workspace, which would take the file away.
        assertTrue("switched off" in refused { fs.move(p("Home/notes.txt"), p("Workspace/notes.txt")) })
        assertFalse(File(home, "new.txt").exists())
        assertEquals("top note", File(home, "notes.txt").readText())
    }

    @Test
    fun `with both switches on files are written moved and deleted, and switching off ends it at once`() = runBlocking {
        read = true
        write = true
        val files = fs
        files.write(p("Home/Documents/list.txt"), "milk".toByteArray())
        assertEquals("milk", File(home, "Documents/list.txt").readText())
        files.write(p("Home/New folder/deep/a.txt"), "a".toByteArray())
        files.move(p("Home/Documents/list.txt"), p("Home/list.txt"))
        assertTrue(File(home, "list.txt").isFile)
        files.delete(p("Home/New folder/deep"))
        assertFalse(File(home, "New folder/deep").exists())

        write = false
        assertTrue("switched off" in refused { files.write(p("Home/list.txt"), "eggs".toByteArray()) })
        assertEquals("milk", File(home, "list.txt").readText())
        read = false
        assertTrue("switched off" in refused { files.readText(p("Home/list.txt"), 100) })
    }

    @Test
    fun `hidden names, links and the main folders are out of reach whatever is switched on`() = runBlocking {
        read = true
        write = true
        assertNull(fs.stat(p("Home/.ssh/id_ed25519")))
        assertTrue("hidden" in refused { fs.readText(p("Home/.ssh/id_ed25519"), 100) })
        assertTrue("hidden" in refused { fs.list(p("Home/.ssh")) })
        assertTrue("hidden" in refused { fs.write(p("Home/.bashrc"), "x".toByteArray()) })
        assertTrue("hidden" in refused { fs.write(p("Home/Documents/.hidden/x"), "x".toByteArray()) })
        assertTrue("hidden" in refused { fs.move(p("Home/notes.txt"), p("Home/.config/notes.txt")) })

        val secret = File(tempDir(), "secret.txt").apply { writeText("outside") }
        Files.createSymbolicLink(File(home, "link.txt").toPath(), secret.toPath())
        Files.createSymbolicLink(File(home, "linked").toPath(), secret.parentFile.toPath())
        assertFalse(fs.list(p("Home")).any { it.name.startsWith("link") })
        assertTrue("link" in refused { fs.readText(p("Home/link.txt"), 100) })
        assertTrue("link" in refused { fs.readText(p("Home/linked/secret.txt"), 100) })
        assertTrue("link" in refused { fs.write(p("Home/linked/new.txt"), "x".toByteArray()) })

        assertTrue("main folders" in refused { fs.delete(p("Home/Documents")) })
        assertTrue("main folders" in refused { fs.move(p("Home/Documents"), p("Home/Docs")) })
        assertTrue(File(home, "Documents/plan.txt").isFile)
        try {
            WsPath.parse("Home/../etc/passwd")
            fail("a path with .. was accepted")
        } catch (_: McpArgException) {
        }
    }

    @Test
    fun `the workspace alone never has the home folder`() = runBlocking {
        read = true
        write = true
        val only = fs.workspaceOnly()
        assertEquals(listOf("Workspace"), only.roots())
        assertNull(only.stat(p("Home/notes.txt")))
        assertTrue("not a granted folder" in refused { only.readText(p("Home/notes.txt"), 100) })
    }

    // The agent with the switches.

    private class FakeModel(vararg replies: String) : AgentModel {
        private val replies = ArrayDeque(replies.toList())
        val seen = CopyOnWriteArrayList<List<Pair<String, String>>>()
        override fun unavailable(): String? = null
        override suspend fun <T : Any> use(label: String, work: suspend (Replier) -> T): T? = work(
            Replier { messages ->
                seen += messages
                flowOf(synchronized(replies) { replies.removeFirstOrNull() } ?: "Done.")
            },
        )
        override fun stop() = Unit
    }

    private fun call(tool: String, args: String) = "I will use $tool.\n<tool_call>{\"name\":\"$tool\",\"arguments\":$args}</tool_call>"

    private fun center(model: AgentModel, screen: ((() -> Boolean) -> DesktopScreen)? = null) = AgentCenter(
        db.agent, db.settings, model, DesktopWorkspaceFs(workspace), null, null, scope, clock = { 1_800_000_000_000L }, zone = ZoneId.of("UTC"),
        home = home, screen = screen,
    ).also { runBlocking { it.awaitReady() } }

    private fun AgentCenter.finish() = waitFor("the task to end") { state.value.let { !it.running && it.outcome != null } }

    @Test
    fun `every permission starts off and the agent is refused the home folder`() {
        val model = FakeModel(call("read_file", """{"path":"Home/notes.txt"}"""), "I could not read it.")
        val agent = center(model)
        val state = agent.state.value
        assertFalse(state.filesRead || state.filesWrite || state.computerUse)
        agent.start("Read my notes")
        agent.finish()
        val result = model.seen[1].last().second
        assertFalse(result.contains("top note"))
        assertTrue(result.contains("error"))
    }

    @Test
    fun `with reading on the agent reads a home file, and a write waits for the person`() {
        val model = FakeModel(
            call("read_file", """{"path":"Home/notes.txt"}"""),
            call("write_file", """{"path":"Home/Documents/copy.txt","content":"top note"}"""),
            "Copied.",
        )
        val agent = center(model)
        agent.setFilesWrite(true)
        assertFalse("writing cannot be on without reading", agent.state.value.filesWrite)
        agent.setFilesRead(true)
        agent.setFilesWrite(true)
        agent.start("Copy my notes into Documents")
        waitFor("the write to wait for a yes") { agent.state.value.pending != null }
        assertTrue(model.seen[1].last().second.contains("top note"))
        assertFalse(File(home, "Documents/copy.txt").exists())
        agent.decide(ApprovalDecision.Approve)
        agent.finish()
        assertEquals("top note", File(home, "Documents/copy.txt").readText())
        assertEquals("Copied.", agent.state.value.answer)
    }

    @Test
    fun `the switches are remembered, and reading off takes writing with it`() {
        val first = center(FakeModel())
        first.setFilesRead(true)
        first.setFilesWrite(true)
        waitFor("the switches to be saved") { db.settings.all()[AgentCenter.KEY_FILES_WRITE] == "true" }
        val second = center(FakeModel())
        assertTrue(second.state.value.filesRead && second.state.value.filesWrite)
        second.setFilesRead(false)
        assertFalse(second.state.value.filesWrite)
        waitFor("both to be saved as off") { db.settings.all().let { it[AgentCenter.KEY_FILES_READ] == "false" && it[AgentCenter.KEY_FILES_WRITE] == "false" } }
        assertFalse(center(FakeModel()).state.value.filesRead)
    }

    // Other programs.

    private val calculator = DesktopApp("org.gnome.Calculator", "Calculator", listOf("gnome-calculator"), null)
    private val terminal = DesktopApp("org.gnome.Terminal", "Terminal", listOf("gnome-terminal"), null)
    private val bank = DesktopApp("com.example.bank", "My Bank", listOf("mybank"), null)

    /** Stands in for the helper: one window in front, a few items, and a record of what was asked. */
    private class FakeBackend : ScreenBackend {
        @Volatile var why: String? = null
        @Volatile var frontPid = 100L
        @Volatile var frontNames = listOf("org.gnome.Calculator", "gnome-calculator")
        val asked = CopyOnWriteArrayList<JSONObject>()
        @Volatile var pointer = listOf(100, 100)
        /** Runs when a click is asked for: a test moves the mouse here, or holds the click. */
        @Volatile var onClick: () -> Unit = {}
        override fun unavailable() = why
        override fun ask(request: JSONObject): JSONObject? {
            asked += request
            return when (request.getString("do")) {
                "pointer" -> JSONObject().put("ok", true).put("at", JSONArray(pointer))
                "click" -> { onClick(); JSONObject().put("ok", true) }
                "front" -> JSONObject().put("ok", true).put("front", JSONObject().put("pid", frontPid).put("wm", JSONArray(frontNames)).put("title", "Calculator"))
                "windows" -> JSONObject().put("ok", true).put("windows", JSONArray().put(JSONObject().put("pid", 100).put("wm", JSONArray(listOf("org.gnome.Calculator")))))
                "snapshot" -> JSONObject().put("ok", true).put(
                    "snapshot",
                    JSONObject().put("title", "Calculator").put(
                        "nodes",
                        JSONArray()
                            .put(JSONObject().put("id", 1).put("role", "push button").put("label", "7").put("enabled", true).put("checked", JSONObject.NULL))
                            .put(JSONObject().put("id", 2).put("role", "text").put("label", "").put("editable", true).put("enabled", true).put("checked", JSONObject.NULL))
                            .put(JSONObject().put("id", 3).put("role", "password text").put("label", "hunter2").put("password", true).put("editable", true).put("enabled", true).put("checked", JSONObject.NULL)),
                    ),
                )
                else -> JSONObject().put("ok", true)
            }
        }
    }

    private fun screenCenter(model: AgentModel, backend: FakeBackend) = center(model) { enabled ->
        DesktopScreen(backend, enabled, apps = { listOf(calculator, terminal, bank) }, ownPid = 1L, start = { true }, programName = { null }, settleMs = 0)
    }

    @Test
    fun `desktop files are read as programs and windows are matched to them`() {
        val app = DesktopApps.parse(
            "org.gnome.Calculator",
            "[Desktop Entry]\nName=Calculator\nName[fr]=Calculatrice\nExec=env GDK_BACKEND=x11 /usr/bin/gnome-calculator %U\nType=Application\n[Desktop Action new]\nName=New\nExec=other\n",
        )!!
        assertEquals("Calculator", app.name)
        assertEquals(listOf("env", "GDK_BACKEND=x11", "/usr/bin/gnome-calculator"), app.exec)
        assertEquals("gnome-calculator", app.command)
        assertNull(DesktopApps.parse("x", "[Desktop Entry]\nName=X\nExec=x\nType=Application\nNoDisplay=true\n"))
        assertNull(DesktopApps.parse("x", "[Desktop Entry]\nName=X\nExec=x\nType=Application\nTerminal=true\n"))
        assertNull(DesktopApps.parse("x", "[Desktop Entry]\nName=X\nURL=https://example.org\nType=Link\n"))
        assertEquals(listOf("sh", "-c", "echo hi there"), DesktopApps.words("sh -c \"echo hi there\""))

        val firefox = DesktopApp("firefox_firefox", "Firefox", listOf("/snap/bin/firefox"), "firefox")
        val apps = listOf(app, firefox)
        assertEquals(app, DesktopApps.owner(apps, listOf("Org.gnome.Calculator", "gnome-calculator")))
        assertEquals(app, DesktopApps.owner(apps, listOf("", "", "gnome-calculator")))
        assertEquals(firefox, DesktopApps.owner(apps, listOf("firefox", "Navigator")))
        assertNull(DesktopApps.owner(apps, listOf("something-else")))
        assertNull(DesktopApps.owner(apps, listOf("", "")))
    }

    @Test
    fun `terminals, settings, banks and password programs are always blocked`() {
        for (name in listOf("org.gnome.Terminal", "org.gnome.Console", "org.kde.konsole", "gnome-control-center", "org.gnome.Settings", "org.gnome.Software", "bitwarden", "org.keepassxc.KeePassXC", "com.example.bank", "org.gnome.seahorse.Application", "gparted")) {
            assertTrue(name, DesktopComputerPolicy.blocked(name))
        }
        for (name in listOf("org.gnome.Calculator", "org.gnome.TextEditor", "firefox_firefox", "org.gnome.Nautilus", "libreoffice-writer", "org.gnome.Papers")) {
            assertFalse(name, DesktopComputerPolicy.blocked(name))
        }
    }

    @Test
    fun `the keys the agent may press`() {
        assertEquals(listOf("Return"), PressKeyTool.parse("Enter"))
        assertEquals(listOf("Control_L", "s"), PressKeyTool.parse("Ctrl + S"))
        assertEquals(listOf("Control_L", "Shift_L", "t"), PressKeyTool.parse("ctrl+shift+t"))
        assertEquals(listOf("Alt_L", "Left"), PressKeyTool.parse("alt+left"))
        for (bad in listOf("ctrl+alt+t", "ctrl+alt+delete", "alt+f2", "alt+f4", "alt+tab", "super+l", "super", "ctrl+", "nonsense", "ctrl+enter+enter+a+b")) {
            try {
                PressKeyTool.parse(bad)
                fail("$bad was accepted")
            } catch (_: McpArgException) {
            }
        }
    }

    @Test
    fun `computer use is off until switched on, then only allowed programs are operated and each click asks`() {
        val backend = FakeBackend()
        val model = FakeModel(
            call("read_screen", "{}"),
            call("tap", """{"id":1}"""),
            call("tap", """{"id":3}"""),
            call("type_text", """{"id":3,"text":"secret"}"""),
            "Pressed 7.",
        )
        val agent = screenCenter(model, backend)
        assertFalse(agent.state.value.tools.any { it.name == "read_screen" })
        assertTrue(backend.asked.isEmpty())

        agent.setComputerUse(true)
        waitFor("the programs to be listed") { agent.state.value.apps.size == 3 }
        waitFor("the tools") { agent.state.value.tools.any { it.name == "read_screen" } }
        assertTrue(agent.state.value.tools.map { it.name }.containsAll(DesktopComputerTools.NAMES))
        assertTrue(agent.state.value.apps.first { it.id == terminal.id }.blocked)
        assertTrue(agent.state.value.apps.first { it.id == bank.id }.blocked)
        agent.setAppAllowed(terminal.id, true)
        assertFalse("a blocked program cannot be allowed", agent.state.value.apps.first { it.id == terminal.id }.allowed)

        // Not on the list yet: reading its window is refused, and nothing of it reaches the model.
        val refusedModel = FakeModel(call("read_screen", "{}"), "Not allowed.")
        val refusedAgent = screenCenter(refusedModel, backend)
        refusedAgent.setComputerUse(true)
        waitFor("the tools") { refusedAgent.state.value.tools.any { it.name == "read_screen" } }
        refusedAgent.start("Press 7")
        refusedAgent.finish()
        assertTrue(refusedModel.seen[1].last().second.contains("not on the user's Computer use list"))
        assertFalse(backend.asked.any { it.getString("do") == "snapshot" })

        agent.setAppAllowed(calculator.id, true)
        agent.start("Press 7 in the calculator")
        waitFor("the click to wait for a yes") { agent.state.value.pending != null }
        val seen = model.seen[1].last().second
        assertTrue(seen.contains("[1] push button \"7\""))
        assertFalse("the text of a password field never reaches the model", seen.contains("hunter2"))
        assertTrue(seen.contains("password field"))
        assertFalse(backend.asked.any { it.getString("do") == "click" })
        agent.decide(ApprovalDecision.Approve)
        agent.finish()
        assertEquals(1, backend.asked.count { it.getString("do") == "click" })
        assertFalse("password fields are never clicked or filled", backend.asked.any { it.getString("do") == "text" })
        assertEquals("Completed", agent.state.value.outcome)
    }

    @Test
    fun `a trusted program is operated without asking, a window that is no longer in front is not touched`() {
        val backend = FakeBackend()
        val model = FakeModel(call("read_screen", "{}"), call("tap", """{"id":1}"""), call("press_key", """{"key":"Enter"}"""), "Done.")
        val agent = screenCenter(model, backend)
        agent.setComputerUse(true)
        waitFor("the programs to be listed") { agent.state.value.apps.size == 3 }
        agent.setAppAllowed(calculator.id, true)
        agent.setAppTrusted(calculator.id, true)
        waitFor("the choice to be saved") { db.settings.all()[AgentCenter.KEY_COMPUTER_TRUSTED] == calculator.id }
        agent.start("Press 7 then Enter")
        agent.finish()
        assertEquals(1, backend.asked.count { it.getString("do") == "click" })
        assertEquals(listOf("Return"), backend.asked.first { it.getString("do") == "keys" }.getJSONArray("keys").toList())

        // The bank's window comes to the front: the next click is refused, not sent there.
        backend.frontPid = 200
        backend.frontNames = listOf("mybank")
        backend.asked.clear()
        val next = FakeModel(call("tap", """{"id":1}"""), call("read_screen", "{}"), "Stopped.")
        val again = screenCenter(next, backend)
        waitFor("the saved choices") { again.state.value.apps.any { it.trusted } }
        again.start("Press 7")
        again.finish()
        assertFalse(backend.asked.any { it.getString("do") == "click" })
        assertTrue(next.seen[2].last().second.contains("always blocked"))
    }

    @Test
    fun `in Control an allowed program is operated without asking, and nothing starts before a program is allowed`() {
        val backend = FakeBackend()
        val model = FakeModel(call("read_screen", "{}"), call("tap", """{"id":1}"""), "Pressed 7.")
        val agent = screenCenter(model, backend)
        assertTrue(agent.controlProblem()!!.contains("Switch on"))
        agent.setComputerUse(true)
        waitFor("the programs to be listed") { agent.state.value.apps.size == 3 }
        assertTrue(agent.controlProblem()!!.contains("No program is allowed"))
        agent.setAppAllowed(calculator.id, true)
        assertNull(agent.controlProblem())

        agent.startControl("Press 7 in the calculator")
        agent.finish()
        assertEquals("Completed", agent.state.value.outcome)
        assertEquals(1, backend.asked.count { it.getString("do") == "click" })
        assertEquals("Pressed 7.", agent.state.value.answer)
        assertFalse("Control ends with the task", agent.state.value.control)
        // The same program in an ordinary task still asks: Control did not make it trusted for good.
        assertFalse(agent.state.value.apps.first { it.id == calculator.id }.trusted)
    }

    @Test
    fun `in Control moving the mouse stops Alal, and a change to a file still waits for a yes`() {
        val backend = FakeBackend()
        val model = FakeModel(call("read_screen", "{}"), call("tap", """{"id":1}"""), call("tap", """{"id":1}"""), call("tap", """{"id":1}"""), "Done.")
        val agent = screenCenter(model, backend)
        agent.setComputerUse(true)
        waitFor("the programs to be listed") { agent.state.value.apps.size == 3 }
        agent.setAppAllowed(calculator.id, true)
        // The person grabs the mouse during the first click; the click is slow enough for that to be seen.
        backend.onClick = {
            backend.pointer = listOf(700, 500)
            backend.onClick = {}
            Thread.sleep(1500)
        }
        agent.startControl("Press 7 three times")
        agent.finish()
        assertEquals("Stopped", agent.state.value.outcome)
        assertTrue(agent.state.value.notice!!.contains("moved the mouse"))
        assertTrue(backend.asked.count { it.getString("do") == "click" } < 3)

        val writer = FakeModel(call("write_file", """{"path":"Workspace/a.txt","content":"x"}"""), "Written.")
        val second = screenCenter(writer, backend)
        waitFor("the saved choices") { second.state.value.apps.any { it.allowed } }
        second.startControl("Write a file")
        waitFor("the write to wait for a yes") { second.state.value.pending != null }
        assertFalse(File(workspace, "a.txt").exists())
        second.decide(ApprovalDecision.Reject)
        second.finish()
        assertFalse(File(workspace, "a.txt").exists())
    }

    @Test
    fun `a Control command opens and reads in one step, clicks several named items in one step, and its prompt is short`() {
        val backend = FakeBackend()
        val model = FakeModel(
            call("open_app", """{"app":"Calculator"}"""),
            call("tap", """{"items":["7","7",1]}"""),
            call("tap", """{"items":["hunter2"]}"""),
            call("tap", """{"items":["7","nothing here"]}"""),
            "Pressed 7 three times.",
        )
        val agent = screenCenter(model, backend)
        agent.setComputerUse(true)
        waitFor("the programs to be listed") { agent.state.value.apps.size == 3 }
        agent.setAppAllowed(calculator.id, true)
        agent.startControl("Press 7 three times")
        agent.finish()
        val steps = agent.state.value.steps.filter { it.toolName != null }
        assertTrue("opening shows the window", steps[0].resultSnippet!!.contains("push button \"7\""))
        assertFalse(steps[0].resultSnippet!!.contains("hunter2"))
        assertTrue(steps[1].resultSnippet!!.startsWith("Clicked push button \"7\", push button \"7\", push button \"7\""))
        // A password field has no name to click it by, and a name that is not there clicks nothing at all.
        assertTrue(steps[2].resultSnippet!!.contains("nothing in the window is called"))
        assertTrue(steps[3].resultSnippet!!.contains("nothing in the window is called"))
        assertEquals(3, backend.asked.count { it.getString("do") == "click" })
        // Only what a command needs is offered, and the prompt starts the same way for every command.
        val system = model.seen.first().first().second
        assertTrue("tap" in system && "open_app" in system)
        assertFalse("run_code" in system || "spawn" in system || "remember" in system)
        assertTrue(system.endsWith("Task goal: Press 7 three times"))
    }

    @Test
    fun `when the computer cannot do it the reason is shown and no tool is offered`() {
        val backend = FakeBackend().apply { why = "Using other apps works in an X11 session for now." }
        val agent = screenCenter(FakeModel(), backend)
        agent.setComputerUse(true)
        waitFor("the reason") { agent.state.value.computerWhy != null }
        waitFor("the reason among the missing tools") { agent.state.value.missing.any { it.why.contains("X11") } }
        assertFalse(agent.state.value.tools.any { it.name == "read_screen" })
    }
}
