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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * On-device ML Kit GenAI Text-to-Speech engine delivering human-like neural voices,
 * cached voice/status metadata (eliminating per-sentence IPC overhead), word-level RangeStart
 * highlighting, and instant stop for barge-in.
 */
class MlKitTtsEngine : TtsEngine {

    private val cacheMutex = Mutex()
    private var client: SpeechSynthesizer? = null
    private var clientLocaleTag: String? = null
    private var cachedVoices: List<VoiceInfo> = emptyList()
    private var cachedReadyVoiceName: String? = null
    private var cachedVoiceInfo: VoiceInfo? = null
    private var cachedCapabilities: TtsCapabilities? = null
    private var activeSpeakJob: Job? = null

    private fun getOrCreateClientLocked(localeTag: String): SpeechSynthesizer {
        val existing = client
        if (existing != null && clientLocaleTag == localeTag) {
            return existing
        }
        runCatching {
            existing?.stop()
            existing?.close()
        }
        cachedVoices = emptyList()
        cachedReadyVoiceName = null
        cachedVoiceInfo = null
        cachedCapabilities = null

        val locale = Locale.forLanguageTag(localeTag)
        return SpeechSynthesis.getClient(speechSynthesizerOptions(locale)).also {
            client = it
            clientLocaleTag = localeTag
        }
    }

    /**
     * Pre-warms ML Kit TTS client, supported voice list, and availability status in the background
     * when entering Voice Mode so the first sentence speaks with zero IPC setup delay.
     */
    suspend fun warmup(settings: AgentSettings) {
        runCatching { resolveReadyVoice(settings) }
    }

    override suspend fun checkCapabilities(settings: AgentSettings): TtsCapabilities {
        val localeTag = settings.voiceLocaleTag
        val preferred = settings.preferredTtsVoiceName
        cacheMutex.withLock {
            val cached = cachedCapabilities
            if (cached != null && clientLocaleTag == localeTag && cachedReadyVoiceName == preferred) {
                return cached
            }
        }

        val locale = Locale.forLanguageTag(localeTag)
        val synthesizer = cacheMutex.withLock {
            runCatching { getOrCreateClientLocked(localeTag) }.getOrNull()
        } ?: return TtsCapabilities(
            engineName = "ML Kit GenAI TTS",
            isAvailable = false,
            voices = emptyList(),
            detail = "Unable to initialize ML Kit TTS"
        )

        val supportedVoices = getOrFetchVoices(synthesizer, locale)
        if (supportedVoices.isEmpty()) {
            return TtsCapabilities(
                engineName = "ML Kit GenAI TTS",
                isAvailable = false,
                voices = emptyList(),
                detail = "No neural voices on this device (requires Pixel 8–11 / Galaxy S25–S26 & updated Speech Services). Using Android TTS fallback."
            )
        }

        val sampleVoice = pickVoice(supportedVoices, preferred)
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

        val caps = TtsCapabilities(
            engineName = "ML Kit GenAI TTS",
            isAvailable = available,
            voices = options,
            detail = detail
        )
        cacheMutex.withLock {
            if (statusResult?.status == FeatureStatus.AVAILABLE) {
                cachedReadyVoiceName = preferred
                cachedVoiceInfo = sampleVoice
                cachedCapabilities = caps
            }
        }
        return caps
    }

    override fun speak(text: String, settings: AgentSettings): Flow<TtsEvent> = channelFlow {
        val resolved = resolveReadyVoice(settings)
        if (resolved == null) {
            send(TtsEvent.Error("ML Kit GenAI TTS unavailable on this device"))
            return@channelFlow
        }
        val (synthesizer, voice, status) = resolved

        if (status == FeatureStatus.DOWNLOADABLE) {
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
            cacheMutex.withLock {
                cachedReadyVoiceName = settings.preferredTtsVoiceName
                cachedVoiceInfo = voice
            }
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
        clientLocaleTag = null
        cachedVoices = emptyList()
        cachedReadyVoiceName = null
        cachedVoiceInfo = null
        cachedCapabilities = null
    }

    private suspend fun getOrFetchVoices(synthesizer: SpeechSynthesizer, locale: Locale): List<VoiceInfo> {
        cacheMutex.withLock {
            if (cachedVoices.isNotEmpty() && clientLocaleTag == locale.toLanguageTag()) {
                return cachedVoices
            }
        }
        val voices = runCatching { synthesizer.getSupportedVoices(locale) }
            .getOrDefault(emptyList())
            .ifEmpty { runCatching { synthesizer.getSupportedVoices() }.getOrDefault(emptyList()) }
        if (voices.isNotEmpty()) {
            cacheMutex.withLock { cachedVoices = voices }
        }
        return voices
    }

    private suspend fun resolveReadyVoice(
        settings: AgentSettings
    ): Triple<SpeechSynthesizer, VoiceInfo, Int>? {
        val localeTag = settings.voiceLocaleTag
        val preferred = settings.preferredTtsVoiceName

        // Fast-path: zero Binder IPC calls when client and voice are already verified ready
        cacheMutex.withLock {
            val syn = client
            val voice = cachedVoiceInfo
            if (syn != null &&
                voice != null &&
                clientLocaleTag == localeTag &&
                cachedReadyVoiceName == preferred
            ) {
                return Triple(syn, voice, FeatureStatus.AVAILABLE)
            }
        }

        val synthesizer = cacheMutex.withLock {
            runCatching { getOrCreateClientLocked(localeTag) }.getOrNull()
        } ?: return null

        val locale = Locale.forLanguageTag(localeTag)
        val voices = getOrFetchVoices(synthesizer, locale)
        if (voices.isEmpty()) return null

        val voice = pickVoice(voices, preferred)
        val statusResult = runCatching { synthesizer.checkStatus(voice) }.getOrNull()
            ?: return null
        if (statusResult.status == FeatureStatus.UNAVAILABLE) return null

        if (statusResult.status == FeatureStatus.AVAILABLE) {
            cacheMutex.withLock {
                cachedReadyVoiceName = preferred
                cachedVoiceInfo = voice
            }
        }
        return Triple(synthesizer, voice, statusResult.status)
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
