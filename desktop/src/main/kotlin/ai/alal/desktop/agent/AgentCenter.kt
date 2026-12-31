package ai.alal.desktop.agent

import ai.alal.app.agent.ScheduleKind
import ai.alal.app.agent.ScheduleMath
import ai.alal.app.agent.ScheduleSpec
import ai.alal.app.agent.SkillStore
import ai.alal.app.data.AgentMemoryEntity
import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.data.AgentSkillEntity
import ai.alal.app.data.AgentStepEntity
import ai.alal.app.data.AgentTaskEntity
import ai.alal.app.mcp.AgentConfig
import ai.alal.app.mcp.AgentHost
import ai.alal.app.mcp.AgentRuntime
import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.AgentStepStatus
import ai.alal.app.mcp.AgentTurn
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.ImageBackend
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.McpToolRegistry
import ai.alal.app.mcp.MemoryKind
import ai.alal.app.mcp.MemoryLimits
import ai.alal.app.mcp.MemoryRanker
import ai.alal.app.mcp.MemoryTools
import ai.alal.app.mcp.SkillFormatException
import ai.alal.app.mcp.SkillParser
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.UnattendedPolicy
import ai.alal.app.mcp.WorkspaceTools
import ai.alal.app.viewmodel.splitThinking
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.computer.DesktopComputerGate
import ai.alal.desktop.computer.DesktopComputerPolicy
import ai.alal.desktop.computer.DesktopComputerTools
import ai.alal.desktop.computer.DesktopScreen
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.KnowledgeSource
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.data.DesktopAgentDao
import ai.alal.desktop.data.SettingsDao
import ai.alal.desktop.online.Online
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId

/** One reply of the model to a list of (role, text) messages. */
fun interface Replier {
    fun reply(messages: List<Pair<String, String>>): Flow<String>
}

/** The model as the agent uses it. Tests and the screen check pass a stand-in. */
interface AgentModel {
    /** Null when a task can start now; otherwise why not, in words for the person. */
    fun unavailable(): String?

    /** Holds the model for [work]. Null when the model was not free after all. */
    suspend fun <T : Any> use(label: String, work: suspend (Replier) -> T): T?

    /** [use], and afterwards the model still remembers the prompt it read, so the next one that starts the same way is quick. */
    suspend fun <T : Any> useKept(label: String, work: suspend (Replier) -> T): T? = use(label, work)

    /** Has the model read [system] ahead of time, so the first reply to a prompt that starts with it comes sooner. */
    suspend fun warm(system: String) {}

    fun stop()
}

/** The chat model, lent to the agent while chat waits (the same way a summary borrows it). */
class ChatAgentModel(private val chat: ChatController) : AgentModel {
    override fun unavailable(): String? {
        val now = chat.state.value
        return when {
            now.model !is ModelState.Ready -> "Load a model on the Models screen first."
            now.busy -> "The model is busy. Try again when it has finished."
            else -> null
        }
    }

    override suspend fun <T : Any> use(label: String, work: suspend (Replier) -> T): T? = use(label, keep = false, work)

    override suspend fun <T : Any> useKept(label: String, work: suspend (Replier) -> T): T? = use(label, keep = true, work)

    override suspend fun warm(system: String) {
        use("Getting ready", keep = true) { _ ->
            // One token is asked for: the point is the reading, not the reply.
            chat.engineForWarmUp().replyPlain(listOf("system" to system, "user" to "Ready?"), 1, TEMPERATURE).collect { }
            true
        }
    }

    private suspend fun <T : Any> use(label: String, keep: Boolean, work: suspend (Replier) -> T): T? {
        val done = CompletableDeferred<T>()
        val started = chat.runTask(label, keep) { engine, _ ->
            try {
                // A command is carried out, not thought up: the likeliest next word is taken every time.
                done.complete(work(Replier { messages -> visible(engine, messages, if (keep) EXACT else TEMPERATURE) }))
            } catch (e: CancellationException) {
                done.cancel(e)
                throw e
            } catch (e: Throwable) {
                done.completeExceptionally(e)
            }
        }
        if (!started) return null
        return try {
            done.await()
        } catch (e: CancellationException) {
            chat.stop()
            throw e
        }
    }

    override fun stop() = chat.stop()

    /** The reply without the model's reasoning, which is never an instruction or an answer. */
    private fun visible(engine: ChatEngine, messages: List<Pair<String, String>>, temperature: Float): Flow<String> = flow {
        val raw = StringBuilder()
        engine.replyPlain(messages, MAX_TOKENS, temperature).collect { raw.append(it) }
        val markers = engine.thinkingMarkers()
        emit(splitThinking(raw.toString(), markers.start, markers.ends, markers.supported, thinkingEnabled = false).text)
    }

