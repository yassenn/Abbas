package ai.alal.app.mcp

import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.LocationPointEntity
import ai.alal.app.data.PersonalDao
import ai.alal.app.data.PersonalSource
import ai.alal.app.data.SourceStat
import ai.alal.app.data.TodoEntity
import ai.alal.app.personal.PersonalSummarizer
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Read-only view of the collected personal data; the Room-backed implementation is below. */
interface PersonalDataSource {
    suspend fun sourceStats(): List<SourceStat>

    /** [term] null = no text filter; [source] null = any source. Newest first. */
    suspend fun items(term: String?, source: String?, since: Long, until: Long, limit: Int): List<IngestedItemEntity>

    suspend fun item(id: Long): IngestedItemEntity?
    suspend fun todos(includeDone: Boolean, limit: Int): List<TodoEntity>
    suspend fun points(since: Long, until: Long, limit: Int): List<LocationPointEntity>
}

/**
 * Items for the words of [term]. The exact phrase comes first; when nothing contains it, items
 * with some of the words are returned, those with the most words first, then the newest.
 * [find] looks for one piece of text (null = everything), newest first.
 */
internal suspend fun searchWords(
    term: String?, limit: Int, find: suspend (String?, Int) -> List<IngestedItemEntity>
): List<IngestedItemEntity> {
    val phrase = find(term, limit)
    if (term == null || phrase.isNotEmpty()) return phrase
    val all = term.split(Regex("[^\\p{L}\\p{N}@._+-]+")).map { it.trim('.', '-', '_') }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    // Short words ("to", "la") are in nearly every item.
    val words = all.filter { it.length >= 3 }.ifEmpty { all }.take(MAX_SEARCH_WORDS)
    if (words.isEmpty() || words == listOf(term)) return phrase
    val hits = LinkedHashMap<Long, Pair<IngestedItemEntity, Int>>()
    for (word in words) for (item in find(word, limit * 4)) {
        hits[item.id] = item to (hits[item.id]?.second ?: 0) + 1
    }
    return hits.values.sortedWith(compareByDescending<Pair<IngestedItemEntity, Int>> { it.second }.thenByDescending { it.first.timestamp })
        .take(limit).map { it.first }
}

private const val MAX_SEARCH_WORDS = 6

class RoomPersonalDataSource(private val dao: PersonalDao) : PersonalDataSource {
    override suspend fun sourceStats() = dao.sourceStats()

    override suspend fun items(term: String?, source: String?, since: Long, until: Long, limit: Int) =
        searchWords(term, limit) { t, n -> dao.queryItems(likePattern(t), source, since, until, n) }

    override suspend fun item(id: Long) = dao.itemById(id)
    override suspend fun todos(includeDone: Boolean, limit: Int) = dao.todosForTools(includeDone, limit)
    override suspend fun points(since: Long, until: Long, limit: Int) = dao.pointsBetween(since, until, limit)

    private fun likePattern(term: String?): String {
        if (term == null) return "%"
        val escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "%$escaped%"
    }
}

object PersonalMcp {
    fun create(dao: PersonalDao, zone: ZoneId = ZoneId.systemDefault()): McpServer =
        McpServer(registry(dao, zone))

    /** The same tools as [create], for callers (the agent runtime) that drive the registry directly. */
    fun registry(dao: PersonalDao, zone: ZoneId = ZoneId.systemDefault()): McpToolRegistry =
        McpToolRegistry(PersonalTools.all(RoomPersonalDataSource(dao), zone))
}

object PersonalTools {
    fun all(data: PersonalDataSource, zone: ZoneId = ZoneId.systemDefault()): List<McpTool> = listOf(
        PersonalSourcesTool(data, zone),
        PersonalSearchTool(data, zone),
        PersonalRecentTool(data),
        PersonalTableTool(data, zone),
        PersonalGetTool(data, zone),
        TodosListTool(data, zone),
        LocationHistoryTool(data, zone)
    )
}

// ── Shared helpers ────────────────────────────────────────────────

private fun objectSchema(props: JSONObject, required: List<String> = emptyList()): JSONObject =
    JSONObject()
        .put("type", "object")
        .put("properties", props)
        .put("required", JSONArray(required))
        .put("additionalProperties", false)

