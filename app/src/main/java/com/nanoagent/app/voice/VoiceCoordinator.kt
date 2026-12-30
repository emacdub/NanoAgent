package com.nanoagent.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.nanoagent.app.ai.AgentOrchestrator
import com.nanoagent.app.ai.AgentStreamEvent
import com.nanoagent.app.ai.SentenceChunker
import com.nanoagent.app.data.db.ChatDao
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ChatSessionEntity
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.SettingsRepository
import com.nanoagent.app.data.settings.SttEnginePreference
import com.nanoagent.app.data.settings.TtsEnginePreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class VoiceLoopState {
    IDLE,
    PREPARING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    ERROR
}

data class VoiceUiState(
    val loopState: VoiceLoopState = VoiceLoopState.IDLE,
    val isActive: Boolean = false,
    val isTtsEnabled: Boolean = true,
    val audioLevel: Float = 0f,
    val endOfSpeechProgress: Float = 0f, // 0f..1f live countdown ring while pausing
    val liveUserTranscript: String = "",
    val currentSpokenSentence: String = "",
    val highlightedWordRange: IntRange? = null,
    val fullAgentResponse: String = "",
    val activeToolStatus: String? = null,
    val statusBanner: String = "Tap orb or speak naturally",
    val activeSttLabel: String = "ML Kit GenAI Speech",
    val activeTtsLabel: String = "ML Kit GenAI TTS",
    val activeModelLabel: String = "Gemma 4 E4B",
    val errorMessage: String? = null
)

/**
 * Coordinates the natural hands-free voice conversation loop across all local engines:
 * - ASR: ML Kit GenAI Speech, Sherpa-ONNX (Moonshine/Parakeet/Whisper/SenseVoice + Silero VAD), Platform offline
 * - LLM: Android AICore (Gemma 4 E4B / E2B / Nano 4) or LiteRT-LM (Gemma 4 E4B / E2B / Qwen 3 / Custom)
 * - TTS: ML Kit GenAI Neural TTS, Sherpa-ONNX (Kokoro / KittenTTS / Piper), Platform TTS (with audio focus + guaranteed fallback)
 * - Natural turn-taking: Smart auto end-of-prompt + neural pre-roll barge-in interruption!
 */
