package ai.alal.app.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import ai.alal.app.mcp.InstalledApp
import ai.alal.app.mcp.ScreenController
import ai.alal.app.mcp.ScreenIdentity
import ai.alal.app.mcp.ScreenNode
import ai.alal.app.mcp.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Computer use: lets the agent read and operate the apps the user allowed, while the user has
 * this service switched on in Accessibility settings. It records nothing: events are ignored,
 * no screenshots are taken, and screen text is only read when a tool asks for it.
 */
class ComputerUseService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: ComputerUseService? = null
    }
}

/** [ScreenController] over the live accessibility service. Keeps the last snapshot's nodes in memory only. */
class AndroidScreenController(context: Context) : ScreenController {
    private val app = context.applicationContext
    private val labels = HashMap<String, String>()
    private var lastSnapshot: ScreenSnapshot? = null
    private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    private val service: ComputerUseService? get() = ComputerUseService.instance

    override val ready: Boolean get() = service != null

    override fun label(pkg: String): String = synchronized(labels) {
        labels.getOrPut(pkg) {
            try {
                app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
        }
    }

    override fun installed(): List<InstalledApp> = try {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        app.packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }.distinct().filter { it != app.packageName }
            .map { InstalledApp(it, label(it)) }.sortedBy { it.label.lowercase() }
    } catch (e: Exception) {
        emptyList()
    }

    override suspend fun foregroundApp(): String? = withContext(Dispatchers.Default) {
        try {
            service?.rootInActiveWindow?.packageName?.toString()
        } catch (e: Exception) {
            null
        }
    }

    override fun last(): ScreenSnapshot? = lastSnapshot

    override suspend fun snapshot(): ScreenSnapshot? = withContext(Dispatchers.Default) {
        val root = try {
            service?.rootInActiveWindow
        } catch (e: Exception) {
            null
        } ?: return@withContext null
        val pkg = root.packageName?.toString() ?: return@withContext null
        val nodes = ArrayList<ScreenNode>()
        val refs = HashMap<Int, AccessibilityNodeInfo>()
        try {
            collect(root, nodes, refs, 0)
        } catch (e: Exception) {
            // A window that changes while it is read gives a partial list; that is fine.
        }
        ScreenSnapshot(pkg, nodes).also {
            lastSnapshot = it
            lastNodes = refs
        }
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<ScreenNode>, refs: MutableMap<Int, AccessibilityNodeInfo>, depth: Int) {
        if (depth > 40 || out.size >= MAX_NODES || !node.isVisibleToUser) return
        val item = describe(node, out.size + 1)
        if (item != null) {
            out += item
            refs[item.id] = node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, refs, depth + 1)
        }
    }

    /** [node] as read_screen lists it under [id], or null when it is not something the agent can refer to. */
    private fun describe(node: AccessibilityNodeInfo, id: Int): ScreenNode? {
        val password = node.isPassword
        val text = if (password) "" else node.text?.toString()?.trim().orEmpty()
        val described = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (password) "" else node.hintText?.toString()?.trim().orEmpty()
        val label = when {
            password -> ""
            text.isNotEmpty() -> text
            described.isNotEmpty() -> described
            else -> hint
        }
        val editable = node.isEditable
        val leafButton = node.isClickable && node.childCount == 0
        if (!(label.isNotEmpty() || editable || password || node.isScrollable || leafButton)) return null
        return ScreenNode(
            id, role(node, editable), label.take(120), editable = editable, password = password,
            scrollable = node.isScrollable, checked = if (node.isCheckable) node.isChecked else null
        )
    }

    private fun role(node: AccessibilityNodeInfo, editable: Boolean): String {
        val cls = node.className?.toString().orEmpty()
        return when {
            editable -> "input"
            node.isCheckable -> "toggle"
            cls.endsWith("Button") -> "button"
            node.isScrollable -> "list"
            node.isClickable -> "button"
            cls.endsWith("ImageView") -> "image"
            else -> "text"
        }
    }

    /**
     * The live node behind a snapshot id, or null when the screen moved on. Password nodes are
     * never returned. Used by every action (tap, text entry, scroll), so none of them can land
     * on something other than the item the agent was shown and the user approved.
     */
    private fun live(id: Int): AccessibilityNodeInfo? {
        val node = lastNodes[id] ?: return null
        val seen = lastSnapshot?.nodes?.firstOrNull { it.id == id } ?: return null
        return try {
            if (!node.refresh() || node.isPassword) return null
            // A list reuses its rows: after a scroll or an update the same node can show another
            // item. Read it again and refuse unless it is still what read_screen listed.
            val now = describe(node, id) ?: return null
            if (ScreenIdentity.same(seen, now)) node else null
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun launch(pkg: String): Boolean = withContext(Dispatchers.Default) {
        val svc = service ?: return@withContext false
        val intent = app.packageManager.getLaunchIntentForPackage(pkg) ?: return@withContext false
        try {
            // Started from the accessibility service, which may open activities from the background.
            svc.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            return@withContext false
        }
        repeat(12) {
            delay(250)
            if (foregroundApp() == pkg) {
                delay(SETTLE_MS)
                return@withContext true
            }
        }
        false
    }

    override suspend fun tap(id: Int): Boolean = withContext(Dispatchers.Default) {
        val node = live(id) ?: return@withContext false
        var target: AccessibilityNodeInfo? = node
        var hops = 0
        while (target != null && !target.isClickable && hops < 8) {
            target = target.parent
            hops++
        }
        val ok = try {
            if (target != null && target.isClickable && !target.isPassword) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            else gestureTap(node)
        } catch (e: Exception) {
            false
        }
        if (ok) delay(SETTLE_MS)
        ok
    }

    private fun gestureTap(node: AccessibilityNodeInfo): Boolean {
        val svc = service ?: return false
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        return svc.dispatchGesture(gesture, null, null)
    }

    override suspend fun setText(id: Int, text: String): Boolean = withContext(Dispatchers.Default) {
        val node = live(id) ?: return@withContext false
        if (!node.isEditable) return@withContext false
        try {
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun scroll(down: Boolean, id: Int?): Boolean = withContext(Dispatchers.Default) {
        val node = if (id != null) live(id) else try {
            service?.rootInActiveWindow?.let { firstScrollable(it, 0) }
        } catch (e: Exception) {
            null
        }
        val ok = try {
            node?.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
        } catch (e: Exception) {
            false
        }
        if (ok) delay(SETTLE_MS)
        ok
    }

    private fun firstScrollable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40 || !node.isVisibleToUser) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = node.getChild(i)?.let { firstScrollable(it, depth + 1) }
            if (found != null) return found
        }
        return null
    }

    override suspend fun back(): Boolean = global(AccessibilityService.GLOBAL_ACTION_BACK)
    override suspend fun home(): Boolean = global(AccessibilityService.GLOBAL_ACTION_HOME)

    private suspend fun global(action: Int): Boolean = withContext(Dispatchers.Default) {
        val ok = try {
            service?.performGlobalAction(action) == true
        } catch (e: Exception) {
            false
        }
        if (ok) delay(SETTLE_MS)
        ok
    }

    private companion object {
        const val MAX_NODES = 200
        const val SETTLE_MS = 600L
    }
}
