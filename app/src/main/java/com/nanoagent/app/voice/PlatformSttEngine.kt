package com.nanoagent.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext

/**
 * Automatic fallback STT engine backed by Android's platform SpeechRecognizer,
 * preferring on-device offline recognition whenever supported by the OS.
 */
class PlatformSttEngine(private val context: Context) : SttEngine {

    private var activeRecognizer: SpeechRecognizer? = null

    override suspend fun checkCapabilities(settings: AgentSettings): SttCapabilities {
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val general = SpeechRecognizer.isRecognitionAvailable(context)
        return SttCapabilities(
            engineName = if (onDevice) "Android On-Device SpeechRecognizer" else "Android Platform SpeechRecognizer",
            isAvailable = onDevice || general,
            detail = if (onDevice) "On-device offline recognizer available" else "System recognizer fallback"
        )
    }

    override fun listenOnce(
        settings: AgentSettings,
        preRollAudio: FloatArray?
    ): Flow<SttEvent> = channelFlow {
        val recognizer = withContext(Dispatchers.Main) {
            val instance = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }
            activeRecognizer = instance
            instance
        }

        if (recognizer == null) {
            send(SttEvent.Error("No speech recognition service available on this device.", isRecoverable = false))
            return@channelFlow
        }

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                trySend(SttEvent.Ready)
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                trySend(SttEvent.AudioLevel(normalized))
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required"
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                    else -> "Speech recognizer error ($error)"
                }
                val recoverable = error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                trySend(SttEvent.Error(msg, isRecoverable = recoverable))
                close()
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    trySend(SttEvent.FinalTranscript(text))
                } else {
                    trySend(SttEvent.Error("No speech detected", isRecoverable = true))
                }
                close()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    trySend(SttEvent.PartialTranscript(text))
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.voiceLocaleTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                settings.autoEndOfSpeechMs
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                settings.autoEndOfSpeechMs
            )
        }

        withContext(Dispatchers.Main) {
            recognizer.setRecognitionListener(listener)
            recognizer.startListening(intent)
        }

        awaitClose {
            destroyOnMain(recognizer)
        }
    }

    override suspend fun stop() {
        withContext(Dispatchers.Main) {
            runCatching { activeRecognizer?.stopListening() }
        }
    }

    override fun close() {
        val current = activeRecognizer ?: return
        activeRecognizer = null
        destroyOnMain(current)
    }

    private fun destroyOnMain(recognizer: SpeechRecognizer) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                recognizer.cancel()
                recognizer.destroy()
            }
            if (activeRecognizer === recognizer) {
                activeRecognizer = null
            }
        }
    }
}