class VoiceCoordinator(
    private val context: Context,
    private val mlKitStt: MlKitSttEngine,
    private val sherpaAsr: SherpaAsrEngine,
    private val platformStt: PlatformSttEngine,
    private val mlKitTts: MlKitTtsEngine,
    private val sherpaTts: SherpaTtsEngine,
    private val platformTts: PlatformTtsEngine,
    private val bargeInMonitor: BargeInMonitor,
    private val orchestrator: AgentOrchestrator,
    private val chatDao: ChatDao,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { encodeDefaults = true }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var activeSessionId: String = ""
    private var listenJob: Job? = null
    private var turnJob: Job? = null
    private var speakJob: Job? = null
    private var sentenceChannel: Channel<String>? = null
    private var isMuted: Boolean = false
    private var activeFocusRequest: AudioFocusRequest? = null

    fun startHandsFreeSession(sessionId: String) {
        activeSessionId = sessionId
        isMuted = false
        scope.launch {
            val currentSettings = settingsRepository.getCurrent()
            _state.update {
                it.copy(
                    isActive = true,
                    isTtsEnabled = currentSettings.enableVoiceTts,
                    loopState = VoiceLoopState.PREPARING,
                    errorMessage = null,
                    endOfSpeechProgress = 0f,
                    liveUserTranscript = "",
                    currentSpokenSentence = "",
                    fullAgentResponse = "",
                    activeToolStatus = null,
                    activeModelLabel = currentSettings.modelTier.shortName,
                    statusBanner = "Preparing local speech & model..."
                )
            }
            startListeningCycle(preRollAudio = null)
        }
    }

    fun stopHandsFreeSession() {
        isMuted = false
        cancelAllActiveWork()
        abandonAudioFocus()
        _state.update {
            VoiceUiState(
                loopState = VoiceLoopState.IDLE,
                isActive = false,
                isTtsEnabled = it.isTtsEnabled,
                statusBanner = "Voice session ended"
            )
        }
    }

    fun toggleVoiceTts() {
        scope.launch {
            val current = settingsRepository.getCurrent()
            val nextEnabled = !current.enableVoiceTts
            settingsRepository.update { it.copy(enableVoiceTts = nextEnabled) }
            _state.update {
                it.copy(
                    isTtsEnabled = nextEnabled,
                    activeTtsLabel = if (nextEnabled) it.activeTtsLabel else "TTS Muted"
                )
            }
            if (!nextEnabled) {
                // Stop active speech immediately when muted
                bargeInMonitor.stop()
                speakJob?.cancel()
                mlKitTts.stop()
                sherpaTts.stop()
                platformTts.stop()
                abandonAudioFocus()
            }
        }
    }

    fun toggleMute() {
        isMuted = !isMuted
        if (isMuted) {
            bargeInMonitor.stop()
            listenJob?.cancel()
            scope.launch {
                mlKitStt.stop()
                sherpaAsr.stop()
                platformStt.stop()
            }
            _state.update {
                it.copy(
                    loopState = VoiceLoopState.MUTED,
                    audioLevel = 0f,
                    endOfSpeechProgress = 0f,
                    statusBanner = "Microphone muted"
                )
            }
        } else if (_state.value.isActive) {
            startListeningCycle(preRollAudio = null)
        }
    }

    /**
     * Immediately interrupts active TTS and LLM streaming (barge-in) and transitions straight back
     * to listening, preserving any pre-roll interruption audio so opening words aren't clipped.
     */
    fun interruptAndListen(preRollAudio: FloatArray? = null) {
        if (!_state.value.isActive) return
        bargeInMonitor.stop()
        orchestrator.cancelActiveGeneration()
        turnJob?.cancel()
        speakJob?.cancel()
        sentenceChannel?.close()
        sentenceChannel = null
        scope.launch {
            mlKitTts.stop()
            sherpaTts.stop()
            platformTts.stop()
            abandonAudioFocus()
            _state.update {
                it.copy(
                    loopState = VoiceLoopState.LISTENING,
                    currentSpokenSentence = "",
                    highlightedWordRange = null,
                    activeToolStatus = null,
                    endOfSpeechProgress = 0f,
                    statusBanner = "Interrupted — listening..."
                )
            }
            startListeningCycle(preRollAudio = preRollAudio)
        }
    }

    fun speakOneShotFromChat(text: String) {
        scope.launch {
            val settings = settingsRepository.getCurrent()
            val cleaned = SentenceChunker.cleanForSpeech(text)
            if (cleaned.isBlank()) return@launch
            stopOneShotTts()
            speakJob = launch {
                requestAudioFocus()
                try {
                    speakSingleSentence(cleaned, settings, startBargeInOnPlay = false)
                } finally {
                    abandonAudioFocus()
                }
            }
        }
    }

    fun stopOneShotTts() {
        speakJob?.cancel()
        scope.launch {
            mlKitTts.stop()
            sherpaTts.stop()
            platformTts.stop()
            abandonAudioFocus()
        }
    }

    private fun startListeningCycle(preRollAudio: FloatArray?) {
        if (!_state.value.isActive || isMuted) return
        listenJob?.cancel()
        bargeInMonitor.stop()

        listenJob = scope.launch {
            val settings = settingsRepository.getCurrent()
            val sttEngine = resolveSttEngine(settings)

            _state.update {
                it.copy(
                    loopState = VoiceLoopState.LISTENING,
                    isTtsEnabled = settings.enableVoiceTts,
                    activeModelLabel = settings.modelTier.shortName,
                    liveUserTranscript = "",
                    endOfSpeechProgress = 0f,
                    errorMessage = null,
                    statusBanner = if (preRollAudio != null) "Listening (interrupted)..." else "Listening... pause when finished"
                )
            }

            var capturedFinal: String? = null
            var shouldRetry = false

            sttEngine.listenOnce(settings, preRollAudio = preRollAudio).collect { event ->
                when (event) {
                    is SttEvent.Ready -> {
                        _state.update { it.copy(statusBanner = "Listening...") }
                    }
                    is SttEvent.DownloadProgress -> {
                        _state.update { it.copy(statusBanner = event.statusText) }
                    }
                    is SttEvent.AudioLevel -> {
                        _state.update { it.copy(audioLevel = event.level) }
                    }
                    is SttEvent.EndOfSpeechProgress -> {
                        _state.update {
                            it.copy(
                                endOfSpeechProgress = event.progress,
                                statusBanner = if (event.progress > 0.25f) "Finishing prompt..." else "Listening..."
                            )
                        }
                    }
                    is SttEvent.PartialTranscript -> {
                        _state.update {
                            it.copy(
                                liveUserTranscript = event.text,
                                statusBanner = "Listening..."
                            )
                        }
                    }
                    is SttEvent.FinalTranscript -> {
                        capturedFinal = event.text
                        _state.update {
                            it.copy(
                                liveUserTranscript = event.text,
                                audioLevel = 0f,
                                endOfSpeechProgress = 0f
                            )
                        }
                    }
                    is SttEvent.Error -> {
                        if (event.isRecoverable) {
                            shouldRetry = true
                        } else {
                            _state.update {
                                it.copy(
                                    loopState = VoiceLoopState.ERROR,
                                    endOfSpeechProgress = 0f,
                                    errorMessage = event.message,
                                    statusBanner = event.message
                                )
                            }
                        }
                    }
                }
            }

            val spokenText = capturedFinal?.trim().orEmpty()
            if (spokenText.isNotEmpty() && _state.value.isActive && !isMuted) {
                // Brief handoff so Android audio HAL releases microphone cleanly before TTS speaker output
                delay(180L)
                runAgentAndSpeak(spokenText, settings)
            } else if (shouldRetry && _state.value.isActive && !isMuted) {
                delay(350L)
                startListeningCycle(preRollAudio = null)
            }
        }
    }

    private suspend fun resolveSttEngine(settings: AgentSettings): SttEngine {
        return when {
            settings.sttEngine.sherpaCatalogId != null -> {
                val caps = sherpaAsr.checkCapabilities(settings)
                if (caps.isAvailable) {
                    _state.update { it.copy(activeSttLabel = caps.engineName) }
                    sherpaAsr
                } else {
                    fallbackSttEngine(settings)
                }
            }
            settings.sttEngine == SttEnginePreference.PLATFORM_OFFLINE -> {
                val platCaps = platformStt.checkCapabilities(settings)
                _state.update { it.copy(activeSttLabel = platCaps.engineName) }
                platformStt
            }
            else -> {
                val mlCaps = mlKitStt.checkCapabilities(settings)
                if (mlCaps.isAvailable) {
                    _state.update { it.copy(activeSttLabel = mlCaps.engineName) }
                    mlKitStt
                } else {
                    val platCaps = platformStt.checkCapabilities(settings)
                    _state.update { it.copy(activeSttLabel = platCaps.engineName) }
                    platformStt
                }
            }
        }
    }

    private suspend fun fallbackSttEngine(settings: AgentSettings): SttEngine {
        val mlCaps = mlKitStt.checkCapabilities(settings)
        if (mlCaps.isAvailable) {
            _state.update { it.copy(activeSttLabel = "${mlCaps.engineName} (fallback)") }
            return mlKitStt
        }
        val platCaps = platformStt.checkCapabilities(settings)
        _state.update { it.copy(activeSttLabel = "${platCaps.engineName} (fallback)") }
        return platformStt
    }

    private fun runAgentAndSpeak(userUtterance: String, settings: AgentSettings) {
        turnJob?.cancel()
        speakJob?.cancel()
        sentenceChannel?.close()

        val channel = Channel<String>(Channel.UNLIMITED)
        sentenceChannel = channel

        _state.update {
            it.copy(
                loopState = VoiceLoopState.THINKING,
                isTtsEnabled = settings.enableVoiceTts,
                activeModelLabel = settings.modelTier.shortName,
                fullAgentResponse = "",
                currentSpokenSentence = "",
                highlightedWordRange = null,
                endOfSpeechProgress = 0f,
                activeToolStatus = null,
                statusBanner = "${settings.modelTier.shortName} thinking..."
            )
        }

        // Launch streaming TTS consumer concurrently with LLM generation
        speakJob = scope.launch {
            if (settings.enableVoiceTts) {
                requestAudioFocus()
            }
            try {
                for (sentence in channel) {
                    if (!_state.value.isActive) break
                    val latestSettings = settingsRepository.getCurrent()
                    if (!latestSettings.enableVoiceTts) {
                        _state.update {
                            it.copy(
                                isTtsEnabled = false,
                                currentSpokenSentence = sentence,
                                activeTtsLabel = "TTS Muted"
                            )
                        }
                        continue
                    }

                    _state.update {
                        it.copy(
                            loopState = VoiceLoopState.SPEAKING,
                            isTtsEnabled = true,
                            currentSpokenSentence = sentence,
                            highlightedWordRange = null,
                            statusBanner = if (latestSettings.enableBargeIn) {
                                "Speaking... (just talk or tap to interrupt)"
                            } else {
                                "Speaking... (tap orb to interrupt)"
                            }
                        )
                    }
                    speakSingleSentence(
                        sentence = sentence,
                        settings = latestSettings,
                        startBargeInOnPlay = latestSettings.enableBargeIn
                    )
                }
            } catch (_: CancellationException) {
                // Interrupted by barge-in or user stop
            } finally {
                bargeInMonitor.stop()
                abandonAudioFocus()
                _state.update { it.copy(highlightedWordRange = null, audioLevel = 0f) }
                val latest = settingsRepository.getCurrent()
                if (_state.value.isActive && !isMuted && latest.autoRestartListening &&
                    _state.value.loopState != VoiceLoopState.ERROR
                ) {
                    // Brief pause when TTS is muted so the user can read the response before mic re-opens
                    delay(if (latest.enableVoiceTts) 280L else 1800L)
                    startListeningCycle(preRollAudio = null)
                }
            }
        }

        turnJob = scope.launch {
            var sentAnySentence = false
            try {
                val now = System.currentTimeMillis()
                val existingSession = chatDao.getSession(activeSessionId)
                if (existingSession == null) {
                    chatDao.upsertSession(
                        ChatSessionEntity(
                            id = activeSessionId,
                            title = userUtterance.take(42),
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                } else {
                    val newTitle = if (existingSession.title == "New Chat") userUtterance.take(42) else existingSession.title
                    chatDao.updateSessionMeta(activeSessionId, newTitle, now)
                }

                val historyBeforeTurn = chatDao.getMessages(activeSessionId)
                chatDao.insertMessage(
                    ChatMessageEntity(
                        sessionId = activeSessionId,
                        role = "user",
                        content = userUtterance,
                        timestamp = now
                    )
                )

                orchestrator.runTurn(
                    historyMessages = historyBeforeTurn,
                    userText = userUtterance,
                    attachments = emptyList(),
                    settings = settings,
                    voiceMode = true
                ).collect { event ->
                    when (event) {
                        is AgentStreamEvent.ThoughtChunk -> {
                            _state.update { it.copy(statusBanner = "Reasoning on-device...") }
                        }
                        is AgentStreamEvent.ToolStarted -> {
                            _state.update {
                                it.copy(
                                    activeToolStatus = "Running ${event.toolName}...",
                                    statusBanner = "Using ${event.toolName}..."
                                )
                            }
                        }
                        is AgentStreamEvent.ToolFinished -> {
                            _state.update {
                                it.copy(activeToolStatus = event.trace.resultSummary)
                            }
                        }
                        is AgentStreamEvent.TextChunk -> {
                            _state.update {
                                it.copy(fullAgentResponse = it.fullAgentResponse + event.delta)
                            }
                        }
                        is AgentStreamEvent.SentenceReady -> {
                            sentAnySentence = true
                            channel.trySend(event.sentence)
                        }
                        is AgentStreamEvent.Completed -> {
                            if (!sentAnySentence && event.finalText.isNotBlank()) {
                                val cleaned = SentenceChunker.cleanForSpeech(event.finalText)
                                if (cleaned.isNotBlank()) {
                                    sentAnySentence = true
                                    channel.trySend(cleaned)
                                }
                            }
                            chatDao.insertMessage(
                                ChatMessageEntity(
                                    sessionId = activeSessionId,
                                    role = "model",
                                    content = event.finalText,
                                    thoughtProcess = event.thoughtProcess,
                                    toolTracesJson = json.encodeToString(event.toolTraces),
                                    timestamp = System.currentTimeMillis()
                                )
                            )
                            _state.update {
                                it.copy(
                                    fullAgentResponse = event.finalText,
                                    activeToolStatus = null
                                )
                            }
                        }
                        is AgentStreamEvent.Error -> {
                            _state.update {
                                it.copy(
                                    loopState = VoiceLoopState.ERROR,
                                    errorMessage = event.message,
                                    statusBanner = event.message
                                )
                            }
                        }
                    }
                }
            } finally {
                channel.close()
            }
        }
    }

    private suspend fun speakSingleSentence(
        sentence: String,
        settings: AgentSettings,
        startBargeInOnPlay: Boolean
    ) {
        val engine: TtsEngine = when {
            settings.ttsEngine.sherpaCatalogId != null -> {
                val caps = sherpaTts.checkCapabilities(settings)
                if (caps.isAvailable) {
                    _state.update { it.copy(activeTtsLabel = caps.engineName) }
                    sherpaTts
                } else {
                    fallbackTtsEngine(settings)
                }
            }
            settings.ttsEngine == TtsEnginePreference.MLKIT_GENAI -> {
                val caps = mlKitTts.checkCapabilities(settings)
                if (caps.isAvailable) {
                    _state.update { it.copy(activeTtsLabel = caps.engineName) }
                    mlKitTts
                } else {
                    _state.update { it.copy(activeTtsLabel = "Android Platform TTS") }
                    platformTts
                }
            }
            else -> {
                _state.update { it.copy(activeTtsLabel = "Android Platform TTS") }
                platformTts
            }
        }

        var fallbackNeeded = false
        var bargeInArmed = false

        fun armBargeInIfNeeded() {
            if (startBargeInOnPlay && !bargeInArmed && _state.value.isActive) {
                bargeInArmed = true
                bargeInMonitor.start(
                    scope = scope,
                    sensitivity = settings.bargeInSensitivity,
                    useNeuralVad = settings.useNeuralSileroVad,
                    onAudioLevel = { lvl -> _state.update { it.copy(audioLevel = lvl) } },
                    onBargeInDetected = { preRoll -> interruptAndListen(preRollAudio = preRoll) }
                )
            }
        }

        val completedNormally = withTimeoutOrNull(30_000L) {
            engine.speak(sentence, settings).collect { event ->
                when (event) {
                    is TtsEvent.DownloadProgress -> {
                        _state.update { it.copy(statusBanner = event.statusText) }
                    }
                    is TtsEvent.Started -> {
                        armBargeInIfNeeded()
                    }
                    is TtsEvent.WordRange -> {
                        armBargeInIfNeeded()
                        _state.update { it.copy(highlightedWordRange = event.start until event.end) }
                    }
                    is TtsEvent.Error -> {
                        if (engine !== platformTts) {
                            fallbackNeeded = true
                        }
                    }
                    else -> Unit
                }
            }
            true
        } ?: false

        if (!completedNormally && engine !== platformTts) {
            runCatching { engine.stop() }
            fallbackNeeded = true
        }

        if (fallbackNeeded) {
            _state.update { it.copy(activeTtsLabel = "Android Platform TTS (fallback)") }
            withTimeoutOrNull(30_000L) {
                platformTts.speak(sentence, settings).collect { event ->
                    when (event) {
                        is TtsEvent.Started -> armBargeInIfNeeded()
                        is TtsEvent.WordRange -> {
                            armBargeInIfNeeded()
                            _state.update { it.copy(highlightedWordRange = event.start until event.end) }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }

    private suspend fun fallbackTtsEngine(settings: AgentSettings): TtsEngine {
        val mlCaps = mlKitTts.checkCapabilities(settings)
        if (mlCaps.isAvailable) {
            _state.update { it.copy(activeTtsLabel = "${mlCaps.engineName} (fallback)") }
            return mlKitTts
        }
        _state.update { it.copy(activeTtsLabel = "Android Platform TTS (fallback)") }
        return platformTts
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            activeFocusRequest = req
            am.requestAudioFocus(req)
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        activeFocusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
        }
        activeFocusRequest = null
    }

    private fun cancelAllActiveWork() {
        bargeInMonitor.stop()
        orchestrator.cancelActiveGeneration()
        listenJob?.cancel()
        turnJob?.cancel()
        speakJob?.cancel()
        sentenceChannel?.close()
        sentenceChannel = null
        scope.launch {
            mlKitStt.stop()
            sherpaAsr.stop()
            platformStt.stop()
            mlKitTts.stop()
            sherpaTts.stop()
            platformTts.stop()
        }
    }

    fun close() {
        cancelAllActiveWork()
        abandonAudioFocus()
        mlKitStt.close()
        sherpaAsr.close()
        platformStt.close()
        mlKitTts.close()
        sherpaTts.close()
        platformTts.close()
    }
}
