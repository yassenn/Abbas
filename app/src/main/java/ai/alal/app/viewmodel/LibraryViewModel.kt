package ai.alal.app.viewmodel

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.agent.ImageGallery
import ai.alal.app.agent.toStep
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.ProjectEntity
import ai.alal.app.library.LibraryIndex
import ai.alal.app.library.LibraryItem
import ai.alal.app.library.LibraryKind
import ai.alal.app.library.TaskFiles
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.TaskSummarizer
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.app.repository.KnowledgeRepository
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.repository.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Text shown when a document, project file or skill is opened. */
data class LibraryText(val title: String, val body: String)

/**
 * Library screen state. The list is an index over what already exists on the phone (workspace
 * files, the image gallery, the encrypted database); nothing is copied and nothing leaves the app
 * unless the user shares or saves an item themselves.
 */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.getInstance(app)
    private val agentDao = db.agentDao()
    private val projectDao = db.projectDao()
    private val knowledgeDao = db.knowledgeDao()
    private val workspace = WorkspaceStore.get(app)

    private val _items = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = _items.asStateFlow()
    private val _projects = MutableStateFlow<List<ProjectEntity>>(emptyList())
    val projects: StateFlow<List<ProjectEntity>> = _projects.asStateFlow()
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    private val _text = MutableStateFlow<LibraryText?>(null)
    val text: StateFlow<LibraryText?> = _text.asStateFlow()
    private val _image = MutableStateFlow<Bitmap?>(null)
    val image: StateFlow<Bitmap?> = _image.asStateFlow()

    fun clearNotice() { _notice.value = null }
    fun closeText() { _text.value = null }
    fun closeImage() { _image.value = null }

    /** Agent files deleted here: the step log still names them, so they are kept out of the list. */
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    init { reload() }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = "That did not work. Nothing was changed."
            }
        }
    }

    fun reload() = run {
        try {
            val projects = projectDao.allProjects()
            val projectName = projects.associate { it.id to it.name }
            val taskProject = projectDao.taskLinks().first().associate { it.taskId to it.projectId }
            val chatProject = projectDao.chatLinks().first().associate { it.sessionId to it.projectId }

            val tasks = agentDao.recentTasks(MAX_TASKS).first().mapNotNull { t ->
                val steps = agentDao.stepsFor(t.id).map { it.toStep() }
                val paths = TaskSummarizer.from(steps, finished = true).artifacts
                if (paths.isEmpty()) null else TaskFiles(t.id, t.goal, t.updatedAt, paths)
            }
            val out = ArrayList<LibraryItem>()
            out += LibraryIndex.artifacts(tasks, taskProject)
            out += ImageGallery.list(getApplication()).map { LibraryIndex.image(it.id, it.createdAt) }
            out += knowledgeDao.getDocumentsWithChunkCounts().first().map {
                LibraryIndex.chatDocument(it.id, it.title, it.sessionTitle, it.addedAt, it.sessionId?.let(chatProject::get))
            }
            out += projectDao.files().first().map {
                LibraryIndex.projectFile(it.id, it.name, projectName[it.projectId], it.addedAt, it.projectId)
            }
            out += agentDao.allSkills().map {
                LibraryIndex.skill(it.id, it.name, it.description, it.builtIn, it.enabled, it.createdAt)
            }
            _projects.value = projects
            _items.value = out.filter { it.key !in gone }
            _loading.value = false
            dropMissingFiles()
        } finally {
            _loading.value = false
        }
    }

    /**
     * The step log remembers files that were later deleted outside a task. Once the list is on
     * screen, files that are plainly gone are taken off it. A folder that cannot be reached proves
     * nothing, so its files stay listed.
     */
    private suspend fun dropMissingFiles() {
        val fs = try {
            if (workspace.refresh().isEmpty()) return
            SafWorkspaceFs(getApplication(), workspace)
        } catch (e: SecurityException) {
            return
        }
        for (item in _items.value.filter { it.kind == LibraryKind.ARTIFACT }) {
            val missing = try {
                fs.locate(WsPath.parse(item.ref)) == null
            } catch (e: WsException) {
                false
            } catch (e: McpArgException) {
                true
            } catch (e: SecurityException) {
                false
            }
            if (missing) { gone += item.key; _items.value = _items.value.filter { it.key != item.key } }
        }
    }

    private suspend fun locate(path: String) = try {
        workspace.refresh()
        SafWorkspaceFs(getApplication(), workspace).locate(WsPath.parse(path))
    } catch (e: WsException) {
        null
    } catch (e: McpArgException) {
        null
    } catch (e: SecurityException) {
        null
    }

    fun open(item: LibraryItem) = run {
        when (item.kind) {
            LibraryKind.ARTIFACT -> sendToApp(item, Intent.ACTION_VIEW)
            LibraryKind.IMAGE -> {
                val bitmap = ImageGallery.bitmap(getApplication(), item.ref)
                if (bitmap == null) _notice.value = "That image is no longer there." else _image.value = bitmap
            }
            LibraryKind.DOCUMENT -> {
                val id = item.ref.toLong()
                val body = if (item.source == LibraryItem.FROM_PROJECT) {
                    projectDao.files().first().firstOrNull { it.id == id }?.text
                } else {
                    knowledgeDao.getChunksForDocOnce(id).sortedBy { it.ordinal }.joinToString("\n\n") { it.text }.ifEmpty { null }
                }
                if (body == null) _notice.value = "That document is no longer there."
                else _text.value = LibraryText(item.title, body.take(MAX_PREVIEW_CHARS))
            }
            LibraryKind.SKILL -> {
                val skill = agentDao.allSkills().firstOrNull { it.id == item.ref.toLong() }
                if (skill == null) _notice.value = "That skill is no longer there."
                else _text.value = LibraryText(skill.name, listOf(skill.description, skill.instructions).filter { it.isNotBlank() }.joinToString("\n\n"))
            }
        }
    }

    /** Hands an agent file to another app on this phone: a viewer, or the share sheet. */
    private suspend fun sendToApp(item: LibraryItem, action: String) {
        val found = locate(item.ref)
        if (found == null) { _notice.value = "That file is no longer there."; return }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        val intent = if (action == Intent.ACTION_VIEW) {
            Intent(Intent.ACTION_VIEW).setDataAndType(found.first, found.second).addFlags(flags)
        } else {
            val send = Intent(Intent.ACTION_SEND).setType(found.second).putExtra(Intent.EXTRA_STREAM, found.first).addFlags(flags)
            Intent.createChooser(send, null).addFlags(flags)
        }
        try {
            getApplication<Application>().startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            _notice.value = "No app on this phone can open that file."
        }
    }

    /** Agent files go to the share sheet; images are saved to the phone's Photos. */
    fun share(item: LibraryItem) = run {
        when (item.kind) {
            LibraryKind.ARTIFACT -> sendToApp(item, Intent.ACTION_SEND)
            LibraryKind.IMAGE -> _notice.value =
                if (ImageGallery.saveToPhotos(getApplication(), item.ref)) "Saved to Photos." else "Could not save the image."
            else -> Unit
        }
    }

    /** Deletes the real thing, not a library entry: there are no copies. */
    fun delete(item: LibraryItem) = run {
        when (item.kind) {
            LibraryKind.ARTIFACT -> {
                try {
                    workspace.refresh()
                    SafWorkspaceFs(getApplication(), workspace).delete(WsPath.parse(item.ref))
                } catch (e: WsException) {
                    _notice.value = "Could not delete the file. It may already be gone."
                } catch (e: McpArgException) {
                    _notice.value = "Could not delete the file."
                } catch (e: SecurityException) {
                    _notice.value = "Could not delete the file. The app can no longer reach that folder."
                }
                // The step log still names the file, so it is hidden here rather than re-listed.
                gone += item.key
            }
            LibraryKind.IMAGE -> ImageGallery.delete(getApplication(), item.ref)
            LibraryKind.DOCUMENT ->
                if (item.source == LibraryItem.FROM_PROJECT) projectDao.deleteFile(item.ref.toLong())
                else KnowledgeRepository.getInstance(getApplication()).deleteDocument(item.ref.toLong())
            LibraryKind.SKILL -> agentDao.deleteSkill(item.ref.toLong())
        }
        _items.value = _items.value.filter { it.key != item.key }
    }

    private companion object {
        const val MAX_TASKS = 200
        const val MAX_PREVIEW_CHARS = 20_000
    }
}
