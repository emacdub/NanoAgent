package com.nanoagent.app.voice

import android.media.AudioAttributes
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.FeatureStatusResult
import com.google.mlkit.genai.texttospeech.SpeechSynthesis
import com.google.mlkit.genai.texttospeech.SpeechSynthesizer
import com.google.mlkit.genai.texttospeech.SpeechSynthesizerRequest
import com.google.mlkit.genai.texttospeech.SpeechSynthesizerResponse
import com.google.mlkit.genai.texttospeech.VoiceInfo
import com.google.mlkit.genai.texttospeech.speechSynthesizerOptions
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * On-device ML Kit GenAI Text-to-Speech engine delivering human-like neural voices,
 * voice downloads, word-level RangeStart highlighting, and instant stop for barge-in.
 */
class MlKitTtsEngine : TtsEngine {

    private var client: SpeechSynthesizer? = null
    private var activeSpeakJob: Job? = null

    private fun getOrCreateClient(locale: Locale): SpeechSynthesizer {
        return client ?: SpeechSynthesis.getClient(speechSynthesizerOptions(locale)).also {
            client = it
        }
    }

    override suspend fun checkCapabilities(settings: AgentSettings): TtsCapabilities {
        val locale = Locale.forLanguageTag(settings.voiceLocaleTag)
        val synthesizer = runCatching { getOrCreateClient(locale) }.getOrElse { err ->
            return TtsCapabilities(
                engineName = "ML Kit GenAI TTS",
                isAvailable = false,
                voices = emptyList(),
                detail = err.localizedMessage ?: "Unable to initialize ML Kit TTS"
            )
        }

        val supportedVoices = runCatching { synthesizer.getSupportedVoices(locale) }
            .getOrDefault(emptyList())
            .ifEmpty { runCatching { synthesizer.getSupportedVoices() }.getOrDefault(emptyList()) }

        if (supportedVoices.isEmpty()) {
            return TtsCapabilities(
                engineName = "ML Kit GenAI TTS",
                isAvailable = false,
                voices = emptyList(),
                detail = "No neural voices on this device (requires Pixel 8–11 / Galaxy S25–S26 & updated Speech Services). Using Android TTS fallback."
            )
        }

        val sampleVoice = pickVoice(supportedVoices, settings.preferredTtsVoiceName)
        val statusResult = runCatching { synthesizer.checkStatus(sampleVoice) }.getOrNull()
        val available = statusResult != null && statusResult.status != FeatureStatus.UNAVAILABLE
        val detail = when {
            statusResult == null -> "Unable to verify ML Kit GenAI TTS status"
            statusResult.status == FeatureStatus.AVAILABLE -> "Neural voice '${sampleVoice.name}' ready on-device"
            statusResult.status == FeatureStatus.DOWNLOADABLE -> "Neural voice '${sampleVoice.name}' ready to download"
            statusResult.status == FeatureStatus.DOWNLOADING -> "Downloading neural voice '${sampleVoice.name}'..."
            else -> describeUnavailableReason(statusResult.unavailableReason)
        }

        val options = supportedVoices.map { voice ->
            VoiceOption(
                id = voice.name,
                displayName = friendlyVoiceTitle(voice.name),
                description = friendlyVoiceDesc(voice.name),
                localeTag = locale.toLanguageTag(),
                isNeural = true
            )
        }

        return TtsCapabilities(
            engineName = "ML Kit GenAI TTS",
            isAvailable = available,
            voices = options,
            detail = detail
        )
    }

