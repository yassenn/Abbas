package ai.alal.app.library

import android.content.Context
import ai.alal.app.agent.ImageGallery
import ai.alal.app.agent.toStep
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.ProjectEntity
import ai.alal.app.mcp.TaskSummarizer
import kotlinx.coroutines.flow.first

/** Reads the Library rows from where the things already live. Call it off the main thread. */
object LibrarySource {
    private const val MAX_TASKS = 200

    class Loaded(val projects: List<ProjectEntity>, val items: List<LibraryItem>)

    suspend fun load(context: Context): Loaded {
        val db = AppDatabase.getInstance(context)
        val agentDao = db.agentDao()
        val projectDao = db.projectDao()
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
        out += ImageGallery.list(context).map { LibraryIndex.image(it.id, it.createdAt) }
        out += db.knowledgeDao().getDocumentsWithChunkCounts().first().map {
            LibraryIndex.chatDocument(it.id, it.title, it.sessionTitle, it.addedAt, it.sessionId?.let(chatProject::get))
        }
        out += projectDao.files().first().map {
            LibraryIndex.projectFile(it.id, it.name, projectName[it.projectId], it.addedAt, it.projectId)
        }
        out += agentDao.allSkills().map {
            LibraryIndex.skill(it.id, it.name, it.description, it.builtIn, it.enabled, it.createdAt)
        }
        return Loaded(projects, out)
    }
}
