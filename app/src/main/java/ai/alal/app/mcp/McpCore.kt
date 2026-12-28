package ai.alal.app.mcp

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * In-process, MCP-shaped tool server (JSON-RPC 2.0). No sockets, no network:
 * the chat layer calls [McpServer.handle] directly. Nothing here logs request
 * or result content.
 */

/** Thrown by tools/arg parsing for invalid arguments; becomes JSON-RPC error -32602. */
class McpArgException(message: String) : IllegalArgumentException(message)

/** What a tool may do to user data or device state. Anything above [READ] is gated by user approval. */
enum class ToolRisk { READ, WRITE, DESTRUCTIVE }

interface McpTool {
    val name: String
    val description: String
    /** JSON Schema (object) describing the accepted arguments. */
    val inputSchema: JSONObject

    /** Defaults to read-only so existing lookup tools need no changes. */
    val risk: ToolRisk get() = ToolRisk.READ

    /** The agent runtime pauses for the user before running this tool. Always true for non-read tools. */
    val requiresApproval: Boolean get() = risk != ToolRisk.READ

    /**
     * True when the user has switched off being asked for this tool (a setting they control).
     * Only skips the interactive prompt; an unattended run still needs the tool pre-approved.
     */
    val preApproved: Boolean get() = false

    /** The same, for tools where it depends on the call (e.g. which app it would act in). */
    suspend fun preApprovedFor(args: JSONObject): Boolean = preApproved

    /**
     * What [call] would do with [args], shown to the user in the approval prompt (a diff for an
     * edit). Must not change anything. Throwing [McpArgException] means the call cannot succeed,
     * so the user is not asked. Null = nothing to show beyond the arguments.
     */
    suspend fun preview(args: JSONObject): String? = null

    /** Returns plain text for the model. May throw [McpArgException] for bad arguments. */
    suspend fun call(args: JSONObject): String
}

class McpToolRegistry(tools: List<McpTool>) {
    private val byName = LinkedHashMap<String, McpTool>()

    init {
        for (t in tools) {
            require(byName.put(t.name, t) == null) { "duplicate tool ${t.name}" }
        }
    }

    fun all(): List<McpTool> = byName.values.toList()
    fun find(name: String): McpTool? = byName[name]
}

object McpLimits {
    const val MAX_OUTPUT_CHARS = 6000
    const val DEFAULT_LIMIT = 20
    const val ITEM_CAP = 50
    const val TIME_SERIES_CAP = 100
    const val GET_BODY_CHARS = 2000
    const val LINE_CHARS = 500
    const val MAX_QUERY_CHARS = 200
}

internal fun capOutput(text: String, cap: Int = McpLimits.MAX_OUTPUT_CHARS): String {
    if (text.length <= cap) return text
    val note = "\n[truncated: output capped at $cap characters]"
    return text.substring(0, (cap - note.length).coerceAtLeast(0)) + note
}

/** Strict argument readers. Every failure is an [McpArgException]. */
object McpArgs {

