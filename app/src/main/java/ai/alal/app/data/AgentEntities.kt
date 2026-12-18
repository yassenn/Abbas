package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One agent task run. [status] is RUNNING, COMPLETED, STEP_LIMIT, REJECTED, FAILED, STOPPED or INTERRUPTED. */
@Entity(tableName = "agent_tasks", indices = [Index("createdAt")])
data class AgentTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goal: String,
    val status: String,
    val approvalMode: Boolean,
    val maxSteps: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val result: String? = null
)

/** One step of a task's log; rewritten in place (same key) as its status changes. */
@Entity(tableName = "agent_steps", primaryKeys = ["taskId", "stepIndex"])
data class AgentStepEntity(
    val taskId: Long,
    val stepIndex: Int,
    val kind: String,
    val summary: String,
    val toolName: String? = null,
    val argsJson: String? = null,
    val risk: String? = null,
    val resultSnippet: String? = null,
    val status: String,
    val createdAt: Long
)

@Dao
interface AgentDao {
    @Insert
    suspend fun insertTask(task: AgentTaskEntity): Long

    @Query("UPDATE agent_tasks SET status = :status, result = :result, updatedAt = :now WHERE id = :id")
    suspend fun finishTask(id: Long, status: String, result: String?, now: Long)

    @Query("UPDATE agent_tasks SET status = 'INTERRUPTED', updatedAt = :now WHERE status = 'RUNNING'")
    suspend fun markInterrupted(now: Long)

    @Query("SELECT * FROM agent_tasks ORDER BY createdAt DESC LIMIT :limit")
    fun recentTasks(limit: Int): Flow<List<AgentTaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStep(step: AgentStepEntity)

    @Query("SELECT * FROM agent_steps WHERE taskId = :taskId ORDER BY stepIndex")
    suspend fun stepsFor(taskId: Long): List<AgentStepEntity>

    @Query("DELETE FROM agent_steps WHERE taskId = :taskId")
    suspend fun deleteSteps(taskId: Long)

    @Query("DELETE FROM agent_tasks WHERE id = :id")
    suspend fun deleteTask(id: Long)
}
