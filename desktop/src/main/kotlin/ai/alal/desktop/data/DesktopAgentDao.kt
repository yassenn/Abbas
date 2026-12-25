package ai.alal.desktop.data

import ai.alal.app.data.AgentDao
import ai.alal.app.data.AgentMemoryEntity
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.data.AgentSkillEntity
import ai.alal.app.data.AgentStepEntity
import ai.alal.app.data.AgentTaskEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * The agent's tasks, steps, schedules, skills and memory in the encrypted database: the
 * Android app's AgentDao (shared, compiled in place) over the same tables.
 */
class DesktopAgentDao internal constructor(connection: Connection) : AgentDao {
    private val sql = Sql(connection)

    /** Reads again after every change made through this class. */
    private fun <T> watch(read: () -> List<T>): Flow<List<T>> =
        sql.revision.map { read() }.distinctUntilChanged().catch { }.flowOn(Dispatchers.IO)

    private fun ResultSet.longOrNull(i: Int): Long? = getLong(i).let { if (wasNull()) null else it }
    private fun PreparedStatement.long(i: Int, v: Long?) = if (v == null) setNull(i, Types.INTEGER) else setLong(i, v)
    private fun PreparedStatement.flag(i: Int, v: Boolean) = setInt(i, if (v) 1 else 0)

    // Memory.

