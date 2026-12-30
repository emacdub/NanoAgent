package com.nanoagent.app.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nanoagent.app.AppContainer
import com.nanoagent.app.ai.AiCoreStatus
import com.nanoagent.app.data.models.DownloadableModelSpec
import com.nanoagent.app.data.models.ModelDownloadState
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.LlmRuntimeBackend
import com.nanoagent.app.data.settings.ModelTierPreference
import com.nanoagent.app.data.settings.SttEnginePreference
import com.nanoagent.app.data.settings.TtsEnginePreference
import com.nanoagent.app.voice.MlKitTtsEngine
import com.nanoagent.app.voice.SttCapabilities
import com.nanoagent.app.voice.TtsCapabilities
import com.nanoagent.app.voice.VoiceOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceDiagnostics(
    val sttStatus: SttCapabilities = SttCapabilities("Checking...", false),
    val ttsStatus: TtsCapabilities = TtsCapabilities("Checking...", false, MlKitTtsEngine.DEFAULT_NEURAL_VOICES, ""),
    val availableVoices: List<VoiceOption> = MlKitTtsEngine.DEFAULT_NEURAL_VOICES,
    val sileroVadInstalled: Boolean = false
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    val settings: StateFlow<AgentSettings> = container.settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AgentSettings())

    val downloadStates: StateFlow<Map<String, ModelDownloadState>> =
        container.modelDownloadManager.states

    val updateState = container.appUpdateManager.state

    val activeModelStatus: StateFlow<AiCoreStatus> = combine(
        settings,
        container.modelManager.status,
        container.liteRtModelManager.status
    ) { current, aiCore, liteRt ->
        if (current.modelTier.runtime == LlmRuntimeBackend.LITERT_LM) liteRt else aiCore
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AiCoreStatus())

    private val _diagnostics = MutableStateFlow(VoiceDiagnostics())
    val diagnostics: StateFlow<VoiceDiagnostics> = _diagnostics.asStateFlow()

    init {
        refreshDiagnostics()
    }

    fun updateSettings(transform: (AgentSettings) -> AgentSettings) {
        viewModelScope.launch {
            val prev = container.settingsRepository.getCurrent()
            container.settingsRepository.update(transform)
            val updated = container.settingsRepository.getCurrent()

            // When switching TTS engine, default to its first voice if current voice doesn't belong to it
            if (updated.ttsEngine != prev.ttsEngine) {
                val defaultVoice = defaultVoiceIdForEngine(updated.ttsEngine)
                if (defaultVoice != null) {
                    container.settingsRepository.update { it.copy(preferredTtsVoiceName = defaultVoice) }
                }
            }

            if (updated.modelTier != prev.modelTier || updated.liteRtBackend != prev.liteRtBackend) {
                prepareSelectedModel(updated)
            }
            refreshDiagnostics()
        }
    }

    private suspend fun prepareSelectedModel(current: AgentSettings) {
        if (current.modelTier.runtime == LlmRuntimeBackend.LITERT_LM) {
            container.liteRtModelManager.checkAndPrepare(current)
        } else {
            container.modelManager.ensureInitialized(current.modelTier)
        }
    }

    fun refreshDiagnostics() {
        viewModelScope.launch {
            container.modelDownloadManager.refreshInstalledStates()
            val current = container.settingsRepository.getCurrent()
            prepareSelectedModel(current)

            val stt = when {
                current.sttEngine.sherpaCatalogId != null -> container.sherpaAsrEngine.checkCapabilities(current)
                current.sttEngine == SttEnginePreference.PLATFORM_OFFLINE -> container.platformSttEngine.checkCapabilities(current)
                else -> {
                    val ml = container.mlKitSttEngine.checkCapabilities(current)
                    if (ml.isAvailable) ml else container.platformSttEngine.checkCapabilities(current)
                }
            }

            val tts = when {
                current.ttsEngine.sherpaCatalogId != null -> container.sherpaTtsEngine.checkCapabilities(current)
                current.ttsEngine == TtsEnginePreference.PLATFORM -> container.platformTtsEngine.checkCapabilities(current)
                else -> {
                    val ml = container.mlKitTtsEngine.checkCapabilities(current)
                    if (ml.isAvailable) ml else container.platformTtsEngine.checkCapabilities(current)
                }
            }

            val voices = when {
                current.ttsEngine.sherpaCatalogId != null -> {
                    OnDeviceModelCatalog.findById(current.ttsEngine.sherpaCatalogId)?.voices.orEmpty()
                }
                current.ttsEngine == TtsEnginePreference.MLKIT_GENAI -> {
                    tts.voices.ifEmpty { MlKitTtsEngine.DEFAULT_NEURAL_VOICES }
                }
                else -> tts.voices
            }

            _diagnostics.update {
                VoiceDiagnostics(
                    sttStatus = stt,
                    ttsStatus = tts,
                    availableVoices = voices,
                    sileroVadInstalled = container.sileroVadHelper.isInstalled()
                )
            }
        }
    }

    fun downloadCatalogModel(spec: DownloadableModelSpec) {
        viewModelScope.launch {
            container.modelDownloadManager.downloadModel(spec)
            refreshDiagnostics()
        }
    }

    fun deleteCatalogModel(spec: DownloadableModelSpec) {
        viewModelScope.launch {
            container.modelDownloadManager.deleteModel(spec)
            refreshDiagnostics()
        }
    }

    fun importCustomLiteRtModel(uri: Uri) {
        viewModelScope.launch {
            container.modelDownloadManager.importCustomLiteRtModel(uri).onSuccess { path ->
                container.settingsRepository.update {
                    it.copy(
                        customLiteRtModelPath = path,
                        modelTier = ModelTierPreference.LITERT_CUSTOM
                    )
                }
                refreshDiagnostics()
            }
        }
    }

    fun downloadActiveAiCoreModel() {
        viewModelScope.launch {
            val current = container.settingsRepository.getCurrent()
            if (current.modelTier.runtime == LlmRuntimeBackend.AICORE) {
                container.modelManager.downloadActiveModel(current.modelTier)
            } else {
                val id = current.modelTier.catalogModelId ?: return@launch
                val spec = OnDeviceModelCatalog.findById(id) ?: return@launch
                downloadCatalogModel(spec)
            }
        }
    }

    fun warmupModel() {
        viewModelScope.launch {
            val current = container.settingsRepository.getCurrent()
            if (current.modelTier.runtime == LlmRuntimeBackend.AICORE) {
                container.modelManager.warmup()
            } else {
                container.liteRtModelManager.checkAndPrepare(current)
            }
        }
    }

    fun testVoice(sampleText: String = "Hello! I am NanoAgent running completely on-device. You can interrupt me anytime just by speaking.") {
        container.voiceCoordinator.speakOneShotFromChat(sampleText)
    }

    fun clearAllChats() {
        viewModelScope.launch {
            container.database.chatDao().clearNonMainSessions()
            container.database.chatDao().clearSessionMessages(com.nanoagent.app.data.db.SessionType.MAIN_CONTROL_SESSION_ID)
            container.persistentMemoryStore.clearContextDigest()
        }
    }

    fun clearAllMemories() {
        viewModelScope.launch {
            container.database.memoryDao().clearAllMemories()
        }
    }

    fun checkForAppUpdates(feedUrl: String) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(updateManifestUrl = feedUrl.trim()) }
            container.appUpdateManager.checkForUpdates(feedUrl)
        }
    }

    fun downloadAndInstallAppUpdate() {
        viewModelScope.launch {
            container.appUpdateManager.downloadAndInstallUpdate()
        }
    }

    private fun defaultVoiceIdForEngine(engine: TtsEnginePreference): String? {
        val sherpaId = engine.sherpaCatalogId
        if (sherpaId != null) {
            return OnDeviceModelCatalog.findById(sherpaId)?.voices?.firstOrNull()?.id
        }
        return when (engine) {
            TtsEnginePreference.MLKIT_GENAI -> "star02"
            TtsEnginePreference.PLATFORM -> ""
            else -> null
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(container) as T
                }
            }
    }
}
