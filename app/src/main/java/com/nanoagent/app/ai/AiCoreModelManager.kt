package com.nanoagent.app.ai

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import com.nanoagent.app.data.settings.ModelTierPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ModelAvailability {
    UNKNOWN,
    CHECKING,
    AVAILABLE,
    DOWNLOADABLE,
    DOWNLOADING,
    UNAVAILABLE
}

data class AiCoreStatus(
    val availability: ModelAvailability = ModelAvailability.UNKNOWN,
    val requestedTier: ModelTierPreference = ModelTierPreference.GEMMA4_E4B_PREVIEW,
    val activeTier: ModelTierPreference? = null,
    val baseModelName: String = "Checking AICore...",
    val supportsFunctionCalling: Boolean = false,
    val tokenLimit: Int = 4096,
    val downloadBytesReceived: Long = 0L,
    val downloadTotalBytes: Long = 0L,
    val statusDetail: String = "Initializing Android AICore...",
    val usedFallback: Boolean = false
)

/**
 * Manages the Android AICore GenerativeModel client targeting Gemma 4 E4B (Gemini Nano 4 Full)
 * with graceful fallback to Gemma 4 E2B / Stable Gemini Nano when a device ships a Fast-only
 * or production-only bundle.
 */
class AiCoreModelManager {

    private val mutex = Mutex()
    private var currentModel: GenerativeModel? = null
    private var currentTier: ModelTierPreference? = null

    private val _status = MutableStateFlow(AiCoreStatus())
    val status: StateFlow<AiCoreStatus> = _status.asStateFlow()

    @OptIn(ExperimentalGenAiApi::class)
    suspend fun ensureInitialized(
        requestedTier: ModelTierPreference,
        allowFallback: Boolean = true
    ): GenerativeModel? = mutex.withLock {
        if (currentModel != null &&
            currentTier == requestedTier &&
            _status.value.availability == ModelAvailability.AVAILABLE
        ) {
            return currentModel
        }

        _status.update {
            it.copy(
                availability = ModelAvailability.CHECKING,
                requestedTier = requestedTier,
                statusDetail = "Connecting to Android AICore (${requestedTier.label})..."
            )
        }

        val candidates = buildFallbackChain(requestedTier, allowFallback)

        var lastDownloadableModel: Pair<ModelTierPreference, GenerativeModel>? = null
        var lastDownloadingModel: Pair<ModelTierPreference, GenerativeModel>? = null

        for ((index, tier) in candidates.withIndex()) {
            val model = createClientForTier(tier)
            val featureStatus = try {
                model.checkStatus()
            } catch (err: Exception) {
                runCatching { model.close() }
                if (index == candidates.lastIndex) {
                    _status.update {
                        it.copy(
                            availability = ModelAvailability.UNAVAILABLE,
                            baseModelName = "AICore unavailable",
                            statusDetail = err.localizedMessage ?: "Failed to bind Android AICore"
                        )
                    }
                }
                continue
            }

            when (featureStatus) {
                FeatureStatus.AVAILABLE -> {
                    replaceCurrentModel(model, tier)
                    val baseName = runCatching { model.getBaseModelName() }.getOrDefault(tier.name)
                    val tokenLimit = runCatching { model.getTokenLimit() }.getOrDefault(4096)
                    val functionCallingSupported = checkFunctionCallingSupport(model, baseName)
                    val usedFallback = tier != requestedTier
                    _status.update {
                        it.copy(
                            availability = ModelAvailability.AVAILABLE,
                            requestedTier = requestedTier,
                            activeTier = tier,
                            baseModelName = baseName,
                            supportsFunctionCalling = functionCallingSupported,
                            tokenLimit = tokenLimit,
                            usedFallback = usedFallback,
                            statusDetail = if (usedFallback) {
                                "Active: $baseName (fallback from ${requestedTier.label})"
                            } else {
                                "Ready on AICore: $baseName"
                            }
                        )
                    }
                    return model
                }
                FeatureStatus.DOWNLOADING -> {
                    if (lastDownloadingModel == null) {
                        lastDownloadingModel = tier to model
                    } else {
                        runCatching { model.close() }
                    }
                }
                FeatureStatus.DOWNLOADABLE -> {
                    if (lastDownloadableModel == null) {
                        lastDownloadableModel = tier to model
                    } else {
                        runCatching { model.close() }
                    }
                }
                else -> {
                    runCatching { model.close() }
                }
            }
        }

        if (lastDownloadingModel != null) {
            val (tier, model) = lastDownloadingModel
            lastDownloadableModel?.second?.let { runCatching { it.close() } }
            replaceCurrentModel(model, tier)
            _status.update {
                it.copy(
                    availability = ModelAvailability.DOWNLOADING,
                    activeTier = tier,
                    baseModelName = tier.label,
                    statusDetail = "AICore is downloading ${tier.label}..."
                )
            }
            return model
        }

        if (lastDownloadableModel != null) {
            val (tier, model) = lastDownloadableModel
            replaceCurrentModel(model, tier)
            _status.update {
                it.copy(
                    availability = ModelAvailability.DOWNLOADABLE,
                    activeTier = tier,
                    baseModelName = tier.label,
                    statusDetail = "${tier.label} is ready to download via AICore."
                )
            }
            return model
        }

        _status.update {
            it.copy(
                availability = ModelAvailability.UNAVAILABLE,
                activeTier = null,
                baseModelName = "Not available",
                supportsFunctionCalling = false,
                statusDetail = "Gemma 4 / Gemini Nano is unavailable. Enable AICore Developer Preview in Developer Options on a supported device."
            )
        }
        return null
    }

