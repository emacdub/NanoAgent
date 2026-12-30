package com.nanoagent.app.voice

import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.flow.Flow

data class VoiceOption(
    val id: String,
    val displayName: String,
    val description: String,
    val localeTag: String,
    val isNeural: Boolean
)

sealed interface TtsEvent {
    data class DownloadProgress(val statusText: String) : TtsEvent
    data object Started : TtsEvent
    data class WordRange(val start: Int, val end: Int) : TtsEvent
    data object Done : TtsEvent
    data object Stopped : TtsEvent
    data class Error(val message: String) : TtsEvent
}

data class TtsCapabilities(
    val engineName: String,
    val isAvailable: Boolean,
    val voices: List<VoiceOption>,
    val detail: String
)

interface TtsEngine {
    suspend fun checkCapabilities(settings: AgentSettings): TtsCapabilities
    fun speak(text: String, settings: AgentSettings): Flow<TtsEvent>
    suspend fun stop()
    fun close()
}
