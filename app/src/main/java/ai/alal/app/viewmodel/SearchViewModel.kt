package ai.alal.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.data.AppDatabase
import ai.alal.app.library.LibrarySource
import ai.alal.app.search.GlobalSearch
import ai.alal.app.search.SearchDoc
import ai.alal.app.search.SearchResult
import ai.alal.app.search.SearchType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Search across what is stored on this phone. The searchable text is read from the encrypted
 * database once when the screen opens and held in memory only while it is open. Queries and
 * results are never logged or stored.
 */
class SearchViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.getInstance(app)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _results = MutableStateFlow<Map<SearchType, List<SearchResult>>>(emptyMap())
    val results: StateFlow<Map<SearchType, List<SearchResult>>> = _results.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val docs = viewModelScope.async(Dispatchers.IO) {
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    private var job: Job? = null

    fun setQuery(text: String) {
        _query.value = text.take(MAX_QUERY)
        job?.cancel()
        if (text.trim().length < GlobalSearch.MIN_QUERY) {
            _results.value = emptyMap(); _busy.value = false
            return
        }
        _busy.value = true
        job = viewModelScope.launch {
            delay(TYPING_PAUSE_MS)
            val all = docs.await()
            _results.value = withContext(Dispatchers.Default) { GlobalSearch.search(_query.value, all) }
            _busy.value = false
        }
    }

    private suspend fun load(): List<SearchDoc> {
        val out = ArrayList<SearchDoc>()
        val sessions = db.messageDao().getAllSessions().first()
        val titles = sessions.associate { it.id to it.title }
        sessions.forEach { out += SearchDoc(SearchType.CHAT, it.id, it.title, it.title, it.timestamp) }
        db.messageDao().recentMessages(MAX_MESSAGES).forEach { m ->
            val title = titles[m.sessionId] ?: return@forEach
            out += SearchDoc(SearchType.CHAT, m.sessionId, title, m.text, m.timestamp)
        }
        db.agentDao().recentTasks(MAX_TASKS).first().forEach { t ->
            out += SearchDoc(SearchType.TASK, t.id.toString(), t.goal.lineSequence().firstOrNull().orEmpty().take(80), t.goal + "\n" + t.result.orEmpty(), t.updatedAt)
        }
        db.agentDao().allMemories().forEach { m ->
            out += SearchDoc(SearchType.MEMORY, m.id.toString(), "Memory", m.text, m.updatedAt)
        }
        val library = LibrarySource.load(getApplication())
        library.items.forEach { out += SearchDoc(SearchType.LIBRARY, it.key, it.title, it.detail, it.date) }
        val projectDao = db.projectDao()
        val notes = projectDao.notes().first().groupBy { it.projectId }
        val files = projectDao.files().first().groupBy { it.projectId }
        library.projects.forEach { p ->
            val text = buildString {
                append(p.instructions)
                notes[p.id]?.forEach { append('\n').append(it.text) }
                files[p.id]?.forEach { append('\n').append(it.name) }
            }
            out += SearchDoc(SearchType.PROJECT, p.id.toString(), p.name, text.ifBlank { p.name }, p.updatedAt)
        }
        return out
    }

    private companion object {
        const val MAX_QUERY = 120
        const val MAX_MESSAGES = 5_000
        const val MAX_TASKS = 200
        const val TYPING_PAUSE_MS = 250L
    }
}