    suspend fun downloadActiveModel(requestedTier: ModelTierPreference) {
        val model = mutex.withLock {
            currentModel ?: createClientForTier(requestedTier).also {
                replaceCurrentModel(it, requestedTier)
            }
        }
        _status.update {
            it.copy(
                availability = ModelAvailability.DOWNLOADING,
                statusDetail = "Downloading ${requestedTier.label} via Android AICore..."
            )
        }
        runCatching {
            model.download().collect { downloadStatus ->
                when (downloadStatus) {
                    is DownloadStatus.DownloadStarted -> {
                        _status.update {
                            it.copy(
                                availability = ModelAvailability.DOWNLOADING,
                                downloadTotalBytes = downloadStatus.bytesToDownload,
                                statusDetail = "Downloading model via AICore..."
                            )
                        }
                    }
                    is DownloadStatus.DownloadProgress -> {
                        _status.update {
                            it.copy(
                                availability = ModelAvailability.DOWNLOADING,
                                downloadBytesReceived = downloadStatus.totalBytesDownloaded,
                                statusDetail = "Downloaded ${formatMb(downloadStatus.totalBytesDownloaded)}..."
                            )
                        }
                    }
                    is DownloadStatus.DownloadCompleted -> {
                        _status.update {
                            it.copy(
                                availability = ModelAvailability.AVAILABLE,
                                statusDetail = "Download complete! Warming up model..."
                            )
                        }
                    }
                    is DownloadStatus.DownloadFailed -> {
                        _status.update {
                            it.copy(
                                availability = ModelAvailability.DOWNLOADABLE,
                                statusDetail = "Download failed: ${downloadStatus.e.localizedMessage ?: "Check Wi-Fi & AICore"}"
                            )
                        }
                    }
                }
            }
        }.onFailure { err ->
            _status.update {
                it.copy(
                    availability = ModelAvailability.DOWNLOADABLE,
                    statusDetail = "Download error: ${err.localizedMessage ?: "Unknown error"}"
                )
            }
        }

        if (_status.value.availability == ModelAvailability.AVAILABLE) {
            ensureInitialized(requestedTier, allowFallback = true)
            warmup()
        }
    }

    suspend fun warmup() {
        val model = mutex.withLock { currentModel } ?: return
        runCatching {
            model.warmup()
        }
    }

    fun close() {
        runCatching { currentModel?.close() }
        currentModel = null
        currentTier = null
    }

    private fun replaceCurrentModel(model: GenerativeModel, tier: ModelTierPreference) {
        if (currentModel != null && currentModel !== model) {
            runCatching { currentModel?.close() }
        }
        currentModel = model
        currentTier = tier
    }

    private fun createClientForTier(tier: ModelTierPreference): GenerativeModel {
        val config = generationConfig {
            modelConfig = modelConfig {
                when (tier) {
                    ModelTierPreference.GEMMA4_E4B_PREVIEW -> {
                        releaseStage = ModelReleaseStage.PREVIEW
                        preference = ModelPreference.FULL
                    }
                    ModelTierPreference.GEMMA4_E2B_PREVIEW -> {
                        releaseStage = ModelReleaseStage.PREVIEW
                        preference = ModelPreference.FAST
                    }
                    ModelTierPreference.STABLE_FULL -> {
                        releaseStage = ModelReleaseStage.STABLE
                        preference = ModelPreference.FULL
                    }
                    ModelTierPreference.STABLE_FAST -> {
                        releaseStage = ModelReleaseStage.STABLE
                        preference = ModelPreference.FAST
                    }
                    else -> {
                        releaseStage = ModelReleaseStage.PREVIEW
                        preference = ModelPreference.FULL
                    }
                }
            }
        }
        return Generation.getClient(config)
    }

    private fun buildFallbackChain(
        requested: ModelTierPreference,
        allowFallback: Boolean
    ): List<ModelTierPreference> {
        val aiCoreOnly = listOf(
            ModelTierPreference.GEMMA4_E4B_PREVIEW,
            ModelTierPreference.GEMMA4_E2B_PREVIEW,
            ModelTierPreference.STABLE_FULL,
            ModelTierPreference.STABLE_FAST
        )
        val safeRequested = if (requested in aiCoreOnly) requested else ModelTierPreference.GEMMA4_E4B_PREVIEW
        if (!allowFallback) return listOf(safeRequested)
        return (listOf(safeRequested) + aiCoreOnly).distinct()
    }

    private suspend fun checkFunctionCallingSupport(
        model: GenerativeModel,
        baseModelName: String
    ): Boolean {
        val normalized = baseModelName.lowercase()
        // Gemini Nano 4 / Gemma 4 models support native on-device function calling.
        return normalized.contains("v4") ||
            normalized.contains("gemma-4") ||
            normalized.contains("gemma4") ||
            normalized.contains("nano-4") ||
            runCatching { model.getTokenLimit() >= 4000 }.getOrDefault(false)
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.1f MB", mb)
    }
}
