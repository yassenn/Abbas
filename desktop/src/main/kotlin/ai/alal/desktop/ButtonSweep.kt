package ai.alal.desktop

import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.mcp.MemoryKind
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.data.Vault
import ai.alal.desktop.ui.AgentSection
import ai.alal.desktop.ui.AlalDesktopApp
import ai.alal.desktop.ui.AppModel
import ai.alal.desktop.ui.Destination
import ai.alal.desktop.data.LockState
import ai.alal.desktop.ui.Outside
import ai.alal.desktop.ui.Session
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.ContinuationInterceptor

/**
 * `Alal --button-sweep <folder>`: presses every button, switch, chip and row on every screen
 * of the app, then everything a press brought up (a dialog's buttons, a menu's entries), first
 * with the text fields empty and then with every one filled in. Each screen starts from a new
 * copy of the same made-up test data as the screen check: an encrypted store in a scratch
 * folder, stand-ins for the model, the image engine and the voice, a made-up home folder.
 * File dialogs and the browser stay closed, and downloads are stand-ins. Run it with the
 * network taken away (`unshare -rn`) and nothing it presses can connect. It fails when a
 * press throws, when something fails in the background, or when a screen stops drawing.
 * The report names buttons, never what a screen showed.
 */
@OptIn(ExperimentalComposeUiApi::class)
object ButtonSweep {
    private const val WIDTH = 1180
    private const val HEIGHT = 760
    private const val SCALE = 1f

    /** How many of the things one press brought up are pressed in turn. */
    private const val MAX_FOLLOW_UPS = 12
    private const val SAMPLE_TEXT = "Test 123"

    private class Target(val key: String, val node: SemanticsNode)

    private class Count {
        var found = 0
        var pressed = 0
        var followUps = 0
        var disabled = 0
        var gone = 0
        var filled = 0
    }

    private val failures = CopyOnWriteArrayList<String>()

