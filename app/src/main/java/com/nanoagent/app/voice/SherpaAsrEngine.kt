package com.nanoagent.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.nanoagent.app.data.models.DownloadableModelSpec
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.models.SherpaAsrArch
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Advanced on-device neural ASR engine backed by Sherpa-ONNX v2.0.4.
 * Supports Moonshine Tiny/Base, NVIDIA Parakeet TDT 0.6B, Whisper Tiny/Base, and SenseVoice
 * paired with pooled Silero VAD + adaptive noise floor + non-blocking partial decodes +
 * trailing-silence trimming and barge-in pre-roll audio.
 */
class SherpaAsrEngine(
    private val downloadManager: ModelDownloadManager,
    private val vadHelper: SileroVadHelper
) : SttEngine {

    private val recognizerMutex = Mutex()
    private var cachedRecognizer: OfflineRecognizer? = null
    private var cachedModelId: String? = null
    private val stopRequested = AtomicBoolean(false)

    private fun resolveSpec(settings: AgentSettings): DownloadableModelSpec? {
        val catalogId = settings.sttEngine.sherpaCatalogId ?: return null
        return OnDeviceModelCatalog.findById(catalogId)
    }

    /**
     * Pre-warms the selected Sherpa-ONNX ASR recognizer and Silero VAD into memory.
     */
    suspend fun warmup(settings: AgentSettings) = withContext(Dispatchers.IO) {
        val spec = resolveSpec(settings) ?: return@withContext
        if (downloadManager.isInstalled(spec)) {
            runCatching { getOrLoadRecognizer(spec) }
        }
        if (settings.useNeuralSileroVad && vadHelper.isInstalled()) {
            runCatching { vadHelper.warmupDefault() }
        }
    }

    override suspend fun checkCapabilities(settings: AgentSettings): SttCapabilities {
        val spec = resolveSpec(settings) ?: return SttCapabilities(
            engineName = "Sherpa-ONNX ASR",
            isAvailable = false,
            detail = "No Sherpa-ONNX ASR model selected"
        )
        val installed = downloadManager.isInstalled(spec)
        val vadLabel = if (vadHelper.isInstalled()) "Silero VAD ready" else "Adaptive VAD"
        return SttCapabilities(
            engineName = spec.displayName,
            isAvailable = installed,
            isDownloadable = !installed,
            detail = if (installed) "Installed on-device ($vadLabel)" else "Not downloaded (~${spec.approxSizeMb} MB)"
        )
    }

    @SuppressLint("MissingPermission")
    override fun listenOnce(
        settings: AgentSettings,
        preRollAudio: FloatArray?
    ): Flow<SttEvent> = channelFlow {
        val spec = resolveSpec(settings)
        if (spec == null || !downloadManager.isInstalled(spec)) {
            send(
                SttEvent.Error(
                    message = "${spec?.displayName ?: "Local ASR model"} is not downloaded yet.",
                    isRecoverable = false
                )
            )
            return@channelFlow
        }

        if (settings.useNeuralSileroVad && !vadHelper.isInstalled()) {
            send(SttEvent.DownloadProgress("Downloading Silero VAD (~2 MB) for natural turn-taking..."))
            vadHelper.ensureDownloaded()
        }

        val recognizer = getOrLoadRecognizer(spec)
        if (recognizer == null) {
            send(SttEvent.Error("Failed to initialize ${spec.displayName}.", isRecoverable = false))
            return@channelFlow
        }

        stopRequested.set(false)

        withContext(Dispatchers.IO) {
            val sampleRate = 16000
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
                    minBuf * 3
                )
            }.getOrNull()

            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record?.release() }
                send(SttEvent.Error("Unable to open microphone for local ASR.", isRecoverable = false))
                return@withContext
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

            val vad = if (settings.useNeuralSileroVad) {
                vadHelper.acquireVad(
                    threshold = 0.45f,
                    minSilenceDurationSec = 0.35f,
                    minSpeechDurationSec = 0.16f
                )
            } else null

            val noiseFloor = EndOfPromptDetector.AdaptiveNoiseFloor()
            val frameSize = 512 // 32ms at 16 kHz (matches Silero VAD native window!)
            val shortBuf = ShortArray(frameSize)
            val floatBuf = FloatArray(frameSize)

            // Keep 450ms pre-speech ring buffer so first consonants aren't clipped
            val preSpeechCapacity = (sampleRate * 0.45f).toInt()
            val preSpeechRing = FloatArray(preSpeechCapacity)
            var preSpeechPos = 0
            var preSpeechCount = 0

            val speechSamples = ArrayList<Float>(sampleRate * 6)
            var speechStarted = false
            var consecutiveSpeechFrames = 0
            var silenceDurationMs = 0L
            var totalSpeechMs = 0L
            var lastSpeechSampleEnd = 0
            var lastPartialDecodeAtMs = 0L
            val latestPartialText = AtomicReference("")
            var initialSilenceMs = 0L
            val partialDecodeInFlight = AtomicBoolean(false)
            var partialJob: Job? = null

            // If barge-in captured pre-roll audio, seed it immediately so interruption words aren't clipped!
            if (preRollAudio != null && preRollAudio.isNotEmpty()) {
                speechStarted = true
                for (s in preRollAudio) speechSamples.add(s)
                lastSpeechSampleEnd = speechSamples.size
                totalSpeechMs = (preRollAudio.size * 1000L) / sampleRate
                vad?.acceptWaveform(preRollAudio)
            }

            try {
                record.startRecording()
                send(SttEvent.Ready)

                while (isActive && !stopRequested.get()) {
                    val read = record.read(shortBuf, 0, frameSize)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toDouble()
                        sumSq += s * s
                        floatBuf[i] = shortBuf[i] / 32768.0f
                    }
                    val rms = sqrt(sumSq / read)
                    val normalizedLevel = (rms / 4500.0).toFloat().coerceIn(0f, 1f)
                    trySend(SttEvent.AudioLevel(normalizedLevel))

                    val frameSlice = if (read == frameSize) floatBuf else floatBuf.copyOf(read)
                    val neuralSpeech = if (vad != null && read == frameSize) {
                        vad.acceptWaveform(frameSlice)
                        vad.isSpeechDetected()
                    } else {
                        false
                    }

                    val acousticSpeech = rms >= noiseFloor.speechThreshold(settings.bargeInSensitivity)
                    val isSpeechFrame = if (vad != null) {
                        neuralSpeech || (acousticSpeech && rms > noiseFloor.currentFloor() * 3.8)
                    } else {
                        acousticSpeech
                    }

                    noiseFloor.update(rms, isSpeechFrame)
                    val frameDurationMs = (read * 1000L) / sampleRate

                    if (!speechStarted) {
                        // Store in circular pre-speech ring buffer
                        for (i in 0 until read) {
                            preSpeechRing[preSpeechPos] = floatBuf[i]
                            preSpeechPos = (preSpeechPos + 1) % preSpeechCapacity
                            if (preSpeechCount < preSpeechCapacity) preSpeechCount++
                        }

                        if (isSpeechFrame) {
                            consecutiveSpeechFrames++
                            if (consecutiveSpeechFrames >= 3) {
                                speechStarted = true
                                silenceDurationMs = 0L
                                // Copy ring buffer into speechSamples in chronological order
                                val startIdx = if (preSpeechCount < preSpeechCapacity) 0 else preSpeechPos
                                for (i in 0 until preSpeechCount) {
                                    speechSamples.add(preSpeechRing[(startIdx + i) % preSpeechCapacity])
                                }
                                lastSpeechSampleEnd = speechSamples.size
                                totalSpeechMs = (speechSamples.size * 1000L) / sampleRate
                            }
                        } else {
                            consecutiveSpeechFrames = 0
                            initialSilenceMs += frameDurationMs
                            if (initialSilenceMs >= 15_000L) {
                                send(SttEvent.Error("No speech detected", isRecoverable = true))
                                return@withContext
                            }
                        }
                    } else {
                        for (i in 0 until read) {
                            speechSamples.add(floatBuf[i])
                        }
                        totalSpeechMs += frameDurationMs

                        if (isSpeechFrame) {
                            silenceDurationMs = 0L
                            lastSpeechSampleEnd = speechSamples.size
                            trySend(SttEvent.EndOfSpeechProgress(0f))
                        } else {
                            silenceDurationMs += frameDurationMs
                        }

                        // Offload partial decode to background coroutine so AudioRecord.read() NEVER stalls!
                        val nowMs = System.currentTimeMillis()
                        val supportsFastPartial = spec.asrArch == SherpaAsrArch.MOONSHINE ||
                            spec.asrArch == SherpaAsrArch.SENSE_VOICE ||
                            spec.asrArch == SherpaAsrArch.WHISPER
                        if (supportsFastPartial &&
                            totalSpeechMs >= 800L &&
                            nowMs - lastPartialDecodeAtMs >= 900L &&
                            speechSamples.size <= sampleRate * 16 &&
                            partialDecodeInFlight.compareAndSet(false, true)
                        ) {
                            lastPartialDecodeAtMs = nowMs
                            val snapshot = speechSamples.toFloatArray()
                            partialJob = launch(Dispatchers.Default) {
                                try {
                                    val partial = decodeAudio(recognizer, snapshot)
                                    if (partial.isNotBlank() && partial != latestPartialText.get()) {
                                        latestPartialText.set(partial)
                                        trySend(SttEvent.PartialTranscript(partial))
                                    }
                                } finally {
                                    partialDecodeInFlight.set(false)
                                }
                            }
                        }

                        val targetSilenceMs = EndOfPromptDetector.computeSilenceWindowMs(
                            baseSilenceMs = settings.autoEndOfSpeechMs,
                            currentTranscript = latestPartialText.get(),
                            smartExtensionEnabled = settings.smartTrailingPauseExtension
                        )

                        if (silenceDurationMs > 180L) {
                            val progress = (silenceDurationMs.toFloat() / targetSilenceMs.toFloat()).coerceIn(0f, 1f)
                            trySend(SttEvent.EndOfSpeechProgress(progress))
                        }

                        if (silenceDurationMs >= targetSilenceMs || totalSpeechMs >= 28_000L) {
                            break
                        }
                    }
                }

                partialJob?.cancel()
                trySend(SttEvent.EndOfSpeechProgress(0f))
                trySend(SttEvent.AudioLevel(0f))

                // Trim excess trailing silence (keep crisp 200ms tail) to accelerate final ONNX decode
                val trimmedEnd = if (lastSpeechSampleEnd > 0) {
                    (lastSpeechSampleEnd + (sampleRate / 5)).coerceAtMost(speechSamples.size)
                } else {
                    speechSamples.size
                }

                if (trimmedEnd >= sampleRate / 4) {
                    val audioArray = FloatArray(trimmedEnd) { idx -> speechSamples[idx] }
                    val finalTranscript = decodeAudio(recognizer, audioArray)
                    if (finalTranscript.isNotBlank()) {
                        send(SttEvent.FinalTranscript(finalTranscript))
                    } else {
                        send(SttEvent.Error("No speech detected", isRecoverable = true))
                    }
                } else {
                    send(SttEvent.Error("No speech detected", isRecoverable = true))
                }
            } catch (e: Exception) {
                send(SttEvent.Error(e.localizedMessage ?: "Sherpa ASR error", isRecoverable = true))
            } finally {
                partialJob?.cancel()
                runCatching { record.stop() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { record.release() }
                vadHelper.releaseVad(
                    vad = vad,
                    threshold = 0.45f,
                    minSilenceDurationSec = 0.35f,
                    minSpeechDurationSec = 0.16f
                )
            }
        }
    }

    override suspend fun stop() {
        stopRequested.set(true)
    }

    override fun close() {
        stopRequested.set(true)
        runCatching { cachedRecognizer?.release() }
        cachedRecognizer = null
        cachedModelId = null
    }

    private suspend fun getOrLoadRecognizer(spec: DownloadableModelSpec): OfflineRecognizer? =
        recognizerMutex.withLock {
            if (cachedRecognizer != null && cachedModelId == spec.id) {
                return cachedRecognizer
            }
            runCatching { cachedRecognizer?.release() }
            cachedRecognizer = null
            cachedModelId = null

            val root = downloadManager.getExtractedModelRoot(spec)
            val modelConfig = buildOfflineModelConfig(spec, root) ?: return null
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                decodingMethod = "greedy_search"
            )
            val created = runCatching {
                OfflineRecognizer(assetManager = null, config = config)
            }.getOrNull() ?: return null

            cachedRecognizer = created
            cachedModelId = spec.id
            created
        }

    private fun buildOfflineModelConfig(
        spec: DownloadableModelSpec,
        root: File
    ): OfflineModelConfig? {
        val files = root.walkTopDown().filter { it.isFile }.toList()
        val tokensFile = files.firstOrNull { it.name.endsWith("tokens.txt") } ?: return null
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        return when (spec.asrArch) {
            SherpaAsrArch.MOONSHINE -> {
                val preprocess = files.firstOrNull { it.name.contains("preprocess") && it.name.endsWith(".onnx") }
                    ?: return null
                val encoder = files.firstOrNull { it.name.contains("encode") && it.name.endsWith(".onnx") }
                    ?: return null
                val uncached = files.firstOrNull { it.name.contains("uncached_decode") && it.name.endsWith(".onnx") }
                    ?: return null
                val cached = files.firstOrNull { it.name.contains("cached_decode") && it.name.endsWith(".onnx") }
                    ?: return null
                OfflineModelConfig(
                    moonshine = OfflineMoonshineModelConfig(
                        preprocessor = preprocess.absolutePath,
                        encoder = encoder.absolutePath,
                        uncachedDecoder = uncached.absolutePath,
                        cachedDecoder = cached.absolutePath
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = threads,
                    provider = "cpu",
                    debug = false
                )
            }
            SherpaAsrArch.WHISPER -> {
                val encoder = files.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                    ?: return null
                val decoder = files.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                    ?: return null
                OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = encoder.absolutePath,
                        decoder = decoder.absolutePath,
                        language = "en",
                        task = "transcribe",
                        tailPaddings = 1000
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = threads,
                    provider = "cpu",
                    debug = false
                )
            }
            SherpaAsrArch.PARAKEET_TDT -> {
                val encoder = files.firstOrNull { it.name.contains("encoder") && it.name.endsWith(".onnx") }
                    ?: return null
                val decoder = files.firstOrNull { it.name.contains("decoder") && it.name.endsWith(".onnx") }
                    ?: return null
                val joiner = files.firstOrNull { it.name.contains("joiner") && it.name.endsWith(".onnx") }
                    ?: return null
                OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = encoder.absolutePath,
                        decoder = decoder.absolutePath,
                        joiner = joiner.absolutePath
                    ),
                    tokens = tokensFile.absolutePath,
                    modelType = "nemo_transducer",
                    numThreads = threads,
                    provider = "cpu",
                    debug = false
                )
            }
            SherpaAsrArch.SENSE_VOICE -> {
                val model = files.firstOrNull { it.name.contains("model") && it.name.endsWith(".onnx") }
                    ?: return null
                OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = model.absolutePath,
                        language = "auto",
                        useInverseTextNormalization = true
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = threads,
                    provider = "cpu",
                    debug = false
                )
            }
            null -> null
        }
    }

    private fun decodeAudio(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }
}
