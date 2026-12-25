package ai.alal.app.personal

import ai.alal.app.data.IngestedItemEntity

/**
 * The desktop's stand-in for the Android app's PersonalSummarizer, which reads phone data
 * (messages, calls, notifications) and cannot be built here. The shared SummaryManager only
 * needs these two functions from it, and only for summaries of phone data, which the
 * desktop does not have.
 */
object PersonalSummarizer {
    internal fun systemPrompt(): String =
        "You summarize recent activity. Use only the text you are given. " +
            "Reply with a markdown bullet list, one idea per line, and nothing else."

    internal fun formatItem(item: IngestedItemEntity): String =
        listOfNotNull(item.sender, item.title, item.body).joinToString(": ")
}
