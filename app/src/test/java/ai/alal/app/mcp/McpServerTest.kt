package ai.alal.app.mcp

import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.LocationPointEntity
import ai.alal.app.data.SourceStat
import ai.alal.app.data.TodoEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

private class FakeData : PersonalDataSource {
    var items: List<IngestedItemEntity> = emptyList()
    var stats: List<SourceStat> = emptyList()
    var points: List<LocationPointEntity> = emptyList()
    var failWith: Exception? = null

    var lastTerm: String? = "unset"
    var lastSource: String? = "unset"
    var lastSince = -1L
    var lastUntil = -1L
    var lastLimit = -1

    override suspend fun sourceStats(): List<SourceStat> {
        failWith?.let { throw it }
        return stats
    }

    override suspend fun items(term: String?, source: String?, since: Long, until: Long, limit: Int): List<IngestedItemEntity> {
        failWith?.let { throw it }
        lastTerm = term; lastSource = source; lastSince = since; lastUntil = until; lastLimit = limit
        return items.take(limit)
    }

    override suspend fun item(id: Long): IngestedItemEntity? = items.firstOrNull { it.id == id }
    override suspend fun todos(includeDone: Boolean, limit: Int): List<TodoEntity> {
        lastLimit = limit
        return emptyList()
    }

    override suspend fun points(since: Long, until: Long, limit: Int): List<LocationPointEntity> {
        lastLimit = limit; lastSince = since; lastUntil = until
        return points.take(limit)
    }
}

class McpServerTest {

    private val data = FakeData()
    private val server = McpServer(McpToolRegistry(PersonalTools.all(data, ZoneOffset.UTC)))

    private fun item(id: Long, body: String = "hello", source: String = "SMS") =
        IngestedItemEntity(id = id, source = source, sourceKey = "k$id", sender = "Alice", body = body, timestamp = 1_700_000_000_000L + id)

