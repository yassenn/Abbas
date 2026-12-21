package ai.alal.app.mcp

import org.json.JSONObject

data class PlanItem(val text: String, val done: Boolean)

/** What a task has done so far, read off its step log: plan progress, what it read, what it made. */
data class TaskSummary(val plan: List<PlanItem>, val sources: List<String>, val artifacts: List<String>) {
    val isEmpty: Boolean get() = plan.isEmpty() && sources.isEmpty() && artifacts.isEmpty()
}

/**
 * Builds the summary from the steps alone, so it works for live runs and past ones. A plan line
 * that names a tool is ticked when that tool has run successfully, in plan order; a line that
 * names no tool is ticked once a later line is, or when the task has finished.
 */
object TaskSummarizer {
    private val PLAN_LINE = Regex("^\\s*(?:\\d{1,2}[.)]|[-*])\\s+(.+)$")
    private val TOOL_TOKEN = Regex("[a-z]+(?:_[a-z]+)+")
    private val REPORT_PATH = Regex("report (.+) \\(\\d+ characters\\)\\.?$")
    private val IMAGE_PATH = Regex("^Saved image (.+) \\(\\d+x\\d+, seed \\d+\\)\\.?$")
    private val FILE_READERS = setOf("read_file", "list_dir", "search_files")
    private val FILE_WRITERS = setOf("write_file", "create_file", "edit_file")
    private const val MAX_LIST = 30

    fun from(steps: List<AgentStep>, finished: Boolean): TaskSummary {
        val done = steps.filter { it.kind == AgentStepKind.TOOL && it.status == AgentStepStatus.DONE }
        return TaskSummary(plan(steps, done, finished), sources(done), artifacts(done))
    }

    private fun plan(steps: List<AgentStep>, done: List<AgentStep>, finished: Boolean): List<PlanItem> {
        val text = steps.firstOrNull { it.kind == AgentStepKind.PLAN && it.status != AgentStepStatus.REJECTED }?.summary ?: return emptyList()
        val raw = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val lines = raw.mapNotNull { PLAN_LINE.matchEntire(it)?.groupValues?.get(1)?.trim() }.ifEmpty { raw }.take(12)
        var pointer = 0
        var blocked = false
        // true/false for a line that names tools, null for one that does not.
        val state = lines.map { line ->
            val named = TOOL_TOKEN.findAll(line).map { it.value }.toSet()
            if (named.isEmpty()) return@map null
            if (blocked) return@map false
            val at = (pointer until done.size).firstOrNull { done[it].toolName in named }
            if (at == null) { blocked = true; false } else { pointer = at + 1; true }
        }
        return lines.mapIndexed { i, line ->
            PlanItem(line, state[i] ?: (finished || (i + 1 until state.size).any { state[it] == true }))
        }
    }

    private fun args(step: AgentStep): JSONObject? = try {
        step.argsJson?.let { JSONObject(it) }
    } catch (e: Exception) {
        null // Long arguments are stored cut short and no longer parse.
    }

    private fun sources(done: List<AgentStep>): List<String> {
        val out = LinkedHashSet<String>()
        for (s in done) {
            val tool = s.toolName ?: continue
            when {
                tool in FILE_READERS -> args(s)?.optString("path")?.takeIf { it.isNotBlank() }?.let { out += it.trim('/') }
                tool == "run_code" -> args(s)?.optJSONArray("files")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { out += it } }
                tool == "recall_memory" -> out += "Memory"
                tool.startsWith("personal_") || tool == "todos_list" || tool == "location_history" -> out += "Phone data ($tool)"
            }
        }
        return out.take(MAX_LIST)
    }

    private fun artifacts(done: List<AgentStep>): List<String> {
        val out = LinkedHashSet<String>()
        for (s in done) {
            when (s.toolName) {
                in FILE_WRITERS -> args(s)?.optString("path")?.takeIf { it.isNotBlank() }?.let { out += it.trim('/') }
                "create_report" -> s.resultSnippet?.let { REPORT_PATH.find(it)?.groupValues?.get(1) }?.let { out += it }
                "generate_image" -> s.resultSnippet?.let { IMAGE_PATH.find(it)?.groupValues?.get(1) }?.let { out += it }
                "move_file" -> args(s)?.let { a ->
                    val from = a.optString("from").trim('/')
                    val to = a.optString("to").trim('/')
                    if (out.remove(from) && to.isNotEmpty()) out += to
                }
                "delete_file" -> args(s)?.optString("path")?.let { out.remove(it.trim('/')) }
            }
        }
        return out.take(MAX_LIST)
    }
}
