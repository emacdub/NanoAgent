package com.nanoagent.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "nano_agent_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val MODEL_TIER = stringPreferencesKey("model_tier")
        val LITERT_BACKEND = stringPreferencesKey("litert_backend")
        val CUSTOM_LITERT_MODEL_PATH = stringPreferencesKey("custom_litert_model_path")
        val ENABLE_THINKING = booleanPreferencesKey("enable_thinking")
        val SHOW_THOUGHTS_IN_CHAT = booleanPreferencesKey("show_thoughts_in_chat")
        val TEMPERATURE = floatPreferencesKey("temperature")
        val TOP_K = intPreferencesKey("top_k")
        val MAX_OUTPUT_TOKENS = intPreferencesKey("max_output_tokens")
        val MAX_AGENT_TURNS = intPreferencesKey("max_agent_turns")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")

        val STT_ENGINE = stringPreferencesKey("stt_engine")
        val TTS_ENGINE = stringPreferencesKey("tts_engine")
        val ENABLE_VOICE_TTS = booleanPreferencesKey("enable_voice_tts")
        val VOICE_LOCALE_TAG = stringPreferencesKey("voice_locale_tag")
        val PREFERRED_TTS_VOICE = stringPreferencesKey("preferred_tts_voice")
        val TTS_SPEECH_RATE = floatPreferencesKey("tts_speech_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val AUTO_SPEAK_IN_CHAT = booleanPreferencesKey("auto_speak_in_chat")

        val AUTO_END_OF_SPEECH_MS = longPreferencesKey("auto_end_of_speech_ms")
        val SMART_TRAILING_PAUSE = booleanPreferencesKey("smart_trailing_pause")
        val USE_NEURAL_SILERO_VAD = booleanPreferencesKey("use_neural_silero_vad")
        val ENABLE_BARGE_IN = booleanPreferencesKey("enable_barge_in")
        val BARGE_IN_SENSITIVITY = floatPreferencesKey("barge_in_sensitivity")
        val AUTO_RESTART_LISTENING = booleanPreferencesKey("auto_restart_listening")

        val ENABLE_DEVICE_TOOLS = booleanPreferencesKey("enable_device_tools")
        val ENABLE_NOTES_TOOLS = booleanPreferencesKey("enable_notes_tools")
        val ENABLE_MEMORY_TOOLS = booleanPreferencesKey("enable_memory_tools")
        val ENABLE_WEB_SEARCH_TOOLS = booleanPreferencesKey("enable_web_search_tools")
        val STRICT_OFFLINE_MODE = booleanPreferencesKey("strict_offline_mode")
        val CONTROL_AGENT_SYSTEM_PROMPT = stringPreferencesKey("control_agent_system_prompt")
        val BACKGROUND_MEMORY_MODEL_TIER = stringPreferencesKey("background_memory_model_tier")
        val ENABLE_AUTO_BACKGROUND_MEMORY = booleanPreferencesKey("enable_auto_background_memory")
        val UPDATE_MANIFEST_URL = stringPreferencesKey("update_manifest_url")
    }

    val settings: Flow<AgentSettings> = context.settingsDataStore.data.map { prefs ->
        AgentSettings(
            modelTier = prefs[Keys.MODEL_TIER]?.let { runCatching { ModelTierPreference.valueOf(it) }.getOrNull() }
                ?: ModelTierPreference.GEMMA4_E4B_PREVIEW,
            liteRtBackend = prefs[Keys.LITERT_BACKEND]?.let { runCatching { LiteRtHardwareBackend.valueOf(it) }.getOrNull() }
                ?: LiteRtHardwareBackend.GPU,
            customLiteRtModelPath = prefs[Keys.CUSTOM_LITERT_MODEL_PATH] ?: "",
            enableThinking = prefs[Keys.ENABLE_THINKING] ?: true,
            showThoughtsInChat = prefs[Keys.SHOW_THOUGHTS_IN_CHAT] ?: true,
            temperature = prefs[Keys.TEMPERATURE] ?: 0.4f,
            topK = prefs[Keys.TOP_K] ?: 40,
            maxOutputTokens = prefs[Keys.MAX_OUTPUT_TOKENS] ?: 1024,
            maxAgentTurns = prefs[Keys.MAX_AGENT_TURNS] ?: 6,
            systemPrompt = prefs[Keys.SYSTEM_PROMPT] ?: AgentSettings.DEFAULT_SYSTEM_PROMPT,
            sttEngine = prefs[Keys.STT_ENGINE]?.let { runCatching { SttEnginePreference.valueOf(it) }.getOrNull() }
                ?: SttEnginePreference.MLKIT_GENAI_ADVANCED,
            ttsEngine = prefs[Keys.TTS_ENGINE]?.let { runCatching { TtsEnginePreference.valueOf(it) }.getOrNull() }
                ?: TtsEnginePreference.MLKIT_GENAI,
            enableVoiceTts = prefs[Keys.ENABLE_VOICE_TTS] ?: true,
            voiceLocaleTag = prefs[Keys.VOICE_LOCALE_TAG] ?: "en-US",
            preferredTtsVoiceName = prefs[Keys.PREFERRED_TTS_VOICE] ?: "star02",
            ttsSpeechRate = prefs[Keys.TTS_SPEECH_RATE] ?: 1.0f,
            ttsPitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            autoSpeakInChat = prefs[Keys.AUTO_SPEAK_IN_CHAT] ?: false,
            autoEndOfSpeechMs = prefs[Keys.AUTO_END_OF_SPEECH_MS] ?: 850L,
            smartTrailingPauseExtension = prefs[Keys.SMART_TRAILING_PAUSE] ?: true,
            useNeuralSileroVad = prefs[Keys.USE_NEURAL_SILERO_VAD] ?: true,
            enableBargeIn = prefs[Keys.ENABLE_BARGE_IN] ?: true,
            bargeInSensitivity = prefs[Keys.BARGE_IN_SENSITIVITY] ?: 0.6f,
            autoRestartListening = prefs[Keys.AUTO_RESTART_LISTENING] ?: true,
            enableDeviceTools = prefs[Keys.ENABLE_DEVICE_TOOLS] ?: true,
            enableNotesTools = prefs[Keys.ENABLE_NOTES_TOOLS] ?: true,
            enableMemoryTools = prefs[Keys.ENABLE_MEMORY_TOOLS] ?: true,
            enableWebSearchTools = prefs[Keys.ENABLE_WEB_SEARCH_TOOLS] ?: true,
            strictOfflineMode = prefs[Keys.STRICT_OFFLINE_MODE] ?: false,
            controlAgentSystemPrompt = prefs[Keys.CONTROL_AGENT_SYSTEM_PROMPT]?.takeIf { it.isNotBlank() }
                ?: AgentSettings.DEFAULT_CONTROL_AGENT_SYSTEM_PROMPT,
            backgroundMemoryModelTier = prefs[Keys.BACKGROUND_MEMORY_MODEL_TIER]
                ?.let { runCatching { ModelTierPreference.valueOf(it) }.getOrNull() }
                ?: ModelTierPreference.GEMMA4_E2B_PREVIEW,
            enableAutoBackgroundMemory = prefs[Keys.ENABLE_AUTO_BACKGROUND_MEMORY] ?: true,
            updateManifestUrl = prefs[Keys.UPDATE_MANIFEST_URL]?.takeIf { it.isNotBlank() }
                ?: AgentSettings.DEFAULT_UPDATE_MANIFEST_URL
        )
    }

    suspend fun getCurrent(): AgentSettings = settings.first()

    suspend fun update(transform: (AgentSettings) -> AgentSettings) {
        val updated = transform(getCurrent())
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.MODEL_TIER] = updated.modelTier.name
            prefs[Keys.LITERT_BACKEND] = updated.liteRtBackend.name
            prefs[Keys.CUSTOM_LITERT_MODEL_PATH] = updated.customLiteRtModelPath
            prefs[Keys.ENABLE_THINKING] = updated.enableThinking
            prefs[Keys.SHOW_THOUGHTS_IN_CHAT] = updated.showThoughtsInChat
            prefs[Keys.TEMPERATURE] = updated.temperature
            prefs[Keys.TOP_K] = updated.topK
            prefs[Keys.MAX_OUTPUT_TOKENS] = updated.maxOutputTokens
            prefs[Keys.MAX_AGENT_TURNS] = updated.maxAgentTurns
            prefs[Keys.SYSTEM_PROMPT] = updated.systemPrompt

            prefs[Keys.STT_ENGINE] = updated.sttEngine.name
            prefs[Keys.TTS_ENGINE] = updated.ttsEngine.name
            prefs[Keys.ENABLE_VOICE_TTS] = updated.enableVoiceTts
            prefs[Keys.VOICE_LOCALE_TAG] = updated.voiceLocaleTag
            prefs[Keys.PREFERRED_TTS_VOICE] = updated.preferredTtsVoiceName
            prefs[Keys.TTS_SPEECH_RATE] = updated.ttsSpeechRate
            prefs[Keys.TTS_PITCH] = updated.ttsPitch
            prefs[Keys.AUTO_SPEAK_IN_CHAT] = updated.autoSpeakInChat

            prefs[Keys.AUTO_END_OF_SPEECH_MS] = updated.autoEndOfSpeechMs
            prefs[Keys.SMART_TRAILING_PAUSE] = updated.smartTrailingPauseExtension
            prefs[Keys.USE_NEURAL_SILERO_VAD] = updated.useNeuralSileroVad
            prefs[Keys.ENABLE_BARGE_IN] = updated.enableBargeIn
            prefs[Keys.BARGE_IN_SENSITIVITY] = updated.bargeInSensitivity
            prefs[Keys.AUTO_RESTART_LISTENING] = updated.autoRestartListening

            prefs[Keys.ENABLE_DEVICE_TOOLS] = updated.enableDeviceTools
            prefs[Keys.ENABLE_NOTES_TOOLS] = updated.enableNotesTools
            prefs[Keys.ENABLE_MEMORY_TOOLS] = updated.enableMemoryTools
            prefs[Keys.ENABLE_WEB_SEARCH_TOOLS] = updated.enableWebSearchTools
            prefs[Keys.STRICT_OFFLINE_MODE] = updated.strictOfflineMode
            prefs[Keys.CONTROL_AGENT_SYSTEM_PROMPT] = updated.controlAgentSystemPrompt
            prefs[Keys.BACKGROUND_MEMORY_MODEL_TIER] = updated.backgroundMemoryModelTier.name
            prefs[Keys.ENABLE_AUTO_BACKGROUND_MEMORY] = updated.enableAutoBackgroundMemory
            prefs[Keys.UPDATE_MANIFEST_URL] = updated.updateManifestUrl
        }
    }
}
