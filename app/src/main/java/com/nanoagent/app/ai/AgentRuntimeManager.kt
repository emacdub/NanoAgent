package com.nanoagent.app.ai

import com.nanoagent.app.data.db.ChatDao
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ChatSessionEntity
import com.nanoagent.app.data.db.SessionType
import com.nanoagent.app.data.settings.ModelTierPreference
import com.nanoagent.app.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class SubAgentState(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class RunningAgentRecord(
    val id: String,
    val name: String,
    val goal: String,
    val modelTier: ModelTierPreference,
    val state: SubAgentState,
    val liveStatus: String,
    val resultSummary: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null
)

/**
 * Autonomous background Sub-Agent runtime manager (OpenClaw / Hermes style).
 * Allows the Main Control Agent (via spawn_sub_agent) or the user (via the left drawer)
 * to spin off isolated worker agents that run in the background, stream progress into
 * their own persistent conversation, and report results back to the Main Control Agent.
 */
class AgentRuntimeManager(
    private val chatDao: ChatDao,
    private val settingsRepository: SettingsRepository,
    private val orchestratorProvider: () -> AgentOrchestrator
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    // Serialize background LLM inference so AICore doesn't reject concurrent calls with BUSY
    private val inferenceQueueMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _agents = MutableStateFlow<List<RunningAgentRecord>>(emptyList())
    val agents: StateFlow<List<RunningAgentRecord>> = _agents.asStateFlow()

    init {
        // Hydrate any persisted sub-agent sessions from Room on startup
        scope.launch(Dispatchers.IO) {
            chatDao.observeSessions().collect { sessions ->
                val subSessions = sessions.filter { it.sessionType == SessionType.SUB_AGENT }
                _agents.update { current ->
                    val byId = current.associateBy { it.id }.toMutableMap()
                    for (s in subSessions) {
                        if (!byId.containsKey(s.id)) {
                            val tier = s.modelTierName?.let {
                                runCatching { ModelTierPreference.valueOf(it) }.getOrNull()
                            } ?: ModelTierPreference.GEMMA4_E2B_PREVIEW
                            val st = when (s.agentStatus) {
                                "COMPLETED" -> SubAgentState.COMPLETED
                                "FAILED" -> SubAgentState.FAILED
                                "CANCELLED" -> SubAgentState.CANCELLED
                                else -> SubAgentState.COMPLETED // Any previously running agent from prior process
                            }
                            byId[s.id] = RunningAgentRecord(
                                id = s.id,
                                name = s.title,
                                goal = "Saved agent session",
                                modelTier = tier,
                                state = st,
                                liveStatus = st.label,
                                startedAt = s.createdAt,
                                finishedAt = s.updatedAt
                            )
                        }
                    }
                    // Remove agents whose sessions were deleted from Room
                    val validIds = subSessions.map { it.id }.toSet()
                    byId.values
                        .filter { it.id in validIds || activeJobs.containsKey(it.id) }
                        .sortedByDescending { it.startedAt }
                }
            }
        }
    }

    /**
     * Spins off a new autonomous background sub-agent with its own persistent session.
     */
    suspend fun spawnSubAgent(
        name: String,
        taskPrompt: String,
        modelTier: ModelTierPreference? = null,
        reportBackToMainChat: Boolean = true
    ): RunningAgentRecord {
        val currentSettings = settingsRepository.getCurrent()
        val chosenTier = modelTier ?: currentSettings.modelTier
        val cleanName = name.trim().ifBlank { "Worker Agent" }.take(40)
        val cleanGoal = taskPrompt.trim()
        val agentId = "agent_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()

        // Create persistent Room session + initial task prompt immediately
        chatDao.upsertSession(
            ChatSessionEntity(
                id = agentId,
                title = cleanName,
                createdAt = now,
                updatedAt = now,
                sessionType = SessionType.SUB_AGENT,
                modelTierName = chosenTier.name,
                agentStatus = SubAgentState.QUEUED.name
            )
        )
        chatDao.insertMessage(
            ChatMessageEntity(
                sessionId = agentId,
                role = "user",
                content = cleanGoal,
                timestamp = now
            )
        )

        val record = RunningAgentRecord(
            id = agentId,
            name = cleanName,
            goal = cleanGoal,
            modelTier = chosenTier,
            state = SubAgentState.QUEUED,
            liveStatus = "Queued on ${chosenTier.shortName}...",
            startedAt = now
        )
        upsertRecord(record)

        val job = scope.launch {
            try {
                inferenceQueueMutex.withLock {
                    updateAgent(agentId) {
                        it.copy(
                            state = SubAgentState.RUNNING,
                            liveStatus = "Running on ${chosenTier.shortName}..."
                        )
                    }
                    chatDao.updateAgentStatus(agentId, SubAgentState.RUNNING.name)

                    val agentSettings = settingsRepository.getCurrent().copy(
                        modelTier = chosenTier,
                        systemPrompt = "You are sub-agent '$cleanName', an autonomous background worker spun off to complete a focused task. " +
                            "Be thorough, structured, and concise. Use available tools if needed, then present a clear final result."
                    )

                    val orchestrator = orchestratorProvider()
                    var finalText = ""
                    var finalThought: String? = null
                    val collectedTraces = mutableListOf<com.nanoagent.app.data.db.ToolTrace>()
                    var errorMsg: String? = null

                    orchestrator.runTurn(
                        historyMessages = emptyList(),
                        userText = cleanGoal,
                        attachments = emptyList(),
                        settings = agentSettings,
                        voiceMode = false,
                        sessionId = agentId,
                        sessionType = SessionType.SUB_AGENT
                    ).collect { event ->
                        when (event) {
                            is AgentStreamEvent.ThoughtChunk -> {
                                updateAgent(agentId) { it.copy(liveStatus = "Reasoning...") }
                            }
                            is AgentStreamEvent.ToolStarted -> {
                                updateAgent(agentId) { it.copy(liveStatus = "Using ${event.toolName}...") }
                            }
                            is AgentStreamEvent.ToolFinished -> {
                                collectedTraces += event.trace
                                updateAgent(agentId) { it.copy(liveStatus = "Tool ${event.trace.name} done") }
                            }
                            is AgentStreamEvent.TextChunk -> {
                                updateAgent(agentId) { it.copy(liveStatus = "Writing response...") }
                            }
                            is AgentStreamEvent.Completed -> {
                                finalText = event.finalText
                                finalThought = event.thoughtProcess
                            }
                            is AgentStreamEvent.Error -> {
                                errorMsg = event.message
                            }
                            is AgentStreamEvent.SentenceReady -> Unit
                        }
                    }

                    val finishedAt = System.currentTimeMillis()
                    if (errorMsg != null && finalText.isBlank()) {
                        chatDao.insertMessage(
                            ChatMessageEntity(
                                sessionId = agentId,
                                role = "model",
                                content = "Agent failed: $errorMsg",
                                timestamp = finishedAt
                            )
                        )
                        chatDao.updateAgentStatus(agentId, SubAgentState.FAILED.name, finishedAt)
                        updateAgent(agentId) {
                            it.copy(
                                state = SubAgentState.FAILED,
                                liveStatus = errorMsg ?: "Failed",
                                resultSummary = errorMsg,
                                finishedAt = finishedAt
                            )
                        }
                    } else {
                        val safeFinal = finalText.ifBlank { "Task completed." }
                        chatDao.insertMessage(
                            ChatMessageEntity(
                                sessionId = agentId,
                                role = "model",
                                content = safeFinal,
                                thoughtProcess = finalThought,
                                toolTracesJson = json.encodeToString(collectedTraces),
                                timestamp = finishedAt
                            )
                        )
                        chatDao.updateAgentStatus(agentId, SubAgentState.COMPLETED.name, finishedAt)
                        val summary = safeFinal.replace("\n", " ").take(180)
                        updateAgent(agentId) {
                            it.copy(
                                state = SubAgentState.COMPLETED,
                                liveStatus = "Completed",
                                resultSummary = summary,
                                finishedAt = finishedAt
                            )
                        }
                        if (reportBackToMainChat) {
                            postCompletionReportToMainChat(cleanName, agentId, safeFinal)
                        }
                    }
                }
            } catch (_: CancellationException) {
                val cancelledAt = System.currentTimeMillis()
                chatDao.updateAgentStatus(agentId, SubAgentState.CANCELLED.name, cancelledAt)
                updateAgent(agentId) {
                    it.copy(
                        state = SubAgentState.CANCELLED,
                        liveStatus = "Cancelled",
                        finishedAt = cancelledAt
                    )
                }
            } catch (e: Exception) {
                val failedAt = System.currentTimeMillis()
                val msg = e.localizedMessage ?: "Agent execution error"
                chatDao.updateAgentStatus(agentId, SubAgentState.FAILED.name, failedAt)
                updateAgent(agentId) {
                    it.copy(
                        state = SubAgentState.FAILED,
                        liveStatus = msg,
                        resultSummary = msg,
                        finishedAt = failedAt
                    )
                }
            } finally {
                activeJobs.remove(agentId)
            }
        }

        activeJobs[agentId] = job
        return record
    }

    fun cancelAgent(agentIdOrName: String): Boolean {
        val target = _agents.value.firstOrNull {
            it.id == agentIdOrName || it.name.equals(agentIdOrName, ignoreCase = true)
        } ?: return false
        val job = activeJobs.remove(target.id)
        return if (job != null) {
            job.cancel()
            true
        } else {
            false
        }
    }

    fun getAgentSnapshot(): List<RunningAgentRecord> = _agents.value

    private suspend fun postCompletionReportToMainChat(
        agentName: String,
        agentId: String,
        fullResult: String
    ) {
        val mainSession = chatDao.getSession(SessionType.MAIN_CONTROL_SESSION_ID) ?: return
        val now = System.currentTimeMillis()
        val preview = fullResult.trim().take(700)
        val report = "**[Sub-Agent `$agentName` Completed]** *(open `$agentName` in the left menu for full thread)*\n\n$preview"
        chatDao.insertMessage(
            ChatMessageEntity(
                sessionId = mainSession.id,
                role = "model",
                content = report,
                timestamp = now
            )
        )
        chatDao.updateSessionMeta(mainSession.id, mainSession.title, now)
    }

    private fun upsertRecord(record: RunningAgentRecord) {
        _agents.update { list ->
            (list.filterNot { it.id == record.id } + record).sortedByDescending { it.startedAt }
        }
    }

    private fun updateAgent(agentId: String, transform: (RunningAgentRecord) -> RunningAgentRecord) {
        _agents.update { list ->
            list.map { if (it.id == agentId) transform(it) else it }
        }
    }

    fun close() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
