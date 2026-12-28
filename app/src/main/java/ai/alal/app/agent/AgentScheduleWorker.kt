package ai.alal.app.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ai.alal.app.MainActivity
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.data.AgentTaskEntity
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.GenerationSettings
import ai.alal.app.inference.GenerationTicket
import ai.alal.app.inference.LlamaEngineManager
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.AgentHost
import ai.alal.app.mcp.AgentRuntime
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.AgentTurn
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.McpToolRegistry
import ai.alal.app.mcp.UnattendedPolicy
import ai.alal.app.personal.PersonalSummarizer
import ai.alal.app.personal.SummaryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.concurrent.TimeUnit

fun AgentScheduleEntity.spec(): ScheduleSpec = ScheduleSpec(
    runCatching { ScheduleKind.valueOf(kind) }.getOrDefault(ScheduleKind.DAILY),
    hour, minute, dayOfWeek, dayOfMonth, intervalHours, onceAt
)

/** Queues each schedule's next run as one delayed, uniquely named WorkManager job. */
object AgentScheduler {
    const val KEY_SCHEDULE_ID = "schedule_id"
    private fun workName(id: Long) = "alal_agent_schedule_$id"

    /** Call after a schedule is created, edited, paused or resumed. Replaces a queued or running job. */
    fun sync(context: Context, schedule: AgentScheduleEntity) {
        val next = schedule.nextRunAt
        if (!schedule.enabled || next == null) cancel(context, schedule.id)
        else enqueue(context, schedule.id, next, ExistingWorkPolicy.REPLACE)
    }

    fun cancel(context: Context, id: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
    }

    fun enqueue(context: Context, id: Long, atMs: Long, policy: ExistingWorkPolicy) {
        val delay = (atMs - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<AgentScheduleWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_SCHEDULE_ID to id))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), policy, request)
    }
}

/**
 * Runs one scheduled agent task with nobody watching, then queues the schedule's next run.
 * Shown as a foreground service while the model works. Everything stays on the device and
 * nothing about the task is logged; notifications carry no task text.
 */
class AgentScheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = AgentNotifications.running(applicationContext)

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val id = inputData.getLong(AgentScheduler.KEY_SCHEDULE_ID, -1)
        val dao = AppDatabase.getInstance(ctx).agentDao()
        val schedule = dao.schedule(id) ?: return Result.success()
        if (!schedule.enabled) return Result.success()

        val startedAt = System.currentTimeMillis()
        var status = "FAILED"
        var taskId: Long? = null
        try {
            if (batteryTooLow(ctx, schedule.minBattery)) {
                status = SKIPPED_BATTERY
            } else {
                try {
                    setForeground(AgentNotifications.running(ctx))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Android may refuse a foreground service started from the background; the run still goes ahead.
                }
                val outcome = AgentScheduleRunner.run(ctx, schedule)
                status = outcome.first
                taskId = outcome.second
            }
        } catch (e: CancellationException) {
            status = "STOPPED"
            throw e
        } finally {
            withContext(NonCancellable) {
                // Re-read: the user may have edited, paused or deleted the schedule meanwhile.
                val current = dao.schedule(id)
                if (current != null) {
                    val next = if (current.enabled) ScheduleMath.nextRun(current.spec(), System.currentTimeMillis(), ZoneId.systemDefault()) else null
                    dao.updateSchedule(
                        current.copy(
                            lastRunAt = startedAt, lastStatus = status, lastTaskId = taskId ?: current.lastTaskId,
                            nextRunAt = next, enabled = current.enabled && next != null
                        )
                    )
                    if (status != "STOPPED") {
                        AgentNotifications.result(ctx, id, status, taskId)
                        // Appended, so queuing it does not cancel this job while it finishes.
                        if (next != null) AgentScheduler.enqueue(ctx, id, next, ExistingWorkPolicy.APPEND_OR_REPLACE)
                    }
                }
            }
        }
        return Result.success()
    }

    private fun batteryTooLow(context: Context, minPercent: Int): Boolean {
        if (minPercent <= 0) return false
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return false
        val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return !plugged && level * 100 / scale < minPercent
    }

    companion object {
        const val SKIPPED_BATTERY = "SKIPPED_BATTERY"
        const val SKIPPED_BUSY = "SKIPPED_BUSY"
        const val NO_MODEL = "NO_MODEL"
    }
}

/** The unattended run itself: same runtime and step log as an interactive task, with [UnattendedPolicy] as the user. */
object AgentScheduleRunner {

    /** Returns the final status and the id of the run's task row (null when the run never started). */
    suspend fun run(context: Context, schedule: AgentScheduleEntity): Pair<String, Long?> = withContext(Dispatchers.Default) {
        if (!AgentBusy.lock.tryLock()) return@withContext AgentScheduleWorker.SKIPPED_BUSY to null
        try {
            // The digest lock too, so a summary run and an agent run never fight over the model.
            PersonalSummarizer.exclusive {
                try {
                    PersonalSummarizer.withSummaryEngine(context, {}) { engine -> runWith(context, schedule, engine) }
                } catch (e: SummaryException) {
                    AgentScheduleWorker.NO_MODEL to null
                }
            } ?: (AgentScheduleWorker.SKIPPED_BUSY to null)
        } finally {
            AgentBusy.lock.unlock()
        }
    }

