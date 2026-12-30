package com.nanoagent.app.voice

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.models.OnDeviceModelCatalog

/**
 * Manages on-device Silero VAD v5 instances via Sherpa-ONNX for accurate neural speech
 * boundary detection (auto end-of-prompt) and human-voice barge-in filtering.
 * Pools initialized ONNX Vad instances and calls reset() between turns to avoid reloading
 * the 2 MB model from disk on every listening or speaking cycle.
 */
class SileroVadHelper(private val downloadManager: ModelDownloadManager) {

    private data class VadKey(
        val thresholdBucket: Int,
        val minSilenceMs: Int,
        val minSpeechMs: Int
    )

    private val poolLock = Any()
    private val idlePool = mutableMapOf<VadKey, ArrayDeque<Vad>>()

    fun isInstalled(): Boolean = downloadManager.isInstalled(OnDeviceModelCatalog.SILERO_VAD)

    suspend fun ensureDownloaded(): Boolean {
        if (isInstalled()) return true
        return downloadManager.downloadModel(OnDeviceModelCatalog.SILERO_VAD).isSuccess
    }

    /**
     * Pre-warms a default Silero VAD instance into the pool so turn-taking starts immediately.
     */
    fun warmupDefault() {
        if (!isInstalled()) return
        val vad = acquireVad(threshold = 0.45f, minSilenceDurationSec = 0.35f, minSpeechDurationSec = 0.16f)
        if (vad != null) {
            releaseVad(vad, threshold = 0.45f, minSilenceDurationSec = 0.35f, minSpeechDurationSec = 0.16f)
        }
    }

    fun acquireVad(
        threshold: Float = 0.48f,
        minSilenceDurationSec: Float = 0.5f,
        minSpeechDurationSec: Float = 0.2f,
        maxSpeechDurationSec: Float = 30.0f
    ): Vad? {
        val key = keyFor(threshold, minSilenceDurationSec, minSpeechDurationSec)
        synchronized(poolLock) {
            val deque = idlePool[key]
            if (!deque.isNullOrEmpty()) {
                val reused = deque.removeFirst()
                runCatching { reused.reset() }
                return reused
            }
        }
        return createVad(threshold, minSilenceDurationSec, minSpeechDurationSec, maxSpeechDurationSec)
    }

    fun releaseVad(
        vad: Vad?,
        threshold: Float = 0.48f,
        minSilenceDurationSec: Float = 0.5f,
        minSpeechDurationSec: Float = 0.2f
    ) {
        if (vad == null) return
        val key = keyFor(threshold, minSilenceDurationSec, minSpeechDurationSec)
        synchronized(poolLock) {
            val deque = idlePool.getOrPut(key) { ArrayDeque() }
            if (deque.size < 2) {
                runCatching { vad.reset() }
                deque.addLast(vad)
                return
            }
        }
        runCatching { vad.release() }
    }

    fun createVad(
        threshold: Float = 0.48f,
        minSilenceDurationSec: Float = 0.5f,
        minSpeechDurationSec: Float = 0.2f,
        maxSpeechDurationSec: Float = 30.0f
    ): Vad? {
        if (!isInstalled()) return null
        val modelFile = downloadManager.getSingleFilePath(OnDeviceModelCatalog.SILERO_VAD)
        if (!modelFile.exists()) return null

        return runCatching {
            val config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = modelFile.absolutePath,
                    threshold = threshold.coerceIn(0.15f, 0.9f),
                    minSilenceDuration = minSilenceDurationSec.coerceIn(0.15f, 3.0f),
                    minSpeechDuration = minSpeechDurationSec.coerceIn(0.08f, 1.0f),
                    windowSize = 512,
                    maxSpeechDuration = maxSpeechDurationSec
                ),
                sampleRate = 16000,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            Vad(assetManager = null, config = config)
        }.getOrNull()
    }

    fun close() {
        synchronized(poolLock) {
            for (deque in idlePool.values) {
                while (deque.isNotEmpty()) {
                    runCatching { deque.removeFirst().release() }
                }
            }
            idlePool.clear()
        }
    }

    private fun keyFor(threshold: Float, minSilenceSec: Float, minSpeechSec: Float): VadKey {
        return VadKey(
            thresholdBucket = (threshold.coerceIn(0.15f, 0.9f) * 20f).toInt(),
            minSilenceMs = (minSilenceSec.coerceIn(0.15f, 3.0f) * 1000f).toInt(),
            minSpeechMs = (minSpeechSec.coerceIn(0.08f, 1.0f) * 1000f).toInt()
        )
    }
}
