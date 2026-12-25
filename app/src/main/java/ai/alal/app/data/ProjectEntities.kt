package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A project: a named group of chats and agent tasks with its own instructions, files and notes. */
@Entity(tableName = "projects", indices = [Index("updatedAt")])
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val instructions: String,
    val createdAt: Long,
    val updatedAt: Long
)

/** Which project a chat belongs to. A chat is in at most one project; the chat itself is untouched. */
@Entity(tableName = "project_chats", indices = [Index("projectId")])
data class ProjectChatEntity(
    @PrimaryKey val sessionId: String,
    val projectId: Long,
    val addedAt: Long
)

/** Which project an agent task run belongs to. */
@Entity(tableName = "project_tasks", indices = [Index("projectId")])
data class ProjectTaskEntity(
    @PrimaryKey val taskId: Long,
    val projectId: Long,
    val addedAt: Long
)

/** A text file attached to a project as reference material. The text lives in the encrypted DB. */
@Entity(tableName = "project_files", indices = [Index("projectId")])
data class ProjectFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val name: String,
    val text: String,
    val addedAt: Long
)

/** Something to remember inside one project only. */
@Entity(tableName = "project_notes", indices = [Index("projectId")])
data class ProjectNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val text: String,
    val createdAt: Long
)

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun projects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    suspend fun allProjects(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun project(id: Long): ProjectEntity?

    @Insert
    suspend fun insertProject(project: ProjectEntity): Long

    @Query("UPDATE projects SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun renameProject(id: Long, name: String, now: Long)

    @Query("UPDATE projects SET instructions = :instructions, updatedAt = :now WHERE id = :id")
    suspend fun setInstructions(id: Long, instructions: String, now: Long)

    @Query("UPDATE projects SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteProjectRow(id: Long)

    // Chats
    @Query("SELECT * FROM project_chats")
    fun chatLinks(): Flow<List<ProjectChatEntity>>

    @Query("SELECT projectId FROM project_chats WHERE sessionId = :sessionId")
    suspend fun projectOfChat(sessionId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun linkChat(link: ProjectChatEntity)

    @Query("DELETE FROM project_chats WHERE sessionId = :sessionId")
    suspend fun unlinkChat(sessionId: String)

    @Query("DELETE FROM project_chats WHERE projectId = :projectId")
    suspend fun unlinkChatsOf(projectId: Long)

    /** Links to chats that no longer exist (the chat was deleted). */
    @Query("DELETE FROM project_chats WHERE sessionId NOT IN (SELECT id FROM chat_sessions)")
    suspend fun dropDeadChatLinks()

    // Agent tasks
    @Query("SELECT * FROM project_tasks")
    fun taskLinks(): Flow<List<ProjectTaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun linkTask(link: ProjectTaskEntity)

    @Query("DELETE FROM project_tasks WHERE taskId = :taskId")
    suspend fun unlinkTask(taskId: Long)

    @Query("DELETE FROM project_tasks WHERE projectId = :projectId")
    suspend fun unlinkTasksOf(projectId: Long)

    @Query("DELETE FROM project_tasks WHERE taskId NOT IN (SELECT id FROM agent_tasks)")
    suspend fun dropDeadTaskLinks()

    // Files
    @Query("SELECT * FROM project_files ORDER BY addedAt DESC")
    fun files(): Flow<List<ProjectFileEntity>>

    @Query("SELECT * FROM project_files WHERE projectId = :projectId ORDER BY addedAt")
    suspend fun filesOf(projectId: Long): List<ProjectFileEntity>

    @Insert
    suspend fun insertFile(file: ProjectFileEntity): Long

    @Query("DELETE FROM project_files WHERE id = :id")
    suspend fun deleteFile(id: Long)

    @Query("DELETE FROM project_files WHERE projectId = :projectId")
    suspend fun deleteFilesOf(projectId: Long)

    // Notes (project-only memory)
    @Query("SELECT * FROM project_notes ORDER BY createdAt DESC")
    fun notes(): Flow<List<ProjectNoteEntity>>

    @Query("SELECT * FROM project_notes WHERE projectId = :projectId ORDER BY createdAt")
    suspend fun notesOf(projectId: Long): List<ProjectNoteEntity>

    @Insert
    suspend fun insertNote(note: ProjectNoteEntity): Long

    @Query("DELETE FROM project_notes WHERE id = :id")
    suspend fun deleteNote(id: Long)

    @Query("DELETE FROM project_notes WHERE projectId = :projectId")
    suspend fun deleteNotesOf(projectId: Long)
}
