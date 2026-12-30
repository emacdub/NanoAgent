package com.nanoagent.app.voice

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.SttEnginePreference
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * On-device ML Kit GenAI Speech Recognition engine with automatic Advanced -> Basic mode
 * fallback, live audio levels, partial transcription, and auto end-of-speech silence detection.
 */
class MlKitSttEngine : SttEngine {

    private var activeRecognizer: SpeechRecognizer? = null

    override suspend fun checkCapabilities(settings: AgentSettings): SttCapabilities {
        val locale = Locale.forLanguageTag(settings.voiceLocaleTag)
        val modes = when (settings.sttEngine) {
            SttEnginePreference.MLKIT_GENAI_ADVANCED -> listOf(
                SpeechRecognizerOptions.Mode.MODE_ADVANCED to "ML Kit GenAI Speech (Advanced)",
                SpeechRecognizerOptions.Mode.MODE_BASIC to "ML Kit Speech (Basic)"
            )
            else -> listOf(
                SpeechRecognizerOptions.Mode.MODE_BASIC to "ML Kit Speech (Basic)"
            )
        }

        for ((mode, label) in modes) {
            val client = createClient(locale, mode)
            val status = runCatching { client.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
            runCatching { client.close() }
            when (status) {
                FeatureStatus.AVAILABLE -> return SttCapabilities(
                    engineName = label,
                    isAvailable = true,
                    detail = "On-device model ready"
                )
                FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> return SttCapabilities(
                    engineName = label,
                    isAvailable = true,
                    isDownloadable = true,
                    detail = "On-device speech model ready to download"
                )
            }
        }
        return SttCapabilities(
            engineName = "ML Kit Speech",
            isAvailable = false,
            detail = "Unavailable on this device; will use Android SpeechRecognizer fallback."
        )
    }

    override fun listenOnce(
        settings: AgentSettings,
        preRollAudio: FloatArray?
    ): Flow<SttEvent> = channelFlow {
        val locale = Locale.forLanguageTag(settings.voiceLocaleTag)
        val preferredMode = if (settings.sttEngine == SttEnginePreference.MLKIT_GENAI_BASIC) {
            SpeechRecognizerOptions.Mode.MODE_BASIC
        } else {
            SpeechRecognizerOptions.Mode.MODE_ADVANCED
        }

        val recognizer = resolveAvailableClient(locale, preferredMode)
        if (recognizer == null) {
            send(SttEvent.Error("ML Kit Speech Recognition is unavailable on this device.", isRecoverable = false))
            return@channelFlow
        }
        activeRecognizer = recognizer

        val status = runCatching { recognizer.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        if (status == FeatureStatus.DOWNLOADABLE) {
            send(SttEvent.DownloadProgress("Downloading local speech model..."))
            var downloadOk = false
            runCatching {
                recognizer.download().collect { dl ->
                    when (dl) {
                        is DownloadStatus.DownloadProgress -> {
                            send(SttEvent.DownloadProgress("Downloading speech model (${dl.totalBytesDownloaded / 1024} KB)..."))
                        }
                        is DownloadStatus.DownloadCompleted -> downloadOk = true
                        is DownloadStatus.DownloadFailed -> {
                            send(SttEvent.Error("Speech model download failed: ${dl.e.localizedMessage}", isRecoverable = false))
                        }
                        else -> Unit
                    }
                }
            }
            if (!downloadOk) {
                closeClient(recognizer)
                return@channelFlow
            }
        } else if (status == FeatureStatus.UNAVAILABLE) {
            send(SttEvent.Error("Local speech model unavailable.", isRecoverable = false))
            closeClient(recognizer)
            return@channelFlow
        }

        val finalizedSegments = mutableListOf<String>()
        var latestPartial = ""
        var emittedFinal = false
        var silenceJob: Job? = null

        fun combinedTranscript(): String {
            return (finalizedSegments + latestPartial)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .trim()
        }

        val request = speechRecognizerRequest {
            audioSource = AudioSource.fromMic()
        }

        send(SttEvent.Ready)

        var recJob: Job? = null
        fun armSilenceTimerSafe() {
            silenceJob?.cancel()
            trySend(SttEvent.EndOfSpeechProgress(0f))
            val currentText = combinedTranscript()
            val targetMs = EndOfPromptDetector.computeSilenceWindowMs(
                baseSilenceMs = settings.autoEndOfSpeechMs,
                currentTranscript = currentText,
                smartExtensionEnabled = settings.smartTrailingPauseExtension
            )
            silenceJob = launch {
                val startAt = System.currentTimeMillis()
                while (true) {
                    val elapsed = System.currentTimeMillis() - startAt
                    if (elapsed >= targetMs) break
                    if (elapsed > 220L) {
                        trySend(SttEvent.EndOfSpeechProgress((elapsed.toFloat() / targetMs.toFloat()).coerceIn(0f, 1f)))
                    }
                    delay(65L)
                }
                val transcript = combinedTranscript()
                trySend(SttEvent.EndOfSpeechProgress(0f))
                if (transcript.isNotBlank() && !emittedFinal) {
                    emittedFinal = true
                    runCatching { recognizer.stopRecognition() }
                    send(SttEvent.FinalTranscript(transcript))
                    recJob?.cancel()
                }
            }
        }

        try {
            recJob = launch {
                recognizer.startRecognition(request).collect { response ->
                    when (response) {
                        is SpeechRecognizerResponse.AudioLevelResponse -> {
                            val normalized = normalizeAudioLevel(response.audioLevel.toFloat())
                            trySend(SttEvent.AudioLevel(normalized))
                        }
                        is SpeechRecognizerResponse.PartialTextResponse -> {
                            val partial = response.text.trim()
                            if (partial.isNotEmpty()) {
                                latestPartial = partial
                                send(SttEvent.PartialTranscript(combinedTranscript()))
                                armSilenceTimerSafe()
                            }
                        }
                        is SpeechRecognizerResponse.FinalTextResponse -> {
                            val segment = response.text.trim()
                            if (segment.isNotEmpty()) {
                                finalizedSegments += segment
                                latestPartial = ""
                                send(SttEvent.PartialTranscript(combinedTranscript()))
                                armSilenceTimerSafe()
                            }
                        }
                        is SpeechRecognizerResponse.CompletedResponse -> {
                            silenceJob?.cancel()
                            if (!emittedFinal) {
                                emittedFinal = true
                                val transcript = combinedTranscript()
                                if (transcript.isNotBlank()) {
                                    send(SttEvent.FinalTranscript(transcript))
                                } else {
                                    send(SttEvent.Error("No speech detected", isRecoverable = true))
                                }
                            }
                        }
                        is SpeechRecognizerResponse.ErrorResponse -> {
                            silenceJob?.cancel()
                            if (!emittedFinal) {
                                send(SttEvent.Error(response.e.localizedMessage ?: "Speech recognition error", isRecoverable = true))
                            }
                        }
                    }
                }
            }
            recJob.join()
        } catch (e: Exception) {
            if (!emittedFinal) {
                send(SttEvent.Error(e.localizedMessage ?: "Speech recognition stopped", isRecoverable = true))
            }
        } finally {
            silenceJob?.cancel()
            recJob?.cancel()
            runCatching { recognizer.stopRecognition() }
            closeClient(recognizer)
        }
    }

    override suspend fun stop() {
        runCatching { activeRecognizer?.stopRecognition() }
    }

    override fun close() {
        runCatching { activeRecognizer?.close() }
        activeRecognizer = null
    }

    private suspend fun resolveAvailableClient(
        locale: Locale,
        preferredMode: Int
    ): SpeechRecognizer? {
        val primary = createClient(locale, preferredMode)
        val primaryStatus = runCatching { primary.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        if (primaryStatus != FeatureStatus.UNAVAILABLE) {
            return primary
        }
        runCatching { primary.close() }

        if (preferredMode == SpeechRecognizerOptions.Mode.MODE_ADVANCED) {
            val fallback = createClient(locale, SpeechRecognizerOptions.Mode.MODE_BASIC)
            val fallbackStatus = runCatching { fallback.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
            if (fallbackStatus != FeatureStatus.UNAVAILABLE) {
                return fallback
            }
            runCatching { fallback.close() }
        }
        return null
    }

    private fun createClient(locale: Locale, mode: Int): SpeechRecognizer {
        val options = speechRecognizerOptions {
            this.locale = locale
            this.preferredMode = mode
        }
        return SpeechRecognition.getClient(options)
    }

    private fun closeClient(recognizer: SpeechRecognizer) {
        runCatching { recognizer.close() }
        if (activeRecognizer === recognizer) {
            activeRecognizer = null
        }
    }

    private fun normalizeAudioLevel(raw: Float): Float {
        // ML Kit audioLevel may be normalized (0..1) or dB/RMS scaled; clamp safely into 0..1
        return when {
            raw <= 0f -> 0f
            raw <= 1f -> raw
            raw <= 100f -> (raw / 100f).coerceIn(0f, 1f)
            else -> 1f
        }
    }
}