    override fun speak(text: String, settings: AgentSettings): Flow<TtsEvent> = channelFlow {
        val locale = Locale.forLanguageTag(settings.voiceLocaleTag)
        val synthesizer = runCatching { getOrCreateClient(locale) }.getOrElse { err ->
            send(TtsEvent.Error(err.localizedMessage ?: "ML Kit TTS init failed"))
            return@channelFlow
        }

        val voices = runCatching { synthesizer.getSupportedVoices(locale) }
            .getOrDefault(emptyList())
            .ifEmpty { runCatching { synthesizer.getSupportedVoices() }.getOrDefault(emptyList()) }

        if (voices.isEmpty()) {
            send(TtsEvent.Error("ML Kit GenAI TTS voices unavailable on this device"))
            return@channelFlow
        }

        val voice = pickVoice(voices, settings.preferredTtsVoiceName)
        val statusResult = runCatching { synthesizer.checkStatus(voice) }.getOrNull()
        if (statusResult == null || statusResult.status == FeatureStatus.UNAVAILABLE) {
            val reason = statusResult?.unavailableReason?.let(::describeUnavailableReason)
                ?: "ML Kit GenAI TTS unavailable"
            send(TtsEvent.Error(reason))
            return@channelFlow
        }

        if (statusResult.status == FeatureStatus.DOWNLOADABLE) {
            send(TtsEvent.DownloadProgress("Downloading neural voice ${friendlyVoiceTitle(voice.name)}..."))
            var completed = false
            runCatching {
                synthesizer.download(voice).collect { dl ->
                    when (dl) {
                        is DownloadStatus.DownloadProgress -> {
                            send(TtsEvent.DownloadProgress("Downloading voice (${dl.totalBytesDownloaded / 1024} KB)..."))
                        }
                        is DownloadStatus.DownloadCompleted -> completed = true
                        is DownloadStatus.DownloadFailed -> {
                            send(TtsEvent.Error("Voice download failed: ${dl.e.localizedMessage}"))
                        }
                        else -> Unit
                    }
                }
            }
            if (!completed) return@channelFlow
        }

        val request = SpeechSynthesizerRequest(
            input = SpeechSynthesizerRequest.Input.Text(text, voice),
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )

        val speakJob = launch {
            send(TtsEvent.Started)
            try {
                var finished = false
                synthesizer.synthesize(request).collect { response ->
                    when (response) {
                        is SpeechSynthesizerResponse.RangeStart -> {
                            trySend(TtsEvent.WordRange(response.start, response.end))
                        }
                        is SpeechSynthesizerResponse.StatusUpdate -> {
                            when (response.status) {
                                SpeechSynthesizerResponse.Status.DONE -> {
                                    finished = true
                                    trySend(TtsEvent.Done)
                                }
                                SpeechSynthesizerResponse.Status.STOP -> {
                                    finished = true
                                    trySend(TtsEvent.Stopped)
                                }
                                else -> Unit
                            }
                        }
                        is SpeechSynthesizerResponse.Error -> {
                            finished = true
                            trySend(TtsEvent.Error("ML Kit TTS error (${response.errorCode})"))
                        }
                        else -> Unit
                    }
                }
                if (!finished) {
                    send(TtsEvent.Done)
                }
            } catch (_: CancellationException) {
                trySend(TtsEvent.Stopped)
            } catch (e: Exception) {
                trySend(TtsEvent.Error(e.localizedMessage ?: "TTS synthesis failed"))
            }
        }
        activeSpeakJob = speakJob
        try {
            speakJob.join()
        } finally {
            speakJob.cancel()
            if (activeSpeakJob === speakJob) activeSpeakJob = null
        }
    }

    override suspend fun stop() {
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        runCatching { client?.stop() }
    }

    override fun close() {
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        runCatching {
            client?.stop()
            client?.close()
        }
        client = null
    }

    private fun pickVoice(voices: List<VoiceInfo>, preferredName: String): VoiceInfo {
        return voices.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }
            ?: voices.first()
    }

    private fun describeUnavailableReason(reason: Int): String = when (reason) {
        FeatureStatusResult.UnavailableReason.SPEECH_SERVICES_MISSING ->
            "Install 'Speech Recognition & Synthesis' from Google Play for neural TTS."
        FeatureStatusResult.UnavailableReason.SPEECH_SERVICES_OUTDATED ->
            "Update 'Speech Recognition & Synthesis' in Google Play for neural TTS."
        FeatureStatusResult.UnavailableReason.DEVICE_UNSUPPORTED ->
            "Neural TTS is not supported on this hardware; using Android platform TTS."
        FeatureStatusResult.UnavailableReason.OS_VERSION_UNSUPPORTED ->
            "Requires Android 11+ for neural TTS; using platform TTS."
        FeatureStatusResult.UnavailableReason.LOCALE_UNSUPPORTED ->
            "Selected language is not supported by neural TTS."
        else -> "ML Kit GenAI TTS unavailable (code $reason); using fallback."
    }

    companion object {
        val DEFAULT_NEURAL_VOICES = listOf(
            VoiceOption("star02", "Star 02 (Clara)", "Female, medium pitch", "en-US", true),
            VoiceOption("star04", "Star 04 (Marcus)", "Male, medium-high pitch", "en-US", true),
            VoiceOption("star05", "Star 05 (Orion)", "Male, low pitch", "en-US", true),
            VoiceOption("star08", "Star 08 (Nova)", "Female, low pitch", "en-US", true),
            VoiceOption("star11", "Star 11 (Leo)", "Male, medium pitch, younger", "en-US", true),
            VoiceOption("star12", "Star 12 (Aria)", "Female, medium-high pitch", "en-US", true),
            VoiceOption("star13", "Star 13 (Atlas)", "Male, medium pitch", "en-US", true),
            VoiceOption("star16", "Star 16 (Luna)", "Female, medium-low pitch", "en-US", true)
        )

        private fun friendlyVoiceTitle(name: String): String =
            DEFAULT_NEURAL_VOICES.firstOrNull { it.id == name }?.displayName ?: name

        private fun friendlyVoiceDesc(name: String): String =
            DEFAULT_NEURAL_VOICES.firstOrNull { it.id == name }?.description ?: "On-device neural voice"
    }
}