private fun prop(type: String, description: String): JSONObject =
    JSONObject().put("type", type).put("description", description)

private fun sourceProp(): JSONObject =
    prop("string", "Only this source.").put("enum", JSONArray(PersonalSource.values().map { it.name }))

private fun timeProp(what: String): JSONObject =
    prop("string", "$what: ISO date/date-time (e.g. 2026-03-01) or epoch milliseconds.")

private fun limitProp(default: Int, cap: Int): JSONObject =
    prop("integer", "Max results (default $default, hard cap $cap).").put("minimum", 1).put("maximum", cap)

private fun formatTime(ms: Long, zone: ZoneId): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US).withZone(zone)
        .format(java.time.Instant.ofEpochMilli(ms))

private fun sourceLabel(name: String): String =
    PersonalSource.values().firstOrNull { it.name == name }?.label ?: name

private fun optSource(args: JSONObject): String? {
    val s = McpArgs.optString(args, "source", 40) ?: return null
    return PersonalSource.values().firstOrNull { it.name.equals(s, ignoreCase = true) }?.name
        ?: throw McpArgException("'source' must be one of ${PersonalSource.values().joinToString(", ") { it.name }}")
}

private fun clip(text: String, max: Int): String =
    if (text.length <= max) text else text.substring(0, max) + "…"

private fun itemLine(item: IngestedItemEntity): String =
    clip("#${item.id} " + PersonalSummarizer.formatItem(item), McpLimits.LINE_CHARS)

private fun itemList(items: List<IngestedItemEntity>): String =
    if (items.isEmpty()) "No matching items." else "${items.size} item(s):\n" + items.joinToString("\n") { itemLine(it) }

private fun timeRange(args: JSONObject, zone: ZoneId): Pair<Long, Long> {
    val since = McpArgs.optTime(args, "since", endOfRange = false, zone = zone) ?: 0L
    val until = McpArgs.optTime(args, "until", endOfRange = true, zone = zone) ?: Long.MAX_VALUE
    if (since > until) throw McpArgException("'since' must not be after 'until'")
    return since to until
}

// ── Tools ─────────────────────────────────────────────────────────

class PersonalSourcesTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "personal_sources"
    override val description =
        "Counts of collected personal items per source (SMS, calls, notifications, files, …) with the oldest and newest timestamp."
    override val inputSchema: JSONObject = objectSchema(JSONObject())

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, emptySet())
        val stats = data.sourceStats()
        if (stats.isEmpty()) return "No personal data has been collected yet."
        return stats.sortedBy { it.source }.joinToString("\n") {
            "${sourceLabel(it.source)} (${it.source}): ${it.count} item(s), oldest ${formatTime(it.oldest, zone)}, newest ${formatTime(it.newest, zone)}"
        }
    }
}

class PersonalSearchTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "personal_search"
    override val description =
        "Search collected personal items (title, body, sender) by text, optionally by source and date range. Newest first."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject()
            .put("query", prop("string", "Text to look for (max ${McpLimits.MAX_QUERY_CHARS} chars)."))
            .put("source", sourceProp())
            .put("since", timeProp("Earliest time"))
            .put("until", timeProp("Latest time"))
            .put("limit", limitProp(McpLimits.DEFAULT_LIMIT, McpLimits.ITEM_CAP)),
        listOf("query")
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("query", "source", "since", "until", "limit"))
        val query = McpArgs.requireString(args, "query")
        val source = optSource(args)
        val (since, until) = timeRange(args, zone)
        val limit = McpArgs.optLimit(args, McpLimits.DEFAULT_LIMIT, McpLimits.ITEM_CAP)
        return itemList(data.items(query, source, since, until, limit))
    }
}

class PersonalRecentTool(private val data: PersonalDataSource) : McpTool {
    override val name = "personal_recent"
    override val description = "The most recent collected personal items, optionally from one source."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject()
            .put("source", sourceProp())
            .put("limit", limitProp(McpLimits.DEFAULT_LIMIT, McpLimits.ITEM_CAP))
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("source", "limit"))
        val source = optSource(args)
        val limit = McpArgs.optLimit(args, McpLimits.DEFAULT_LIMIT, McpLimits.ITEM_CAP)
        return itemList(data.items(null, source, 0L, Long.MAX_VALUE, limit))
    }
}

class PersonalTableTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "personal_table"
    override val description =
        "Markdown table (date | from/title | preview) of collected items of one source, newest first, optionally within a date range."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject()
            .put("source", sourceProp().put("description", "Source to tabulate."))
            .put("since", timeProp("Earliest time"))
            .put("until", timeProp("Latest time"))
            .put("limit", limitProp(20, McpLimits.ITEM_CAP)),
        listOf("source")
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("source", "since", "until", "limit"))
        McpArgs.requireString(args, "source")
        val source = optSource(args)
        val (since, until) = timeRange(args, zone)
        val limit = McpArgs.optLimit(args, 20, McpLimits.ITEM_CAP)
        val items = data.items(null, source, since, until, limit)
        if (items.isEmpty()) return "No matching items."
        val sb = StringBuilder("| date | from/title | preview |\n|---|---|---|\n")
        var shown = 0
        for (it in items) {
            val who = cell(it.sender ?: it.title ?: it.app ?: "", 40)
            val row = "| ${formatTime(it.timestamp, zone)} | $who | ${cell(it.body, 100)} |\n"
            if (sb.length + row.length > McpLimits.MAX_OUTPUT_CHARS - 80) break
            sb.append(row)
            shown++
        }
        sb.append("($shown of ${items.size} row(s) shown)")
        return sb.toString()
    }

    private fun cell(text: String, max: Int): String =
        clip(text.replace('\n', ' ').replace('\r', ' ').replace("|", "/").trim(), max)
}

class PersonalGetTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "personal_get"
    override val description =
        "Fetch one collected item by id (as shown by the other tools); the body is cut to ${McpLimits.GET_BODY_CHARS} characters."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject().put("id", prop("integer", "Item id.").put("minimum", 1)),
        listOf("id")
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("id"))
        val id = McpArgs.requireId(args)
        val item = data.item(id) ?: return "No item with id $id."
        val body = if (item.body.length > McpLimits.GET_BODY_CHARS) {
            item.body.substring(0, McpLimits.GET_BODY_CHARS) + "… [body truncated]"
        } else item.body
        return "#${item.id} ${PersonalSummarizer.formatItem(item.copy(body = body))}\n(${formatTime(item.timestamp, zone)})"
    }
}

class TodosListTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "todos_list"
    override val description = "The user's to-dos (open ones by default)."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject()
            .put("include_done", prop("boolean", "Also list completed to-dos (default false)."))
            .put("limit", limitProp(50, McpLimits.TIME_SERIES_CAP))
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("include_done", "limit"))
        val includeDone = McpArgs.optBoolean(args, "include_done", false)
        val limit = McpArgs.optLimit(args, 50, McpLimits.TIME_SERIES_CAP)
        val todos = data.todos(includeDone, limit)
        if (todos.isEmpty()) return "No to-dos."
        return todos.joinToString("\n") {
            val due = it.dueAt?.let { d -> " (due ${formatTime(d, zone)})" } ?: ""
            "${if (it.done) "[x]" else "[ ]"} #${it.id} ${clip(it.text.replace('\n', ' '), McpLimits.LINE_CHARS)}$due"
        }
    }
}

class LocationHistoryTool(private val data: PersonalDataSource, private val zone: ZoneId) : McpTool {
    override val name = "location_history"
    override val description = "Recorded location fixes (newest first), optionally within a date range."
    override val inputSchema: JSONObject = objectSchema(
        JSONObject()
            .put("since", timeProp("Earliest time"))
            .put("until", timeProp("Latest time"))
            .put("limit", limitProp(50, McpLimits.TIME_SERIES_CAP))
    )

    override suspend fun call(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("since", "until", "limit"))
        val (since, until) = timeRange(args, zone)
        val limit = McpArgs.optLimit(args, 50, McpLimits.TIME_SERIES_CAP)
        val points = data.points(since, until, limit)
        if (points.isEmpty()) return "No location history in that range."
        return points.joinToString("\n") {
            String.format(Locale.US, "%s %.4f,%.4f (±%.0f m)", formatTime(it.time, zone), it.latitude, it.longitude, it.accuracy)
        }
    }
}
