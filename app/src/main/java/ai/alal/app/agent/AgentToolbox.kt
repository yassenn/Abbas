package ai.alal.app.agent

import android.content.Context
import ai.alal.app.data.AgentStepEntity
import ai.alal.app.data.AppDatabase
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.ComputerTools
import ai.alal.app.mcp.GenerateImageTool
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.MemoryTools
import ai.alal.app.mcp.PersonalTools
import ai.alal.app.mcp.RoomPersonalDataSource
import ai.alal.app.mcp.RunCodeTool
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.UnattendedPolicy
import ai.alal.app.mcp.WorkspaceTools
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.repository.WorkspaceStore
import kotlinx.coroutines.sync.Mutex

/** Every tool an agent run can be given, for interactive and scheduled runs alike. Does I/O. */
object AgentToolbox {
    /**
     * [computerUse] is false for unattended runs: nobody is there to watch the screen or press
     * Stop, and a scheduled run must not swap the chat model out to draw an image.
     */
    fun tools(context: Context, computerUse: Boolean = true): List<McpTool> {
        val app = context.applicationContext
        val db = AppDatabase.getInstance(app)
        val workspace = WorkspaceStore.get(app)
        // The file tools are only offered while at least one folder is granted.
        val granted = workspace.refresh().any { it.accessible }
        val memory = MemoryPrefs(app)
        return PersonalTools.all(RoomPersonalDataSource(db.personalDao())) +
            (if (granted) workspaceTools(app) else emptyList()) +
            RunCodeTool(if (granted) SafWorkspaceFs(app, workspace) else null) +
            (if (memory.useInAgent) MemoryTools.all(RoomMemorySource(db.agentDao(), memory)) else emptyList()) +
            // Offered only once an image model is set up and there is a folder to save into.
            (if (computerUse && granted && ImageGenerator.unavailable(app) == null) {
                listOf(GenerateImageTool(SafWorkspaceFs(app, workspace), LocalImageBackend(app)))
            } else emptyList()) +
            // Offered only once the user has allowed at least one app.
            (if (computerUse && ComputerUsePrefs(app).allowed.isNotEmpty()) {
                ComputerTools.all(AndroidScreenController(app), SessionGate(app), app.packageName)
            } else emptyList())
    }

    /** Recalled memory for a run's system prompt, or "" when memory is off for agent tasks. Does I/O. */
    suspend fun background(context: Context, goal: String): String {
        val app = context.applicationContext
        if (!MemoryPrefs(app).useInAgent) return ""
        return MemoryRecall.block(AppDatabase.getInstance(app).agentDao(), goal)
    }

    /** Write tools a schedule can be allowed to use with nobody approving. */
    fun preApprovableNames(context: Context): List<String> {
        val app = context.applicationContext
        val memory = MemoryTools.all(RoomMemorySource(AppDatabase.getInstance(app).agentDao(), MemoryPrefs(app)))
        return UnattendedPolicy.preApprovable(workspaceTools(app) + memory).map { it.name }
    }

    /** The file tools regardless of grants, e.g. to list which ones a schedule can pre-approve. */
    fun workspaceTools(context: Context): List<McpTool> {
        val app = context.applicationContext
        return WorkspaceTools.all(SafWorkspaceFs(app, WorkspaceStore.get(app)))
    }
}

/** One agent run at a time: there is a single local model. */
object AgentBusy {
    val lock = Mutex()
}

fun AgentStep.toEntity(taskId: Long) = AgentStepEntity(
    taskId, index, kind.name, summary, toolName, argsJson, risk?.name,
    // What another app showed on screen is never written to the task log.
    if (toolName == "read_screen" && status == AgentStepStatus.DONE) "(screen text is not saved)" else resultSnippet,
    status.name,
    System.currentTimeMillis()
)

fun AgentStepEntity.toStep() = AgentStep(
    stepIndex,
    runCatching { AgentStepKind.valueOf(kind) }.getOrDefault(AgentStepKind.ERROR),
    summary, toolName, argsJson,
    risk?.let { r -> runCatching { ToolRisk.valueOf(r) }.getOrNull() },
    resultSnippet,
    runCatching { AgentStepStatus.valueOf(status) }.getOrDefault(AgentStepStatus.FAILED)
)
