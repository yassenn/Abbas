package ai.alal.desktop.docs

import ai.alal.app.data.DigestEntity
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.SummaryOrigin
import ai.alal.app.personal.BuiltInPrompts
import ai.alal.app.personal.PromptSpec
import ai.alal.app.personal.PromptTemplate
import ai.alal.app.personal.SummaryException
import ai.alal.app.personal.SummaryGenerator
import ai.alal.app.personal.SummaryManager
import ai.alal.app.viewmodel.splitThinking
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.data.DesktopKnowledgeDao
import ai.alal.desktop.data.DesktopMessageDao
import ai.alal.desktop.data.DesktopSummaryStore

/** Writes summary text with the loaded model. [contextTokens] is the model's window. */
class EngineSummaryGenerator(private val engine: ChatEngine, contextTokens: Int) : SummaryGenerator {
    // About three characters per token, leaving room for the instructions and the reply.
    override val charBudget: Int = ((contextTokens - REPLY_TOKENS - 300) * 3).coerceIn(1_500, 24_000)

    override suspend fun generate(system: String, prompt: String): String {
        engine.reset()
        val raw = StringBuilder()
        engine.reply(listOf("system" to system, "user" to prompt), maxTokens = REPLY_TOKENS, temperature = 0.3f)
            .collect { raw.append(it) }
        val markers = engine.thinkingMarkers()
        val split = splitThinking(raw.toString(), markers.start, markers.ends, markers.supported)
        // A model that never ended its reasoning wrote the summary there.
        return (if (split.text.isBlank() && !split.closed) split.thought.orEmpty() else split.text).trim()
    }

    private companion object {
        const val REPLY_TOKENS = 700
    }
}

/**
 * Summaries of a document or of a conversation. The prompts, the cutting into parts that
 * fit the model and the merging of the parts are the Android app's (SummaryPrompts and
 * SummaryManager); this class only chooses what text goes in and where the result is kept.
 */
class Summaries(
    private val store: DesktopSummaryStore,
    private val knowledge: DesktopKnowledgeDao,
    private val messages: DesktopMessageDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun list(): List<DigestEntity> = store.list()

    suspend fun ofDocument(
        docId: Long, generator: SummaryGenerator,
        spec: PromptSpec = BuiltInPrompts.SUMMARIZE, onProgress: (String) -> Unit = {},
    ): Long {
        val document = knowledge.getDocument(docId) ?: throw SummaryException("That document is no longer in Alal")
        val parts = knowledge.getChunksForDocOnce(docId).map { it.text }
        if (parts.isEmpty()) throw SummaryException("“${document.title}” has no text to summarize")
        return write(parts, "${spec.label} of ${document.title}", "$DOCUMENT:$docId", spec, generator, onProgress)
    }

    suspend fun ofConversation(
        sessionId: String, title: String, generator: SummaryGenerator,
        spec: PromptSpec = BuiltInPrompts.SUMMARIZE, onProgress: (String) -> Unit = {},
    ): Long {
        val turns = messages.messages(sessionId).filter { it.text.isNotBlank() }
            .map { (if (it.isUser) "User: " else "Assistant: ") + it.text.trim() }
        if (turns.isEmpty()) throw SummaryException("This conversation has nothing to summarize yet")
        return write(turns, "${spec.label} of $title", "$CONVERSATION:$sessionId", spec, generator, onProgress)
    }

    /**
     * What the mail in [items] says and asks for. Mail is written by strangers: it goes to the model
     * as marked data under the shared PromptTemplate, and all that comes back is text that is saved.
     */
    suspend fun ofMail(items: List<IngestedItemEntity>, generator: SummaryGenerator, onProgress: (String) -> Unit = {}): Long {
        if (items.isEmpty()) throw SummaryException("There is no mail to summarize")
        val parts = items.map { "From ${it.sender ?: "Unknown sender"} (${it.app.orEmpty()}): ${it.body}" }
        val title = "Email summary, ${items.size} ${if (items.size == 1) "message" else "messages"}"
        return write(parts, title, SummaryOrigin.ITEMS, MAIL, generator, onProgress, items.minOf { it.timestamp }, items.maxOf { it.timestamp })
    }

    suspend fun rename(id: Long, title: String) = manager(NO_MODEL).rename(id, title)

    suspend fun delete(id: Long) = manager(NO_MODEL).delete(id)

    private suspend fun write(
        sections: List<String>, title: String, sourceRef: String, spec: PromptSpec,
        generator: SummaryGenerator, onProgress: (String) -> Unit, from: Long? = null, to: Long? = null,
    ): Long {
        val instruction = spec.instruction
        val text = manager(generator).reduce(
            sections, PromptTemplate.system(instruction), PromptTemplate.frame(instruction, ""), onProgress,
            frame = { PromptTemplate.frame(instruction, it) }, part = { PromptTemplate.frame(instruction, it) },
        ).trim()
        if (text.isEmpty()) throw SummaryException("The model wrote nothing. Try again, or load a larger model.")
        val now = clock()
        return store.create(
            DigestEntity(
                createdAt = now, periodStart = from ?: now, periodEnd = to ?: now, itemCount = sections.size,
                summary = text, title = title.take(MAX_TITLE), updatedAt = now, sourceRef = sourceRef, prompt = instruction,
            ),
            emptyList(),
        )
    }

    private fun manager(generator: SummaryGenerator) = SummaryManager(store, generator, clock)

    companion object {
        /** What a summary was made from, kept in the Android table's `sourceRef` column. */
        const val DOCUMENT = "document"
        const val CONVERSATION = "conversation"
        const val MAX_TITLE = 120

        private val MAIL = PromptSpec(
            "Email summary",
            "Summarize these emails, most important first, one short bullet per email or thread, starting with the sender. " +
                "Keep names, dates and amounts. End with a list of what the reader has to do, with dates, if anything.",
        )

        private val NO_MODEL = object : SummaryGenerator {
            override val charBudget = 0
            override suspend fun generate(system: String, prompt: String): String = throw SummaryException("No model is loaded")
        }
    }
}