    private companion object {
        // The Android app's settings for agent turns.
        const val MAX_TOKENS = 1024
        const val TEMPERATURE = 0.3f
        const val EXACT = 0f
    }
}

data class ToolInfo(val name: String, val description: String, val risk: ToolRisk)

data class AgentState(
    /** The task on screen: the one running, or an earlier one that was opened. */
    val goal: String = "",
    val openTaskId: Long? = null,
    val running: Boolean = false,
    /** The running task was started by a schedule, not by the person. */
    val scheduled: Boolean = false,
    val steps: List<AgentStep> = emptyList(),
    /** The step waiting for the person's yes or no. */
    val pending: AgentStep? = null,
    val outcome: String? = null,
    val approvalMode: Boolean = false,
    val maxSteps: Int = AgentConfig.DEFAULT_STEPS,
    val pinnedSkill: String? = null,
    val tasks: List<AgentTaskEntity> = emptyList(),
    val memories: List<AgentMemoryEntity> = emptyList(),
    val skills: List<AgentSkillEntity> = emptyList(),
    val schedules: List<AgentScheduleEntity> = emptyList(),
    val memoryAutoSave: Boolean = false,
    val memoryInAgent: Boolean = true,
    val tools: List<ToolInfo> = emptyList(),
    val missing: List<MissingTool> = DesktopToolbox.NOT_ON_DESKTOP,
    /** Tools a schedule may be allowed to use without asking. */
    val preApprovable: List<String> = emptyList(),
    val notice: String? = null,
    /** What the task on screen ended with, in the agent's words. In memory only. */
    val answer: String? = null,
    /** The person's permissions. All off until they switch them on. */
    val filesRead: Boolean = false,
    val filesWrite: Boolean = false,
    val computerUse: Boolean = false,
    /** Why other programs cannot be operated on this computer, or null. Known once computer use is switched on. */
    val computerWhy: String? = null,
    val apps: List<AppChoice> = emptyList(),
    /** The running task was started in Control: allowed programs are operated without asking, and moving the mouse stops it. */
    val control: Boolean = false,
)

/** One installed program on the computer use list. */
data class AppChoice(val id: String, val name: String, val allowed: Boolean, val trusted: Boolean, val blocked: Boolean)

fun AgentScheduleEntity.spec(): ScheduleSpec = ScheduleSpec(
    runCatching { ScheduleKind.valueOf(kind) }.getOrDefault(ScheduleKind.DAILY), hour, minute, dayOfWeek, dayOfMonth, intervalHours, onceAt,
)

fun AgentStepEntity.toStep() = AgentStep(
    stepIndex,
    runCatching { AgentStepKind.valueOf(kind) }.getOrDefault(AgentStepKind.ERROR),
    summary, toolName, argsJson,
    risk?.let { r -> runCatching { ToolRisk.valueOf(r) }.getOrNull() },
    resultSnippet,
    runCatching { AgentStepStatus.valueOf(status) }.getOrDefault(AgentStepStatus.FAILED),
)

/**
 * Agent tasks on the desktop: the Android app's AgentTaskViewModel and schedule worker
 * over the shared AgentRuntime. Nothing here writes task content anywhere but the
 * encrypted database and, when the person allows a tool to, the workspace folder.
 */
