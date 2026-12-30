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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * On-device ML Kit GenAI Speech Recognition engine with automatic Advanced -> Basic mode
 * fallback, cached client binding (eliminating per-turn IPC cold-starts), live audio levels,
 * partial transcription, and auto end-of-speech silence detection.
 */
class MlKitSttEngine : SttEngine {

    private val clientMutex = Mutex()
    private var cachedRecognizer: SpeechRecognizer? = null
    private var cachedLocaleTag: String? = null
    private var cachedPreferredMode: Int? = null
    private var cachedResolvedLabel: String? = null
    private var cachedStatus: Int? = null

    private fun preferredModeFor(settings: AgentSettings): Int {
        return if (settings.sttEngine == SttEnginePreference.MLKIT_GENAI_BASIC) {
            SpeechRecognizerOptions.Mode.MODE_BASIC
        } else {
            SpeechRecognizerOptions.Mode.MODE_ADVANCED
        }
    }

    override suspend fun checkCapabilities(settings: AgentSettings): SttCapabilities {
        val localeTag = settings.voiceLocaleTag
        val preferredMode = preferredModeFor(settings)

        // Fast-path: return cached capability without Binder IPC round-trip
        clientMutex.withLock {
            val status = cachedStatus
            val label = cachedResolvedLabel
            if (cachedRecognizer != null &&
                cachedLocaleTag == localeTag &&
                cachedPreferredMode == preferredMode &&
                status != null &&
                label != null &&
                status != FeatureStatus.UNAVAILABLE
            ) {
                return SttCapabilities(
                    engineName = label,
                    isAvailable = true,
                    isDownloadable = status == FeatureStatus.DOWNLOADABLE || status == FeatureStatus.DOWNLOADING,
                    detail = if (status == FeatureStatus.AVAILABLE) "On-device model ready" else "On-device speech model ready to download"
                )
            }
        }

        val resolved = getOrResolveClient(settings)
        if (resolved == null) {
            return SttCapabilities(
                engineName = "ML Kit Speech",
                isAvailable = false,
                detail = "Unavailable on this device; will use Android SpeechRecognizer fallback."
            )
        }
        val (_, label, status) = resolved
        return when (status) {
            FeatureStatus.AVAILABLE -> SttCapabilities(
                engineName = label,
                isAvailable = true,
                detail = "On-device model ready"
            )
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> SttCapabilities(
                engineName = label,
                isAvailable = true,
                isDownloadable = true,
                detail = "On-device speech model ready to download"
            )
            else -> SttCapabilities(
                engineName = "ML Kit Speech",
                isAvailable = false,
                detail = "Unavailable on this device; will use Android SpeechRecognizer fallback."
            )
        }
    }

    override fun listenOnce(
        settings: AgentSettings,
        preRollAudio: FloatArray?
    ): Flow<SttEvent> = channelFlow {
        val resolved = getOrResolveClient(settings)
        if (resolved == null) {
            send(SttEvent.Error("ML Kit Speech Recognition is unavailable on this device.", isRecoverable = false))
            return@channelFlow
        }
        val (recognizer, _, initialStatus) = resolved

        if (initialStatus == FeatureStatus.DOWNLOADABLE) {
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
                invalidateClient()
                return@channelFlow
            }
            clientMutex.withLock { cachedStatus = FeatureStatus.AVAILABLE }
        } else if (initialStatus == FeatureStatus.UNAVAILABLE) {
            send(SttEvent.Error("Local speech model unavailable.", isRecoverable = false))
            invalidateClient()
            return@channelFlow
        }

