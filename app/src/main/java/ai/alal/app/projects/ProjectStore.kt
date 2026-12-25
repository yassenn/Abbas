package ai.alal.app.projects

import ai.alal.app.data.ProjectChatEntity
import ai.alal.app.data.ProjectDao
import ai.alal.app.data.ProjectEntity
import ai.alal.app.data.ProjectFileEntity
import ai.alal.app.data.ProjectNoteEntity
import ai.alal.app.data.ProjectTaskEntity

/** Projects in the encrypted database. Nothing here leaves the device or is logged. */
object ProjectStore {
    class ProjectException(message: String) : Exception(message)

    suspend fun create(dao: ProjectDao, rawName: String, now: Long = System.currentTimeMillis()): Long {
        val name = ProjectText.cleanName(rawName) ?: throw ProjectException("Give the project a name.")
        if (dao.allProjects().any { it.name.equals(name, ignoreCase = true) }) {
            throw ProjectException("There is already a project called \"$name\".")
        }
        return dao.insertProject(ProjectEntity(name = name, instructions = "", createdAt = now, updatedAt = now))
    }

    suspend fun rename(dao: ProjectDao, id: Long, rawName: String, now: Long = System.currentTimeMillis()) {
        val name = ProjectText.cleanName(rawName) ?: throw ProjectException("Give the project a name.")
        if (dao.allProjects().any { it.id != id && it.name.equals(name, ignoreCase = true) }) {
            throw ProjectException("There is already a project called \"$name\".")
        }
        dao.renameProject(id, name, now)
    }

    /** Deletes the project with its files and notes. Its chats and tasks are kept, outside any project. */
    suspend fun delete(dao: ProjectDao, id: Long) {
        dao.unlinkChatsOf(id)
        dao.unlinkTasksOf(id)
        dao.deleteFilesOf(id)
        dao.deleteNotesOf(id)
        dao.deleteProjectRow(id)
    }

    suspend fun moveChat(dao: ProjectDao, sessionId: String, projectId: Long?, now: Long = System.currentTimeMillis()) {
        if (projectId == null) dao.unlinkChat(sessionId)
        else { dao.linkChat(ProjectChatEntity(sessionId, projectId, now)); dao.touch(projectId, now) }
    }

    suspend fun moveTask(dao: ProjectDao, taskId: Long, projectId: Long?, now: Long = System.currentTimeMillis()) {
        if (projectId == null) dao.unlinkTask(taskId)
        else { dao.linkTask(ProjectTaskEntity(taskId, projectId, now)); dao.touch(projectId, now) }
    }

    suspend fun addFile(dao: ProjectDao, projectId: Long, rawName: String, rawText: String, now: Long = System.currentTimeMillis()): Long {
        val text = ProjectText.cleanFile(rawText)
            ?: throw ProjectException("Only text files can be attached to a project for now.")
        if (dao.filesOf(projectId).size >= ProjectText.MAX_FILES) {
            throw ProjectException("A project holds at most ${ProjectText.MAX_FILES} files.")
        }
        val name = ProjectText.cleanName(rawName) ?: "file"
        return dao.insertFile(ProjectFileEntity(projectId = projectId, name = name, text = text, addedAt = now))
            .also { dao.touch(projectId, now) }
    }

    suspend fun addNote(dao: ProjectDao, projectId: Long, raw: String, now: Long = System.currentTimeMillis()): Long {
        val text = ProjectText.cleanNote(raw) ?: throw ProjectException("Write something to remember.")
        if (dao.notesOf(projectId).size >= ProjectText.MAX_NOTES) {
            throw ProjectException("A project holds at most ${ProjectText.MAX_NOTES} notes.")
        }
        return dao.insertNote(ProjectNoteEntity(projectId = projectId, text = text, createdAt = now))
    }

    /** The system-turn block of the project [sessionId] is in, or "" when it is in none. Does I/O. */
    suspend fun blockForChat(dao: ProjectDao, sessionId: String, nCtx: Int): String {
        val projectId = dao.projectOfChat(sessionId) ?: return ""
        val project = dao.project(projectId) ?: return ""
        return ProjectText.block(
            project.name, project.instructions,
            dao.notesOf(projectId).map { it.text },
            dao.filesOf(projectId).map { ProjectText.File(it.name, it.text) },
            nCtx
        )
    }
}
