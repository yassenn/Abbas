package ai.alal.desktop.computer

import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Asks questions about the windows on screen and acts in them. One JSON object in, one out. */
interface ScreenBackend {
    /** Why other programs cannot be read or operated here, in words for the person, or null when they can. */
    fun unavailable(): String?

    /** The answer, or null when there was none in time. */
    fun ask(request: JSONObject): JSONObject?

    fun close() {}
}

/**
 * The bundled accessibility helper (computeruse/screen_helper.py), run with this computer's
 * own Python and kept running while computer use is on. Alal talks to it through its
 * standard input and output only. What it says about the screen is never written to a log.
 */
class ScreenHelper(
    private val python: File = File("/usr/bin/python3"),
    private val sessionType: String? = System.getenv("XDG_SESSION_TYPE"),
    private val display: String? = System.getenv("DISPLAY"),
) : ScreenBackend {
    private var process: Process? = null
    private var input: BufferedWriter? = null
    private val answers = LinkedBlockingQueue<String>()

    @Volatile
    private var why: String? = null

    @Volatile
    private var checked = false

    override fun unavailable(): String? {
        if (!checked) synchronized(this) { if (!checked) { why = start(); checked = true } }
        return why
    }

    private fun start(): String? {
        if (display.isNullOrBlank() || sessionType.equals("wayland", ignoreCase = true)) {
            return "Using other apps works in an X11 session for now. This session is ${sessionType ?: "not a graphical one"}; on the sign-in screen, choose the X11 (Xorg) session."
        }
        if (!python.canExecute()) return "Using other apps needs Python 3 (/usr/bin/python3), which this computer does not have."
        val source = javaClass.getResourceAsStream("/computeruse/screen_helper.py")?.use { it.readBytes().decodeToString() }
            ?: return "The helper that reads other apps is missing from this copy of Alal."
        return try {
            // -I: Python ignores the folder it is started in, the user's own packages and every PYTHON* variable.
            val started = ProcessBuilder(python.path, "-I", "-c", source)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process = started
            input = started.outputStream.bufferedWriter()
            answers.clear()
            Thread({
                try {
                    started.inputStream.bufferedReader().forEachLine { answers.put(it) }
                } catch (_: Exception) {
                }
            }, "alal-screen-helper").apply { isDaemon = true }.start()
            val hello = exchange(JSONObject().put("do", "hello"), START_TIMEOUT_MS)
            when {
                hello == null -> {
                    stop()
                    "Using other apps needs the desktop's accessibility library for Python (packages gir1.2-atspi-2.0 and python3-gi), which did not load."
                }
                !hello.optBoolean("windows") -> {
                    stop()
                    "Using other apps needs the desktop's window library for Python (packages gir1.2-wnck-3.0 and gir1.2-gtk-3.0) and an X11 session."
                }
                else -> null
            }
        } catch (_: Exception) {
            stop()
            "The helper that reads other apps could not be started."
        }
    }

    private fun exchange(request: JSONObject, timeoutMs: Long): JSONObject? {
        val out = input ?: return null
        return try {
            answers.clear()
            out.write(request.toString())
            out.newLine()
            out.flush()
            answers.poll(timeoutMs, TimeUnit.MILLISECONDS)?.let { JSONObject(it) }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    override fun ask(request: JSONObject): JSONObject? {
        if (unavailable() != null) return null
        val answer = exchange(request, TIMEOUT_MS)
        if (answer == null) {
            // It hung on a program that does not answer, or it ended: the next question starts a new one.
            stop()
            checked = false
        }
        return answer
    }

    private fun stop() {
        process?.destroyForcibly()
        process = null
        input = null
    }

    @Synchronized
    override fun close() {
        stop()
        checked = false
    }

    private companion object {
        const val START_TIMEOUT_MS = 8_000L
        const val TIMEOUT_MS = 10_000L
    }
}
