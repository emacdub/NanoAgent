package com.nanoagent.app.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nanoagent.app.AppContainer
import com.nanoagent.app.ai.AgentStreamEvent
import com.nanoagent.app.ai.AiCoreStatus
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ChatSessionEntity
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class ChatUiState(
    val activeSessionId: String = "",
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

    private val _activeSessionId = MutableStateFlow(UUID.randomUUID().toString())
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    val sessions: StateFlow<List<ChatSessionEntity>> = chatDao.observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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

    private val _uiState = MutableStateFlow(ChatUiState(activeSessionId = _activeSessionId.value))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var activeGenerationJob: Job? = null

    init {
        viewModelScope.launch {
            val initialSettings = container.settingsRepository.getCurrent()
            prepareSelectedModel(initialSettings)
        }
    }

    fun selectModelTier(tier: ModelTierPreference) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(modelTier = tier) }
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

    fun selectSession(sessionId: String) {
        stopGeneration()
        _activeSessionId.value = sessionId
        _uiState.update { it.copy(activeSessionId = sessionId, errorBanner = null) }
    }

    fun createNewSession() {
        stopGeneration()
        val id = UUID.randomUUID().toString()
        _activeSessionId.value = id
        _uiState.update {
            it.copy(
                activeSessionId = id,
                pendingAttachments = emptyList(),
                errorBanner = null
            )
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            chatDao.deleteSession(sessionId)
            if (_activeSessionId.value == sessionId) {
                createNewSession()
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
            if (existing == null) {
                chatDao.upsertSession(
                    ChatSessionEntity(
                        id = sessionId,
                        title = titleSeed,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            } else {
                val updatedTitle = if (existing.title == "New Chat") titleSeed else existing.title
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
                sessionId = sessionId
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