    private fun rpc(method: String, params: JSONObject? = null, id: Any = 1): JSONObject {
        val req = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method)
        if (params != null) req.put("params", params)
        return JSONObject(runBlocking { server.handle(req.toString()) }!!)
    }

    private fun call(tool: String, args: JSONObject = JSONObject()): JSONObject =
        rpc("tools/call", JSONObject().put("name", tool).put("arguments", args))

    private fun text(resp: JSONObject): String =
        resp.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")

    private fun errorCode(resp: JSONObject): Int = resp.getJSONObject("error").getInt("code")

    @Test
    fun toolsListExposesSchemas() {
        val tools = rpc("tools/list").getJSONObject("result").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertEquals(
            listOf("personal_sources", "personal_search", "personal_recent", "personal_table", "personal_get", "todos_list", "location_history"),
            names
        )
        for (i in 0 until tools.length()) {
            val t = tools.getJSONObject(i)
            assertTrue(t.getString("description").isNotBlank())
            val schema = t.getJSONObject("inputSchema")
            assertEquals("object", schema.getString("type"))
            assertTrue(schema.has("properties"))
        }
        val search = (0 until tools.length()).map { tools.getJSONObject(it) }.first { it.getString("name") == "personal_search" }
        val required = search.getJSONObject("inputSchema").getJSONArray("required")
        assertEquals("query", required.getString(0))
        assertEquals(50, search.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject("limit").getInt("maximum"))
    }

    @Test
    fun personalTableRendersMarkdownAndCapsLimit() {
        data.items = (1L..60L).map { item(it, body = "line one\nwith | pipe") }
        val out = text(call("personal_table", JSONObject().put("source", "SMS").put("limit", 3)))
        assertTrue(out.startsWith("| date | from/title | preview |"))
        assertTrue(out.contains("Alice"))
        assertTrue(out.contains("line one with / pipe"))
        assertEquals(3, data.lastLimit)
        assertEquals("SMS", data.lastSource)
        text(call("personal_table", JSONObject().put("source", "SMS")))
        assertEquals(20, data.lastLimit)
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_table")))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_table", JSONObject().put("source", "NOPE"))))
    }

    @Test
    fun missingOrWrongTypedArgsAreInvalidParams() {
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search")))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", 5))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("limit", "abc"))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("limit", 0))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("limit", 1.5))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("bogus", 1))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("source", "FAX"))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "x").put("since", "not-a-date"))))
        assertEquals(
            McpServer.INVALID_PARAMS,
            errorCode(call("personal_search", JSONObject().put("query", "x").put("since", "2026-05-02").put("until", "2026-05-01")))
        )
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_get")))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_get", JSONObject().put("id", -3))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_sources", JSONObject().put("x", 1))))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("personal_search", JSONObject().put("query", "q".repeat(500)))))
    }

    @Test
    fun dateParsingAcceptsIsoAndEpoch() {
        call("personal_search", JSONObject().put("query", "x").put("since", "2026-01-01").put("until", "2026-01-01"))
        assertEquals(1767225600000L, data.lastSince)
        assertEquals(1767225600000L + 86_400_000L - 1, data.lastUntil)
        call("personal_search", JSONObject().put("query", "x").put("since", 1000).put("until", "2000"))
        assertEquals(1000L, data.lastSince)
        assertEquals(2000L, data.lastUntil)
        call("personal_search", JSONObject().put("query", "x").put("since", "2026-01-01T00:00:00Z"))
        assertEquals(1767225600000L, data.lastSince)
    }

    @Test
    fun limitsDefaultAndCap() {
        call("personal_search", JSONObject().put("query", "x"))
        assertEquals(20, data.lastLimit)
        call("personal_search", JSONObject().put("query", "x").put("limit", 1000))
        assertEquals(50, data.lastLimit)
        call("personal_recent", JSONObject().put("limit", 9999))
        assertEquals(50, data.lastLimit)
        assertNull(data.lastTerm)
        call("personal_recent", JSONObject().put("source", "call"))
        assertEquals("CALL", data.lastSource)
        assertEquals(20, data.lastLimit)
        call("location_history", JSONObject().put("limit", 500))
        assertEquals(100, data.lastLimit)
        call("todos_list", JSONObject().put("limit", 500))
        assertEquals(100, data.lastLimit)
    }

    @Test
    fun outputIsCappedWithNote() {
        data.items = (1L..50L).map { item(it, body = "x".repeat(3000)) }
        val out = text(call("personal_search", JSONObject().put("query", "x").put("limit", 50)))
        assertTrue(out.length <= McpLimits.MAX_OUTPUT_CHARS)
        assertTrue(out.contains("truncated"))
        // A short result is left alone.
        data.items = listOf(item(1))
        val short = text(call("personal_recent"))
        assertFalse(short.contains("truncated"))
        assertTrue(short.contains("#1"))
    }

    @Test
    fun getTruncatesBodyTo2000() {
        data.items = listOf(item(7, body = "b".repeat(5000)))
        val out = text(call("personal_get", JSONObject().put("id", 7)))
        assertTrue(out.contains("b".repeat(2000)))
        assertFalse(out.contains("b".repeat(2001)))
        assertTrue(out.contains("body truncated"))
        assertTrue(text(call("personal_get", JSONObject().put("id", 99))).contains("No item"))
    }

    @Test
    fun sourcesReportsCountsAndRange() {
        data.stats = listOf(SourceStat("SMS", 3, 1_700_000_000_000L, 1_700_086_400_000L))
        val out = text(call("personal_sources"))
        assertTrue(out.contains("3 item(s)"))
        assertTrue(out.contains("2023-11-14"))
    }

    @Test
    fun unknownToolAndMethodAreErrors() {
        assertEquals(McpServer.INVALID_PARAMS, errorCode(call("nope")))
        assertEquals(McpServer.METHOD_NOT_FOUND, errorCode(rpc("resources/list")))
        assertEquals(McpServer.INVALID_PARAMS, errorCode(rpc("tools/call", JSONObject())))
        assertEquals(
            McpServer.INVALID_PARAMS,
            errorCode(rpc("tools/call", JSONObject().put("name", "personal_sources").put("arguments", "str")))
        )
    }

    @Test
    fun malformedRequestsNeverThrow() {
        val bad = runBlocking { server.handle("{not json") }!!
        assertEquals(McpServer.PARSE_ERROR, JSONObject(bad).getJSONObject("error").getInt("code"))
        val noVersion = runBlocking { server.handle("""{"id":1,"method":"tools/list"}""") }!!
        assertEquals(McpServer.INVALID_REQUEST, JSONObject(noVersion).getJSONObject("error").getInt("code"))
        val badId = runBlocking { server.handle("""{"jsonrpc":"2.0","id":[1],"method":"tools/list"}""") }!!
        assertEquals(McpServer.INVALID_REQUEST, JSONObject(badId).getJSONObject("error").getInt("code"))
        // Notifications get no response.
        assertNull(runBlocking { server.handle("""{"jsonrpc":"2.0","method":"tools/list"}""") })
    }

    @Test
    fun toolFailureIsReportedWithoutLeakingMessage() {
        data.failWith = IllegalStateException("secret user content")
        val resp = call("personal_sources")
        val result = resp.getJSONObject("result")
        assertTrue(result.getBoolean("isError"))
        assertFalse(resp.toString().contains("secret user content"))
    }

    @Test
    fun responseEchoesRequestId() {
        assertEquals("abc", rpc("tools/list", id = "abc").getString("id"))
        assertEquals(42, rpc("ping", id = 42).getInt("id"))
    }
}
