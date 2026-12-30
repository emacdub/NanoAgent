package com.nanoagent.app.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nanoagent.app.AppContainer
import com.nanoagent.app.ai.AgentStreamEvent
import com.nanoagent.app.ai.AiCoreStatus
import com.nanoagent.app.ai.BackgroundMemoryStatus
import com.nanoagent.app.ai.RunningAgentRecord
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ChatSessionEntity
import com.nanoagent.app.data.db.SessionType
import com.nanoagent.app.data.db.ToolTrace
import com.nanoagent.app.data.models.ModelDownloadState
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.LlmRuntimeBackend
import com.nanoagent.app.data.settings.ModelTierPreference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class ChatUiState(
    val activeSessionId: String = SessionType.MAIN_CONTROL_SESSION_ID,
    val pendingAttachments: List<AttachmentRef> = emptyList(),
    val isImportingAttachment: Boolean = false,
    val isGenerating: Boolean = false,
    val streamingText: String = "",
    val streamingThought: String = "",
    val activeToolStatus: String? = null,
    val streamingToolTraces: List<ToolTrace> = emptyList(),
    val errorBanner: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(private val container: AppContainer) : ViewModel() {

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val chatDao = container.database.chatDao()

    // Always boot directly into the persistent Main Control Agent chat
    private val _activeSessionId = MutableStateFlow(SessionType.MAIN_CONTROL_SESSION_ID)
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    val sessions: StateFlow<List<ChatSessionEntity>> = chatDao.observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeSession: StateFlow<ChatSessionEntity?> = combine(sessions, activeSessionId) { all, id ->
        all.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val regularConversations: StateFlow<List<ChatSessionEntity>> = sessions
        .map { list -> list.filter { it.sessionType == SessionType.REGULAR_CHAT } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val runningAgents: StateFlow<List<RunningAgentRecord>> = container.agentRuntimeManager.agents

    val backgroundMemoryStatus: StateFlow<BackgroundMemoryStatus> =
        container.backgroundMemoryEngine.status

    val messages: StateFlow<List<ChatMessageEntity>> = _activeSessionId
        .flatMapLatest { sessionId -> chatDao.observeMessages(sessionId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AgentSettings> = container.settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AgentSettings())

    val downloadStates: StateFlow<Map<String, ModelDownloadState>> =
        container.modelDownloadManager.states

    /** Unified live status for whichever LLM runtime (Android AICore or LiteRT-LM) is currently selected. */
    val activeModelStatus: StateFlow<AiCoreStatus> = combine(
        settings,
        container.modelManager.status,
        container.liteRtModelManager.status
    ) { currentSettings, aiCoreStatus, liteRtStatus ->
        if (currentSettings.modelTier.runtime == LlmRuntimeBackend.LITERT_LM) {
            liteRtStatus
        } else {
            aiCoreStatus
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AiCoreStatus())

    private val _uiState = MutableStateFlow(ChatUiState(activeSessionId = SessionType.MAIN_CONTROL_SESSION_ID))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var activeGenerationJob: Job? = null

    init {
        viewModelScope.launch {
            ensureMainControlSessionExists()
            val initialSettings = container.settingsRepository.getCurrent()
            prepareSelectedModel(initialSettings)
        }
    }

    private suspend fun ensureMainControlSessionExists() {
        val existing = chatDao.getSession(SessionType.MAIN_CONTROL_SESSION_ID)
        if (existing == null) {
            val now = System.currentTimeMillis()
            chatDao.upsertSession(
                ChatSessionEntity(
                    id = SessionType.MAIN_CONTROL_SESSION_ID,
                    title = "Main Control Agent",
                    createdAt = now,
                    updatedAt = now,
                    sessionType = SessionType.MAIN_CONTROL
                )
            )
        } else if (existing.sessionType != SessionType.MAIN_CONTROL) {
            chatDao.upsertSession(existing.copy(sessionType = SessionType.MAIN_CONTROL, title = "Main Control Agent"))
        }
    }

    fun selectModelTier(tier: ModelTierPreference) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(modelTier = tier) }
            val currentId = _activeSessionId.value
            chatDao.updateSessionModel(currentId, tier.name)
            val updated = container.settingsRepository.getCurrent()
            prepareSelectedModel(updated)
        }
    }

    private suspend fun prepareSelectedModel(currentSettings: AgentSettings) {
        if (currentSettings.modelTier.runtime == LlmRuntimeBackend.LITERT_LM) {
            container.liteRtModelManager.checkAndPrepare(currentSettings)
        } else {
            val model = container.modelManager.ensureInitialized(currentSettings.modelTier)
            if (model != null) {
                container.modelManager.warmup()
            }
        }
    }

    fun openMainControlAgent() {
        selectSession(SessionType.MAIN_CONTROL_SESSION_ID)
    }

    fun selectSession(sessionId: String) {
        stopGeneration()
        _activeSessionId.value = sessionId
        _uiState.update { it.copy(activeSessionId = sessionId, errorBanner = null) }
        // If the selected regular chat / sub-agent was pinned to a model tier, sync active model smoothly
        viewModelScope.launch {
            val session = chatDao.getSession(sessionId)
            val pinnedTier = session?.modelTierName?.let {
                runCatching { ModelTierPreference.valueOf(it) }.getOrNull()
            }
            if (pinnedTier != null && pinnedTier != settings.value.modelTier) {
                container.settingsRepository.update { it.copy(modelTier = pinnedTier) }
                prepareSelectedModel(container.settingsRepository.getCurrent())
            }
        }
    }

    /**
     * Spins off a clean standalone Regular Model Chat (no Control Agent MEMORY.md or control tools).
     */
    fun spinOffRegularModelChat(modelTier: ModelTierPreference? = null) {
        stopGeneration()
        viewModelScope.launch {
            val chosenTier = modelTier ?: settings.value.modelTier
            if (modelTier != null && modelTier != settings.value.modelTier) {
                container.settingsRepository.update { it.copy(modelTier = chosenTier) }
                prepareSelectedModel(container.settingsRepository.getCurrent())
            }
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            chatDao.upsertSession(
                ChatSessionEntity(
                    id = id,
                    title = "New ${chosenTier.shortName} Chat",
                    createdAt = now,
                    updatedAt = now,
                    sessionType = SessionType.REGULAR_CHAT,
                    modelTierName = chosenTier.name
                )
            )
            _activeSessionId.value = id
            _uiState.update {
                it.copy(
                    activeSessionId = id,
                    pendingAttachments = emptyList(),
                    errorBanner = null
                )
            }
        }
    }

    /** Backward-compatible alias that spins off a clean Regular Model Chat. */
    fun createNewSession() {
        spinOffRegularModelChat(modelTier = null)
    }

    /**
     * Spins off an autonomous background Sub-Agent that runs in the background and shows up in Running Agents.
     */
    fun spawnBackgroundAgent(
        name: String,
        taskPrompt: String,
        modelTier: ModelTierPreference,
        openImmediately: Boolean = true
    ) {
        if (taskPrompt.isBlank()) return
        viewModelScope.launch {
            val record = container.agentRuntimeManager.spawnSubAgent(
                name = name.ifBlank { "Worker Agent" },
                taskPrompt = taskPrompt,
                modelTier = modelTier,
                reportBackToMainChat = true
            )
            if (openImmediately) {
                _activeSessionId.value = record.id
                _uiState.update { it.copy(activeSessionId = record.id, errorBanner = null) }
            }
        }
    }

    fun cancelBackgroundAgent(agentId: String) {
        container.agentRuntimeManager.cancelAgent(agentId)
    }

    fun triggerBackgroundMemorySync() {
        container.backgroundMemoryEngine.triggerManualSync()
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            if (sessionId == SessionType.MAIN_CONTROL_SESSION_ID) {
                // Never delete the persistent Main Control Agent session itself; clear messages + digest instead
                chatDao.clearSessionMessages(sessionId)
                container.persistentMemoryStore.clearContextDigest()
                return@launch
            }
            container.agentRuntimeManager.cancelAgent(sessionId)
            chatDao.deleteSession(sessionId)
            if (_activeSessionId.value == sessionId) {
                openMainControlAgent()
            }
        }
    }

    fun addAttachmentFromUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingAttachment = true, errorBanner = null) }
            runCatching { container.attachmentManager.importUri(uri) }
                .onSuccess { attachment ->
                    _uiState.update {
                        it.copy(
                            pendingAttachments = it.pendingAttachments + attachment,
                            isImportingAttachment = false
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isImportingAttachment = false,
                            errorBanner = "Could not attach file: ${err.localizedMessage}"
                        )
                    }
                }
        }
    }

    fun removePendingAttachment(id: String) {
        _uiState.update { state ->
            state.copy(pendingAttachments = state.pendingAttachments.filterNot { it.id == id })
        }
    }

    fun sendMessage(rawText: String) {
        val trimmed = rawText.trim()
        val attachments = _uiState.value.pendingAttachments
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        if (_uiState.value.isGenerating) return

        val sessionId = _activeSessionId.value
        _uiState.update {
            it.copy(
                pendingAttachments = emptyList(),
                isGenerating = true,
                streamingText = "",
                streamingThought = "",
                activeToolStatus = null,
                streamingToolTraces = emptyList(),
                errorBanner = null
            )
        }

        activeGenerationJob = viewModelScope.launch {
            val currentSettings = container.settingsRepository.getCurrent()
            val now = System.currentTimeMillis()
            val titleSeed = trimmed.ifBlank { attachments.firstOrNull()?.displayName ?: "Attachment" }.take(44)

            val existing = chatDao.getSession(sessionId)
            val resolvedSessionType = existing?.sessionType ?: if (sessionId == SessionType.MAIN_CONTROL_SESSION_ID) {
                SessionType.MAIN_CONTROL
            } else {
                SessionType.REGULAR_CHAT
            }

            if (existing == null) {
                chatDao.upsertSession(
                    ChatSessionEntity(
                        id = sessionId,
                        title = if (resolvedSessionType == SessionType.MAIN_CONTROL) "Main Control Agent" else titleSeed,
                        createdAt = now,
                        updatedAt = now,
                        sessionType = resolvedSessionType,
                        modelTierName = currentSettings.modelTier.name
                    )
                )
            } else {
                val isPlaceholderTitle = existing.sessionType == SessionType.REGULAR_CHAT &&
                    (existing.title == "New Chat" || existing.title.startsWith("New "))
                val updatedTitle = if (isPlaceholderTitle) titleSeed else existing.title
                chatDao.updateSessionMeta(sessionId, updatedTitle, now)
            }

            val historyBeforeTurn = chatDao.getMessages(sessionId)
            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "user",
                    content = trimmed,
                    attachmentsJson = json.encodeToString(attachments),
                    timestamp = now
                )
            )

            container.orchestrator.runTurn(
                historyMessages = historyBeforeTurn,
                userText = trimmed,
                attachments = attachments,
                settings = currentSettings,
                voiceMode = false,
                sessionId = sessionId,
                sessionType = resolvedSessionType
            ).collect { event ->
                when (event) {
                    is AgentStreamEvent.ThoughtChunk -> {
                        _uiState.update { it.copy(streamingThought = it.streamingThought + event.delta) }
                    }
                    is AgentStreamEvent.TextChunk -> {
                        _uiState.update { it.copy(streamingText = it.streamingText + event.delta) }
                    }
                    is AgentStreamEvent.ToolStarted -> {
                        _uiState.update {
                            it.copy(activeToolStatus = "Running ${event.toolName}(${event.argsSummary})...")
                        }
                    }
                    is AgentStreamEvent.ToolFinished -> {
                        _uiState.update {
                            it.copy(
                                activeToolStatus = null,
                                streamingToolTraces = it.streamingToolTraces + event.trace
                            )
                        }
                    }
                    is AgentStreamEvent.Completed -> {
                        chatDao.insertMessage(
                            ChatMessageEntity(
                                sessionId = sessionId,
                                role = "model",
                                content = event.finalText,
                                thoughtProcess = event.thoughtProcess,
                                toolTracesJson = json.encodeToString(event.toolTraces),
                                timestamp = System.currentTimeMillis()
                            )
                        )
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                streamingText = "",
                                streamingThought = "",
                                activeToolStatus = null,
                                streamingToolTraces = emptyList()
                            )
                        }
                        if (resolvedSessionType == SessionType.MAIN_CONTROL) {
                            container.backgroundMemoryEngine.notifyMainAgentTurnCompleted()
                        }
                        if (currentSettings.autoSpeakInChat) {
                            container.voiceCoordinator.speakOneShotFromChat(event.finalText)
                        }
                    }
                    is AgentStreamEvent.Error -> {
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                activeToolStatus = null,
                                errorBanner = event.message
                            )
                        }
                    }
                    is AgentStreamEvent.SentenceReady -> Unit
                }
            }
        }
    }

    fun stopGeneration() {
        container.orchestrator.cancelActiveGeneration()
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _uiState.update {
            it.copy(
                isGenerating = false,
                activeToolStatus = null
            )
        }
    }

    fun downloadActiveModel() {
        viewModelScope.launch {
            val currentSettings = container.settingsRepository.getCurrent()
            if (currentSettings.modelTier.runtime == LlmRuntimeBackend.LITERT_LM) {
                val catalogId = currentSettings.modelTier.catalogModelId ?: return@launch
                val spec = OnDeviceModelCatalog.findById(catalogId) ?: return@launch
                container.modelDownloadManager.downloadModel(spec).onSuccess {
                    container.liteRtModelManager.checkAndPrepare(currentSettings)
                }
            } else {
                container.modelManager.downloadActiveModel(currentSettings.modelTier)
            }
        }
    }

    fun speakMessage(text: String) {
        container.voiceCoordinator.speakOneShotFromChat(text)
    }

    fun dismissError() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun parseAttachments(jsonStr: String): List<AttachmentRef> =
        runCatching { json.decodeFromString<List<AttachmentRef>>(jsonStr) }.getOrDefault(emptyList())

    fun parseToolTraces(jsonStr: String): List<ToolTrace> =
        runCatching { json.decodeFromString<List<ToolTrace>>(jsonStr) }.getOrDefault(emptyList())

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(container) as T
                }
            }
    }
}
