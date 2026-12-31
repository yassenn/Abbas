package ai.alal.desktop.computer

import ai.alal.app.mcp.ComputerTool
import ai.alal.app.mcp.ComputerTools
import ai.alal.app.mcp.ComputerUseGate
import ai.alal.app.mcp.InstalledApp
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.ScreenController
import ai.alal.app.mcp.ScreenNode
import ai.alal.app.mcp.ScreenSnapshot
import ai.alal.app.mcp.ScreenText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The window in front, as the helper reports it. */
data class FrontWindow(val pid: Long, val names: List<String>, val title: String)

/**
 * Other programs' windows as the agent can reach them on a computer: the desktop version of
 * the phone's accessibility service. It reads the window in front as a numbered list and
 * acts on an item by its number. No screenshot is taken and nothing read is kept or logged.
 */
class DesktopScreen(
    private val backend: ScreenBackend,
    private val enabled: () -> Boolean,
    private val apps: () -> List<DesktopApp> = { DesktopApps.scan() },
    private val ownPid: Long = ProcessHandle.current().pid(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Starts a program. Replaced in tests. */
    private val start: (DesktopApp) -> Boolean = ::launchProcess,
    private val programName: (Long) -> String? = ::nameOfProcess,
    private val settleMs: Long = 350,
) : ScreenController {
    @Volatile private var installed: List<DesktopApp>? = null
    @Volatile private var lastSnapshot: ScreenSnapshot? = null
    @Volatile private var lastWindow: FrontWindow? = null

    /** Why computer use cannot work on this computer, or null. Starts the helper the first time. */
    fun unavailable(): String? = backend.unavailable()

    fun programs(): List<DesktopApp> = installed ?: apps().also { installed = it }

    /** Reads the menu again: a program may have been installed since. */
    fun refreshPrograms() {
        installed = null
    }

    fun close() {
        lastSnapshot = null
        lastWindow = null
        backend.close()
    }

    override val ready: Boolean get() = enabled() && backend.unavailable() == null

    override fun label(pkg: String): String = when {
        pkg == OWN -> "Alal"
        else -> programs().firstOrNull { it.id == pkg }?.name ?: pkg.removePrefix(UNLISTED).ifBlank { "this program" }
    }

    override fun installed(): List<InstalledApp> = programs().map { InstalledApp(it.id, it.name) }

    private fun ask(what: String, fill: JSONObject.() -> Unit = {}): JSONObject? = backend.ask(JSONObject().put("do", what).apply(fill))?.takeIf { it.optBoolean("ok") }

    private fun front(): FrontWindow? {
        val f = ask("front")?.optJSONObject("front") ?: return null
        val names = f.optJSONArray("wm") ?: JSONArray()
        return FrontWindow(f.optLong("pid"), (0 until names.length()).map { names.optString(it) }, f.optString("title"))
    }

    private fun idOf(pid: Long, names: List<String>): String {
        if (pid == ownPid) return OWN
        val all = names + listOfNotNull(programName(pid))
        return DesktopApps.owner(programs(), all)?.id ?: (UNLISTED + (all.firstOrNull { it.isNotBlank() } ?: "unknown").lowercase())
    }

    override suspend fun foregroundApp(): String? = withContext(io) { front()?.let { idOf(it.pid, it.names) } }

    override suspend fun snapshot(): ScreenSnapshot? = withContext(io) {
        val window = front() ?: return@withContext null
        // A program that has just opened takes a moment to tell the accessibility service about its window.
        var read: JSONObject? = null
        for (attempt in 0 until READ_TRIES) {
            read = ask("snapshot") { put("pid", window.pid); put("title", window.title) }?.optJSONObject("snapshot")
            if (read != null && (read.optJSONArray("nodes")?.length() ?: 0) > 0) break
            if (attempt < READ_TRIES - 1) delay(READ_WAIT_MS)
        }
        if (read == null) return@withContext null
        val list = read.optJSONArray("nodes") ?: JSONArray()
        val nodes = (0 until list.length()).mapNotNull { i ->
            val n = list.optJSONObject(i) ?: return@mapNotNull null
            val password = n.optBoolean("password")
            ScreenNode(
                id = n.optInt("id"),
                role = (if (n.optBoolean("enabled", true)) "" else "disabled ") + n.optString("role", "item"),
                label = if (password) "" else n.optString("label"),
                editable = n.optBoolean("editable"), password = password, scrollable = n.optBoolean("scrollable"),
                checked = if (n.isNull("checked")) null else n.optBoolean("checked"),
            )
        }
        ScreenSnapshot(idOf(window.pid, window.names), nodes).also {
            lastSnapshot = it
            lastWindow = window
        }
    }

    override fun last(): ScreenSnapshot? = lastSnapshot

    /** Brings the program to the front, starting it when it has no window. True once it is in front. */
    override suspend fun launch(pkg: String): Boolean = withContext(io) {
        val app = programs().firstOrNull { it.id == pkg } ?: return@withContext false
        if (foregroundApp() == pkg) return@withContext true
        var started = false
        if (!raise(app)) {
            if (!start(app)) return@withContext false
            started = true
        }
        val deadline = System.nanoTime() + (if (started) START_WAIT_MS else RAISE_WAIT_MS) * 1_000_000
        var tries = 0
        while (System.nanoTime() < deadline) {
            delay(POLL_MS)
            if (foregroundApp() == pkg) {
                delay(settleMs)
                return@withContext true
            }
            // A new window may open behind Alal: ask for it to come forward.
            if (++tries % 4 == 0) raise(app)
        }
        false
    }

    private fun raise(app: DesktopApp): Boolean {
        val windows = ask("windows")?.optJSONArray("windows") ?: return false
        for (i in 0 until windows.length()) {
            val w = windows.optJSONObject(i) ?: continue
            val names = w.optJSONArray("wm") ?: JSONArray()
            val pid = w.optLong("pid")
            if (pid != ownPid && idOf(pid, (0 until names.length()).map { names.optString(it) }) == app.id) {
                return ask("activate") { put("pid", pid) } != null
            }
        }
        return false
    }

    private suspend fun act(what: String, fill: JSONObject.() -> Unit): Boolean = withContext(io) {
        val window = lastWindow ?: return@withContext false
        val done = ask(what) { put("pid", window.pid); put("title", window.title); fill() } != null
        if (done) delay(settleMs)
        // A click or a scroll of Alal's own may have moved the pointer: that is not the person taking over.
        expectedPointer = readPointer()
        done
    }

    /** Where the pointer was after Alal's last action, or when [watchPointer] was last called. */
    @Volatile private var expectedPointer: Pair<Int, Int>? = null

    private fun readPointer(): Pair<Int, Int>? = ask("pointer")?.optJSONArray("at")?.let { it.optInt(0) to it.optInt(1) }

    /** Takes where the pointer is now as the place it is expected to stay. */
    suspend fun watchPointer() = withContext(io) { expectedPointer = readPointer() }

    /** True when the pointer is no longer where Alal left it: the person has taken the mouse. */
    suspend fun pointerMoved(): Boolean = withContext(io) {
        val before = expectedPointer ?: return@withContext false
        val now = readPointer() ?: return@withContext false
        kotlin.math.abs(now.first - before.first) > POINTER_SLACK || kotlin.math.abs(now.second - before.second) > POINTER_SLACK
    }

    override suspend fun tap(id: Int): Boolean = act("click") { put("id", id) }
    override suspend fun setText(id: Int, text: String): Boolean = act("text") { put("id", id); put("text", text) }
    override suspend fun scroll(down: Boolean, id: Int?): Boolean = act("scroll") { put("down", down); if (id != null) put("id", id) }
    override suspend fun back(): Boolean = keys(listOf("Escape"))

    /** A computer has no Home button; the agent leaves a program by opening another. */
    override suspend fun home(): Boolean = false

    /** Presses the last of [names] (X11 key names) with the ones before it held down. */
    suspend fun keys(names: List<String>): Boolean = act("keys") { put("keys", JSONArray(names)) }

    companion object {
        /** Alal's own window. The agent never operates it. */
        const val OWN = "ai.alal.desktop"

        /** Prefix of the name given to a window of a program the menu does not list. It can never be allowed. */
        const val UNLISTED = "window:"
        private const val START_WAIT_MS = 12_000L
        private const val RAISE_WAIT_MS = 4_000L
        private const val POLL_MS = 250L
        private const val POINTER_SLACK = 24
        private const val READ_TRIES = 6
        private const val READ_WAIT_MS = 400L

        fun launchProcess(app: DesktopApp): Boolean = try {
            val launcher = File("/usr/bin/gtk-launch")
            val command = if (launcher.canExecute()) listOf(launcher.path, app.id) else app.exec
            ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            true
        } catch (_: Exception) {
            false
        }

        fun nameOfProcess(pid: Long): String? = try {
            File("/proc/$pid/exe").toPath().toRealPath().fileName?.toString()
        } catch (_: Exception) {
            null
        }
    }
}

/** The person's choices for computer use, as the shared tools ask for them. */
class DesktopComputerGate(
    private val enabled: () -> Boolean,
    private val allowedIds: () -> Set<String>,
    private val trustedIds: () -> Set<String>,
    private val why: () -> String?,
) : ComputerUseGate {
    override val allowed: Set<String> get() = allowedIds().filterNot { DesktopComputerPolicy.blocked(it) }.toSet()
    override val trusted: Set<String> get() = trustedIds().filterNot { DesktopComputerPolicy.blocked(it) }.toSet()
    override fun begin(): String? = when {
        !enabled() -> "Computer use is off. The user can switch it on in ${DesktopComputerTools.HINT}."
        else -> why()
    }
}

/**
 * Presses a key or a shortcut in the program being operated: Enter to confirm, Tab to move on,
 * Ctrl+S to save. A computer is used with its keyboard as much as with its mouse.
 */
class PressKeyTool(private val screen: DesktopScreen, gate: ComputerUseGate) : ComputerTool(screen, gate, DesktopScreen.OWN) {
    override val name = NAME
    override val description =
        "Press a key or shortcut in the app in front, e.g. Enter, Tab, Escape, Down, PageDown, Backspace, ctrl+s, ctrl+l, alt+Left. Call read_screen first."
    override val inputSchema: JSONObject = schema(listOf("key"), "key" to prop("string", "A key name, or modifiers and a key joined by +, e.g. Enter or ctrl+shift+t."))

    private fun plan(args: JSONObject): Pair<ScreenSnapshot, List<String>> {
        val snap = target()
        val raw = (args.opt("key") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: throw McpArgException("'key' is required")
        return snap to parse(raw)
    }

    override suspend fun preApprovedFor(args: JSONObject): Boolean = trustedTarget()
    override suspend fun preview(args: JSONObject): String = plan(args).let { (s, _) -> "Press ${(args.opt("key") as String).trim()} in ${controller.label(s.app)}" }

    override suspend fun run(args: JSONObject): String {
        val (snap, names) = plan(args)
        return act(snap.app, "Pressed the key. Call read_screen to see the result.") { screen.keys(names) }
    }

    companion object {
        const val NAME = "press_key"
        private val MODIFIERS = mapOf("ctrl" to "Control_L", "control" to "Control_L", "shift" to "Shift_L", "alt" to "Alt_L")
        private val KEYS = mapOf(
            "enter" to "Return", "return" to "Return", "tab" to "Tab", "escape" to "Escape", "esc" to "Escape", "backspace" to "BackSpace",
            "delete" to "Delete", "del" to "Delete", "space" to "space", "up" to "Up", "down" to "Down", "left" to "Left", "right" to "Right",
            "pageup" to "Page_Up", "pagedown" to "Page_Down", "home" to "Home", "end" to "End", "plus" to "plus", "minus" to "minus",
        ) + (1..12).associate { "f$it" to "F$it" }

        /** The X11 names of the keys, modifiers first. Throws for what the agent may not press. */
        fun parse(raw: String): List<String> {
            val parts = raw.lowercase().replace(" ", "").split('+').filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 4) throw McpArgException("'key' is one key, or modifiers and a key joined by +")
            val mods = parts.dropLast(1).map { MODIFIERS[it] ?: throw McpArgException("'$it' is not a modifier the agent can hold; use ctrl, shift or alt") }.distinct()
            val last = parts.last()
            val key = KEYS[last] ?: last.takeIf { it.length == 1 && (it[0] in 'a'..'z' || it[0] in '0'..'9') }
                ?: throw McpArgException("'$last' is not a key the agent can press")
            // Shortcuts that belong to the desktop, not to the program in front: they open terminals, switch sessions or end programs.
            if ("Control_L" in mods && "Alt_L" in mods) throw McpArgException("ctrl+alt shortcuts belong to the system and are never pressed")
            if ("Alt_L" in mods && key.startsWith("F")) throw McpArgException("alt with a function key belongs to the system and is never pressed")
            if ("Alt_L" in mods && key in setOf("Tab", "Escape", "space")) throw McpArgException("that shortcut switches windows; use open_app instead")
            return mods + key
        }
    }
}

/** The computer use tools on the desktop: the phone's, worded for a computer, plus the keyboard. */
object DesktopComputerTools {
    const val HINT = "Agent > Tools > Permissions"

    private class Reworded(private val tool: McpTool, override val description: String) : McpTool by tool

    private val WORDING = mapOf(
        "open_app" to "Open a program the user allowed for computer use, by its name, or bring its window to the front. Then call read_screen.",
        "tap" to "Click an item in the window in front by its number from the last read_screen.",
        "read_screen" to "Read the window in front as a numbered list of items (buttons, inputs, text). Works only in programs the user allowed. Call it before tap, type_text, scroll or press_key.",
    )

    fun all(screen: DesktopScreen, gate: ComputerUseGate): List<McpTool> {
        val shared = ComputerTools.all(screen, gate, DesktopScreen.OWN)
        val read = shared.first { it.name == "read_screen" }
        return shared
            // press_button is the phone's Back and Home buttons; press_key takes its place.
            .filterNot { it.name == "press_button" }
            .map { tool ->
                when (tool.name) {
                    "open_app" -> OpenAndRead(tool, read)
                    "tap" -> ClickSeveral(tool, read, screen)
                    else -> WORDING[tool.name]?.let { Reworded(tool, it) } ?: tool
                }
            } + PressKeyTool(screen, gate)
    }

    /**
     * Opening a program is always followed by reading its window, so the two are one step:
     * every step is a whole reply from the model, and that is where the time goes.
     */
    private class OpenAndRead(private val open: McpTool, private val read: McpTool) : McpTool by open {
        override val description =
            "Open a program the user allowed for computer use, by its name, or bring its window to the front. The result is the window as a numbered list of items, so read_screen is not needed after it."

        override suspend fun call(args: JSONObject): String {
            val opened = open.call(args)
            if (opened.startsWith("error")) return opened
            val window = read.call(JSONObject())
            return opened.substringBefore(" Call read_screen") + "\n" + window
        }
    }

    /**
     * Clicks one item, or several in order, and says what changed in the window. Each item
     * goes through the shared tap tool, so every check it makes is made for every click.
     */
    private class ClickSeveral(private val tap: McpTool, private val read: McpTool, private val screen: DesktopScreen) : McpTool by tap {
        override val description =
            "Click items in the window in front, in order, in ONE call. Name each item by the text in quotes in the last listing, or by its number, e.g. items [\"9\", \"+\", \"6\", \"=\"]. The result says what changed in the window."
        override val inputSchema: JSONObject = JSONObject().put("type", "object").put(
            "properties",
            JSONObject().put("items", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "Names or numbers of the items to click, in order (max $MAX_CLICKS).")),
        ).put("required", JSONArray().put("items"))

        /** A number is an item's number; anything else is the name of something that can be pressed. */
        private fun ids(args: JSONObject): List<Int> {
            val many = args.optJSONArray("items") ?: args.optJSONArray("ids")
            val asked = when {
                many != null -> (0 until many.length()).map { many.opt(it) }
                args.has("id") -> listOf(args.opt("id"))
                else -> throw McpArgException("'items' is required")
            }
            if (asked.isEmpty()) throw McpArgException("'items' is empty")
            if (asked.size > MAX_CLICKS) throw McpArgException("too many items (max $MAX_CLICKS in one call)")
            val listed = screen.last()?.nodes.orEmpty()
            return asked.map { item ->
                if (item is Number) return@map item.toInt()
                val name = (item as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: throw McpArgException("'items' must be names or numbers")
                val named = listed.filter { !it.password && it.label.trim().equals(name, ignoreCase = true) }
                // A name wins over a number: "9" is the button that says 9, not the ninth item.
                (named.firstOrNull { "button" in it.role } ?: named.firstOrNull())?.id
                    ?: name.toIntOrNull()
                    ?: throw McpArgException("nothing in the window is called \"${name.take(40)}\". Use the names in quotes from the listing, or call read_screen.")
            }
        }

        private fun one(id: Int) = JSONObject().put("id", id)

        override suspend fun preApprovedFor(args: JSONObject): Boolean = try {
            ids(args).all { tap.preApprovedFor(one(it)) }
        } catch (e: McpArgException) {
            false
        }

        override suspend fun preview(args: JSONObject): String? = ids(args).mapNotNull { tap.preview(one(it)) }.joinToString("\n")

        override suspend fun call(args: JSONObject): String {
            val ids = try {
                ids(args)
            } catch (e: McpArgException) {
                return "error: " + e.message
            }
            val before = screen.last()?.let { lines(it.asText("")) }
            val done = ArrayList<String>()
            for (id in ids) {
                val result = tap.call(one(id))
                if (result.startsWith("error")) return (if (done.isEmpty()) "" else "Clicked ${done.joinToString(", ")}. Then: ") + result
                done += result.substringAfter("Tapped ").substringBefore(". Call read_screen")
            }
            val after = read.call(JSONObject())
            val clicked = "Clicked ${done.joinToString(", ")}."
            if (after.startsWith("error")) return "$clicked Call read_screen to see the result."
            val now = lines(after)
            if (before != null) {
                // The same items in the same places: only what reads differently is worth the model's time.
                if (before.size == now.size) {
                    val changed = now.filterIndexed { i, line -> line != before[i] }
                    return when {
                        changed.isEmpty() -> "$clicked Nothing in the window reads differently."
                        changed.size <= MAX_CHANGED -> "$clicked The item numbers are the same. These now read:\n" + changed.joinToString("\n")
                        else -> "$clicked The window now:\n$after"
                    }
                }
                // Items came or went, so the numbers moved: what is new is named, and the rest is as it was.
                val had = before.groupingBy(::unnumbered).eachCount().toMutableMap()
                val fresh = now.filter { line ->
                    val key = unnumbered(line)
                    val left = had[key] ?: 0
                    if (left > 0) { had[key] = left - 1; false } else true
                }
                if (fresh.size <= MAX_CHANGED) {
                    return "$clicked The window changed and its item numbers moved (names still work). " +
                        (if (fresh.isEmpty()) "Nothing new is shown." else "New in it:\n" + fresh.joinToString("\n"))
                }
            }
            return "$clicked The window changed. It is now:\n$after"
        }

        private fun unnumbered(line: String) = line.substringAfter("] ")

        private fun lines(listing: String) = listing.lines().drop(1)
    }

    private const val MAX_CLICKS = 12
    private const val MAX_CHANGED = 12

    val NAMES: Set<String> = ComputerTools.NAMES - "press_button" + PressKeyTool.NAME
}

/** Used when the screen text needs an example for a test or a check. */
internal fun ScreenSnapshot.asText(label: String): String = ScreenText.render(this, label)
