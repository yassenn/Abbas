package ai.alal.app.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs a JavaScript snippet in a locked-down, interpreted Rhino engine on this device.
 *
 * The script gets the JavaScript language and nothing else: no Java classes, no files, no
 * network, no timers. Its only inputs are strings handed in by the caller, and its only output
 * is text. Running time, memory growth, call depth and output size are all capped. Nothing is
 * logged.
 */
object CodeSandbox {
    data class Limits(
        val timeoutMs: Long = 5_000,
        /** How much the app's heap may grow while the script runs. */
        val memoryBytes: Long = 32L * 1024 * 1024,
        val outputChars: Int = 4_000,
        val stackDepth: Int = 200
    )

    data class Result(val ok: Boolean, val output: String, val error: String? = null)

    /** Thrown inside the engine to end a script. An Error, so the script's own try/catch cannot swallow it. */
    private class Abort(val reason: String) : Error(reason)

    private class Budget(val deadline: Long, val memoryCeiling: Long) { var lastGc = 0L }

    private class SandboxFactory : ContextFactory() {
        override fun makeContext(): Context {
            val cx = super.makeContext()
            // Interpreter only: no bytecode generation (Android cannot load it) and the
            // instruction counter below is honoured.
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = 5_000
            // No Java class is ever visible to a script.
            cx.setClassShutter { false }
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            val budget = cx.getThreadLocal(BUDGET) as? Budget ?: return
            if (System.nanoTime() > budget.deadline) throw Abort("the script ran too long and was stopped")
            val rt = Runtime.getRuntime()
            if (rt.totalMemory() - rt.freeMemory() > budget.memoryCeiling) {
                // Much of that may be garbage the script already dropped: collect once, then measure again.
                val now = System.nanoTime()
                if (now - budget.lastGc > 250_000_000L) {
                    budget.lastGc = now
                    System.gc()
                }
                if (rt.totalMemory() - rt.freeMemory() > budget.memoryCeiling) throw Abort("the script used too much memory and was stopped")
            }
        }

        override fun hasFeature(cx: Context, featureIndex: Int): Boolean = when (featureIndex) {
            // Java exceptions never become catchable script values.
            Context.FEATURE_ENHANCED_JAVA_ACCESS -> false
            else -> super.hasFeature(cx, featureIndex)
        }
    }

    private const val BUDGET = "alal.sandbox.budget"
    private val factory = SandboxFactory()

    /** One worker: scripts run one at a time, off the caller's thread, so a stuck one can be abandoned. */
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "code-sandbox", 512 * 1024).apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /**
     * Runs [code]. [files] (name to text) is visible to the script as the object `files`, and
     * [input] as the string `input`. `print(...)` and `console.log(...)` write output; the value
     * of the last expression is appended.
     */
    suspend fun run(code: String, files: Map<String, String> = emptyMap(), input: String = "", limits: Limits = Limits()): Result =
        withContext(Dispatchers.Default) {
            val future = worker.submit(Callable { execute(code, files, input, limits) })
            try {
                // The in-engine deadline normally fires first; this catches a script stuck inside one long native call.
                future.get(limits.timeoutMs + 2_000, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                future.cancel(true)
                Result(false, "", "the script ran too long and was stopped")
            } catch (e: ExecutionException) {
                Result(false, "", "the script could not be run")
            }
        }

    private fun execute(code: String, files: Map<String, String>, input: String, limits: Limits): Result {
        val out = StringBuilder()
        var truncated = false
        fun emit(text: String) {
            val room = limits.outputChars - out.length
            if (room <= 0) { truncated = true; return }
            if (text.length > room) { out.append(text, 0, room); truncated = true } else out.append(text)
        }
        fun finish(ok: Boolean, error: String?): Result =
            Result(ok, out.toString().trimEnd() + if (truncated) "\n[output cut at ${limits.outputChars} characters]" else "", error)

        val cx = factory.enterContext()
        try {
            val rt = Runtime.getRuntime()
            cx.putThreadLocal(
                BUDGET,
                Budget(System.nanoTime() + limits.timeoutMs * 1_000_000, rt.totalMemory() - rt.freeMemory() + limits.memoryBytes)
            )
            cx.maximumInterpreterStackDepth = limits.stackDepth
            // Safe standard objects: the language built-ins only, with no Packages/java/JavaAdapter bridge.
            val scope: ScriptableObject = cx.initSafeStandardObjects()
            val print = object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    emit(args.joinToString(" ") { Context.toString(it) } + "\n")
                    return Undefined.instance
                }
            }
            ScriptableObject.putProperty(scope, "print", print)
            val console = cx.newObject(scope)
            for (name in listOf("log", "info", "warn", "error")) ScriptableObject.putProperty(console, name, print)
            ScriptableObject.putProperty(scope, "console", console)
            val fileObject = cx.newObject(scope)
            for ((name, text) in files) ScriptableObject.putProperty(fileObject, name, text)
            ScriptableObject.putProperty(scope, "files", fileObject)
            ScriptableObject.putProperty(scope, "input", input)

            val value = cx.evaluateString(scope, code, "script", 1, null)
            if (value != null && value !is Undefined) emit(render(cx, scope, value))
            return finish(true, null)
        } catch (e: Abort) {
            return finish(false, e.reason)
        } catch (e: RhinoException) {
            // details() is the script's own error text (e.g. "ReferenceError: x is not defined"), with the line number.
            return finish(false, (e.details() ?: "script error").take(300) + " (line ${e.lineNumber()})")
        } catch (e: StackOverflowError) {
            return finish(false, "the script nested too deeply and was stopped")
        } catch (e: OutOfMemoryError) {
            out.setLength(0)
            return Result(false, "", "the script used too much memory and was stopped")
        } catch (e: Exception) {
            return finish(false, "the script failed")
        } finally {
            Context.exit()
        }
    }

    /** Objects and arrays are shown as JSON; everything else as JavaScript would print it. */
    private fun render(cx: Context, scope: Scriptable, value: Any): String {
        if (value is Scriptable && value !is BaseFunction) {
            try {
                val json = ScriptableObject.getProperty(scope, "JSON") as? Scriptable
                val stringify = json?.let { ScriptableObject.getProperty(it, "stringify") } as? org.mozilla.javascript.Function
                val text = stringify?.call(cx, scope, json, arrayOf(value, null, 2))
                if (text is CharSequence) return text.toString()
            } catch (e: RhinoException) {
                // Fall through to the plain form (e.g. a cyclic object).
            }
        }
        return Context.toString(value)
    }
}