        val finalizedSegments = mutableListOf<String>()
        var latestPartial = ""
        var lastCombinedSnapshot = ""
        var emittedFinal = false
        var silenceJob: Job? = null
        var hadFatalError = false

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
        fun armSilenceTimerIfChanged() {
            val currentText = combinedTranscript()
            // Don't reset the silence countdown on duplicate partial callbacks with identical text
            if (currentText == lastCombinedSnapshot && silenceJob?.isActive == true) {
                return
            }
            lastCombinedSnapshot = currentText

            silenceJob?.cancel()
            trySend(SttEvent.EndOfSpeechProgress(0f))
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
                    if (elapsed > 180L) {
                        trySend(SttEvent.EndOfSpeechProgress((elapsed.toFloat() / targetMs.toFloat()).coerceIn(0f, 1f)))
                    }
                    delay(50L)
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
                            if (partial.isNotEmpty() && partial != latestPartial) {
                                latestPartial = partial
                                send(SttEvent.PartialTranscript(combinedTranscript()))
                                armSilenceTimerIfChanged()
                            }
                        }
                        is SpeechRecognizerResponse.FinalTextResponse -> {
                            val segment = response.text.trim()
                            if (segment.isNotEmpty()) {
                                finalizedSegments += segment
                                latestPartial = ""
                                send(SttEvent.PartialTranscript(combinedTranscript()))
                                armSilenceTimerIfChanged()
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
                            hadFatalError = true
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
                hadFatalError = true
                send(SttEvent.Error(e.localizedMessage ?: "Speech recognition stopped", isRecoverable = true))
            }
        } finally {
            silenceJob?.cancel()
            recJob?.cancel()
            runCatching { recognizer.stopRecognition() }
            // Keep the ML Kit SpeechRecognizer client warm across turns; only rebuild on error
            if (hadFatalError) {
                invalidateClient()
            }
        }
    }

    override suspend fun stop() {
        runCatching { cachedRecognizer?.stopRecognition() }
    }

    override fun close() {
        runCatching { cachedRecognizer?.close() }
        cachedRecognizer = null
        cachedLocaleTag = null
        cachedPreferredMode = null
        cachedResolvedLabel = null
        cachedStatus = null
    }

    private suspend fun invalidateClient() = clientMutex.withLock {
        runCatching { cachedRecognizer?.close() }
        cachedRecognizer = null
        cachedLocaleTag = null
        cachedPreferredMode = null
        cachedResolvedLabel = null
        cachedStatus = null
    }

    private suspend fun getOrResolveClient(
        settings: AgentSettings
    ): Triple<SpeechRecognizer, String, Int>? = clientMutex.withLock {
        val localeTag = settings.voiceLocaleTag
        val preferredMode = preferredModeFor(settings)
        val existing = cachedRecognizer
        val existingLabel = cachedResolvedLabel
        val existingStatus = cachedStatus

        if (existing != null &&
            cachedLocaleTag == localeTag &&
            cachedPreferredMode == preferredMode &&
            existingLabel != null &&
            existingStatus != null &&
            existingStatus != FeatureStatus.UNAVAILABLE
        ) {
            return Triple(existing, existingLabel, existingStatus)
        }

        runCatching { cachedRecognizer?.close() }
        cachedRecognizer = null
        cachedLocaleTag = null
        cachedPreferredMode = null
        cachedResolvedLabel = null
        cachedStatus = null

        val locale = Locale.forLanguageTag(localeTag)
        val modes = if (preferredMode == SpeechRecognizerOptions.Mode.MODE_ADVANCED) {
            listOf(
                SpeechRecognizerOptions.Mode.MODE_ADVANCED to "ML Kit GenAI Speech (Advanced)",
                SpeechRecognizerOptions.Mode.MODE_BASIC to "ML Kit Speech (Basic)"
            )
        } else {
            listOf(SpeechRecognizerOptions.Mode.MODE_BASIC to "ML Kit Speech (Basic)")
        }

        for ((mode, label) in modes) {
            val client = createClient(locale, mode)
            val status = runCatching { client.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
            if (status != FeatureStatus.UNAVAILABLE) {
                cachedRecognizer = client
                cachedLocaleTag = localeTag
                cachedPreferredMode = preferredMode
                cachedResolvedLabel = label
                cachedStatus = status
                return Triple(client, label, status)
            }
            runCatching { client.close() }
        }
        null
    }

    private fun createClient(locale: Locale, mode: Int): SpeechRecognizer {
        val options = speechRecognizerOptions {
            this.locale = locale
            this.preferredMode = mode
        }
        return SpeechRecognition.getClient(options)
    }

    private fun normalizeAudioLevel(raw: Float): Float {
        return when {
            raw <= 0f -> 0f
            raw <= 1f -> raw
            raw <= 100f -> (raw / 100f).coerceIn(0f, 1f)
            else -> 1f
        }
    }
}
