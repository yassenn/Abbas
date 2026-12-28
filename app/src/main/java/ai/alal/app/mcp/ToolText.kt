package ai.alal.app.mcp

import ai.alal.app.core.takeWhole

/** Text that goes back to the model around tool calls. Pure Kotlin, unit tested. */
internal object ToolText {
    private const val MAX_TURN = 2_000
    private const val MAX_CALL_TURN = 6_000
    private val tag = Regex("<\\s*(/?)\\s*(tool_result|tool_call)\\b(?:[^<>]{0,100}>)?", RegexOption.IGNORE_CASE)

    /** Breaks every spelling of the tool markers in [text], so data can neither close its block nor look like a call. */
    fun defuse(text: String): String = tag.replace(text) { "[${it.groupValues[1]}${it.groupValues[2].lowercase()}]" }

    /** Breaks the <<<...>>> markers that fence untrusted blocks. */
    fun unfence(text: String): String = text.replace("<<<", "\u2039\u2039\u2039").replace(">>>", "\u203A\u203A\u203A")

    /** The model's own turn as it is kept: shortened, but never without the call it made. */
    fun remembered(reply: String): String {
        val text = reply.trim()
        if (text.length <= MAX_TURN) return text
        val call = text.indexOf(ToolCallParser.OPEN)
        return if (call < 0) text.takeWhole(MAX_TURN) else text.substring(call).takeWhole(MAX_CALL_TURN)
    }
}