    fun rejectUnknown(args: JSONObject, allowed: Set<String>) {
        val keys = args.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in allowed) throw McpArgException("unknown argument '$k'")
        }
    }

    fun optString(args: JSONObject, key: String, maxLen: Int = McpLimits.MAX_QUERY_CHARS): String? {
        if (!args.has(key) || args.isNull(key)) return null
        val v = args.get(key)
        if (v !is String) throw McpArgException("'$key' must be a string")
        val t = v.trim()
        if (t.length > maxLen) throw McpArgException("'$key' is too long (max $maxLen characters)")
        return t.ifEmpty { null }
    }

    fun requireString(args: JSONObject, key: String, maxLen: Int = McpLimits.MAX_QUERY_CHARS): String =
        optString(args, key, maxLen) ?: throw McpArgException("'$key' is required")

    private fun wholeNumber(key: String, v: Any): Long {
        if (v !is Number) throw McpArgException("'$key' must be an integer")
        val d = v.toDouble()
        if (d.isNaN() || d.isInfinite() || d != Math.floor(d)) throw McpArgException("'$key' must be an integer")
        if (d > Long.MAX_VALUE.toDouble() / 2) throw McpArgException("'$key' is out of range")
        return d.toLong()
    }

    /** Absent -> [default]; must be an integer >= 1; values above [cap] are clamped to [cap]. */
    fun optLimit(args: JSONObject, default: Int, cap: Int): Int {
        if (!args.has("limit") || args.isNull("limit")) return default.coerceAtMost(cap)
        val n = wholeNumber("limit", args.get("limit"))
        if (n < 1) throw McpArgException("'limit' must be at least 1")
        return minOf(n, cap.toLong()).toInt()
    }

    fun requireId(args: JSONObject, key: String = "id"): Long {
        if (!args.has(key) || args.isNull(key)) throw McpArgException("'$key' is required")
        val n = wholeNumber(key, args.get(key))
        if (n < 1) throw McpArgException("'$key' must be a positive integer")
        return n
    }

    fun optBoolean(args: JSONObject, key: String, default: Boolean): Boolean {
        if (!args.has(key) || args.isNull(key)) return default
        return args.get(key) as? Boolean ?: throw McpArgException("'$key' must be a boolean")
    }

    /**
     * Epoch milliseconds (number or digit string) or an ISO date / date-time.
     * A bare date maps to the start of that day, or its last millisecond when [endOfRange].
     */
    fun optTime(args: JSONObject, key: String, endOfRange: Boolean, zone: ZoneId): Long? {
        if (!args.has(key) || args.isNull(key)) return null
        val v = args.get(key)
        if (v is Number) {
            val n = wholeNumber(key, v)
            if (n < 0) throw McpArgException("'$key' must not be negative")
            return n
        }
        if (v !is String) throw McpArgException("'$key' must be an ISO date or epoch milliseconds")
        return parseTime(key, v, endOfRange, zone)
    }

    internal fun parseTime(key: String, raw: String, endOfRange: Boolean, zone: ZoneId): Long {
        val s = raw.trim()
        if (s.isEmpty() || s.length > 40) throw McpArgException("'$key' is not a valid date")
        if (s.all { it in '0'..'9' }) {
            return s.toLongOrNull() ?: throw McpArgException("'$key' is out of range")
        }
        try {
            if (s.length == 10) {
                val d = LocalDate.parse(s)
                val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
                return if (endOfRange) d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1 else start
            }
            return try {
                OffsetDateTime.parse(s).toInstant().toEpochMilli()
            } catch (e: DateTimeException) {
                // The tools print "2026-03-01 09:30", so that is accepted next to the ISO form with a T.
                LocalDateTime.parse(s.replace(' ', 'T')).atZone(zone).toInstant().toEpochMilli()
            }
        } catch (e: DateTimeException) {
            throw McpArgException("'$key' is not a valid ISO date or epoch milliseconds")
        }
    }
}

class McpServer(private val registry: McpToolRegistry) {

    /**
     * Handles one JSON-RPC request and returns the serialized response, or null for a
     * notification (a request without an id). Never throws, except for coroutine cancellation.
     */
    suspend fun handle(raw: String): String? {
        val req = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            return error(JSONObject.NULL, PARSE_ERROR, "Parse error")
        }
        val isNotification = !req.has("id")
        val id: Any = if (isNotification) JSONObject.NULL else req.get("id")
        val response = dispatch(req, id)
        return if (isNotification) null else response.toString()
    }

    private suspend fun dispatch(req: JSONObject, id: Any): JSONObject {
        if (id !is String && id !is Number && id != JSONObject.NULL) {
            return errorObj(JSONObject.NULL, INVALID_REQUEST, "Invalid id")
        }
        if (req.opt("jsonrpc") != "2.0") return errorObj(id, INVALID_REQUEST, "Invalid request")
        val method = req.opt("method") as? String ?: return errorObj(id, INVALID_REQUEST, "Invalid request")
        val params: JSONObject = when {
            !req.has("params") || req.isNull("params") -> JSONObject()
            else -> req.opt("params") as? JSONObject ?: return errorObj(id, INVALID_PARAMS, "params must be an object")
        }
        return when (method) {
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, listTools())
            "tools/call" -> callTool(id, params)
            else -> errorObj(id, METHOD_NOT_FOUND, "Method not found")
        }
    }

    private fun listTools(): JSONObject {
        val arr = JSONArray()
        for (t in registry.all()) {
            arr.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("inputSchema", t.inputSchema)
            )
        }
        return JSONObject().put("tools", arr)
    }

    private suspend fun callTool(id: Any, params: JSONObject): JSONObject {
        val name = params.opt("name") as? String ?: return errorObj(id, INVALID_PARAMS, "'name' is required")
        val tool = registry.find(name) ?: return errorObj(id, INVALID_PARAMS, "Unknown tool")
        val args: JSONObject = when {
            !params.has("arguments") || params.isNull("arguments") -> JSONObject()
            else -> params.opt("arguments") as? JSONObject ?: return errorObj(id, INVALID_PARAMS, "'arguments' must be an object")
        }
        return try {
            val text = capOutput(tool.call(args))
            result(id, content(text, isError = false))
        } catch (e: CancellationException) {
            throw e
        } catch (e: McpArgException) {
            errorObj(id, INVALID_PARAMS, e.message ?: "Invalid arguments")
        } catch (e: Exception) {
            // Deliberately generic: exception messages could carry user content.
            result(id, content("Tool execution failed.", isError = true))
        }
    }

    private fun content(text: String, isError: Boolean): JSONObject =
        JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", isError)

    private fun result(id: Any, result: JSONObject): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun errorObj(id: Any, code: Int, message: String): JSONObject =
        JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun error(id: Any, code: Int, message: String): String = errorObj(id, code, message).toString()

    companion object {
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
    }
}
