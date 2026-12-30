package com.nanoagent.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Real-time barge-in voice interruption monitor active while the agent is speaking.
 * Combines hardware AcousticEchoCanceler + NoiseSuppressor + optional neural Silero VAD +
 * adaptive ambient noise floor tracking, and maintains a 480ms PCM pre-roll ring buffer so
 * the opening words of an interruption are handed directly to local ASR without clipping.
 */
class BargeInMonitor(private val vadHelper: SileroVadHelper) {

    private var monitorJob: Job? = null

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        sensitivity: Float, // 0.0 (strict) .. 1.0 (sensitive)
        useNeuralVad: Boolean,
        onAudioLevel: (Float) -> Unit,
        onBargeInDetected: (preRollAudio: FloatArray) -> Unit
    ) {
        stop()
        monitorJob = scope.launch(Dispatchers.IO) {
            val sampleRate = 16000
            val frameSize = 512 // 32ms at 16 kHz (native Silero VAD frame size)
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)

            val record = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull() ?: return@launch

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record.release() }
                return@launch
            }

            val aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val ns = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val clampedSens = sensitivity.coerceIn(0f, 1f)
            // Higher sensitivity lowers neural VAD probability threshold slightly
            val vadThreshold = (0.68f - clampedSens * 0.28f).coerceIn(0.35f, 0.72f)
            val vad = if (useNeuralVad) {
                vadHelper.acquireVad(
                    threshold = vadThreshold,
                    minSilenceDurationSec = 0.25f,
                    minSpeechDurationSec = 0.14f
                )
            } else null

            val noiseFloor = EndOfPromptDetector.AdaptiveNoiseFloor(initialFloor = 520.0)
            // ~220ms sustained human speech prevents accidental speaker pops or coughs
            val requiredConsecutiveFrames = if (vad != null) 7 else 8

            val shortBuf = ShortArray(frameSize)
            val floatBuf = FloatArray(frameSize)

            // 480ms pre-roll ring buffer
            val preRollCapacity = (sampleRate * 0.48f).toInt()
            val preRollRing = FloatArray(preRollCapacity)
            var ringPos = 0
            var ringCount = 0

            var hotFrames = 0
            // Settle window (~450ms) so initial TTS speaker burst calibrates noise floor and never self-triggers
            var warmupFrames = 14

            try {
                record.startRecording()
                while (isActive) {
                    val read = record.read(shortBuf, 0, frameSize)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toDouble()
                        sumSq += s * s
                        val f = shortBuf[i] / 32768.0f
                        floatBuf[i] = f
                        preRollRing[ringPos] = f
                        ringPos = (ringPos + 1) % preRollCapacity
                        if (ringCount < preRollCapacity) ringCount++
                    }

                    val rms = sqrt(sumSq / read)
                    if (warmupFrames > 0) {
                        warmupFrames--
                        noiseFloor.update(rms, isLikelySpeech = false)
                        continue
                    }

                    onAudioLevel((rms / 4500.0).toFloat().coerceIn(0f, 1f))

                    val frameSlice = if (read == frameSize) floatBuf else floatBuf.copyOf(read)
                    val neuralHit = if (vad != null && read == frameSize) {
                        vad.acceptWaveform(frameSlice)
                        vad.isSpeechDetected()
                    } else {
                        false
                    }

                    // Require acoustic energy above adaptive speaker-bleed floor even when AEC is active
                    val energyThreshold = noiseFloor.speechThreshold(clampedSens) * 1.25
                    val acousticHit = rms >= energyThreshold

                    val isUserVoice = if (vad != null) {
                        // Neural Silero VAD confirms actual human speech, plus minimal energy check
                        neuralHit && rms >= (noiseFloor.currentFloor() * 1.35 + 240.0)
                    } else {
                        acousticHit
                    }

                    noiseFloor.update(rms, isLikelySpeech = isUserVoice)

                    if (isUserVoice) {
                        hotFrames++
                        if (hotFrames >= requiredConsecutiveFrames) {
                            val preRoll = FloatArray(ringCount)
                            val startIdx = if (ringCount < preRollCapacity) 0 else ringPos
                            for (i in 0 until ringCount) {
                                preRoll[i] = preRollRing[(startIdx + i) % preRollCapacity]
                            }
                            onBargeInDetected(preRoll)
                            break
                        }
                    } else {
                        hotFrames = (hotFrames - 1).coerceAtLeast(0)
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.release() }
                vadHelper.releaseVad(
                    vad = vad,
                    threshold = vadThreshold,
                    minSilenceDurationSec = 0.25f,
                    minSpeechDurationSec = 0.14f
                )
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
    }
}
