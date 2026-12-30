package com.nanoagent.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import com.nanoagent.app.ai.AgentOrchestrator
import com.nanoagent.app.ai.AgentStreamEvent
import com.nanoagent.app.ai.BackgroundMemoryEngine
import com.nanoagent.app.ai.SentenceChunker
import com.nanoagent.app.data.db.ChatDao
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ChatSessionEntity
import com.nanoagent.app.data.db.SessionType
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
 * - Parallel session pre-warming (LLM + TTS + Silero VAD) while the user speaks
 * - Cached STT & TTS engine resolution with zero per-sentence IPC/DataStore overhead
 * - Non-blocking Room writes + persistent LiteRT-LM KV-cache + voice fast-path
 * - Pipelined Sherpa-ONNX TTS lookahead synthesis + turn-scoped Barge-In monitoring
 * - Dedicated high-frequency audioLevel/endOfSpeechProgress StateFlows to prevent UI recomposition storms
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
    private val backgroundMemoryEngine: BackgroundMemoryEngine,
    private val chatDao: ChatDao,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { encodeDefaults = true }
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    // High-frequency animation flows isolated from VoiceUiState to prevent 30-60 Hz full-screen recomposition
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _endOfSpeechProgress = MutableStateFlow(0f)
    val endOfSpeechProgress: StateFlow<Float> = _endOfSpeechProgress.asStateFlow()

    @Volatile
    private var cachedSettings: AgentSettings = AgentSettings()

    private var cachedSttKey: String? = null
    private var cachedSttEngine: SttEngine? = null
    private var cachedSttLabel: String = "ML Kit GenAI Speech"

    private var cachedTtsKey: String? = null
    private var cachedTtsEngine: TtsEngine? = null
    private var cachedTtsLabel: String = "ML Kit GenAI TTS"

    private var activeSessionId: String = ""
    private var listenJob: Job? = null
    private var turnJob: Job? = null
    private var speakJob: Job? = null
    private var warmupJob: Job? = null
    private var sentenceChannel: Channel<String>? = null
    private var isMuted: Boolean = false
    private var activeFocusRequest: AudioFocusRequest? = null

    init {
        scope.launch {
            settingsRepository.settings.collect { latest ->
                cachedSettings = latest
            }
        }
    }

    fun startHandsFreeSession(sessionId: String) {
        activeSessionId = sessionId
        isMuted = false
        scope.launch {
            val currentSettings = settingsRepository.getCurrent()
            cachedSettings = currentSettings
            _audioLevel.value = 0f
            _endOfSpeechProgress.value = 0f
            _state.update {
                it.copy(
                    isActive = true,
                    isTtsEnabled = currentSettings.enableVoiceTts,
                    loopState = VoiceLoopState.PREPARING,
                    errorMessage = null,
                    liveUserTranscript = "",
                    currentSpokenSentence = "",
                    fullAgentResponse = "",
                    activeToolStatus = null,
                    activeModelLabel = currentSettings.modelTier.shortName,
                    statusBanner = "Preparing local speech & model..."
                )
            }

            // Pre-warm LLM, TTS, and VAD concurrently while the microphone opens and user speaks!
            warmupJob?.cancel()
            warmupJob = scope.launch(Dispatchers.IO) {
                launch { orchestrator.warmupForVoice(currentSettings) }
                launch { warmupActiveTts(currentSettings) }
                if (currentSettings.sttEngine.sherpaCatalogId != null) {
                    launch { sherpaAsr.warmup(currentSettings) }
                }
            }

            startListeningCycle(preRollAudio = null)
        }
    }

    fun stopHandsFreeSession() {
        isMuted = false
        warmupJob?.cancel()
        cancelAllActiveWork()
        abandonAudioFocus()
        _audioLevel.value = 0f
        _endOfSpeechProgress.value = 0f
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
            val current = cachedSettings
            val nextEnabled = !current.enableVoiceTts
            cachedSettings = current.copy(enableVoiceTts = nextEnabled)
            settingsRepository.update { it.copy(enableVoiceTts = nextEnabled) }
            _state.update {
                it.copy(
                    isTtsEnabled = nextEnabled,
                    activeTtsLabel = if (nextEnabled) cachedTtsLabel else "TTS Muted"
                )
            }
            if (!nextEnabled) {
                bargeInMonitor.stop()
                speakJob?.cancel()
                mlKitTts.stop()
                sherpaTts.stop()
                platformTts.stop()
                abandonAudioFocus()
            } else {
                scope.launch(Dispatchers.IO) { warmupActiveTts(cachedSettings) }
            }
        }
    }

    fun toggleMute() {
        isMuted = !isMuted
        if (isMuted) {
            bargeInMonitor.stop()
            listenJob?.cancel()
            _audioLevel.value = 0f
            _endOfSpeechProgress.value = 0f
            scope.launch {
                mlKitStt.stop()
                sherpaAsr.stop()
                platformStt.stop()
            }
            _state.update {
                it.copy(
                    loopState = VoiceLoopState.MUTED,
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
        _endOfSpeechProgress.value = 0f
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
                    statusBanner = "Interrupted — listening..."
                )
            }
            startListeningCycle(preRollAudio = preRollAudio)
        }
    }

    fun speakOneShotFromChat(text: String) {
        scope.launch {
            val settings = settingsRepository.getCurrent()
            cachedSettings = settings
            val cleaned = SentenceChunker.cleanForSpeech(text)
            if (cleaned.isBlank()) return@launch
            stopOneShotTts()
            val engine = resolveTtsEngine(settings)
            speakJob = launch {
                requestAudioFocus()
                try {
                    speakSentenceWithEngine(
                        engine = engine,
                        sentence = cleaned,
                        settings = settings,
                        preSynthesizedPcm = null,
                        onAudioStarted = {}
                    )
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

    private suspend fun warmupActiveTts(settings: AgentSettings) {
        if (!settings.enableVoiceTts) return
        val engine = resolveTtsEngine(settings)
        when (engine) {
            sherpaTts -> sherpaTts.warmup(settings)
            mlKitTts -> mlKitTts.warmup(settings)
            else -> platformTts.warmup(settings)
        }
    }

    private fun startListeningCycle(preRollAudio: FloatArray?) {
        if (!_state.value.isActive || isMuted) return
        listenJob?.cancel()
        bargeInMonitor.stop()

        listenJob = scope.launch {
            val settings = cachedSettings
            val sttEngine = resolveSttEngine(settings)

            _audioLevel.value = 0f
            _endOfSpeechProgress.value = 0f
            _state.update {
                it.copy(
                    loopState = VoiceLoopState.LISTENING,
                    isTtsEnabled = settings.enableVoiceTts,
                    activeModelLabel = settings.modelTier.shortName,
                    liveUserTranscript = "",
                    errorMessage = null,
                    statusBanner = if (preRollAudio != null) "Listening (interrupted)..." else "Listening... pause when finished"
                )
            }

            var capturedFinal: String? = null
            var shouldRetry = false
            var finishingBannerShown = false

            sttEngine.listenOnce(settings, preRollAudio = preRollAudio).collect { event ->
                when (event) {
                    is SttEvent.Ready -> {
                        _state.update { it.copy(statusBanner = "Listening...") }
                    }
                    is SttEvent.DownloadProgress -> {
                        _state.update { it.copy(statusBanner = event.statusText) }
                    }
                    is SttEvent.AudioLevel -> {
                        _audioLevel.value = event.level
                    }
                    is SttEvent.EndOfSpeechProgress -> {
                        _endOfSpeechProgress.value = event.progress
                        val shouldShowFinishing = event.progress > 0.30f
                        if (shouldShowFinishing != finishingBannerShown) {
                            finishingBannerShown = shouldShowFinishing
                            _state.update {
                                it.copy(
                                    statusBanner = if (shouldShowFinishing) "Finishing prompt..." else "Listening..."
                                )
                            }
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
                        _audioLevel.value = 0f
                        _endOfSpeechProgress.value = 0f
                        _state.update { it.copy(liveUserTranscript = event.text) }
                    }
                    is SttEvent.Error -> {
                        if (event.isRecoverable) {
                            shouldRetry = true
                        } else {
                            // Clear STT cache so next retry re-checks availability
                            cachedSttKey = null
                            cachedSttEngine = null
                            _endOfSpeechProgress.value = 0f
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
            }

            val spokenText = capturedFinal?.trim().orEmpty()
            if (spokenText.isNotEmpty() && _state.value.isActive && !isMuted) {
                // Invoke LLM immediately with ZERO artificial delay (mic is already released while LLM prefills!)
                runAgentAndSpeak(spokenText, cachedSettings)
            } else if (shouldRetry && _state.value.isActive && !isMuted) {
                delay(220L)
                startListeningCycle(preRollAudio = null)
            }
        }
    }

    private suspend fun resolveSttEngine(settings: AgentSettings): SttEngine {
        val key = "${settings.sttEngine.name}|${settings.voiceLocaleTag}"
        val cached = cachedSttEngine
        if (cached != null && cachedSttKey == key) {
            if (_state.value.activeSttLabel != cachedSttLabel) {
                _state.update { it.copy(activeSttLabel = cachedSttLabel) }
            }
            return cached
        }

        val (engine, label) = when {
            settings.sttEngine.sherpaCatalogId != null -> {
                val caps = sherpaAsr.checkCapabilities(settings)
                if (caps.isAvailable) {
                    sherpaAsr to caps.engineName
                } else {
                    fallbackSttEngine(settings)
                }
            }
            settings.sttEngine == SttEnginePreference.PLATFORM_OFFLINE -> {
                val platCaps = platformStt.checkCapabilities(settings)
                platformStt to platCaps.engineName
            }
            else -> {
                val mlCaps = mlKitStt.checkCapabilities(settings)
                if (mlCaps.isAvailable) {
                    mlKitStt to mlCaps.engineName
                } else {
                    val platCaps = platformStt.checkCapabilities(settings)
                    platformStt to platCaps.engineName
                }
            }
        }

        cachedSttKey = key
        cachedSttEngine = engine
        cachedSttLabel = label
        _state.update { it.copy(activeSttLabel = label) }
        return engine
    }

    private suspend fun fallbackSttEngine(settings: AgentSettings): Pair<SttEngine, String> {
        val mlCaps = mlKitStt.checkCapabilities(settings)
        if (mlCaps.isAvailable) {
            return mlKitStt to "${mlCaps.engineName} (fallback)"
        }
        val platCaps = platformStt.checkCapabilities(settings)
        return platformStt to "${platCaps.engineName} (fallback)"
    }

    private suspend fun resolveTtsEngine(settings: AgentSettings): TtsEngine {
        val key = "${settings.ttsEngine.name}|${settings.voiceLocaleTag}|${settings.preferredTtsVoiceName}"
        val cached = cachedTtsEngine
        if (cached != null && cachedTtsKey == key) {
            if (_state.value.activeTtsLabel != cachedTtsLabel) {
                _state.update { it.copy(activeTtsLabel = cachedTtsLabel) }
            }
            return cached
        }

        val (engine, label) = when {
            settings.ttsEngine.sherpaCatalogId != null -> {
                val caps = sherpaTts.checkCapabilities(settings)
                if (caps.isAvailable) {
                    sherpaTts to caps.engineName
                } else {
                    fallbackTtsEngine(settings)
                }
            }
            settings.ttsEngine == TtsEnginePreference.MLKIT_GENAI -> {
                val caps = mlKitTts.checkCapabilities(settings)
                if (caps.isAvailable) {
                    mlKitTts to caps.engineName
                } else {
                    platformTts to "Android Platform TTS"
                }
            }
            else -> {
                platformTts to "Android Platform TTS"
            }
        }

        cachedTtsKey = key
        cachedTtsEngine = engine
        cachedTtsLabel = label
        _state.update { it.copy(activeTtsLabel = label) }
        return engine
    }

    private suspend fun fallbackTtsEngine(settings: AgentSettings): Pair<TtsEngine, String> {
        val mlCaps = mlKitTts.checkCapabilities(settings)
        if (mlCaps.isAvailable) {
            return mlKitTts to "${mlCaps.engineName} (fallback)"
        }
        return platformTts to "Android Platform TTS (fallback)"
    }

    private fun runAgentAndSpeak(userUtterance: String, settings: AgentSettings) {
        turnJob?.cancel()
        speakJob?.cancel()
        sentenceChannel?.close()

        val channel = Channel<String>(Channel.UNLIMITED)
        sentenceChannel = channel

        _endOfSpeechProgress.value = 0f
        _state.update {
            it.copy(
                loopState = VoiceLoopState.THINKING,
                isTtsEnabled = settings.enableVoiceTts,
                activeModelLabel = settings.modelTier.shortName,
                fullAgentResponse = "",
                currentSpokenSentence = "",
                highlightedWordRange = null,
                activeToolStatus = null,
                statusBanner = "${settings.modelTier.shortName} thinking..."
            )
        }

        // Launch streaming TTS consumer concurrently with LLM generation
        speakJob = scope.launch {
            var bargeInArmedForTurn = false
            val resolvedEngine = if (settings.enableVoiceTts) resolveTtsEngine(settings) else null
            if (settings.enableVoiceTts) {
                requestAudioFocus()
            }

            fun armBargeInOnce(currentSettings: AgentSettings) {
                if (currentSettings.enableBargeIn && !bargeInArmedForTurn && _state.value.isActive) {
                    bargeInArmedForTurn = true
                    bargeInMonitor.start(
                        scope = scope,
                        sensitivity = currentSettings.bargeInSensitivity,
                        useNeuralVad = currentSettings.useNeuralSileroVad,
                        onAudioLevel = { lvl -> _audioLevel.value = lvl },
                        onBargeInDetected = { preRoll -> interruptAndListen(preRollAudio = preRoll) }
                    )
                }
            }

            try {
                if (resolvedEngine === sherpaTts && settings.enableVoiceTts) {
                    // Pipelined Sherpa-ONNX playback:
                    // Sentence 1 streams immediately via generateWithCallback (lowest TTFA);
                    // Sentences 2..N pre-synthesize concurrently in background so inter-sentence gaps = 0ms!
                    val prefetchChannel = Channel<Pair<String, SynthesizedPcm?>>(capacity = 2)
                    val producer = launch(Dispatchers.Default) {
                        var isFirst = true
                        try {
                            for (sentence in channel) {
                                if (!_state.value.isActive) break
                                if (isFirst) {
                                    isFirst = false
                                    // Send first sentence with null PCM so consumer streams it immediately
                                    prefetchChannel.send(sentence to null)
                                } else {
                                    val latest = cachedSettings
                                    val pcm = if (latest.enableVoiceTts) {
                                        sherpaTts.synthesizeToPcm(sentence, latest)
                                    } else null
                                    prefetchChannel.send(sentence to pcm)
                                }
                            }
                        } finally {
                            prefetchChannel.close()
                        }
                    }

                    try {
                        for ((sentence, pcm) in prefetchChannel) {
                            if (!_state.value.isActive) break
                            val latestSettings = cachedSettings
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
                            updateSpeakingUi(sentence, latestSettings)
                            speakSentenceWithEngine(
                                engine = sherpaTts,
                                sentence = sentence,
                                settings = latestSettings,
                                preSynthesizedPcm = pcm,
                                onAudioStarted = { armBargeInOnce(latestSettings) }
                            )
                        }
                    } finally {
                        producer.cancel()
                    }
                } else {
                    for (sentence in channel) {
                        if (!_state.value.isActive) break
                        val latestSettings = cachedSettings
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
                        val engine = resolvedEngine ?: resolveTtsEngine(latestSettings)
                        updateSpeakingUi(sentence, latestSettings)
                        speakSentenceWithEngine(
                            engine = engine,
                            sentence = sentence,
                            settings = latestSettings,
                            preSynthesizedPcm = null,
                            onAudioStarted = { armBargeInOnce(latestSettings) }
                        )
                    }
                }
            } catch (_: CancellationException) {
                // Interrupted by barge-in or user stop
            } finally {
                bargeInMonitor.stop()
                abandonAudioFocus()
                _audioLevel.value = 0f
                _state.update { it.copy(highlightedWordRange = null) }
                val latest = cachedSettings
                if (_state.value.isActive && !isMuted && latest.autoRestartListening &&
                    _state.value.loopState != VoiceLoopState.ERROR
                ) {
                    delay(if (latest.enableVoiceTts) 180L else 1500L)
                    startListeningCycle(preRollAudio = null)
                }
            }
        }

        turnJob = scope.launch {
            var sentAnySentence = false
            try {
                val now = System.currentTimeMillis()
                // Read history + session metadata first (fast local SQLite queries), then persist user message asynchronously
                val existingSession = chatDao.getSession(activeSessionId)
                val resolvedSessionType = existingSession?.sessionType ?: if (activeSessionId == SessionType.MAIN_CONTROL_SESSION_ID) {
                    SessionType.MAIN_CONTROL
                } else {
                    SessionType.REGULAR_CHAT
                }
                val historyBeforeTurn = chatDao.getMessages(activeSessionId)

                launch(Dispatchers.IO) {
                    if (existingSession == null) {
                        val defaultTitle = if (resolvedSessionType == SessionType.MAIN_CONTROL) {
                            "Main Control Agent"
                        } else {
                            userUtterance.take(42)
                        }
                        chatDao.upsertSession(
                            ChatSessionEntity(
                                id = activeSessionId,
                                title = defaultTitle,
                                createdAt = now,
                                updatedAt = now,
                                sessionType = resolvedSessionType,
                                modelTierName = settings.modelTier.name
                            )
                        )
                    } else {
                        val newTitle = if (existingSession.sessionType == SessionType.REGULAR_CHAT &&
                            existingSession.title == "New Chat"
                        ) {
                            userUtterance.take(42)
                        } else {
                            existingSession.title
                        }
                        chatDao.updateSessionMeta(activeSessionId, newTitle, now)
                    }
                    chatDao.insertMessage(
                        ChatMessageEntity(
                            sessionId = activeSessionId,
                            role = "user",
                            content = userUtterance,
                            timestamp = now
                        )
                    )
                }

                orchestrator.runTurn(
                    historyMessages = historyBeforeTurn,
                    userText = userUtterance,
                    attachments = emptyList(),
                    settings = settings,
                    voiceMode = true,
                    sessionId = activeSessionId,
                    sessionType = resolvedSessionType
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
                            _state.update {
                                it.copy(
                                    fullAgentResponse = event.finalText,
                                    activeToolStatus = null
                                )
                            }
                            // Persist model reply asynchronously without blocking channel close
                            scope.launch(Dispatchers.IO) {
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
                                if (resolvedSessionType == SessionType.MAIN_CONTROL) {
                                    backgroundMemoryEngine.notifyMainAgentTurnCompleted()
                                }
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

    private fun updateSpeakingUi(sentence: String, settings: AgentSettings) {
        _state.update {
            it.copy(
                loopState = VoiceLoopState.SPEAKING,
                isTtsEnabled = true,
                currentSpokenSentence = sentence,
                highlightedWordRange = null,
                statusBanner = if (settings.enableBargeIn) {
                    "Speaking... (just talk or tap to interrupt)"
                } else {
                    "Speaking... (tap orb to interrupt)"
                }
            )
        }
    }

    private suspend fun speakSentenceWithEngine(
        engine: TtsEngine,
        sentence: String,
        settings: AgentSettings,
        preSynthesizedPcm: SynthesizedPcm?,
        onAudioStarted: () -> Unit
    ) {
        var fallbackNeeded = false

        val flow = if (engine === sherpaTts && preSynthesizedPcm != null) {
            sherpaTts.playPcm(preSynthesizedPcm, sentence)
        } else {
            engine.speak(sentence, settings)
        }

        val completedNormally = withTimeoutOrNull(30_000L) {
            flow.collect { event ->
                when (event) {
                    is TtsEvent.DownloadProgress -> {
                        _state.update { it.copy(statusBanner = event.statusText) }
                    }
                    is TtsEvent.Started -> {
                        onAudioStarted()
                    }
                    is TtsEvent.WordRange -> {
                        onAudioStarted()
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
            cachedTtsKey = null
            cachedTtsEngine = null
            _state.update { it.copy(activeTtsLabel = "Android Platform TTS (fallback)") }
            withTimeoutOrNull(30_000L) {
                platformTts.speak(sentence, settings).collect { event ->
                    when (event) {
                        is TtsEvent.Started -> onAudioStarted()
                        is TtsEvent.WordRange -> {
                            onAudioStarted()
                            _state.update { it.copy(highlightedWordRange = event.start until event.end) }
                        }
                        else -> Unit
                    }
                }
            }
        }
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
        warmupJob?.cancel()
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
