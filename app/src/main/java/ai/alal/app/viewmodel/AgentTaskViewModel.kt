package ai.alal.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.agent.AgentBusy
import ai.alal.app.agent.AgentScheduler
import ai.alal.app.agent.AgentToolbox
import ai.alal.app.agent.AndroidScreenController
import ai.alal.app.agent.ComputerUsePrefs
import ai.alal.app.agent.ImageGenerator
import ai.alal.app.agent.ImageProgress
import ai.alal.app.agent.ComputerUseService
import ai.alal.app.agent.ComputerUseSession
import ai.alal.app.agent.MemoryPrefs
import ai.alal.app.agent.ScheduleMath
import ai.alal.app.agent.SkillStore
import ai.alal.app.agent.spec
import ai.alal.app.agent.toEntity
import ai.alal.app.agent.toStep
import ai.alal.app.plugins.PluginStore
import ai.alal.app.data.AgentMemoryEntity
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.data.AgentSkillEntity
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
import ai.alal.app.mcp.ComputerTools
import ai.alal.app.mcp.ComputerUsePolicy
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.mcp.ImageRequest
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.McpToolRegistry
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemoryLimits
import ai.alal.app.mcp.MemoryRanker
import ai.alal.app.mcp.MemoryTools
import ai.alal.app.mcp.SkillFormatException
import ai.alal.app.mcp.SkillParser
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.mcp.UnattendedPolicy
import ai.alal.app.repository.WorkspaceFolder
import ai.alal.app.repository.WorkspaceStore
import ai.alal.imagegen.SdJni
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
    val maxSteps: Int = AgentConfig.DEFAULT_STEPS,
    /** A skill the user chose for the next run; null lets the agent pick one itself. */
    val pinnedSkill: String? = null
)

/** Runs agent tasks on the shared local model and persists every step. Never logs task content. */
/** A model file found in the workspace. */
data class ImageModelFile(val path: String, val bytes: Long)

data class ImageUiState(
    val available: Boolean = true,
    val modelName: String? = null,
    val modelBytes: Long = 0,
    val candidates: List<ImageModelFile> = emptyList(),
    val searching: Boolean = false,
    /** 0..1 while a model file is being copied in. */
    val importing: Float? = null,
    val running: Boolean = false,
    val result: android.graphics.Bitmap? = null,
    val resultPath: String? = null,
    val resultSeed: Long = 0,
    val notice: String? = null
)

/** An installed app as listed on the Computer use screen. */
data class ComputerApp(val pkg: String, val label: String, val blocked: Boolean)

class AgentTaskViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = LlamaEngineManager.shared(app)
    private val db = AppDatabase.getInstance(app)
    private val dao = db.agentDao()
    private val workspace = WorkspaceStore.get(app)
    private val pluginDao = AppDatabase.getInstance(app).pluginDao()

    /** Folders the agent may work in (Workspace screen). */
    val folders: StateFlow<List<WorkspaceFolder>> = workspace.folders

    private val _workspaceNotice = MutableStateFlow<String?>(null)
    val workspaceNotice: StateFlow<String?> = _workspaceNotice.asStateFlow()

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    val history: StateFlow<List<AgentTaskEntity>> =
        dao.recentTasks(30).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var job: Job? = null
    /** The Stop of the model call in progress. Its own, so it never ends a chat reply or a summary. */
    @Volatile private var ticket = GenerationTicket()
    @Volatile private var approval: CompletableDeferred<ApprovalDecision>? = null
    private val redirects = ArrayList<String>()

    init {
        // Runs left RUNNING by a killed process can never resume.
        viewModelScope.launch(Dispatchers.IO) { dao.markInterrupted(System.currentTimeMillis()) }
        viewModelScope.launch(Dispatchers.IO) { workspace.refresh() }
        viewModelScope.launch(Dispatchers.IO) {
            SkillStore.ensureBuiltIns(dao)
            runCatching { PluginStore.ensureBuiltIns(pluginDao); PluginStore.active(pluginDao) }
        }
    }

    // ── Summary ───────────────────────────────────────────────────

    private val _summaryNotice = MutableStateFlow<String?>(null)
    val summaryNotice: StateFlow<String?> = _summaryNotice.asStateFlow()

    /** Opens a file the task created in whatever app the user has for it. */
    fun openArtifact(path: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _summaryNotice.value = try {
                workspace.refresh()
                val found = SafWorkspaceFs(getApplication(), workspace).locate(WsPath.parse(path))
                if (found == null) "That file is no longer there." else {
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(found.first, found.second)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    getApplication<Application>().startActivity(intent)
                    null
                }
            } catch (e: WsException) {
                "Could not open the file."
            } catch (e: McpArgException) {
                "Could not open the file."
            } catch (e: android.content.ActivityNotFoundException) {
                "No app on this phone can open that file."
            } catch (e: SecurityException) {
                "Could not open the file."
            }
        }
    }

    // ── Image ─────────────────────────────────────────────────────

    private val _image = MutableStateFlow(ImageUiState())
    val image: StateFlow<ImageUiState> = _image.asStateFlow()
    val imageProgress: StateFlow<ImageProgress?> = ImageGenerator.progress
    private var imageJob: Job? = null

    fun loadImage() {
        viewModelScope.launch(Dispatchers.IO) {
            val file = ImageGenerator.model(getApplication())
            _image.update { it.copy(available = SdJni.available(), modelName = file?.name, modelBytes = file?.length() ?: 0) }
        }
    }

    /** Model files in the granted folders, at most three levels down. */
    fun findImageModels() {
        _image.update { it.copy(searching = true, candidates = emptyList()) }
        viewModelScope.launch(Dispatchers.IO) {
            val fs = SafWorkspaceFs(getApplication(), workspace)
            val found = ArrayList<ImageModelFile>()
            suspend fun walk(dir: WsPath, depth: Int) {
                val entries = try { fs.list(dir) } catch (e: WsException) { emptyList() }
                for (e in entries) {
                    val child = dir.childOrNull(e.name) ?: continue
                    if (e.isDir) { if (depth < 3) walk(child, depth + 1) }
                    else if (e.name.substringAfterLast('.', "").lowercase() in ImageLimits.MODEL_EXTENSIONS && e.size > (50L shl 20)) {
                        found += ImageModelFile(child.toString(), e.size)
                    }
                    if (found.size >= 30) return
                }
            }
            try {
                workspace.refresh()
                for (root in fs.roots()) walk(WsPath.parse(root), 1)
            } catch (e: Exception) {
                // An unreadable folder just yields fewer results.
            }
            _image.update { it.copy(searching = false, candidates = found) }
        }
    }

    fun importImageModel(path: String) {
        if (_image.value.importing != null || _image.value.running) return
        _image.update { it.copy(importing = 0f, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val error = try {
                ImageGenerator.importModel(getApplication(), SafWorkspaceFs(getApplication(), workspace), WsPath.parse(path)) { f ->
                    _image.update { it.copy(importing = f) }
                }
            } catch (e: McpArgException) {
                "That file could not be read."
            }
            val file = ImageGenerator.model(getApplication())
            _image.update { it.copy(importing = null, notice = error, modelName = file?.name, modelBytes = file?.length() ?: 0) }
        }
    }

    fun removeImageModel() {
        viewModelScope.launch(Dispatchers.IO) {
            ImageGenerator.removeModel(getApplication())
            _image.update { it.copy(modelName = null, modelBytes = 0) }
        }
    }

    fun generateImage(prompt: String, negative: String, size: Int, steps: Int, guidance: Float, seedText: String, folder: String) {
        if (_image.value.running) return
        if (_state.value.running) {
            _image.update { it.copy(notice = "An agent task is running. Wait for it to finish.") }
            return
        }
        val request = ImageRequest(
            prompt.trim(), negative.trim(), size, size, steps, guidance, seedText.toLongOrNull() ?: ImageLimits.randomSeed()
        )
        ImageLimits.problem(request)?.let { p -> _image.update { it.copy(notice = "Check the settings: $p.") }; return }
        _image.update { it.copy(running = true, notice = null, result = null, resultPath = null) }
        imageJob = viewModelScope.launch(Dispatchers.Default) {
            // The chat model is swapped out: no agent task may start meanwhile.
            if (!AgentBusy.lock.tryLock()) {
                _image.update { it.copy(running = false, notice = "A scheduled task is running. Try again when it finishes.") }
                return@launch
            }
            try {
                val bitmap = ImageGenerator.bitmap(ImageGenerator.generate(getApplication(), request))
                _image.update { it.copy(result = bitmap, resultSeed = request.seed) }
                val fs = SafWorkspaceFs(getApplication(), workspace)
                val dir = WsPath.parse(folder)
                var path = dir.child("image.png")
                var n = 2
                while (fs.stat(path) != null && n < 500) path = dir.child("image-${n++}.png")
                val saved = fs.write(path, ImageGenerator.png(bitmap))
                _image.update { it.copy(resultPath = dir.child(saved).toString()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: McpArgException) {
                _image.update { it.copy(notice = (e.message ?: "The image could not be generated.").replaceFirstChar { c -> c.uppercase() }) }
            } catch (e: WsException) {
                _image.update { it.copy(notice = "The image was made but could not be saved in that folder.") }
            } catch (e: Exception) {
                _image.update { it.copy(notice = "The image could not be generated.") }
            } finally {
                AgentBusy.lock.unlock()
                _image.update { it.copy(running = false) }
            }
        }
    }

    fun cancelImage() {
        ImageGenerator.cancel()
        imageJob?.cancel()
    }

    // ── Computer use ──────────────────────────────────────────────

    private val computerPrefs by lazy { ComputerUsePrefs(getApplication()) }
    private val _computerApps = MutableStateFlow<List<ComputerApp>>(emptyList())
    val computerApps: StateFlow<List<ComputerApp>> = _computerApps.asStateFlow()
    private val _computerAllowed = MutableStateFlow<Set<String>>(emptySet())
    val computerAllowed: StateFlow<Set<String>> = _computerAllowed.asStateFlow()
    private val _computerTrusted = MutableStateFlow<Set<String>>(emptySet())
    val computerTrusted: StateFlow<Set<String>> = _computerTrusted.asStateFlow()
    private val _computerServiceOn = MutableStateFlow(false)
    val computerServiceOn: StateFlow<Boolean> = _computerServiceOn.asStateFlow()
    private val _computerNotificationsOn = MutableStateFlow(true)
    val computerNotificationsOn: StateFlow<Boolean> = _computerNotificationsOn.asStateFlow()

    fun refreshComputerStatus() {
        _computerServiceOn.value = ComputerUseService.instance != null
        _computerNotificationsOn.value = androidx.core.app.NotificationManagerCompat.from(getApplication<Application>()).areNotificationsEnabled()
    }

    fun loadComputerUse() {
        refreshComputerStatus()
        viewModelScope.launch(Dispatchers.IO) {
            _computerAllowed.value = computerPrefs.allowed
            _computerTrusted.value = computerPrefs.trusted
            _computerApps.value = AndroidScreenController(getApplication()).installed()
                .map { ComputerApp(it.pkg, it.label, ComputerUsePolicy.blocked(it.pkg)) }
        }
    }

    fun setComputerAllowed(pkg: String, on: Boolean) {
        if (on && ComputerUsePolicy.blocked(pkg)) return
        val next = if (on) _computerAllowed.value + pkg else _computerAllowed.value - pkg
        _computerAllowed.value = next
        // Removing an app also ends its trust.
        val trust = _computerTrusted.value.intersect(next)
        _computerTrusted.value = trust
        viewModelScope.launch(Dispatchers.IO) {
            computerPrefs.allowed = next
            computerPrefs.trusted = trust
        }
    }

    fun setComputerTrusted(pkg: String, on: Boolean) {
        if (on && pkg !in _computerAllowed.value) return
        val next = if (on) _computerTrusted.value + pkg else _computerTrusted.value - pkg
        _computerTrusted.value = next
        viewModelScope.launch(Dispatchers.IO) { computerPrefs.trusted = next }
    }

    // ── Memory ────────────────────────────────────────────────────

    private val memoryPrefs by lazy { MemoryPrefs(getApplication()) }

    val memories: StateFlow<List<AgentMemoryEntity>> =
        dao.memories().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _memoryAutoSave = MutableStateFlow(false)
    val memoryAutoSave: StateFlow<Boolean> = _memoryAutoSave.asStateFlow()

    private val _memoryInAgent = MutableStateFlow(true)
    val memoryInAgent: StateFlow<Boolean> = _memoryInAgent.asStateFlow()

    private val _memoryNotice = MutableStateFlow<String?>(null)
    val memoryNotice: StateFlow<String?> = _memoryNotice.asStateFlow()

    fun loadMemorySettings() {
        viewModelScope.launch(Dispatchers.IO) {
            _memoryAutoSave.value = memoryPrefs.autoSave
            _memoryInAgent.value = memoryPrefs.useInAgent
        }
    }

    fun setMemoryAutoSave(on: Boolean) {
        _memoryAutoSave.value = on
        viewModelScope.launch(Dispatchers.IO) { memoryPrefs.autoSave = on }
    }

    fun setMemoryInAgent(on: Boolean) {
        _memoryInAgent.value = on
        viewModelScope.launch(Dispatchers.IO) { memoryPrefs.useInAgent = on }
    }

    /** Adds (id 0) or edits a memory, with the same rules as the remember tool. */
    fun saveMemory(id: Long, kind: MemoryKind, text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _memoryNotice.value = try {
                val clean = MemoryTools.checkText(text)
                val all = dao.allMemories()
                val key = MemoryRanker.normalized(clean)
                when {
                    all.any { it.id != id && MemoryRanker.normalized(it.text) == key } -> "That is already remembered."
                    id == 0L && all.size >= MemoryLimits.MAX_ITEMS -> "Memory is full. Delete something first."
                    else -> {
                        val now = System.currentTimeMillis()
                        if (id == 0L) dao.insertMemory(AgentMemoryEntity(kind = kind.name, text = clean, createdAt = now, updatedAt = now))
                        else dao.updateMemory(id, kind.name, clean, now)
                        null
                    }
                }
            } catch (e: McpArgException) {
                "Write one short sentence (up to ${MemoryLimits.MAX_TEXT} characters)."
            }
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { dao.deleteMemory(id) }
    }

    fun wipeMemories() {
        viewModelScope.launch(Dispatchers.IO) { dao.deleteAllMemories() }
    }

    // ── Skills ────────────────────────────────────────────────────

    val skills: StateFlow<List<AgentSkillEntity>> =
        dao.skills().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _skillNotice = MutableStateFlow<String?>(null)
    val skillNotice: StateFlow<String?> = _skillNotice.asStateFlow()

    /** Workspace files that look like skill packs (name ends in "skill.md"). */
    private val _skillFiles = MutableStateFlow<List<String>>(emptyList())
    val skillFiles: StateFlow<List<String>> = _skillFiles.asStateFlow()

    fun pinSkill(name: String?) = _state.update { it.copy(pinnedSkill = name) }

    fun setSkillEnabled(skill: AgentSkillEntity, on: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { dao.setSkillEnabled(skill.id, on) }
        if (!on && _state.value.pinnedSkill == skill.name) pinSkill(null)
    }

    fun deleteSkill(skill: AgentSkillEntity) {
        viewModelScope.launch(Dispatchers.IO) { dao.deleteSkill(skill.id) }
        if (_state.value.pinnedSkill == skill.name) pinSkill(null)
    }

    fun findSkillFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            workspace.refresh()
            val fs = SafWorkspaceFs(getApplication(), workspace)
            val found = ArrayList<String>()
            val queue = ArrayDeque<WsPath>()
            fs.roots().forEach { r -> WsPath.parse("").childOrNull(r)?.let { queue += it } }
            var visited = 0
            while (queue.isNotEmpty() && visited < 600 && found.size < 20) {
                val dir = queue.removeFirst()
                val entries = try { fs.list(dir) } catch (e: WsException) { continue }
                for (e in entries) {
                    visited++
                    val path = dir.childOrNull(e.name) ?: continue
                    if (e.isDir) { if (!e.name.startsWith(".") && path.depth < 5) queue += path }
                    else if (e.name.lowercase().endsWith("skill.md")) found += path.toString()
                }
            }
            _skillFiles.value = found
        }
    }

    /** Installs the skill file at a workspace path. The outcome is shown through [skillNotice]. */
    fun importSkill(path: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _skillNotice.value = try {
                workspace.refresh()
                val file = WsPath.parse(path)
                val text = SafWorkspaceFs(getApplication(), workspace).readText(file, SkillParser.MAX_FILE_CHARS * 4)
                if (text.truncated) throw SkillFormatException("The skill file is too long.")
                "Imported the skill \"" + SkillStore.import(dao, text.text) + "\"."
            } catch (e: SkillFormatException) {
                e.message
            } catch (e: WsException) {
                "Could not import: " + e.message
            } catch (e: McpArgException) {
                "Could not import: " + e.message
            }
        }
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

    // ── Schedules ─────────────────────────────────────────────────

    val schedules: StateFlow<List<AgentScheduleEntity>> =
        dao.schedules().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Write tools a schedule can be allowed to use with nobody approving. */
    val preApprovableTools: List<String> by lazy {
        AgentToolbox.preApprovableNames(getApplication())
    }

    /** Inserts (id 0) or updates, then queues the next run. */
    fun saveSchedule(draft: AgentScheduleEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val clean = draft.copy(
                goal = draft.goal.trim(), enabled = true,
                maxSteps = draft.maxSteps.coerceIn(1, AgentConfig.HARD_STEP_CAP),
                allowedTools = UnattendedPolicy.parse(draft.allowedTools).filter { it in preApprovableTools }.sorted().joinToString(",")
            )
            if (clean.goal.isEmpty()) return@launch
            val next = ScheduleMath.nextRun(clean.spec(), System.currentTimeMillis(), java.time.ZoneId.systemDefault())
            val ready = clean.copy(nextRunAt = next, enabled = next != null)
            val saved = if (ready.id == 0L) ready.copy(id = dao.insertSchedule(ready)) else ready.also { dao.updateSchedule(it) }
            AgentScheduler.sync(getApplication(), saved)
        }
    }

    fun setScheduleEnabled(schedule: AgentScheduleEntity, on: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = dao.schedule(schedule.id) ?: return@launch
            val next = if (on) ScheduleMath.nextRun(current.spec(), System.currentTimeMillis(), java.time.ZoneId.systemDefault()) else null
            val updated = current.copy(enabled = on && next != null, nextRunAt = next)
            dao.updateSchedule(updated)
            AgentScheduler.sync(getApplication(), updated)
        }
    }

    fun deleteSchedule(schedule: AgentScheduleEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            AgentScheduler.cancel(getApplication(), schedule.id)
            dao.deleteSchedule(schedule.id)
        }
    }

    /** Opens a past run by id (from a schedule or its result notification). */
    fun openById(taskId: Long) {
        if (_state.value.running) return
        viewModelScope.launch(Dispatchers.IO) { dao.taskById(taskId)?.let { open(it) } }
    }

    fun setApprovalMode(on: Boolean) = _state.update { it.copy(approvalMode = on) }

    fun setMaxSteps(n: Int) = _state.update { it.copy(maxSteps = n.coerceIn(1, AgentConfig.HARD_STEP_CAP)) }

    fun start(goal: String) {
        val text = PluginStore.expandCommand(goal.trim())
        if (text.isEmpty() || _state.value.running) return
        if (_image.value.running) {
            _state.update { it.copy(outcome = "An image is being generated. Try again when it finishes.") }
            return
        }
        if (engine.currentModel.value == null) {
            _state.update { it.copy(outcome = "Load a model first.") }
            return
        }
        val cfg = AgentConfig(_state.value.maxSteps, _state.value.approvalMode, _state.value.pinnedSkill)
        synchronized(redirects) { redirects.clear() }
        _state.update { it.copy(goal = text, running = true, steps = emptyList(), pending = null, outcome = null) }
        job = viewModelScope.launch(Dispatchers.Default) {
            // One agent run at a time: a scheduled run may hold the model.
            if (!AgentBusy.lock.tryLock()) {
                _state.update { it.copy(running = false, outcome = "A scheduled task is running. Try again when it finishes.") }
                return@launch
            }
            try {
                runTask(text, cfg)
            } finally {
                AgentBusy.lock.unlock()
            }
        }
    }

    private suspend fun runTask(text: String, cfg: AgentConfig) {
        val now = System.currentTimeMillis()
        val taskId = dao.insertTask(AgentTaskEntity(0, text, "RUNNING", cfg.approvalMode, cfg.maxSteps, now, now))
        var status = "FAILED"
        var answer: String? = null
        ComputerUseSession.reset(getApplication())
        ComputerUseSession.onStop = { stop() }
        try {
            val runtime = withContext(Dispatchers.IO) {
                val plugins = PluginStore.active(pluginDao)
                AgentRuntime(
                    McpToolRegistry(AgentToolbox.tools(getApplication())),
                    PluginStore.withSkills(SkillStore.enabled(dao), plugins), subtasks = true, agents = plugins.agents
                )
            }
            val background = withContext(Dispatchers.IO) { AgentToolbox.background(getApplication(), text) }
            val result = runtime.run(text, cfg.copy(background = background), Host(taskId))
            status = result.outcome.name
            answer = result.answer.ifBlank { null }
        } catch (e: CancellationException) {
            status = "STOPPED"
            throw e
        } catch (e: Exception) {
            status = "FAILED"
        } finally {
            ComputerUseSession.onStop = null
            ComputerUseSession.end(getApplication())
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

    fun stop() {
        engine.stopGeneration(ticket)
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
                system,
                GenerationTicket().also { ticket = it }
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
            // A screen action is usually asked about while another app is in front: offer the
            // decision on the session notification too.
            val outside = step.toolName in ComputerTools.NAMES && ComputerUseSession.active
            if (outside) {
                ComputerUseSession.onDecision = { ok -> decide(if (ok) ApprovalDecision.Approve else ApprovalDecision.Reject) }
                ComputerUseSession.ask(getApplication(), step.preview ?: "Run ${step.toolName}")
            }
            try {
                return d.await()
            } finally {
                if (outside) {
                    ComputerUseSession.onDecision = null
                    ComputerUseSession.asked(getApplication())
                }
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
}