    fun run(outPath: String?): Int {
        val out = File(outPath ?: "sweep").absoluteFile
        Outside.closed = true
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> failures += "in the background: ${where(e)}" }
        return try {
            check(out.isDirectory || out.mkdirs()) { "the folder ${out.path} could not be made" }
            val lines = runBlocking(Dispatchers.Swing) { sweepAll() }
            File(out, "button-sweep.txt").writeText((lines + failures.map { "FAILED $it" }).joinToString("\n") + "\n")
            lines.forEach { println("self-test: $it") }
            failures.forEach { println("self-test: FAILED $it") }
            if (failures.isEmpty()) println("self-test: button sweep ok") else println("self-test: button sweep found ${failures.size} failure(s)")
            if (failures.isEmpty()) 0 else 1
        } catch (e: Throwable) {
            println("self-test: FAILED, button sweep: ${where(e)}")
            1
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
            Outside.closed = false
        }
    }

    /** The kind of failure and where in the code it happened: never what was on the screen. */
    private fun where(e: Throwable): String =
        e.javaClass.simpleName + (e.message?.let { ": ${it.take(160)}" } ?: "") + " at " +
            (e.stackTrace.firstOrNull { it.className.startsWith("ai.alal") } ?: e.stackTrace.firstOrNull())

    private data class Place(val name: String, val go: (AppModel, Session) -> Unit)

    private val places: List<Place> =
        Destination.entries.filter { it != Destination.Agent }.map { d -> Place(d.label, { model, _ -> model.destination = d }) } +
            AgentSection.entries.map { s -> Place("Agent, ${s.label}", { model, session -> model.destination = Destination.Agent; session.agentUi.section = s }) }

    private suspend fun CoroutineScope.sweepAll(): List<String> {
        val thread = coroutineContext[ContinuationInterceptor]!!
        val lines = ArrayList<String>()
        var total = 0
        for (place in places) {
            for (fill in listOf(false, true)) {
                val scratch = Files.createTempDirectory("alal-button-sweep").toFile()
                val scope = CoroutineScope(thread + SupervisorJob() + CoroutineExceptionHandler { _, e -> failures += "${place.name}, in the background: ${where(e)}" })
                val started = System.nanoTime()
                try {
                    val count = sweep(place, fill, scratch, scope, thread)
                    total += count.pressed + count.followUps
                    val took = (System.nanoTime() - started) / 1_000_000_000
                    println("self-test: swept ${place.name}${if (fill) ", fields filled" else ""} in $took s, ${failures.size} failure(s) so far")
                    lines += "${place.name}${if (fill) ", fields filled (${count.filled})" else ""}: ${count.found} to press, ${count.pressed} pressed, " +
                        "${count.followUps} more pressed of what they brought up, ${count.disabled} switched off at the time, ${count.gone} no longer there"
                } catch (e: Throwable) {
                    failures += "${place.name}: ${where(e)}"
                } finally {
                    scope.cancel()
                    scratch.deleteRecursively()
                }
            }
        }
        lines += "$total presses on ${places.size} screens"
        return lines
    }

    private suspend fun until(what: String, done: () -> Boolean) = try {
        withTimeout(30_000) { while (!done()) delay(20) }
    } catch (e: Exception) {
        error("timed out waiting for $what")
    }

    /** The app unlocked with a little of everything in it: a chat, a document, an image model, agent data, packs. */
    private suspend fun demo(scratch: File, scope: CoroutineScope): AppModel {
        val model = AppModel(
            Vault(File(scratch, "open"), ScreenCheck.MemoryKeyring(true)), ScreenCheck.DemoEngine(), scope, File(scratch, "stand-in.gguf").path,
            ScreenCheck.demoVoice(), ScreenCheck.DemoImageEngine(), { ScreenCheck.DemoAgentModel() },
            agentHome = File(scratch, "home").apply { File(this, "Documents").mkdirs() }, computer = null,
            fetch = { item, progress ->
                val size = if (item.sizeBytes > 0) item.sizeBytes else 3_600_000_000L
                progress(size / 3, size)
                kotlinx.coroutines.awaitCancellation()
            },
        )
        model.start()
        until("the store to open") { model.session != null }
        val session = model.session!!
        until("the stand-in model") { session.chat.state.value.model is ModelState.Ready }
        session.library.add(listOf(File(scratch, "Greenhouse notes.txt").apply { writeText(ScreenCheck.NOTES) }))
        until("the test document") { session.library.state.value.let { it.working == null && it.documents.isNotEmpty() } }
        session.chat.send(ScreenCheck.QUESTION)
        until("the test reply") { session.chat.state.value.let { !it.busy && it.messages.size == 2 } }
        session.images.setModel(File(scratch, "test-image-model-turbo.gguf").apply { writeText("test") })
        until("the test image model") { session.images.state.value.model != null }
        session.agent.awaitReady()
        session.agent.saveMemory(0, MemoryKind.PREFERENCE, "Prefers short lists (test item)")
        session.agent.saveSchedule(
            AgentScheduleEntity(
                goal = "Write a list of what was planted in the test greenhouse this week", kind = "WEEKLY", hour = 9, minute = 0, dayOfWeek = 1,
                dayOfMonth = 1, intervalHours = 6, onceAt = 0, enabled = true, allowedTools = "create_report", maxSteps = 6, minBattery = 0,
                createdAt = System.currentTimeMillis(),
            ),
        )
        until("the test schedule") { session.agent.state.value.let { it.schedules.isNotEmpty() && it.memories.isNotEmpty() } }
        return model
    }

    private suspend fun sweep(place: Place, fill: Boolean, scratch: File, scope: CoroutineScope, thread: ContinuationInterceptor): Count {
        val count = Count()
        val model = demo(scratch, scope)
        val scene = ImageComposeScene((WIDTH * SCALE).toInt(), (HEIGHT * SCALE).toInt(), Density(SCALE), thread) { AlalDesktopApp(model, null) }
        var frame = 0L

        suspend fun draw(frames: Int = 6) {
            repeat(frames) {
                frame += 34_000_000L
                scene.render(frame).close()
                delay(8)
            }
        }

        fun nodes(): List<SemanticsNode> {
            val all = ArrayList<SemanticsNode>()
            fun walk(node: SemanticsNode) {
                all += node
                node.children.forEach(::walk)
            }
            scene.semanticsOwners.forEach { walk(it.rootSemanticsNode) }
            return all
        }

        fun label(node: SemanticsNode): String {
            val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
                ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            return (node.config.getOrNull(SemanticsProperties.Role)?.toString() ?: "Item") + " “" + (text ?: "").replace('\n', ' ').take(40) + "”"
        }

        /** Everything that can be pressed now, each with a name that finds it again after the screen is drawn anew. */
        fun targets(): List<Target> {
            val seen = HashMap<String, Int>()
            return nodes().filter { it.config.contains(SemanticsActions.OnClick) }.map { node ->
                val name = label(node)
                val n = seen.merge(name, 1, Int::plus)!!
                Target(if (n == 1) name else "$name #$n", node)
            }
        }

        fun enabled(node: SemanticsNode) = !node.config.contains(SemanticsProperties.Disabled)

        suspend fun press(target: Target) {
            val box = target.node.boundsInRoot
            val at = box.center
            val onScreen = box.width > 0 && at.x in 0f..(WIDTH * SCALE) && at.y in 0f..(HEIGHT * SCALE) && scene.semanticsOwners.size == 1
            if (onScreen) {
                scene.sendPointerEvent(PointerEventType.Move, at)
                scene.sendPointerEvent(PointerEventType.Press, at)
                scene.sendPointerEvent(PointerEventType.Release, at)
                scene.sendPointerEvent(PointerEventType.Move, Offset(1f, 1f))
            } else {
                // Below the fold or in a dialog's own layer: pressed through the same handler a click reaches.
                target.node.config[SemanticsActions.OnClick].action?.invoke()
            }
            draw()
        }

        suspend fun fillFields(): Int {
            var filled = 0
            for (node in nodes().filter { it.config.contains(SemanticsActions.SetText) && enabled(it) }) {
                try {
                    node.config[SemanticsActions.SetText].action?.invoke(AnnotatedString(SAMPLE_TEXT))
                    filled++
                } catch (e: Throwable) {
                    failures += "${place.name}, filling a field: ${where(e)}"
                }
            }
            draw()
            return filled
        }

        try {
            place.go(model, model.session ?: error("the store is not open"))
            draw(20)
            if (fill) count.filled = fillFields()
            val first = targets()
            count.found = first.size
            for (key in first.map { it.key }) {
                val session = model.session
                if (session == null) {
                    // A press locked the app or ended the session: what is left of this screen cannot be reached.
                    count.gone++
                    continue
                }
                place.go(model, session)
                draw(3)
                if (fill) fillFields()
                val before = targets()
                val target = before.firstOrNull { it.key == key }
                when {
                    target == null -> { count.gone++; continue }
                    !enabled(target.node) -> { count.disabled++; continue }
                }
                try {
                    press(target!!)
                    count.pressed++
                } catch (e: Throwable) {
                    failures += "${place.name}, $key: ${where(e)}"
                    continue
                }
                // What the press brought up: a dialog's buttons, a menu's entries, a new panel.
                val known = before.map { it.key }.toSet()
                var followed = 0
                val brought = targets().map { it.key }.filter { it !in known }
                for (next in brought) {
                    if (followed >= MAX_FOLLOW_UPS) break
                    try {
                        if (fill) fillFields()
                        // Looked up after the fields are filled: a button that has left the screen by then cannot be pressed by anyone.
                        val again = targets().firstOrNull { it.key == next && enabled(it.node) && it.node.layoutInfo.isAttached } ?: continue
                        press(again)
                        followed++
                    } catch (e: Throwable) {
                        failures += "${place.name}, $key, then $next: ${where(e)}"
                    }
                }
                count.followUps += followed
            }
            draw(10)
        } finally {
            scene.close()
            (model.lock as? LockState.Open)?.database?.close()
        }
        return count
    }
}
