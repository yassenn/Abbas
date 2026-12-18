package ai.alal.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.data.AgentStepEntity
import ai.alal.app.data.AgentTaskEntity
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.GenerationSettings
import ai.alal.app.inference.LlamaEngineManager
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.AgentHost
import ai.alal.app.mcp.AgentRuntime
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.AgentTurn
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.McpToolRegistry
import ai.alal.app.mcp.PersonalTools
import ai.alal.app.mcp.RoomPersonalDataSource
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.WorkspaceTools
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.repository.WorkspaceFolder
import ai.alal.app.repository.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AgentUiState(
    val goal: String = "",
    val running: Boolean = false,
    val steps: List<AgentStep> = emptyList(),
    /** The step waiting for Approve / Edit / Reject, if any. */
    val pending: AgentStep? = null,
    val outcome: String? = null,
    val approvalMode: Boolean = false,
    val maxSteps: Int = AgentConfig.DEFAULT_STEPS
)

/** Runs agent tasks on the shared local model and persists every step. Never logs task content. */
class AgentTaskViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = LlamaEngineManager.shared(app)
    private val db = AppDatabase.getInstance(app)
    private val dao = db.agentDao()
    private val workspace = WorkspaceStore.get(app)
    private val workspaceFs = SafWorkspaceFs(app, workspace)

    /** Folders the agent may work in (Workspace screen). */
    val folders: StateFlow<List<WorkspaceFolder>> = workspace.folders

    private val _workspaceNotice = MutableStateFlow<String?>(null)
    val workspaceNotice: StateFlow<String?> = _workspaceNotice.asStateFlow()

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    val history: StateFlow<List<AgentTaskEntity>> =
        dao.recentTasks(30).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var job: Job? = null
    @Volatile private var approval: CompletableDeferred<ApprovalDecision>? = null
    private val redirects = ArrayList<String>()

    init {
        // Runs left RUNNING by a killed process can never resume.
        viewModelScope.launch(Dispatchers.IO) { dao.markInterrupted(System.currentTimeMillis()) }
        viewModelScope.launch(Dispatchers.IO) { workspace.refresh() }
    }

    fun addFolder(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceNotice.value =
                if (workspace.add(uri)) null else "That folder could not be added. Pick a folder in the phone's own storage."
        }
    }

    fun removeFolder(uri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            workspace.remove(uri)
            _workspaceNotice.value = null
        }
    }

    /** Built per run: the file tools are only offered while at least one folder is granted. */
    private fun buildRuntime(): AgentRuntime {
        val granted = workspace.refresh().any { it.accessible }
        val tools = PersonalTools.all(RoomPersonalDataSource(db.personalDao())) +
            if (granted) WorkspaceTools.all(workspaceFs) else emptyList()
        return AgentRuntime(McpToolRegistry(tools))
    }

    fun setApprovalMode(on: Boolean) = _state.update { it.copy(approvalMode = on) }

    fun setMaxSteps(n: Int) = _state.update { it.copy(maxSteps = n.coerceIn(1, AgentConfig.HARD_STEP_CAP)) }

    fun start(goal: String) {
        val text = goal.trim()
        if (text.isEmpty() || _state.value.running) return
        if (engine.currentModel.value == null) {
            _state.update { it.copy(outcome = "Load a model first.") }
            return
        }
        val cfg = AgentConfig(_state.value.maxSteps, _state.value.approvalMode)
        synchronized(redirects) { redirects.clear() }
        _state.update { it.copy(goal = text, running = true, steps = emptyList(), pending = null, outcome = null) }
        job = viewModelScope.launch(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val taskId = dao.insertTask(AgentTaskEntity(0, text, "RUNNING", cfg.approvalMode, cfg.maxSteps, now, now))
            var status = "FAILED"
            var answer: String? = null
            try {
                val runtime = withContext(Dispatchers.IO) { buildRuntime() }
                val result = runtime.run(text, cfg, Host(taskId))
                status = result.outcome.name
                answer = result.answer.ifBlank { null }
            } catch (e: CancellationException) {
                status = "STOPPED"
                throw e
            } catch (e: Exception) {
                status = "FAILED"
            } finally {
                withContext(NonCancellable) {
                    val open = _state.value.steps.filter {
                        it.status == AgentStepStatus.RUNNING || it.status == AgentStepStatus.AWAITING_APPROVAL
                    }.map { it.copy(status = AgentStepStatus.STOPPED) }
                    for (s in open) dao.upsertStep(s.toEntity(taskId))
                    dao.finishTask(taskId, status, answer, System.currentTimeMillis())
                    _state.update { st ->
                        st.copy(
                            running = false, pending = null, outcome = label(status),
                            steps = st.steps.map { s -> open.firstOrNull { it.index == s.index } ?: s }
                        )
                    }
                }
            }
        }
    }

    fun stop() {
        engine.stopGeneration()
        approval?.cancel()
        job?.cancel()
    }

    /** Queued for the loop; it is picked up at the start of the next step. */
    fun redirect(message: String) {
        val text = message.trim()
        if (text.isEmpty() || !_state.value.running) return
        synchronized(redirects) { redirects.add(text) }
    }

    fun decide(decision: ApprovalDecision) {
        approval?.complete(decision)
    }

    fun open(task: AgentTaskEntity) {
        if (_state.value.running) return
        viewModelScope.launch(Dispatchers.IO) {
            val steps = dao.stepsFor(task.id).map { it.toStep() }
            _state.update { it.copy(goal = task.goal, steps = steps, pending = null, outcome = label(task.status)) }
        }
    }

    fun delete(task: AgentTaskEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteSteps(task.id)
            dao.deleteTask(task.id)
        }
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }

    private inner class Host(private val taskId: Long) : AgentHost {
        override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> =
            engine.generateResponse(
                prompt,
                history.map { LlamaEngineManager.ChatMessage(role = it.role, content = it.content) },
                GenerationSettings(temperature = 0.3f, maxTokens = 1024, enableThinking = false),
                system
            )

        override suspend fun onStep(step: AgentStep) {
            _state.update { st ->
                val i = st.steps.indexOfFirst { it.index == step.index }
                st.copy(steps = if (i >= 0) st.steps.toMutableList().also { it[i] = step } else st.steps + step)
            }
            dao.upsertStep(step.toEntity(taskId))
        }

        override suspend fun awaitApproval(step: AgentStep): ApprovalDecision {
            val d = CompletableDeferred<ApprovalDecision>()
            approval = d
            _state.update { it.copy(pending = step) }
            try {
                return d.await()
            } finally {
                approval = null
                _state.update { it.copy(pending = null) }
            }
        }

        override fun takeRedirects(): List<String> = synchronized(redirects) {
            val out = redirects.toList()
            redirects.clear()
            out
        }
    }

    private fun label(status: String): String = when (status) {
        "COMPLETED" -> "Completed"
        "STEP_LIMIT" -> "Step limit reached"
        "REJECTED" -> "Plan rejected"
        "STOPPED" -> "Stopped"
        "INTERRUPTED" -> "Interrupted"
        "RUNNING" -> "Running"
        else -> "Failed"
    }

    private fun AgentStep.toEntity(taskId: Long) = AgentStepEntity(
        taskId, index, kind.name, summary, toolName, argsJson, risk?.name, resultSnippet, status.name,
        System.currentTimeMillis()
    )

    private fun AgentStepEntity.toStep() = AgentStep(
        stepIndex,
        runCatching { AgentStepKind.valueOf(kind) }.getOrDefault(AgentStepKind.ERROR),
        summary, toolName, argsJson,
        risk?.let { r -> runCatching { ToolRisk.valueOf(r) }.getOrNull() },
        resultSnippet,
        runCatching { AgentStepStatus.valueOf(status) }.getOrDefault(AgentStepStatus.FAILED)
    )
}
