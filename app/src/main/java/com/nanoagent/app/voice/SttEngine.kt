package com.nanoagent.app.voice

import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.flow.Flow

sealed interface SttEvent {
    data object Ready : SttEvent
    data class DownloadProgress(val statusText: String) : SttEvent
    data class AudioLevel(val level: Float) : SttEvent // 0f..1f
    data class PartialTranscript(val text: String) : SttEvent
    /** 0f..1f visual progress toward auto end-of-prompt lock-in while pausing after speech. */
    data class EndOfSpeechProgress(val progress: Float) : SttEvent
    data class FinalTranscript(val text: String) : SttEvent
    data class Error(val message: String, val isRecoverable: Boolean = true) : SttEvent
}

data class SttCapabilities(
    val engineName: String,
    val isAvailable: Boolean,
    val isDownloadable: Boolean = false,
    val detail: String = ""
)

interface SttEngine {
    suspend fun checkCapabilities(settings: AgentSettings): SttCapabilities
    fun listenOnce(settings: AgentSettings, preRollAudio: FloatArray? = null): Flow<SttEvent>
    suspend fun stop()
    fun close()
}
