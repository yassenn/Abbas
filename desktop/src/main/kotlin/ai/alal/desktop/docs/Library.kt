package ai.alal.desktop.docs

import ai.alal.app.data.DigestEntity
import ai.alal.app.data.DocumentWithChunkCount
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.data.DesktopKnowledgeDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LibraryState(
    /** Newest first. */
    val documents: List<DocumentWithChunkCount> = emptyList(),
    val summaries: List<DigestEntity> = emptyList(),
    /** What is being added right now, in words for the person. */
    val working: String? = null,
    /** What went wrong, in words for the person. */
    val problem: String? = null,
    /** The summary that was written last in this run of the app. */
    val newSummary: Long? = null,
)

/**
 * Everything the Documents screen does, without any UI: add files, list, rename and delete
 * documents, and write summaries with the loaded model.
 */
class Library(
    private val knowledge: DesktopKnowledgeDao,
    private val summaries: Summaries,
    private val chat: ChatController,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    init {
        scope.launch { refresh() }
    }

    /** Reads the lists again, after a summary was written elsewhere. */
    fun reload() { scope.launch { refresh() } }

    /** Adds files one after another. A file that cannot be read is named in [LibraryState.problem]. */
    fun add(files: List<File>) {
        if (files.isEmpty() || _state.value.working != null) return
        _state.update { it.copy(working = "Adding ${files.first().name}…", problem = null) }
        scope.launch {
            val problems = mutableListOf<String>()
            for (file in files) {
                _state.update { it.copy(working = "Adding ${file.name}…") }
                try {
                    withContext(io) { DocumentImport.add(knowledge, file, clock()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: DocumentException) {
                    problems += e.message ?: "“${file.name}” could not be added."
                } catch (e: Exception) {
                    problems += "“${file.name}” could not be added."
                }
                refresh()
            }
            _state.update { it.copy(working = null, problem = problems.takeIf { p -> p.isNotEmpty() }?.joinToString("\n")) }
        }
    }

    fun rename(docId: Long, title: String) {
        val clean = clean(title)
        if (clean.isEmpty()) return
        scope.launch {
            withContext(io) { knowledge.rename(docId, clean) }
            refresh()
        }
    }

    /** Removes a document and its text from Alal. The original file is not touched. */
    fun delete(docId: Long) {
        scope.launch {
            withContext(io) { knowledge.deleteDocumentById(docId) }
            refresh()
        }
    }

    /** The text of a document, in the parts it is kept in. */
    suspend fun parts(docId: Long): List<String> = withContext(io) { knowledge.getChunksForDocOnce(docId).map { it.text } }

    /** @return false when no model is loaded or it is busy */
    fun summarizeDocument(docId: Long, title: String): Boolean =
        summarize("Summarizing “$title”") { generator, progress -> summaries.ofDocument(docId, generator, onProgress = progress) }

    /** @return false when no model is loaded or it is busy */
    fun summarizeConversation(sessionId: String, title: String): Boolean =
        summarize("Summarizing “$title”") { generator, progress -> summaries.ofConversation(sessionId, title, generator, onProgress = progress) }

    fun renameSummary(id: Long, title: String) {
        val clean = clean(title)
        if (clean.isEmpty()) return
        scope.launch {
            withContext(io) { summaries.rename(id, clean) }
            refresh()
        }
    }

    fun deleteSummary(id: Long) {
        scope.launch {
            withContext(io) { summaries.delete(id) }
            _state.update { if (it.newSummary == id) it.copy(newSummary = null) else it }
            refresh()
        }
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    /** The person has seen the summary that was written last. */
    fun seenNewSummary() = _state.update { it.copy(newSummary = null) }

    private fun summarize(label: String, write: suspend (EngineSummaryGenerator, (String) -> Unit) -> Long): Boolean {
        val started = chat.runTask(label) { engine, model ->
            val id = withContext(io) { write(EngineSummaryGenerator(engine, model.contextTokens)) { } }
            refresh()
            _state.update { it.copy(newSummary = id) }
        }
        if (!started) {
            _state.update { it.copy(problem = "A summary needs a loaded model that is not busy. Load a model, or wait until it has finished writing.") }
        }
        return started
    }

    private suspend fun refresh() {
        val (documents, written) = withContext(io) { knowledge.documents() to summaries.list() }
        _state.update { it.copy(documents = documents, summaries = written) }
    }

    private fun clean(title: String) = title.replace(Regex("\\s+"), " ").trim().take(Summaries.MAX_TITLE)
}