/**
 * The agent's calculator and data cruncher: runs JavaScript in [CodeSandbox]. A write-risk tool,
 * so the user sees the code and approves it first. Workspace files named in `files` are read
 * here and handed to the script as strings; the script itself can reach nothing.
 */
class RunCodeTool(private val fs: WorkspaceFs?) : McpTool {
    override val name = "run_code"
    override val description =
        "Run JavaScript in a sandbox for calculations and data work. No file or network access; files listed in 'files' arrive as strings in files[path]. Use print()."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = JSONObject().put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("code", JSONObject().put("type", "string").put("description", "JavaScript (ES6). Output with print(...); the last expression's value is returned too."))
                .put("files", JSONObject().put("type", "array").put("description", "Workspace file paths to pass in (max $MAX_FILES), read as text."))
                .put("input", JSONObject().put("type", "string").put("description", "Extra text for the script, available as the variable input."))
        )
        .put("required", JSONArray(listOf("code")))
        .put("additionalProperties", false)

    private class Plan(val code: String, val paths: List<WsPath>, val input: String)

    private fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("code", "files", "input"))
        val code = (if (args.has("code") && !args.isNull("code")) args.get("code") as? String else null)?.takeIf { it.isNotBlank() }
            ?: throw McpArgException("'code' is required")
        if (code.length > MAX_CODE) throw McpArgException("'code' is too long (max $MAX_CODE characters)")
        val input = (if (args.has("input") && !args.isNull("input")) args.get("input") as? String ?: throw McpArgException("'input' must be a string") else "")
        if (input.length > MAX_INPUT) throw McpArgException("'input' is too long (max $MAX_INPUT characters)")
        val paths = ArrayList<WsPath>()
        if (args.has("files") && !args.isNull("files")) {
            val arr = args.get("files") as? JSONArray ?: throw McpArgException("'files' must be an array of paths")
            if (arr.length() > MAX_FILES) throw McpArgException("too many files (max $MAX_FILES)")
            if (arr.length() > 0 && fs == null) throw McpArgException("no workspace folder is granted, so no files can be passed in")
            for (i in 0 until arr.length()) {
                val p = WsPath.parse(arr.opt(i) as? String ?: throw McpArgException("'files' must be an array of paths"))
                if (p.depth < 2) throw McpArgException("'files' must name files inside a granted folder")
                paths += p
            }
        }
        return Plan(code, paths, input)
    }

    override suspend fun preview(args: JSONObject): String {
        val pl = plan(args)
        for (p in pl.paths) {
            val entry = fs?.stat(p) ?: throw McpArgException("no file at $p")
            if (entry.isDir) throw McpArgException("$p is a folder, not a file")
        }
        val sb = StringBuilder("Run this JavaScript in the sandbox (no file or network access)")
        if (pl.paths.isNotEmpty()) sb.append("\nIt will be given the text of: ").append(pl.paths.joinToString(", "))
        sb.append('\n')
        val lines = pl.code.trimEnd().split('\n')
        sb.append(lines.take(PREVIEW_LINES).joinToString("\n") { "  " + if (it.length > 200) it.substring(0, 200) + "…" else it })
        if (lines.size > PREVIEW_LINES) sb.append("\n@@ ${lines.size - PREVIEW_LINES} more lines @@")
        return sb.toString()
    }

    override suspend fun call(args: JSONObject): String {
        val pl = plan(args)
        val files = LinkedHashMap<String, String>()
        var total = 0
        for (p in pl.paths) {
            val text = try {
                fs!!.readText(p, MAX_FILE_BYTES)
            } catch (e: WsException) {
                return "error: " + e.message
            }
            total += text.text.length
            if (total > MAX_FILES_CHARS) return "error: the files are too large to pass in together (limit $MAX_FILES_CHARS characters)"
            files[p.toString()] = text.text
        }
        val r = CodeSandbox.run(pl.code, files, pl.input)
        return when {
            r.ok && r.output.isEmpty() -> "The script ran and printed nothing. Use print(...) to see a value."
            r.ok -> r.output
            r.output.isEmpty() -> "error: " + r.error
            else -> "error: " + r.error + "\nOutput before the error:\n" + r.output
        }
    }

    companion object {
        const val MAX_CODE = 8_000
        const val MAX_INPUT = 20_000
        const val MAX_FILES = 3
        const val MAX_FILE_BYTES = 256 * 1024
        const val MAX_FILES_CHARS = 400_000
        private const val PREVIEW_LINES = 40
    }
}
