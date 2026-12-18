package ai.alal.app.agent

import android.content.Context
import ai.alal.app.data.AgentStepEntity
import ai.alal.app.data.AppDatabase
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.PersonalTools
import ai.alal.app.mcp.RoomPersonalDataSource
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.WorkspaceTools
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.repository.WorkspaceStore
import kotlinx.coroutines.sync.Mutex

/** Every tool an agent run can be given, for interactive and scheduled runs alike. Does I/O. */
object AgentToolbox {
    fun tools(context: Context): List<McpTool> {
        val app = context.applicationContext
        val db = AppDatabase.getInstance(app)
        val workspace = WorkspaceStore.get(app)
        // The file tools are only offered while at least one folder is granted.
        val granted = workspace.refresh().any { it.accessible }
        return PersonalTools.all(RoomPersonalDataSource(db.personalDao())) +
            if (granted) workspaceTools(app) else emptyList()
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
    taskId, index, kind.name, summary, toolName, argsJson, risk?.name, resultSnippet, status.name,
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