class AgentCenter(
    private val dao: DesktopAgentDao,
    private val settings: SettingsDao,
    private val model: AgentModel,
    private val fs: DesktopWorkspaceFs,
    private val documents: KnowledgeSource?,
    private val images: ImageBackend?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val online: Online? = null,
    /** The person's home folder, reachable only while they allow it. Null: the agent has its workspace only. */
    home: File? = null,
    /** Other programs' windows. Null where computer use does not exist (tests without a screen). */
    private val screen: ((enabled: () -> Boolean) -> DesktopScreen)? = null,
) {
    private val _state = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = _state.asStateFlow()

    /** One task at a time, started by the person or by a schedule. */
    private val busy = Mutex()
    private var job: Job? = null

    /** When the last task ended, on the clock that only counts. Long ago at the start. */
    @Volatile private var endedAt = System.nanoTime() - 3_600_000_000_000L

    @Volatile private var approval: CompletableDeferred<ApprovalDecision>? = null
    private val redirects = ArrayList<String>()
    private val memory = DesktopMemorySource(dao, settings, clock)

    /** Set once what was left over from the last run of the app has been tidied. */
    private val ready = CompletableDeferred<Unit>()

    val workspaceDir: File get() = fs.root
    val homeDir: File? = home

    /** The workspace plus, while the person allows it, their home folder. Only a task they are watching gets it. */
    private val granted: DesktopWorkspaceFs =
        if (home == null) fs else fs.withHome(HomeGrant(home, { _state.value.filesRead }, { _state.value.filesWrite }))

    private val desktop: DesktopScreen? = screen?.invoke { _state.value.computerUse }
    private val gate = DesktopComputerGate(
        enabled = { _state.value.computerUse },
        allowedIds = { _state.value.apps.filter { it.allowed }.map { it.id }.toSet() },
        // In Control the person is watching and can take the mouse at any moment, so every allowed program is operated without asking.
        trustedIds = { _state.value.let { now -> now.apps.filter { it.allowed && (it.trusted || now.control) }.map { it.id }.toSet() } },
        why = { _state.value.computerWhy },
    )

    /** Returns once tasks left running by the last run of the app are marked and the built-in skills are there. */
    suspend fun awaitReady() = ready.await()

    init {
        scope.launch {
            try {
                val prefs = withContext(io) {
                    dao.markInterrupted(clock())
                    SkillStore.ensureBuiltIns(dao)
                    skipMissed()
                    settings.all()
                }
                _state.update {
                    it.copy(
                        memoryAutoSave = prefs[DesktopMemorySource.KEY_AUTO_SAVE] == "true",
                        memoryInAgent = prefs[DesktopMemorySource.KEY_USE_IN_AGENT] != "false",
                        filesRead = home != null && prefs[KEY_FILES_READ] == "true",
                        filesWrite = home != null && prefs[KEY_FILES_READ] == "true" && prefs[KEY_FILES_WRITE] == "true",
                        computerUse = desktop != null && prefs[KEY_COMPUTER_USE] == "true",
                    )
                }
                if (_state.value.computerUse) loadApps(ids(prefs[KEY_COMPUTER_ALLOWED]), ids(prefs[KEY_COMPUTER_TRUSTED]))
                refreshTools()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                ready.complete(Unit)
            }
        }
        scope.launch { dao.recentTasks(HISTORY).collect { rows -> _state.update { it.copy(tasks = rows) } } }
        scope.launch { dao.memories().collect { rows -> _state.update { it.copy(memories = rows) } } }
        scope.launch { dao.skills().collect { rows -> _state.update { it.copy(skills = rows) } } }
        scope.launch { dao.schedules().collect { rows -> _state.update { it.copy(schedules = rows) } } }
    }

    /** A schedule runs with nobody there: it gets the workspace only, never the home folder or other programs. */
    private fun tools(attended: Boolean): List<McpTool> =
        DesktopToolbox.tools(
            if (attended) granted else fs.workspaceOnly(), memory.takeIf { _state.value.memoryInAgent }, documents, images.takeIf { attended },
            online.takeIf { attended },
            computer = if (attended && desktop != null && _state.value.let { it.computerUse && it.computerWhy == null }) DesktopComputerTools.all(desktop, gate) else emptyList(),
        )

    private var warming: Job? = null

    /**
     * Has the model read the Control prompt before the first command, while the person is
     * still saying it. Does nothing when Control cannot run, a task is running or the model is busy.
     */
    fun warmControl() {
        if (controlProblem() != null || _state.value.running || warming?.isActive == true || model.unavailable() != null) return
        val steps = maxOf(_state.value.maxSteps, CONTROL_STEPS).coerceIn(1, AgentConfig.HARD_STEP_CAP)
        val tools = controlTools()
        val system = AgentRuntime(McpToolRegistry(tools), emptyList(), subtasks = false).manifest(steps, tools.map { it.name }.toSet(), top = true) +
            "\n\n" + CONTROL_BRIEF + "\n\nTask goal: "
        warming = scope.launch {
            if (!busy.tryLock()) return@launch
            try {
                model.warm(DesktopWording.adapt(system))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                endedAt = System.nanoTime()
                busy.unlock()
            }
        }
    }

    /** What a Control command may use: the other programs, and the files the person switched on. */
    private fun controlTools(): List<McpTool> = tools(attended = true).filter { it.name in CONTROL_TOOLS }

    // Permissions. Each is off until the person switches it on, and each is kept in the encrypted store.

    /** One at a time and in the order asked: the last choice is the one that stays saved. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val saving = io.limitedParallelism(1)

    private fun keep(key: String, value: String) {
        scope.launch(saving) { runCatching { settings.put(key, value) } }
    }

    /** Lets the agent read the home folder. Switching it off also ends changing files. */
    fun setFilesRead(on: Boolean) {
        if (homeDir == null) return
        _state.update { it.copy(filesRead = on, filesWrite = it.filesWrite && on) }
        keep(KEY_FILES_READ, on.toString())
        if (!on) keep(KEY_FILES_WRITE, "false")
        refreshTools()
    }

    /** Lets the agent change files in the home folder. Each change is still shown and asked about first. */
    fun setFilesWrite(on: Boolean) {
        if (homeDir == null || (on && !_state.value.filesRead)) return
        _state.update { it.copy(filesWrite = on) }
        keep(KEY_FILES_WRITE, on.toString())
    }

    fun setComputerUse(on: Boolean) {
        val screen = desktop ?: return
        _state.update { it.copy(computerUse = on, computerWhy = null) }
        keep(KEY_COMPUTER_USE, on.toString())
        if (!on) {
            scope.launch(io) { screen.close() }
            refreshTools()
            return
        }
        scope.launch {
            val stored = withContext(io) { runCatching { settings.all() }.getOrDefault(emptyMap()) }
            loadApps(ids(stored[KEY_COMPUTER_ALLOWED]), ids(stored[KEY_COMPUTER_TRUSTED]))
            refreshTools()
        }
    }

    private suspend fun loadApps(allowed: Set<String>, trusted: Set<String>) {
        val screen = desktop ?: return
        val (why, programs) = withContext(io) {
            screen.refreshPrograms()
            screen.unavailable() to screen.programs()
        }
        _state.update { now ->
            now.copy(
                computerWhy = why,
                apps = programs.map { app ->
                    val blocked = DesktopComputerPolicy.blocked(app)
                    AppChoice(app.id, app.name, !blocked && app.id in allowed, !blocked && app.id in allowed && app.id in trusted, blocked)
                },
            )
        }
    }

    fun setAppAllowed(id: String, on: Boolean) = changeApps { if (it.id == id && !it.blocked) it.copy(allowed = on, trusted = it.trusted && on) else it }

    /** A trusted program is operated without asking before each click. */
    fun setAppTrusted(id: String, on: Boolean) = changeApps { if (it.id == id && it.allowed) it.copy(trusted = on) else it }

    private fun changeApps(how: (AppChoice) -> AppChoice) {
        _state.update { it.copy(apps = it.apps.map(how)) }
        val apps = _state.value.apps
        keep(KEY_COMPUTER_ALLOWED, apps.filter { it.allowed }.joinToString("\n") { it.id })
        keep(KEY_COMPUTER_TRUSTED, apps.filter { it.trusted }.joinToString("\n") { it.id })
    }

    private fun ids(stored: String?): Set<String> = stored.orEmpty().split('\n').filter { it.isNotBlank() }.toSet()

    /** Works out again which tools there are (an image model may have been added since). */
    fun refreshTools() {
        val all = tools(attended = true)
        val imageWhy = if (all.any { it.name == IMAGE_TOOL }) null else images?.unavailable() ?: "Image generation is not set up."
        _state.update { now ->
            now.copy(
                tools = all.map { ToolInfo(it.name, it.description, it.risk) },
                missing = DesktopToolbox.NOT_ON_DESKTOP + listOfNotNull(
                    when {
                        desktop == null -> MissingTool(DesktopToolbox.COMPUTER_USE, "Not available in this copy of Alal.")
                        !now.computerUse -> MissingTool(DesktopToolbox.COMPUTER_USE, "It is off. Switch it on under Permissions above, then choose the programs the agent may use.")
                        now.computerWhy != null -> MissingTool(DesktopToolbox.COMPUTER_USE, now.computerWhy)
                        else -> null
                    },
                    DesktopToolbox.WEB_IS_OFF.takeIf { all.none { tool -> tool.name == WebSearchTool.NAME } },
                    imageWhy?.let { MissingTool("Making images", it) },
                ),
                preApprovable = UnattendedPolicy.preApprovable(WorkspaceTools.all(fs) + MemoryTools.all(memory)).map { it.name },
            )
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }
    fun setApprovalMode(on: Boolean) = _state.update { it.copy(approvalMode = on) }
    fun setMaxSteps(n: Int) = _state.update { it.copy(maxSteps = n.coerceIn(1, AgentConfig.HARD_STEP_CAP)) }
    fun pinSkill(name: String?) = _state.update { it.copy(pinnedSkill = name) }

    // Running a task.

    /** Whether Control could run a command now, in words for the person when it could not. */
    fun controlProblem(): String? {
        val now = _state.value
        return when {
            desktop == null -> "Control is not available in this copy of Alal."
            !now.computerUse -> "Switch on “Let the agent use other apps” in Agent > Tools > Permissions, and allow the programs Alal may operate."
            now.computerWhy != null -> now.computerWhy
            now.apps.none { it.allowed } -> "No program is allowed yet. Choose the programs Alal may operate in Agent > Tools > Permissions."
            else -> null
        }
    }

    /**
     * A command given in Control: the same runtime and the same tools, but the programs the
     * person allowed are operated without a question before each click, and the task stops
     * the moment the person moves the mouse. Changes to files still wait for a yes.
     */
    fun startControl(command: String) = start(command, control = true)

    fun start(goal: String) = start(goal, control = false)

    private fun start(goal: String, control: Boolean) {
        val text = goal.trim()
        val now = _state.value
        if (text.isEmpty() || now.running) return
        // Right after a task of the agent's own the model is still being handed back: the wait below covers that.
        // Reading the Control prompt ahead of time holds the model too, and the command waits for it below.
        val justEnded = System.nanoTime() - endedAt < MODEL_TRIES * MODEL_WAIT_MS * 1_000_000 || (control && warming?.isActive == true)
        if (!justEnded) {
            model.unavailable()?.let { why ->
                _state.update { it.copy(notice = why) }
                return
            }
        }
        val config = if (control) AgentConfig(maxOf(now.maxSteps, CONTROL_STEPS), false, null) else AgentConfig(now.maxSteps, now.approvalMode, now.pinnedSkill)
        synchronized(redirects) { redirects.clear() }
        _state.update {
            it.copy(goal = text, openTaskId = null, running = true, scheduled = false, steps = emptyList(), pending = null, outcome = null, notice = null, answer = null, control = control)
        }
        job = scope.launch {
            ready.await()
            // The model may be reading the Control prompt ahead of time: the command waits for that, since it is the same reading.
            if (control) warming?.join()
            // The task before may still be finishing its own clean-up: that takes a moment.
            if (kotlinx.coroutines.withTimeoutOrNull(MODEL_TRIES * MODEL_WAIT_MS) { busy.lock() } == null) {
                _state.update { it.copy(running = false, control = false, notice = "A scheduled task is running. Try again when it finishes.") }
                return@launch
            }
            val watcher = if (control && desktop != null) launch { stopWhenMouseMoves(desktop) } else null
            try {
                // The task before this one may still be handing the model back: that takes a moment, not a refusal.
                var ran: Any? = null
                for (attempt in 0 until MODEL_TRIES) {
                    ran = if (control) {
                        model.useKept("Working on a command") { replier -> runTask(text, config, replier, controlTools(), null, null, true) }
                    } else {
                        model.use("Working on an agent task") { replier -> runTask(text, config, replier, tools(attended = true), null, null) }
                    }
                    if (ran != null) break
                    delay(MODEL_WAIT_MS)
                }
                if (ran == null) _state.update { it.copy(running = false, control = false, notice = "The model is busy. Try again when it has finished.") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(running = false, control = false, pending = null, outcome = label("FAILED")) }
            } finally {
                // The state is left alone here: the next task may already have been started.
                watcher?.cancel()
                busy.unlock()
            }
        }
    }

    /** Ends the running task when the pointer leaves the place Alal left it, except while a question waits for the person. */
    private suspend fun stopWhenMouseMoves(screen: DesktopScreen) {
        screen.watchPointer()
        var asking = false
        while (true) {
            delay(POINTER_POLL_MS)
            val now = _state.value
            if (!now.running) return
            if (now.pending != null) {
                // They are reaching for Allow or Don't allow.
                asking = true
                continue
            }
            if (asking) {
                asking = false
                screen.watchPointer()
                continue
            }
            if (screen.pointerMoved()) {
                _state.update { it.copy(notice = "You moved the mouse, so Alal stopped and the computer is yours.") }
                stop()
                return
            }
        }
    }

    /**
     * One task from start to its saved end. [unattended] is null when the person is there to be
     * asked; otherwise it holds the tools a schedule may use without asking, and the Android
     * app's UnattendedPolicy answers in the person's place (everything else is refused).
     */
    private suspend fun runTask(
        goal: String, config: AgentConfig, replier: Replier, tools: List<McpTool>, unattended: Set<String>?, scheduleId: Long?,
        control: Boolean = false,
    ): Pair<String, Long> {
        val startedAt = clock()
        val taskId = withContext(io) {
            dao.insertTask(AgentTaskEntity(0, goal, "RUNNING", config.approvalMode, config.maxSteps, startedAt, startedAt, scheduleId = scheduleId))
        }
        _state.update { it.copy(openTaskId = taskId) }
        val host = Host(taskId, replier, unattended)
        var status = "FAILED"
        var answer: String? = null
        try {
            // Control is one short job in a window: no skills, no sub-tasks and no recalled memory, so the prompt
            // is short and starts the same way for every command (the model then reads only the command).
            val skills = if (control) emptyList() else withContext(io) { SkillStore.enabled(dao) }
            val background = if (control) CONTROL_BRIEF else if (!_state.value.memoryInAgent) "" else withContext(io) {
                MemoryRanker.block(MemoryRanker.rank(goal, dao.allMemories().map { it.toItem() }))
            }
            val result = AgentRuntime(McpToolRegistry(tools), skills, subtasks = !control, historyMax = HISTORY_MAX, historyKeep = HISTORY_KEEP)
                .run(goal, config.copy(background = background), host)
            status = result.outcome.name
            answer = result.answer.ifBlank { null }
        } catch (e: CancellationException) {
            status = "STOPPED"
            throw e
        } catch (e: Exception) {
            status = "FAILED"
        } finally {
            endedAt = System.nanoTime()
            withContext(NonCancellable) {
                val open = host.open()
                try {
                    withContext(io) {
                        for (step in open) dao.upsertStep(entity(taskId, step))
                        dao.finishTask(taskId, status, answer, clock())
                    }
                } catch (_: Exception) {
                }
                _state.update { now ->
                    if (now.openTaskId != taskId) now else now.copy(
                        running = false, pending = null, outcome = label(status), answer = answer, control = false,
                        steps = now.steps.map { s -> open.firstOrNull { it.index == s.index } ?: s },
                    )
                }
            }
        }
        return status to taskId
    }

    private fun entity(taskId: Long, step: AgentStep) = AgentStepEntity(
        taskId, step.index, step.kind.name, step.summary, step.toolName, step.argsJson, step.risk?.name, step.resultSnippet, step.status.name, clock(),
    )

    private inner class Host(private val taskId: Long, private val replier: Replier, private val unattended: Set<String>?) : AgentHost {
        private val unfinished = HashMap<Int, AgentStep>()

        /** Steps still running or waiting when the task ends: they are saved as stopped. */
        fun open(): List<AgentStep> = synchronized(unfinished) { unfinished.values.map { it.copy(status = AgentStepStatus.STOPPED) } }

        override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> =
            replier.reply(
                listOf("system" to DesktopWording.adapt(system)) + history.map { it.role to DesktopWording.adapt(it.content) } + ("user" to DesktopWording.adapt(prompt))
            )

        override suspend fun onStep(step: AgentStep) {
            synchronized(unfinished) {
                if (step.status == AgentStepStatus.RUNNING || step.status == AgentStepStatus.AWAITING_APPROVAL) unfinished[step.index] = step
                else unfinished.remove(step.index)
            }
            _state.update { now ->
                if (now.openTaskId != taskId) return@update now
                val i = now.steps.indexOfFirst { it.index == step.index }
                now.copy(steps = if (i >= 0) now.steps.toMutableList().also { it[i] = step } else now.steps + step)
            }
            withContext(io) { dao.upsertStep(entity(taskId, step)) }
        }

        override suspend fun awaitApproval(step: AgentStep): ApprovalDecision {
            if (unattended != null) return UnattendedPolicy.decide(step, unattended)
            val decision = CompletableDeferred<ApprovalDecision>()
            approval = decision
            _state.update { it.copy(pending = step) }
            try {
                return decision.await()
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

    /** The person's answer to the step that is waiting. Only this ever approves a step of an attended task. */
    fun decide(decision: ApprovalDecision) {
        approval?.complete(decision)
    }

    fun stop() {
        approval?.cancel()
        model.stop()
        job?.cancel()
    }

    /** Something the person tells the agent while it works; it is read at the start of the next step. */
    fun redirect(message: String) {
        val text = message.trim()
        if (text.isEmpty() || !_state.value.running || _state.value.scheduled) return
        synchronized(redirects) { redirects.add(text) }
    }

    fun open(task: AgentTaskEntity) {
        if (_state.value.running) return
        scope.launch {
            // The row is read again: the list on screen may be a moment behind the task's saved end.
            val (saved, steps) = withContext(io) { (dao.taskById(task.id) ?: task) to dao.stepsFor(task.id).map { it.toStep() } }
            if (_state.value.running) return@launch
            _state.update {
                it.copy(goal = saved.goal, openTaskId = saved.id, steps = steps, pending = null, outcome = label(saved.status), scheduled = saved.scheduleId != null, answer = null)
            }
        }
    }

    /** Clears the run view for a new task. */
    fun newTask() {
        if (_state.value.running) return
        _state.update { it.copy(goal = "", openTaskId = null, steps = emptyList(), pending = null, outcome = null, answer = null) }
    }

    fun delete(task: AgentTaskEntity) {
        val now = _state.value
        if (now.running && now.openTaskId == task.id) return
        if (now.openTaskId == task.id) newTask()
        scope.launch(io) {
            dao.deleteSteps(task.id)
            dao.deleteTask(task.id)
        }
    }

    // Memory.

    fun setMemoryAutoSave(on: Boolean) {
        _state.update { it.copy(memoryAutoSave = on) }
        scope.launch(io) { settings.put(DesktopMemorySource.KEY_AUTO_SAVE, on.toString()) }
    }

    fun setMemoryInAgent(on: Boolean) {
        _state.update { it.copy(memoryInAgent = on) }
        refreshTools()
        scope.launch(io) { settings.put(DesktopMemorySource.KEY_USE_IN_AGENT, on.toString()) }
    }

    fun saveMemory(id: Long, kind: MemoryKind, text: String) {
        scope.launch {
            val notice = withContext(io) {
                try {
                    val clean = MemoryTools.checkText(text)
                    val all = dao.allMemories()
                    val key = MemoryRanker.normalized(clean)
                    when {
                        all.any { it.id != id && MemoryRanker.normalized(it.text) == key } -> "That is already remembered."
                        id == 0L && all.size >= MemoryLimits.MAX_ITEMS -> "Memory is full. Delete something first."
                        else -> {
                            val at = clock()
                            if (id == 0L) dao.insertMemory(AgentMemoryEntity(kind = kind.name, text = clean, createdAt = at, updatedAt = at))
                            else dao.updateMemory(id, kind.name, clean, at)
                            null
                        }
                    }
                } catch (e: McpArgException) {
                    "Write one short sentence (up to ${MemoryLimits.MAX_TEXT} characters)."
                }
            }
            _state.update { it.copy(notice = notice) }
        }
    }

    fun deleteMemory(id: Long) {
        scope.launch(io) { dao.deleteMemory(id) }
    }

    fun wipeMemories() {
        scope.launch(io) { dao.deleteAllMemories() }
    }

    // Skills.

    fun setSkillEnabled(skill: AgentSkillEntity, on: Boolean) {
        scope.launch(io) { dao.setSkillEnabled(skill.id, on) }
        if (!on && _state.value.pinnedSkill == skill.name) pinSkill(null)
    }

    fun deleteSkill(skill: AgentSkillEntity) {
        scope.launch(io) { dao.deleteSkill(skill.id) }
        if (_state.value.pinnedSkill == skill.name) pinSkill(null)
    }

    /** Adds a skill from a file the person chose. The file is read, never run. */
    fun importSkill(file: File) {
        scope.launch {
            val notice = withContext(io) {
                try {
                    if (!file.isFile || file.length() > SkillParser.MAX_FILE_CHARS * 4L) throw SkillFormatException("The skill file is too long.")
                    "Imported the skill \"" + SkillStore.import(dao, file.readText()) + "\"."
                } catch (e: SkillFormatException) {
                    e.message
                } catch (e: java.io.IOException) {
                    "The skill file could not be read."
                }
            }
            _state.update { it.copy(notice = notice) }
        }
    }

    // Schedules. They run only while the app is open: there is no background service on the desktop.

    fun saveSchedule(draft: AgentScheduleEntity) {
        scope.launch(io) {
            val allowed = _state.value.preApprovable
            val clean = draft.copy(
                goal = draft.goal.trim(), enabled = true, minBattery = 0,
                maxSteps = draft.maxSteps.coerceIn(1, AgentConfig.HARD_STEP_CAP),
                allowedTools = UnattendedPolicy.parse(draft.allowedTools).filter { it in allowed }.sorted().joinToString(","),
            )
            if (clean.goal.isEmpty()) return@launch
            val next = ScheduleMath.nextRun(clean.spec(), clock(), zone)
            val ready = clean.copy(nextRunAt = next, enabled = next != null)
            if (ready.id == 0L) dao.insertSchedule(ready) else dao.updateSchedule(ready)
        }
    }

    fun setScheduleEnabled(schedule: AgentScheduleEntity, on: Boolean) {
        scope.launch(io) {
            val current = dao.schedule(schedule.id) ?: return@launch
            val next = if (on) ScheduleMath.nextRun(current.spec(), clock(), zone) else null
            dao.updateSchedule(current.copy(enabled = on && next != null, nextRunAt = next))
        }
    }

    fun deleteSchedule(schedule: AgentScheduleEntity) {
        scope.launch(io) { dao.deleteSchedule(schedule.id) }
    }

    /** Runs that came due while the app was closed are not made up for: they are marked skipped and planned again. */
    private suspend fun skipMissed() {
        val now = clock()
        for (schedule in dao.scheduleList()) {
            val due = schedule.nextRunAt ?: continue
            if (!schedule.enabled || due > now - MISSED_AFTER_MS) continue
            val next = ScheduleMath.nextRun(schedule.spec(), now, zone)
            dao.updateSchedule(schedule.copy(lastStatus = SKIPPED_CLOSED, nextRunAt = next, enabled = next != null))
        }
    }

    /** Looks for due schedules every [everyMs] for as long as the app is open. */
    fun startScheduler(everyMs: Long = 30_000) {
        // On a dispatcher of its own: the loop must never run on whichever thread happens to wake it.
        scope.launch(Dispatchers.Default) {
            ready.await()
            while (isActive) {
                try {
                    runDue()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                delay(everyMs)
            }
        }
    }

    /** Runs every schedule that is due now, one after the other. */
    suspend fun runDue() {
        ready.await()
        val now = clock()
        val due = withContext(io) { dao.scheduleList() }.filter { it.enabled && (it.nextRunAt ?: Long.MAX_VALUE) <= now }
        for (schedule in due.sortedBy { it.nextRunAt }) runSchedule(schedule)
    }

    private suspend fun runSchedule(schedule: AgentScheduleEntity) {
        val startedAt = clock()
        var result: Pair<String, Long?> = SKIPPED_BUSY to null
        if (!_state.value.running && busy.tryLock()) {
            try {
                if (model.unavailable() != null) {
                    result = (if (model.unavailable()!!.startsWith("Load")) NO_MODEL else SKIPPED_BUSY) to null
                } else {
                    val allowed = UnattendedPolicy.parse(schedule.allowedTools)
                    // As on Android: no image generation in a run nobody watches, and only the tools the policy lets through.
                    val tools = UnattendedPolicy.tools(tools(attended = false), allowed)
                    _state.update {
                        it.copy(goal = schedule.goal, openTaskId = null, running = true, scheduled = true, steps = emptyList(), pending = null, outcome = null, answer = null)
                    }
                    result = try {
                        model.use("Working on a scheduled task") { replier ->
                            runTask(schedule.goal, AgentConfig(schedule.maxSteps, approvalMode = false), replier, tools, allowed, schedule.id)
                        } ?: (SKIPPED_BUSY to null)
                    } catch (e: CancellationException) {
                        // Stopped by the person. The loop that looks for due schedules goes on.
                        if (!currentCoroutineContext().isActive) throw e
                        "STOPPED" to null
                    } catch (_: Exception) {
                        "FAILED" to null
                    }
                    _state.update { if (it.running && it.scheduled) it.copy(running = false, pending = null, outcome = it.outcome ?: label(result.first)) else it }
                }
            } finally {
                busy.unlock()
            }
        }
        withContext(io) {
            val current = dao.schedule(schedule.id) ?: return@withContext
            val next = ScheduleMath.nextRun(current.spec(), clock(), zone)
            dao.updateSchedule(
                current.copy(
                    lastRunAt = startedAt, lastStatus = result.first, lastTaskId = result.second ?: current.lastTaskId,
                    nextRunAt = next, enabled = current.enabled && next != null,
                ),
            )
        }
    }

    companion object {
        private const val CONTROL_STEPS = 12
        private val CONTROL_TOOLS = DesktopComputerTools.NAMES + setOf("list_dir", "read_file", "write_file", "search_files")
        private const val CONTROL_BRIEF =
            "You are operating programs on the user's computer for them. Use as few steps as you can: " +
                "open_app already returns the window, and one tap call clicks several items in order by their names. " +
                "When the goal is reached, answer in one short sentence."

        /** Older turns are dropped eight at a time, so the start of the prompt stays as the model last read it. */
        private const val HISTORY_MAX = 16
        private const val HISTORY_KEEP = 8
        private const val POINTER_POLL_MS = 250L
        private const val MODEL_TRIES = 15
        private const val MODEL_WAIT_MS = 200L
        const val KEY_FILES_READ = "agent_files_read"
        const val KEY_FILES_WRITE = "agent_files_write"
        const val KEY_COMPUTER_USE = "agent_computer_use"
        const val KEY_COMPUTER_ALLOWED = "agent_computer_allowed"
        const val KEY_COMPUTER_TRUSTED = "agent_computer_trusted"
        const val SKIPPED_BUSY = "SKIPPED_BUSY"
        const val SKIPPED_CLOSED = "SKIPPED_CLOSED"
        const val NO_MODEL = "NO_MODEL"
        private const val IMAGE_TOOL = "generate_image"
        private const val HISTORY = 30
        private const val MISSED_AFTER_MS = 90_000L

        fun label(status: String): String = when (status) {
            "COMPLETED" -> "Completed"
            "STEP_LIMIT" -> "Step limit reached"
            "REJECTED" -> "Plan rejected"
            "STOPPED" -> "Stopped"
            "INTERRUPTED" -> "Interrupted"
            "RUNNING" -> "Running"
            else -> "Failed"
        }

        /** How a schedule's last run went, in words for the person. */
        fun scheduleStatus(status: String?): String = when (status) {
            null -> "Has not run yet"
            "COMPLETED" -> "Last run finished"
            "STEP_LIMIT" -> "Last run stopped at its step limit"
            SKIPPED_BUSY -> "Last run skipped: the model was busy"
            SKIPPED_CLOSED -> "Last run skipped: Alal was closed"
            NO_MODEL -> "Last run skipped: no model was loaded"
            "STOPPED" -> "Last run was stopped"
            else -> "Last run failed"
        }
    }
}