    private fun memoryList(): List<AgentMemoryEntity> =
        sql.query("SELECT id, kind, text, createdAt, updatedAt FROM agent_memories ORDER BY updatedAt DESC, id DESC") { r ->
            AgentMemoryEntity(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4), r.getLong(5))
        }

    override fun memories(): Flow<List<AgentMemoryEntity>> = watch(::memoryList)
    override suspend fun allMemories(): List<AgentMemoryEntity> = memoryList()

    override suspend fun insertMemory(memory: AgentMemoryEntity): Long =
        sql.insert("INSERT INTO agent_memories (kind, text, createdAt, updatedAt) VALUES (?, ?, ?, ?)") {
            setString(1, memory.kind); setString(2, memory.text); setLong(3, memory.createdAt); setLong(4, memory.updatedAt)
        }

    override suspend fun updateMemory(id: Long, kind: String, text: String, now: Long) {
        sql.update("UPDATE agent_memories SET kind = ?, text = ?, updatedAt = ? WHERE id = ?", {
            setString(1, kind); setString(2, text); setLong(3, now); setLong(4, id)
        })
    }

    override suspend fun deleteMemory(id: Long) {
        sql.update("DELETE FROM agent_memories WHERE id = ?", { setLong(1, id) })
    }

    override suspend fun deleteAllMemories() {
        sql.update("DELETE FROM agent_memories")
    }

    // Skills.

    private fun skillList(): List<AgentSkillEntity> = sql.query(
        "SELECT id, name, description, instructions, tools, templates, enabled, builtIn, createdAt FROM agent_skills ORDER BY builtIn DESC, name",
    ) { r ->
        AgentSkillEntity(
            r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
            r.getInt(7) != 0, r.getInt(8) != 0, r.getLong(9),
        )
    }

    override fun skills(): Flow<List<AgentSkillEntity>> = watch(::skillList)
    override suspend fun allSkills(): List<AgentSkillEntity> = skillList()

    override suspend fun insertSkill(skill: AgentSkillEntity): Long = sql.insert(
        "INSERT INTO agent_skills (name, description, instructions, tools, templates, enabled, builtIn, createdAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    ) {
        setString(1, skill.name); setString(2, skill.description); setString(3, skill.instructions); setString(4, skill.tools)
        setString(5, skill.templates); flag(6, skill.enabled); flag(7, skill.builtIn); setLong(8, skill.createdAt)
    }

    override suspend fun updateSkill(skill: AgentSkillEntity) {
        sql.update(
            "UPDATE agent_skills SET name = ?, description = ?, instructions = ?, tools = ?, templates = ?, enabled = ?, builtIn = ?, createdAt = ? WHERE id = ?",
            {
                setString(1, skill.name); setString(2, skill.description); setString(3, skill.instructions); setString(4, skill.tools)
                setString(5, skill.templates); flag(6, skill.enabled); flag(7, skill.builtIn); setLong(8, skill.createdAt); setLong(9, skill.id)
            },
        )
    }

    override suspend fun setSkillEnabled(id: Long, enabled: Boolean) {
        sql.update("UPDATE agent_skills SET enabled = ? WHERE id = ?", { flag(1, enabled); setLong(2, id) })
    }

    override suspend fun deleteSkill(id: Long) {
        sql.update("DELETE FROM agent_skills WHERE id = ? AND builtIn = 0", { setLong(1, id) })
    }

    // Schedules.

    private val scheduleColumns =
        "goal, kind, hour, minute, dayOfWeek, dayOfMonth, intervalHours, onceAt, enabled, allowedTools, maxSteps, minBattery, " +
            "createdAt, nextRunAt, lastRunAt, lastStatus, lastTaskId"

    private fun schedule(r: ResultSet) = AgentScheduleEntity(
        r.getLong(1), r.getString(2), r.getString(3), r.getInt(4), r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getLong(9),
        r.getInt(10) != 0, r.getString(11), r.getInt(12), r.getInt(13), r.getLong(14), r.longOrNull(15), r.longOrNull(16),
        r.getString(17), r.longOrNull(18),
    )

    private fun PreparedStatement.schedule(s: AgentScheduleEntity) {
        setString(1, s.goal); setString(2, s.kind); setInt(3, s.hour); setInt(4, s.minute); setInt(5, s.dayOfWeek); setInt(6, s.dayOfMonth)
        setInt(7, s.intervalHours); setLong(8, s.onceAt); flag(9, s.enabled); setString(10, s.allowedTools); setInt(11, s.maxSteps)
        setInt(12, s.minBattery); setLong(13, s.createdAt); long(14, s.nextRunAt); long(15, s.lastRunAt); setString(16, s.lastStatus)
        long(17, s.lastTaskId)
    }

    fun scheduleList(): List<AgentScheduleEntity> =
        sql.query("SELECT id, $scheduleColumns FROM agent_schedules ORDER BY createdAt DESC, id DESC") { schedule(it) }

    override fun schedules(): Flow<List<AgentScheduleEntity>> = watch(::scheduleList)

    override suspend fun schedule(id: Long): AgentScheduleEntity? =
        sql.query("SELECT id, $scheduleColumns FROM agent_schedules WHERE id = ?", { setLong(1, id) }) { schedule(it) }.firstOrNull()

    override suspend fun insertSchedule(schedule: AgentScheduleEntity): Long =
        sql.insert("INSERT INTO agent_schedules ($scheduleColumns) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)") { schedule(schedule) }

    override suspend fun updateSchedule(schedule: AgentScheduleEntity) {
        sql.update(
            "UPDATE agent_schedules SET goal = ?, kind = ?, hour = ?, minute = ?, dayOfWeek = ?, dayOfMonth = ?, intervalHours = ?, onceAt = ?, " +
                "enabled = ?, allowedTools = ?, maxSteps = ?, minBattery = ?, createdAt = ?, nextRunAt = ?, lastRunAt = ?, lastStatus = ?, " +
                "lastTaskId = ? WHERE id = ?",
            { schedule(schedule); setLong(18, schedule.id) },
        )
    }

    override suspend fun deleteSchedule(id: Long) {
        sql.update("DELETE FROM agent_schedules WHERE id = ?", { setLong(1, id) })
    }

    // Tasks and their steps.

    private fun task(r: ResultSet) = AgentTaskEntity(
        r.getLong(1), r.getString(2), r.getString(3), r.getInt(4) != 0, r.getInt(5), r.getLong(6), r.getLong(7), r.getString(8), r.longOrNull(9),
    )

    fun taskList(limit: Int): List<AgentTaskEntity> = sql.query(
        "SELECT id, goal, status, approvalMode, maxSteps, createdAt, updatedAt, result, scheduleId FROM agent_tasks ORDER BY createdAt DESC, id DESC LIMIT ?",
        { setInt(1, limit) },
    ) { task(it) }

    override suspend fun taskById(id: Long): AgentTaskEntity? = sql.query(
        "SELECT id, goal, status, approvalMode, maxSteps, createdAt, updatedAt, result, scheduleId FROM agent_tasks WHERE id = ?",
        { setLong(1, id) },
    ) { task(it) }.firstOrNull()

    override suspend fun insertTask(task: AgentTaskEntity): Long = sql.insert(
        "INSERT INTO agent_tasks (goal, status, approvalMode, maxSteps, createdAt, updatedAt, result, scheduleId) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    ) {
        setString(1, task.goal); setString(2, task.status); flag(3, task.approvalMode); setInt(4, task.maxSteps)
        setLong(5, task.createdAt); setLong(6, task.updatedAt); setString(7, task.result); long(8, task.scheduleId)
    }

    override suspend fun finishTask(id: Long, status: String, result: String?, now: Long) {
        sql.update("UPDATE agent_tasks SET status = ?, result = ?, updatedAt = ? WHERE id = ?", {
            setString(1, status); setString(2, result); setLong(3, now); setLong(4, id)
        })
    }

    override suspend fun markInterrupted(now: Long) {
        sql.update("UPDATE agent_tasks SET status = 'INTERRUPTED', updatedAt = ? WHERE status = 'RUNNING'", { setLong(1, now) })
    }

    override fun recentTasks(limit: Int): Flow<List<AgentTaskEntity>> = watch { taskList(limit) }

    override suspend fun upsertStep(step: AgentStepEntity) {
        sql.update(
            "INSERT OR REPLACE INTO agent_steps (taskId, stepIndex, kind, summary, toolName, argsJson, risk, resultSnippet, status, createdAt) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            {
                setLong(1, step.taskId); setInt(2, step.stepIndex); setString(3, step.kind); setString(4, step.summary); setString(5, step.toolName)
                setString(6, step.argsJson); setString(7, step.risk); setString(8, step.resultSnippet); setString(9, step.status); setLong(10, step.createdAt)
            },
        )
    }

    override suspend fun stepsFor(taskId: Long): List<AgentStepEntity> = sql.query(
        "SELECT taskId, stepIndex, kind, summary, toolName, argsJson, risk, resultSnippet, status, createdAt FROM agent_steps WHERE taskId = ? ORDER BY stepIndex",
        { setLong(1, taskId) },
    ) { r ->
        AgentStepEntity(
            r.getLong(1), r.getInt(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8),
            r.getString(9), r.getLong(10),
        )
    }

    override suspend fun deleteSteps(taskId: Long) {
        sql.update("DELETE FROM agent_steps WHERE taskId = ?", { setLong(1, taskId) })
    }

    override suspend fun deleteTask(id: Long) {
        sql.update("DELETE FROM agent_tasks WHERE id = ?", { setLong(1, id) })
    }
}
