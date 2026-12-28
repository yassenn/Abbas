package ai.alal.app.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ComputerUseTest {
    private val own = "ai.alal.app"

    private class FakeScreen : ScreenController {
        override var ready = true
        var front: String? = "com.notes"
        var screens = HashMap<String, List<ScreenNode>>()
        var snap: ScreenSnapshot? = null
        val actions = ArrayList<String>()
        val apps = listOf(
            InstalledApp("com.notes", "Notes"), InstalledApp("com.calc", "Calculator"), InstalledApp("com.mybank.mobile", "My Bank"),
            InstalledApp("com.chat", "Chat"), InstalledApp("com.chat.lite", "Chat Lite")
        )
        override fun label(pkg: String) = apps.firstOrNull { it.pkg == pkg }?.label ?: pkg
        override fun installed() = apps
        override suspend fun foregroundApp() = front
        override suspend fun snapshot(): ScreenSnapshot? = front?.let { ScreenSnapshot(it, screens[it].orEmpty()) }.also { snap = it }
        override fun last() = snap
        override suspend fun launch(pkg: String): Boolean { actions += "launch $pkg"; front = pkg; return true }
        /** The item is no longer the one that was read (a recycled list row): the controller refuses. */
        var changed = false
        override suspend fun tap(id: Int): Boolean { if (changed) return false; actions += "tap $id"; return true }
        override suspend fun setText(id: Int, text: String): Boolean { if (changed) return false; actions += "type $id $text"; return true }
        override suspend fun scroll(down: Boolean, id: Int?): Boolean { actions += "scroll $down $id"; return true }
        override suspend fun back(): Boolean { actions += "back"; return true }
        override suspend fun home(): Boolean { actions += "home"; return true }
    }

    private class FakeGate(override var allowed: Set<String> = setOf("com.notes"), override var trusted: Set<String> = emptySet()) : ComputerUseGate {
        var refuse: String? = null
        var begun = 0
        override fun begin(): String? { begun++; return refuse }
    }

    private val screen = FakeScreen().apply {
        screens["com.notes"] = listOf(
            ScreenNode(1, "button", "Save"), ScreenNode(2, "input", "Title", editable = true),
            ScreenNode(3, "input", "", editable = true, password = true), ScreenNode(4, "list", "", scrollable = true),
            ScreenNode(5, "toggle", "Pin", checked = false)
        )
    }
    private val gate = FakeGate()
    private val tools = ComputerTools.all(screen, gate, own).associateBy { it.name }
    private fun args(vararg kv: Pair<String, Any>) = JSONObject().apply { kv.forEach { put(it.first, it.second) } }
    private fun call(name: String, vararg kv: Pair<String, Any>) = runBlocking { tools.getValue(name).call(args(*kv)) }
    private fun refusedInPreview(name: String, vararg kv: Pair<String, Any>): String = runBlocking {
        try { tools.getValue(name).preview(args(*kv)); fail("expected a refusal"); "" } catch (e: McpArgException) { e.message.orEmpty() }
    }

    @Test fun aChangedItemIsNotActedOnAndTheAgentIsToldToReadAgain() {
        call("read_screen")
        screen.changed = true
        for (reply in listOf(call("tap", "id" to 1), call("type_text", "id" to 2, "text" to "hello"))) {
            assertTrue(reply, reply.startsWith("error:") && reply.contains("read_screen again"))
        }
        assertTrue(screen.actions.none { it.startsWith("tap") || it.startsWith("type") })
    }

    @Test fun blocksBankingPaymentPasswordAndSystemApps() {
        for (pkg in listOf(
            "com.chase.sig.android", "com.paypal.android.p2pmobile", "com.google.android.apps.authenticator2", "com.android.settings",
            "com.android.vending", "de.somebank.app", "org.example.wallet", "com.vendor.pay", "com.acme.payfast", "com.x.otp", "com.google.android.permissioncontroller"
        )) assertTrue(pkg, ComputerUsePolicy.blocked(pkg))
        for (pkg in listOf("com.whatsapp", "com.google.android.calculator", "org.videolan.vlc", "com.android.chrome", "com.display.player")) {
            assertFalse(pkg, ComputerUsePolicy.blocked(pkg))
        }
        // Ticking a blocked app changes nothing, and Alal never operates itself.
        assertTrue(ComputerUsePolicy.refusal("com.mybank.mobile", own, setOf("com.mybank.mobile"), "My Bank")!!.contains("always blocked"))
        assertTrue(ComputerUsePolicy.refusal(own, own, setOf(own), "Alal")!!.contains("cannot operate itself"))
        assertNull(ComputerUsePolicy.refusal("com.notes", own, setOf("com.notes"), "Notes"))
    }

    @Test fun readsOnlyAllowedAppsAndNeverShowsPasswords() {
        val text = call("read_screen")
        assertTrue(text, text.startsWith("Screen of Notes."))
        assertTrue(text.contains("[1] button \"Save\"") && text.contains("[5] toggle \"Pin\" (off)"))
        assertTrue(text.contains("[3] password field (never read or filled)"))
        assertEquals(ToolRisk.READ, tools.getValue("read_screen").risk)

        screen.front = "com.calc" // installed but not allowed
        assertTrue(call("read_screen").startsWith("error: Calculator is not on the user's Computer use list"))
        screen.front = "com.mybank.mobile"
        gate.allowed = gate.allowed + "com.mybank.mobile"
        assertTrue(call("read_screen").contains("always blocked"))
        // Back in Alal (e.g. to approve): the app being operated is brought back and read.
        screen.front = own
        assertTrue(call("read_screen").startsWith("Screen of Notes."))
        assertEquals("launch com.notes", screen.actions.last())
    }

    @Test fun actionsNeedApprovalUnlessTheAppIsTrusted() = runBlocking {
        call("read_screen")
        val tap = tools.getValue("tap")
        assertEquals(ToolRisk.WRITE, tap.risk)
        assertTrue(tap.requiresApproval)
        assertFalse(tap.preApprovedFor(args("id" to 1)))
        assertEquals("Tap button \"Save\" in Notes", tap.preview(args("id" to 1)))
        assertEquals("Type into input \"Title\" in Notes:\n  hi", tools.getValue("type_text").preview(args("id" to 2, "text" to "hi")))
        assertEquals("Scroll down in Notes", tools.getValue("scroll").preview(args("direction" to "down")))
        assertEquals("Press Back in Notes", tools.getValue("press_button").preview(args("button" to "back")))

        gate.trusted = setOf("com.notes")
        for (t in listOf("tap", "type_text", "scroll")) assertTrue(t, tools.getValue(t).preApprovedFor(args("id" to 1)))
        assertTrue(tools.getValue("press_button").preApprovedFor(args("button" to "back")))
        // Trust does not outlive the allow list.
        gate.allowed = emptySet()
        assertFalse(tap.preApprovedFor(args("id" to 1)))
        gate.allowed = setOf("com.notes")
        gate.trusted = emptySet()
        // Home only leaves an app.
        assertTrue(tools.getValue("press_button").preApprovedFor(args("button" to "home")))

        assertTrue(call("tap", "id" to 1).startsWith("Tapped button \"Save\""))
        assertTrue(call("type_text", "id" to 2, "text" to "hi").startsWith("Entered"))
        assertTrue(call("scroll", "direction" to "up", "id" to 4).startsWith("Scrolled up"))
        assertTrue(call("press_button", "button" to "back").startsWith("Pressed Back"))
        assertEquals(listOf("tap 1", "type 2 hi", "scroll false 4", "back"), screen.actions)
    }

    @Test fun neverActsInPasswordFieldsOrOnStaleScreens() {
        assertTrue(call("tap", "id" to 1).contains("call read_screen first"))
        call("read_screen")
        assertTrue(refusedInPreview("tap", "id" to 3).contains("password field"))
        assertTrue(refusedInPreview("type_text", "id" to 3, "text" to "secret").contains("password field"))
        assertTrue(call("type_text", "id" to 3, "text" to "secret").startsWith("error:"))
        assertTrue(call("type_text", "id" to 1, "text" to "x").contains("not a text input"))
        assertTrue(call("tap", "id" to 99).contains("no item 99"))
        assertTrue(call("scroll", "direction" to "down", "id" to 1).contains("cannot be scrolled"))
        assertTrue(call("scroll", "direction" to "sideways").contains("down or up"))
        assertTrue(call("type_text", "id" to 2, "text" to "x".repeat(501)).contains("too long"))
        assertTrue(screen.actions.isEmpty())

        // The app was un-allowed after the screen was read: nothing more happens there.
        gate.allowed = emptySet()
        assertTrue(call("tap", "id" to 1).contains("not on the user's Computer use list"))
        assertTrue(call("press_button", "button" to "back").startsWith("error:"))
        assertTrue(screen.actions.isEmpty())
    }

    @Test fun opensOnlyAllowedApps() = runBlocking {
        val open = tools.getValue("open_app")
        assertEquals("Open Notes", open.preview(args("app" to "notes")))
        assertTrue(call("open_app", "app" to "Notes").startsWith("Opened Notes"))
        assertTrue(call("open_app", "app" to "Calculator").contains("not on the user's Computer use list"))
        assertTrue(call("open_app", "app" to "My Bank").contains("always blocked"))
        assertTrue(call("open_app", "app" to "Nope").contains("Allowed apps: Notes"))
        // "Chat" is an exact name; "Cha" is ambiguous.
        gate.allowed = gate.allowed + "com.chat"
        assertTrue(call("open_app", "app" to "chat").startsWith("Opened Chat."))
        assertTrue(call("open_app", "app" to "Cha").contains("no app named"))
        assertFalse(open.preApprovedFor(args("app" to "Notes")))
        gate.trusted = setOf("com.notes")
        assertTrue(open.preApprovedFor(args("app" to "Notes")))
        assertFalse(open.preApprovedFor(args("app" to "My Bank")))
    }

    @Test fun stopsWhenTheSessionOrServiceIsOff() {
        call("read_screen")
        gate.refuse = "the user stopped computer use for this task."
        for ((name, a) in listOf("read_screen" to args(), "tap" to args("id" to 1), "open_app" to args("app" to "Notes"), "press_button" to args("button" to "home"))) {
            val r = runBlocking { tools.getValue(name).call(a) }
            assertTrue("$name -> $r", r.startsWith("error: the user stopped computer use"))
        }
        gate.refuse = null
        screen.ready = false
        assertTrue(call("tap", "id" to 1).startsWith("error: Computer use is off"))
        assertTrue(screen.actions.isEmpty())
    }

    @Test fun toolsFitTheManifestAndStayOutOfUnattendedRuns() {
        assertEquals(ComputerTools.NAMES, tools.keys)
        for (t in tools.values) assertTrue(t.name, t.description.length <= 160)
        // The runtime asks for every action tool by default.
        for (t in tools.values.filter { it.name != "read_screen" }) assertTrue(t.requiresApproval && !t.preApproved)
        val big = ScreenSnapshot("com.notes", (1..300).map { ScreenNode(it, "text", "row $it ".repeat(20)) })
        val text = ScreenText.render(big, "Notes")
        assertTrue(text.length <= ScreenText.MAX_CHARS + 60 && text.endsWith("(more is on screen; scroll to see it)"))
    }
}
