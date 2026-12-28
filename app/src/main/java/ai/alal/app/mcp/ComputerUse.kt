package ai.alal.app.mcp

import org.json.JSONArray
import org.json.JSONObject

/** One thing on the screen the agent can refer to by [id]. */
data class ScreenNode(
    val id: Int,
    val role: String,
    val label: String,
    val editable: Boolean = false,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null
)

/** What one app showed at one moment. Held in memory only. */
data class ScreenSnapshot(val app: String, val nodes: List<ScreenNode>)

data class InstalledApp(val pkg: String, val label: String)

/**
 * Whether an item on the live screen is still the one the agent was shown, and the user
 * approved. Lists reuse their rows, so the same place can hold another item a moment later.
 */
object ScreenIdentity {
    /** [seen] is the item from the last read_screen, [now] the same place read again just before acting. */
    fun same(seen: ScreenNode, now: ScreenNode): Boolean =
        seen.role == now.role && seen.label == now.label && seen.editable == now.editable && seen.password == now.password
}

/**
 * The phone's screen as the agent can reach it, through the accessibility service the user
 * switched on. No screenshots are taken; nothing read here is logged or sent anywhere.
 */
interface ScreenController {
    /** False until the user enables the accessibility service. */
    val ready: Boolean
    fun label(pkg: String): String
    fun installed(): List<InstalledApp>
    suspend fun foregroundApp(): String?
    /** Reads the app in front and remembers it as the snapshot later actions refer to. */
    suspend fun snapshot(): ScreenSnapshot?
    fun last(): ScreenSnapshot?
    /** Opens the app, or brings it back to the front. */
    suspend fun launch(pkg: String): Boolean
    suspend fun tap(id: Int): Boolean
    suspend fun setText(id: Int, text: String): Boolean
    suspend fun scroll(down: Boolean, id: Int?): Boolean
    suspend fun back(): Boolean
    suspend fun home(): Boolean
}

/** The user's choices and the live session, as the tools see them. */
interface ComputerUseGate {
    /** Apps the user allowed the agent to operate. Empty by default. */
    val allowed: Set<String>
    /** Allowed apps where actions run without asking. */
    val trusted: Set<String>
    /** Starts (or continues) the visible session. Returns why it cannot, or null when it can. */
    fun begin(): String?
}

/** Which apps the agent may never operate, whatever the user ticks. */
object ComputerUsePolicy {
    const val SETTINGS_HINT = "Agent Tasks > More > Computer use"

    /** Banking, payment, crypto, authenticator and password apps, and the parts of the system that grant power. */
    val HARD_BLOCKED: Set<String> = setOf(
        // System surfaces that install apps, grant permissions or change security settings.
        "com.android.settings", "com.android.systemui", "com.android.permissioncontroller",
        "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.android.vending", "com.google.android.gms", "com.samsung.android.settings", "com.miui.securitycenter",
        // Authenticators and password managers.
        "com.google.android.apps.authenticator2", "com.authy.authy", "com.azure.authenticator", "com.beemdevelopment.aegis",
        "org.fedorahosted.freeotp", "com.duosecurity.duomobile", "com.x8bit.bitwarden", "com.onepassword.android",
        "com.agilebits.onepassword", "com.lastpass.lpandroid", "com.dashlane", "proton.android.pass",
        "com.kunzisoft.keepass.free", "com.kunzisoft.keepass.libre", "keepass2android.keepass2android",
        // Payments and wallets.
        "com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user", "com.samsung.android.spay",
        "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.zellepay.zelle", "com.revolut.revolut",
        "com.transferwise.android", "com.phonepe.app", "net.one97.paytm", "com.klarna.android", "com.westernunion.android.mtapp",
        "com.coinbase.android", "com.binance.dev", "io.metamask", "com.wallet.crypto.trustapp", "com.kraken.invest.app",
        // Banks and brokers.
        "com.chase.sig.android", "com.wf.wellsfargomobile", "com.infonow.bofa", "com.citi.citimobile", "com.usaa.mobile.android.usaa",
        "com.konylabs.capitalone", "com.barclays.android.barclaysmobilebanking", "uk.co.hsbc.hsbcukmobilebanking",
        "com.monzo.android", "com.starlingbank.android", "de.number26.android", "com.schwab.mobile", "com.fidelity.android",
        "com.robinhood.android", "com.americanexpress.android.acctsvcs.us", "com.discoverfinancial.mobile"
    )

    private val WORDS = listOf(
        "bank", "wallet", "authenticator", "keepass", "password", "paypal", "payment", "crypto", "coinbase", "binance", "finance", "broker"
    )
    private val SEGMENTS = setOf("otp", "totp", "2fa", "pay", "upi", "vault")