    private suspend fun runWith(context: Context, schedule: AgentScheduleEntity, engine: LlamaEngineManager): Pair<String, Long?> {
        val dao = AppDatabase.getInstance(context).agentDao()
        val allowed = UnattendedPolicy.parse(schedule.allowedTools)
        val tools = UnattendedPolicy.tools(withContext(Dispatchers.IO) { AgentToolbox.tools(context, computerUse = false) }, allowed)
        val cfg = AgentConfig(
            schedule.maxSteps, approvalMode = false,
            background = withContext(Dispatchers.IO) { AgentToolbox.background(context, schedule.goal) }
        )
        val now = System.currentTimeMillis()
        val taskId = dao.insertTask(
            AgentTaskEntity(0, schedule.goal, "RUNNING", false, cfg.maxSteps, now, now, scheduleId = schedule.id)
        )
        val open = HashMap<Int, AgentStep>()
        // This run's own Stop, renewed for every model call: it never ends a chat reply or a summary.
        var ticket = GenerationTicket()
        val host = object : AgentHost {
            override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> =
                engine.generateResponse(
                    prompt,
                    history.map { LlamaEngineManager.ChatMessage(role = it.role, content = it.content) },
                    GenerationSettings(temperature = 0.3f, maxTokens = 1024, enableThinking = false),
                    system,
                    GenerationTicket().also { ticket = it }
                )

            override suspend fun onStep(step: AgentStep) {
                if (step.status == AgentStepStatus.RUNNING || step.status == AgentStepStatus.AWAITING_APPROVAL) open[step.index] = step
                else open.remove(step.index)
                dao.upsertStep(step.toEntity(taskId))
            }

            override suspend fun awaitApproval(step: AgentStep): ApprovalDecision = UnattendedPolicy.decide(step, allowed)

            override fun takeRedirects(): List<String> = emptyList()
        }
        var status = "FAILED"
        var answer: String? = null
        try {
            val skills = withContext(Dispatchers.IO) { SkillStore.ensureBuiltIns(dao); SkillStore.enabled(dao) }
            val plugins = withContext(Dispatchers.IO) {
                val pluginDao = AppDatabase.getInstance(context).pluginDao()
                ai.alal.app.plugins.PluginStore.ensureBuiltIns(pluginDao)
                ai.alal.app.plugins.PluginStore.active(pluginDao)
            }
            val result = AgentRuntime(
                McpToolRegistry(tools), ai.alal.app.plugins.PluginStore.withSkills(skills, plugins), subtasks = true, agents = plugins.agents
            ).run(schedule.goal, cfg, host)
            status = result.outcome.name
            answer = result.answer.ifBlank { null }
        } catch (e: CancellationException) {
            status = "STOPPED"
            engine.stopGeneration(ticket)
            throw e
        } catch (e: Exception) {
            status = "FAILED"
        } finally {
            withContext(NonCancellable) {
                for (s in open.values) dao.upsertStep(s.copy(status = AgentStepStatus.STOPPED).toEntity(taskId))
                dao.finishTask(taskId, status, answer, System.currentTimeMillis())
            }
        }
        return status to taskId
    }
}

/** Notifications for scheduled runs. They never contain the task's goal or result. */
object AgentNotifications {
    const val EXTRA_OPEN_TASK = "ai.alal.app.OPEN_AGENT_TASK"
    private const val CHANNEL_RUNNING = "agent_running"
    private const val CHANNEL_RESULTS = "agent_results"
    private const val RUNNING_ID = 7301
    private const val RESULT_BASE_ID = 7400

    private fun channels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RUNNING, "Scheduled tasks running", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, "Scheduled task results", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    fun running(context: Context): ForegroundInfo {
        channels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Running a scheduled task")
            .setContentText("The model is working on this phone.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open(context, 0, -1))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(RUNNING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(RUNNING_ID, notification)
        }
    }

    fun result(context: Context, scheduleId: Long, status: String, taskId: Long?) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        channels(context)
        val title = statusLabel(status)
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULTS)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(title)
            .setContentText(if (taskId != null) "Tap to open the run log." else "Tap to open Agent Tasks.")
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open(context, (scheduleId % 1000).toInt() + 1, taskId ?: -1))
            .build()
        try {
            NotificationManagerCompat.from(context).notify(RESULT_BASE_ID + (scheduleId % 1000).toInt(), notification)
        } catch (e: SecurityException) {
            // Notification permission was withdrawn; the run log is still in Past tasks.
        }
    }

    fun statusLabel(status: String): String = when (status) {
        "COMPLETED" -> "Scheduled task finished"
        "STEP_LIMIT" -> "Scheduled task stopped at its step limit"
        AgentScheduleWorker.SKIPPED_BATTERY -> "Scheduled task skipped: battery low"
        AgentScheduleWorker.SKIPPED_BUSY -> "Scheduled task skipped: the model was busy"
        AgentScheduleWorker.NO_MODEL -> "Scheduled task skipped: no model downloaded"
        "STOPPED" -> "Scheduled task stopped"
        else -> "Scheduled task failed"
    }

    private fun open(context: Context, requestCode: Int, taskId: Long): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_OPEN_TASK, taskId)
        return PendingIntent.getActivity(
            context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
