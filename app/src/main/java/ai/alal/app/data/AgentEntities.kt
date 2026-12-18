package ai.alal.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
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
    val result: String? = null,
    /** The schedule that started this run unattended; null for a run the user started. */
    val scheduleId: Long? = null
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

/**
 * A saved agent task that runs unattended. [kind] is a ScheduleKind name. [allowedTools] is a
 * comma-separated list of write tools the user pre-approved for it; destructive tools never run
 * unattended. [minBattery] 0 = run at any battery level. [lastStatus] is a task status or SKIPPED_*.
 */
@Entity(tableName = "agent_schedules")
data class AgentScheduleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goal: String,
    val kind: String,
    val hour: Int,
    val minute: Int,
    val dayOfWeek: Int,
    val dayOfMonth: Int,
    val intervalHours: Int,
    val onceAt: Long,
    val enabled: Boolean,
    val allowedTools: String,
    val maxSteps: Int,
    val minBattery: Int,
    val createdAt: Long,
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val lastTaskId: Long? = null
)

/**
 * An installed skill: instructions for a kind of task. [tools] is a comma-separated allowlist
 * (empty = no restriction); [templates] is a JSON array of {name, text}. Lives in the encrypted DB.
 */
@Entity(tableName = "agent_skills", indices = [Index(value = ["name"], unique = true)])
data class AgentSkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String,
    val instructions: String,
    val tools: String,
    val templates: String,
    val enabled: Boolean,
    val builtIn: Boolean,
    val createdAt: Long
)

/** One thing the agent was asked to remember. [kind] is a MemoryKind name. Lives in the encrypted DB. */
@Entity(tableName = "agent_memories", indices = [Index("updatedAt")])
data class AgentMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val text: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Dao
interface AgentDao {
    @Query("SELECT * FROM agent_memories ORDER BY updatedAt DESC")
    fun memories(): Flow<List<AgentMemoryEntity>>

    @Query("SELECT * FROM agent_memories ORDER BY updatedAt DESC")
    suspend fun allMemories(): List<AgentMemoryEntity>

    @Insert
    suspend fun insertMemory(memory: AgentMemoryEntity): Long

    @Query("UPDATE agent_memories SET kind = :kind, text = :text, updatedAt = :now WHERE id = :id")
    suspend fun updateMemory(id: Long, kind: String, text: String, now: Long)

    @Query("DELETE FROM agent_memories WHERE id = :id")
    suspend fun deleteMemory(id: Long)

    @Query("DELETE FROM agent_memories")
    suspend fun deleteAllMemories()

    @Query("SELECT * FROM agent_skills ORDER BY builtIn DESC, name")
    fun skills(): Flow<List<AgentSkillEntity>>

    @Query("SELECT * FROM agent_skills ORDER BY builtIn DESC, name")
    suspend fun allSkills(): List<AgentSkillEntity>

    @Insert
    suspend fun insertSkill(skill: AgentSkillEntity): Long

    @Update
    suspend fun updateSkill(skill: AgentSkillEntity)

    @Query("UPDATE agent_skills SET enabled = :enabled WHERE id = :id")
    suspend fun setSkillEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM agent_skills WHERE id = :id AND builtIn = 0")
    suspend fun deleteSkill(id: Long)

    @Query("SELECT * FROM agent_schedules ORDER BY createdAt DESC")
    fun schedules(): Flow<List<AgentScheduleEntity>>

    @Query("SELECT * FROM agent_schedules WHERE id = :id")
    suspend fun schedule(id: Long): AgentScheduleEntity?

    @Insert
    suspend fun insertSchedule(schedule: AgentScheduleEntity): Long

    @Update
    suspend fun updateSchedule(schedule: AgentScheduleEntity)

    @Query("DELETE FROM agent_schedules WHERE id = :id")
    suspend fun deleteSchedule(id: Long)

    @Query("SELECT * FROM agent_tasks WHERE id = :id")
    suspend fun taskById(id: Long): AgentTaskEntity?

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
