package ai.alal.app.search

import ai.alal.app.repository.Bm25

/** What a search result is, in the order the groups are shown. */
enum class SearchType(val label: String) {
    CHAT("Chats"),
    TASK("Agent tasks"),
    MEMORY("Memory"),
    LIBRARY("Library"),
    PROJECT("Projects")
}

/** Something that can be found. [ref] is what the app needs to jump to it (a chat id, a task id…). */
data class SearchDoc(val type: SearchType, val ref: String, val title: String, val text: String, val date: Long)

data class SearchResult(val type: SearchType, val ref: String, val title: String, val snippet: String, val date: Long)

/**
 * Search over what is stored on this phone. Nothing is sent anywhere and this is not web search.
 * Each type is ranked on its own with BM25; things that only contain the typed text as part of a
 * longer word or name (which BM25 cannot see) follow, newest first.
 */
object GlobalSearch {
    const val MIN_QUERY = 2
    const val PER_TYPE = 20
    private const val SNIPPET = 140
    private const val LEAD = 40
    private val spaces = Regex("\\s+")

    fun search(rawQuery: String, docs: List<SearchDoc>, perType: Int = PER_TYPE): Map<SearchType, List<SearchResult>> {
        val query = rawQuery.trim()
        val out = LinkedHashMap<SearchType, List<SearchResult>>()
        if (query.length < MIN_QUERY) return out
        val needle = query.lowercase()
        for (type in SearchType.entries) {
            val mine = docs.filter { it.type == type }
            if (mine.isEmpty()) continue
            val ranked = Bm25.rank(query, mine.mapIndexed { i, d -> Bm25.Doc(i, d.text, d.title) }, perType, relativeFloor = 0.15)
                .map { mine[it.key] }
            val seen = ranked.toHashSet()
            val plain = mine.asSequence()
                .filter { it !in seen && (it.title.lowercase().contains(needle) || it.text.lowercase().contains(needle)) }
                .sortedByDescending { it.date }
            // A chat or project can match through many of its messages or notes: show it once.
            val results = (ranked.asSequence() + plain).distinctBy { it.ref }.take(perType)
                .map { SearchResult(type, it.ref, it.title, snippet(it.text, query), it.date) }.toList()
            if (results.isNotEmpty()) out[type] = results
        }
        return out
    }

    /** One line of [text] around the first place the query (or one of its words) appears. */
    fun snippet(text: String, query: String): String {
        val flat = text.replace(spaces, " ").trim()
        if (flat.length <= SNIPPET) return flat
        val lower = flat.lowercase()
        val words = listOf(query.trim().lowercase()) + query.lowercase().split(spaces).filter { it.length > 2 }
        val at = words.asSequence().filter { it.isNotEmpty() }.map { lower.indexOf(it) }.firstOrNull { it >= 0 } ?: 0
        var start = (at - LEAD).coerceAtLeast(0)
        if (start > 0) flat.indexOf(' ', start).let { if (it in 0 until at) start = it + 1 }
        val end = (start + SNIPPET).coerceAtMost(flat.length)
        return (if (start > 0) "…" else "") + flat.substring(start, end).trim() + (if (end < flat.length) "…" else "")
    }
}
