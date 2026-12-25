package ai.alal.app.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.data.AgentTaskEntity
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.ProjectChatEntity
import ai.alal.app.data.ProjectEntity
import ai.alal.app.data.ProjectFileEntity
import ai.alal.app.data.ProjectNoteEntity
import ai.alal.app.data.ProjectTaskEntity
import ai.alal.app.projects.ProjectStore
import ai.alal.app.projects.ProjectText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Projects screen state. Everything is read from and written to the encrypted database. */
class ProjectsViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.getInstance(app)
    private val dao = db.projectDao()

    private fun <T> Flow<List<T>>.held(): StateFlow<List<T>> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val projects: StateFlow<List<ProjectEntity>> = dao.projects().held()
    val chatLinks: StateFlow<List<ProjectChatEntity>> = dao.chatLinks().held()
    val taskLinks: StateFlow<List<ProjectTaskEntity>> = dao.taskLinks().held()
    val files: StateFlow<List<ProjectFileEntity>> = dao.files().held()
    val notes: StateFlow<List<ProjectNoteEntity>> = dao.notes().held()
    val chats: StateFlow<List<ChatSessionEntity>> = db.messageDao().getAllSessions().held()
    val tasks: StateFlow<List<AgentTaskEntity>> = db.agentDao().recentTasks(100).held()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    fun clearNotice() { _notice.value = null }

    init {
        // Links to chats and tasks that were deleted elsewhere are dropped quietly.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { dao.dropDeadChatLinks(); dao.dropDeadTaskLinks() }
        }
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProjectStore.ProjectException) {
                _notice.value = e.message
            } catch (e: Exception) {
                _notice.value = "That did not work. Nothing was changed."
            }
        }
    }

    fun create(name: String, onCreated: (Long) -> Unit = {}) = run {
        val id = ProjectStore.create(dao, name)
        viewModelScope.launch(Dispatchers.Main) { onCreated(id) }
    }

    fun rename(id: Long, name: String) = run { ProjectStore.rename(dao, id, name) }
    fun delete(id: Long) = run { ProjectStore.delete(dao, id) }

    fun setInstructions(id: Long, text: String) = run {
        dao.setInstructions(id, ProjectText.cleanInstructions(text), System.currentTimeMillis())
    }

    fun moveChat(sessionId: String, projectId: Long?) = run { ProjectStore.moveChat(dao, sessionId, projectId) }
    fun moveTask(taskId: Long, projectId: Long?) = run { ProjectStore.moveTask(dao, taskId, projectId) }
    fun addNote(projectId: Long, text: String) = run { ProjectStore.addNote(dao, projectId, text) }
    fun deleteNote(id: Long) = run { dao.deleteNote(id) }
    fun deleteFile(id: Long) = run { dao.deleteFile(id) }

    /** Reads a text file the user picked and stores its text with the project. */
    fun addFile(projectId: Long, uri: Uri) = run {
        val resolver = getApplication<Application>().contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "file"
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(MAX_READ_BYTES)
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            buf.copyOf(n)
        } ?: throw ProjectStore.ProjectException("The file could not be opened.")
        ProjectStore.addFile(dao, projectId, name, String(bytes, Charsets.UTF_8))
    }

    private companion object {
        /** More than the stored text can hold; the rest of a longer file is not read. */
        const val MAX_READ_BYTES = 4 * ProjectText.MAX_FILE_CHARS
    }
}
