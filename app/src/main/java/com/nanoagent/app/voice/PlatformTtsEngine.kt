package com.nanoagent.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * Reliable Android platform TextToSpeech engine (and automatic fallback for ML Kit / Sherpa TTS).
 * Initializes on Main Looper with timeout protection, supports speech rate/pitch, and word highlighting.
 */
class PlatformTtsEngine(private val context: Context) : TtsEngine {

    private val initMutex = Mutex()
    private var tts: TextToSpeech? = null
    private var initDeferred: CompletableDeferred<Boolean>? = null
    private var appliedLocaleTag: String? = null
    private var appliedVoiceName: String? = null
    private var appliedRate: Float = Float.NaN
    private var appliedPitch: Float = Float.NaN

    suspend fun warmup(settings: AgentSettings) {
        val engine = ensureInitialized() ?: return
        applyConfigIfChanged(engine, settings)
    }

    private fun applyConfigIfChanged(engine: TextToSpeech, settings: AgentSettings) {
        val localeTag = settings.voiceLocaleTag
        if (appliedLocaleTag != localeTag) {
            val locale = Locale.forLanguageTag(localeTag)
            val langResult = engine.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.US
            }
            appliedLocaleTag = localeTag
            appliedVoiceName = null
        }

        val rate = settings.ttsSpeechRate.coerceIn(0.5f, 2.0f)
        if (appliedRate != rate) {
            engine.setSpeechRate(rate)
            appliedRate = rate
        }

        val pitch = settings.ttsPitch.coerceIn(0.5f, 1.8f)
        if (appliedPitch != pitch) {
            engine.setPitch(pitch)
            appliedPitch = pitch
        }

        val preferredVoice = settings.preferredTtsVoiceName
        if (appliedVoiceName != preferredVoice) {
            runCatching {
                val matchingVoice = engine.voices?.firstOrNull {
                    it.name == preferredVoice && !it.isNetworkConnectionRequired
                }
                if (matchingVoice != null) {
                    engine.voice = matchingVoice
                }
            }
            appliedVoiceName = preferredVoice
        }
    }

    private suspend fun ensureInitialized(): TextToSpeech? = initMutex.withLock {
        val existing = tts
        val existingDeferred = initDeferred
        if (existing != null && existingDeferred != null) {
            if (withTimeoutOrNull(4000L) { existingDeferred.await() } == true) {
                return existing
            }
        }

        val deferred = CompletableDeferred<Boolean>()
        initDeferred = deferred
        val instance = withContext(Dispatchers.Main) {
            TextToSpeech(context.applicationContext) { status ->
                deferred.complete(status == TextToSpeech.SUCCESS)
            }
        }
        val ok = withTimeoutOrNull(5000L) { deferred.await() } == true
        if (!ok) {
            runCatching { instance.shutdown() }
            tts = null
            initDeferred = null
            return null
        }

        instance.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        appliedLocaleTag = null
        appliedVoiceName = null
        appliedRate = Float.NaN
        appliedPitch = Float.NaN
        tts = instance
        instance
    }

    override suspend fun checkCapabilities(settings: AgentSettings): TtsCapabilities {
        val engine = ensureInitialized() ?: return TtsCapabilities(
            engineName = "Android Platform TTS",
            isAvailable = false,
            voices = emptyList(),
            detail = "Android TextToSpeech initialization failed"
        )
        val locale = Locale.forLanguageTag(settings.voiceLocaleTag)
        val voices = runCatching {
            engine.voices.orEmpty()
                .filter { it.locale.language == locale.language && !it.isNetworkConnectionRequired }
                .take(8)
                .map { voice ->
                    VoiceOption(
                        id = voice.name,
                        displayName = voice.name.substringAfterLast('#').ifBlank { voice.name },
                        description = "Offline system voice (${voice.locale.displayName})",
                        localeTag = voice.locale.toLanguageTag(),
                        isNeural = false
                    )
                }
        }.getOrDefault(emptyList())

        return TtsCapabilities(
            engineName = "Android Platform TTS",
            isAvailable = true,
            voices = voices,
            detail = "On-device system TextToSpeech ready"
        )
    }

    override fun speak(text: String, settings: AgentSettings): Flow<TtsEvent> = channelFlow {
        val engine = ensureInitialized()
        if (engine == null) {
            send(TtsEvent.Error("Platform TextToSpeech unavailable"))
            return@channelFlow
        }

        applyConfigIfChanged(engine, settings)

        val utteranceId = UUID.randomUUID().toString()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                if (id == utteranceId) trySend(TtsEvent.Started)
            }

            override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) {
                if (id == utteranceId) trySend(TtsEvent.WordRange(start, end))
            }

            override fun onDone(id: String?) {
                if (id == utteranceId) {
                    trySend(TtsEvent.Done)
                    close()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId) {
                    trySend(TtsEvent.Error("Platform TTS error"))
                    close()
                }
            }

            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId) {
                    trySend(TtsEvent.Error("Platform TTS error ($errorCode)"))
                    close()
                }
            }

            override fun onStop(id: String?, interrupted: Boolean) {
                if (id == utteranceId) {
                    trySend(TtsEvent.Stopped)
                    close()
                }
            }
        })

        val res = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (res != TextToSpeech.SUCCESS) {
            send(TtsEvent.Error("Failed to start platform TTS"))
            close()
        }

        awaitClose {
            runCatching { engine.stop() }
        }
    }

    override suspend fun stop() {
        runCatching { tts?.stop() }
    }

    override fun close() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        initDeferred = null
    }
}
