package com.nanoagent.app.voice

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.models.OnDeviceModelCatalog

/**
 * Manages on-device Silero VAD v5 instances via Sherpa-ONNX for accurate neural speech
 * boundary detection (auto end-of-prompt) and human-voice barge-in filtering.
 */
class SileroVadHelper(private val downloadManager: ModelDownloadManager) {

    fun isInstalled(): Boolean = downloadManager.isInstalled(OnDeviceModelCatalog.SILERO_VAD)

    suspend fun ensureDownloaded(): Boolean {
        if (isInstalled()) return true
        return downloadManager.downloadModel(OnDeviceModelCatalog.SILERO_VAD).isSuccess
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
}