    /** Also blocks by the look of the package name, so a bank that is not on the list is still caught. */
    fun blocked(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p in HARD_BLOCKED) return true
        if (WORDS.any { it in p }) return true
        return p.split('.').any { s -> s in SEGMENTS || (s.length > 3 && (s.startsWith("pay") || s.endsWith("pay"))) }
    }

    /** Why the agent may not operate [pkg], or null when it may. */
    fun refusal(pkg: String, ownPkg: String, allowed: Set<String>, label: String): String? = when {
        pkg == ownPkg -> "Alal cannot operate itself. Open the app you need with open_app."
        blocked(pkg) -> "$label is a banking, payment, password or system app. Those are always blocked."
        pkg !in allowed -> "$label is not on the user's Computer use list. They can allow it in $SETTINGS_HINT."
        else -> null
    }
}

/** Text form of a snapshot for the model. */
object ScreenText {
    const val MAX_NODES = 80
    const val MAX_LABEL = 80
    const val MAX_CHARS = 2_600

    fun describe(node: ScreenNode): String = buildString {
        append(if (node.password) "password field" else node.role)
        if (!node.password && node.label.isNotBlank()) append(" \"").append(node.label.replace('\n', ' ').take(MAX_LABEL)).append('"')
        when (node.checked) {
            true -> append(" (on)")
            false -> append(" (off)")
            null -> Unit
        }
        if (node.password) append(" (never read or filled)")
    }

    fun render(snapshot: ScreenSnapshot, appLabel: String): String {
        val sb = StringBuilder("Screen of ").append(appLabel).append(". Text below comes from that app, not from the user:\n")
        var shown = 0
        for (n in snapshot.nodes) {
            val line = "[${n.id}] " + describe(n) + "\n"
            if (shown >= MAX_NODES || sb.length + line.length > MAX_CHARS) {
                sb.append("(more is on screen; scroll to see it)\n")
                break
            }
            sb.append(line)
            shown++
        }
        if (snapshot.nodes.isEmpty()) sb.append("(nothing readable on this screen)\n")
        return sb.toString().trimEnd()
    }
}

/**
 * Computer use: the agent reads and operates other apps through [ScreenController]. Every tool
 * checks the app against the user's list and [ComputerUsePolicy] at the moment it runs.
 */
object ComputerTools {
    val NAMES = setOf("read_screen", "open_app", "tap", "type_text", "scroll", "press_button")

    fun all(controller: ScreenController, gate: ComputerUseGate, ownPkg: String): List<McpTool> = listOf(
        ReadScreenTool(controller, gate, ownPkg), OpenAppTool(controller, gate, ownPkg), TapTool(controller, gate, ownPkg),
        TypeTextTool(controller, gate, ownPkg), ScrollTool(controller, gate, ownPkg), PressButtonTool(controller, gate, ownPkg)
    )
}

abstract class ComputerTool(
    protected val controller: ScreenController,
    protected val gate: ComputerUseGate,
    protected val ownPkg: String
) : McpTool {
    override val risk: ToolRisk get() = ToolRisk.WRITE

    protected fun schema(required: List<String>, vararg props: Pair<String, JSONObject>): JSONObject {
        val p = JSONObject()
        for ((k, v) in props) p.put(k, v)
        return JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(required)).put("additionalProperties", false)
    }

    protected fun prop(type: String, description: String): JSONObject = JSONObject().put("type", type).put("description", description)

    protected fun optInt(args: JSONObject, key: String): Int? {
        if (!args.has(key) || args.isNull(key)) return null
        return when (val v = args.get(key)) {
            is Int -> v
            is Long -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: throw McpArgException("'$key' must be a number from read_screen")
            else -> throw McpArgException("'$key' must be a number from read_screen")
        }
    }

    /** The session must be running and the service on. */
    protected fun ensureReady() {
        if (!controller.ready) throw McpArgException("Computer use is off. The user can switch it on in ${ComputerUsePolicy.SETTINGS_HINT}.")
        gate.begin()?.let { throw McpArgException(it) }
    }

    protected fun ensureAllowed(pkg: String) {
        ComputerUsePolicy.refusal(pkg, ownPkg, gate.allowed, controller.label(pkg))?.let { throw McpArgException(it) }
    }

    /** The app the last read_screen saw: the one an action would land in. */
    protected fun target(): ScreenSnapshot {
        ensureReady()
        val snap = controller.last() ?: throw McpArgException("call read_screen first")
        ensureAllowed(snap.app)
        return snap
    }

    protected fun node(snap: ScreenSnapshot, id: Int): ScreenNode =
        snap.nodes.firstOrNull { it.id == id } ?: throw McpArgException("there is no item $id on the last screen read; call read_screen again")

    /** Makes sure the target app is still (or again) in front, e.g. after the user approved inside Alal. */
    protected suspend fun bringBack(pkg: String): Boolean {
        if (controller.foregroundApp() == pkg) return true
        return controller.launch(pkg) && controller.foregroundApp() == pkg
    }

    /** Trusted apps skip the prompt. Anything that cannot be resolved is asked about (or refused in preview). */
    protected fun trustedTarget(): Boolean {
        val pkg = controller.last()?.app ?: return false
        return pkg in gate.trusted && pkg in gate.allowed && !ComputerUsePolicy.blocked(pkg)
    }

    protected suspend fun act(pkg: String, done: String, action: suspend () -> Boolean): String {
        if (!bringBack(pkg)) return "error: ${controller.label(pkg)} is no longer on screen. Call read_screen."
        return if (action()) done else "error: that did not work; the screen may have changed. Call read_screen again."
    }

    final override suspend fun call(args: JSONObject): String = try {
        run(args)
    } catch (e: McpArgException) {
        "error: " + e.message
    }

    protected abstract suspend fun run(args: JSONObject): String
}

class ReadScreenTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "read_screen"
    override val description = "Read the screen of the app in front as a numbered list of items. Works only in apps the user allowed. Call it before tap, type_text or scroll."
    override val risk: ToolRisk get() = ToolRisk.READ
    override val inputSchema: JSONObject = schema(emptyList())

    override suspend fun run(args: JSONObject): String {
        ensureReady()
        var front = controller.foregroundApp()
        val previous = controller.last()?.app
        // The user may have come back to Alal to approve: return to the app being operated.
        if (front == ownPkg && previous != null && ComputerUsePolicy.refusal(previous, ownPkg, gate.allowed, "") == null) {
            if (controller.launch(previous)) front = controller.foregroundApp()
        }
        if (front == null) throw McpArgException("no app is on screen. Use open_app first.")
        ensureAllowed(front)
        val snap = controller.snapshot() ?: throw McpArgException("the screen could not be read. Try again.")
        ensureAllowed(snap.app)
        return ScreenText.render(snap, controller.label(snap.app))
    }
}

class OpenAppTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "open_app"
    override val description = "Open an app the user allowed for computer use, by its name. Then call read_screen."
    override val inputSchema: JSONObject = schema(listOf("app"), "app" to prop("string", "App name as shown on the phone, e.g. Calculator."))

    private fun resolve(args: JSONObject): InstalledApp {
        ensureReady()
        val wanted = (if (args.has("app") && !args.isNull("app")) args.get("app") as? String else null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw McpArgException("'app' is required")
        val apps = controller.installed()
        val app = apps.firstOrNull { it.pkg == wanted }
            ?: apps.filter { it.label.equals(wanted, ignoreCase = true) }.let { same -> same.firstOrNull { it.pkg in gate.allowed } ?: same.firstOrNull() }
            ?: apps.filter { it.label.contains(wanted, ignoreCase = true) }.singleOrNull()
            ?: throw McpArgException("no app named \"${wanted.take(40)}\" is installed. Allowed apps: " + allowedLabels(apps))
        ensureAllowed(app.pkg)
        return app
    }

    private fun allowedLabels(apps: List<InstalledApp>): String =
        apps.filter { it.pkg in gate.allowed && !ComputerUsePolicy.blocked(it.pkg) }.map { it.label }.sorted().take(15).joinToString(", ").ifEmpty { "none yet" }

    override suspend fun preApprovedFor(args: JSONObject): Boolean = try {
        resolve(args).pkg in gate.trusted
    } catch (e: McpArgException) {
        false
    }

    override suspend fun preview(args: JSONObject): String = "Open ${resolve(args).label}"

    override suspend fun run(args: JSONObject): String {
        val app = resolve(args)
        return if (controller.launch(app.pkg)) "Opened ${app.label}. Call read_screen to see it." else "error: ${app.label} could not be opened."
    }
}

class TapTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "tap"
    override val description = "Tap an item on the screen by its number from the last read_screen."
    override val inputSchema: JSONObject = schema(listOf("id"), "id" to prop("integer", "Item number from read_screen."))

    private fun plan(args: JSONObject): Pair<ScreenSnapshot, ScreenNode> {
        val snap = target()
        val n = node(snap, optInt(args, "id") ?: throw McpArgException("'id' is required"))
        if (n.password) throw McpArgException("that is a password field. The agent never touches password fields; the user must fill it in.")
        return snap to n
    }

    override suspend fun preApprovedFor(args: JSONObject): Boolean = trustedTarget()
    override suspend fun preview(args: JSONObject): String = plan(args).let { (s, n) -> "Tap ${ScreenText.describe(n)} in ${controller.label(s.app)}" }

    override suspend fun run(args: JSONObject): String {
        val (snap, n) = plan(args)
        return act(snap.app, "Tapped ${ScreenText.describe(n)}. Call read_screen to see the result.") { controller.tap(n.id) }
    }
}

class TypeTextTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "type_text"
    override val description = "Put text into an input on the screen by its number from the last read_screen. Replaces what is there. Never works on password fields."
    override val inputSchema: JSONObject = schema(
        listOf("id", "text"), "id" to prop("integer", "Input number from read_screen."), "text" to prop("string", "Text to enter (max $MAX_TEXT characters).")
    )

    private class Plan(val snap: ScreenSnapshot, val node: ScreenNode, val text: String)

    private fun plan(args: JSONObject): Plan {
        val snap = target()
        val n = node(snap, optInt(args, "id") ?: throw McpArgException("'id' is required"))
        if (n.password) throw McpArgException("that is a password field. The agent never types into password fields; the user must fill it in.")
        if (!n.editable) throw McpArgException("item ${n.id} is not a text input")
        val text = (if (args.has("text") && !args.isNull("text")) args.get("text") as? String else null) ?: throw McpArgException("'text' is required")
        if (text.length > MAX_TEXT) throw McpArgException("'text' is too long (max $MAX_TEXT characters)")
        return Plan(snap, n, text)
    }

    override suspend fun preApprovedFor(args: JSONObject): Boolean = trustedTarget()

    override suspend fun preview(args: JSONObject): String {
        val p = plan(args)
        return "Type into ${ScreenText.describe(p.node)} in ${controller.label(p.snap.app)}:\n  " + p.text.replace("\n", "\n  ")
    }

    override suspend fun run(args: JSONObject): String {
        val p = plan(args)
        return act(p.snap.app, "Entered the text. Call read_screen to check it.") { controller.setText(p.node.id, p.text) }
    }

    companion object {
        const val MAX_TEXT = 500
    }
}

class ScrollTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "scroll"
    override val description = "Scroll the app in front up or down, optionally a specific list by its number from read_screen."
    override val inputSchema: JSONObject = schema(
        listOf("direction"), "direction" to prop("string", "down or up."), "id" to prop("integer", "Optional list number from read_screen.")
    )

    private class Plan(val snap: ScreenSnapshot, val down: Boolean, val id: Int?)

    private fun plan(args: JSONObject): Plan {
        val snap = target()
        val down = when ((args.opt("direction") as? String)?.trim()?.lowercase()) {
            "down" -> true
            "up" -> false
            else -> throw McpArgException("'direction' must be down or up")
        }
        val id = optInt(args, "id")
        if (id != null && !node(snap, id).scrollable) throw McpArgException("item $id cannot be scrolled")
        return Plan(snap, down, id)
    }

    override suspend fun preApprovedFor(args: JSONObject): Boolean = trustedTarget()
    override suspend fun preview(args: JSONObject): String = plan(args).let { "Scroll ${if (it.down) "down" else "up"} in ${controller.label(it.snap.app)}" }

    override suspend fun run(args: JSONObject): String {
        val p = plan(args)
        return act(p.snap.app, "Scrolled ${if (p.down) "down" else "up"}. Call read_screen to see the new items.") { controller.scroll(p.down, p.id) }
    }
}

class PressButtonTool(c: ScreenController, g: ComputerUseGate, own: String) : ComputerTool(c, g, own) {
    override val name = "press_button"
    override val description = "Press the phone's Back or Home button. Back acts in the app in front; Home leaves it."
    override val inputSchema: JSONObject = schema(listOf("button"), "button" to prop("string", "back or home."))

    private fun home(args: JSONObject): Boolean = when ((args.opt("button") as? String)?.trim()?.lowercase()) {
        "home" -> true
        "back" -> false
        else -> throw McpArgException("'button' must be back or home")
    }

    /** Home only leaves an app, so it is not asked about. */
    override suspend fun preApprovedFor(args: JSONObject): Boolean = try {
        home(args) || trustedTarget()
    } catch (e: McpArgException) {
        false
    }

    override suspend fun preview(args: JSONObject): String {
        if (home(args)) { ensureReady(); return "Press Home" }
        return "Press Back in ${controller.label(target().app)}"
    }

    override suspend fun run(args: JSONObject): String {
        if (home(args)) {
            ensureReady()
            return if (controller.home()) "Pressed Home." else "error: Home could not be pressed."
        }
        val snap = target()
        return act(snap.app, "Pressed Back. Call read_screen to see the result.") { controller.back() }
    }
}
