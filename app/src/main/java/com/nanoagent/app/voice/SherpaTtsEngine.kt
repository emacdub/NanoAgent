package com.nanoagent.app.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.nanoagent.app.data.models.DownloadableModelSpec
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.models.SherpaTtsArch
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class SynthesizedPcm(
    val samples: FloatArray,
    val sampleRate: Int
)

/**
 * Advanced on-device neural TTS engine powered by Sherpa-ONNX v2.0.4.
 * Supports Kokoro v0.19/v1.0 (multiple US/UK/multilingual studio voices), KittenTTS Nano (8 voices),
 * and Piper VITS (Lessac, Ryan, Amy, Alba) with chunked AudioTrack streaming, pipelined sentence
 * pre-synthesis, word progress highlighting, and immediate native abort on barge-in interruption.
 */
class SherpaTtsEngine(
    private val downloadManager: ModelDownloadManager
) : TtsEngine {

    private val ttsMutex = Mutex()
    private var cachedTts: OfflineTts? = null
    private var cachedModelId: String? = null

    private val stopFlag = AtomicBoolean(false)
    @Volatile
    private var activeTrack: AudioTrack? = null

    private fun resolveSpec(settings: AgentSettings): DownloadableModelSpec? {
        val catalogId = settings.ttsEngine.sherpaCatalogId ?: return null
        return OnDeviceModelCatalog.findById(catalogId)
    }

    /**
     * Pre-loads the selected Sherpa-ONNX TTS model into memory when entering Voice Mode.
     */
    suspend fun warmup(settings: AgentSettings) = withContext(Dispatchers.IO) {
        val spec = resolveSpec(settings) ?: return@withContext
        if (downloadManager.isInstalled(spec)) {
            runCatching { getOrLoadTts(spec) }
        }
    }

    /**
     * Pre-synthesizes a queued sentence to float PCM in the background while the previous
     * sentence is playing, eliminating inter-sentence synthesis gaps.
     */
    suspend fun synthesizeToPcm(text: String, settings: AgentSettings): SynthesizedPcm? = withContext(Dispatchers.Default) {
        val spec = resolveSpec(settings) ?: return@withContext null
        if (!downloadManager.isInstalled(spec)) return@withContext null
        val tts = getOrLoadTts(spec) ?: return@withContext null
        val numSpeakers = tts.numSpeakers().coerceAtLeast(1)
        val speakerId = resolveSpeakerId(settings.preferredTtsVoiceName, spec, numSpeakers)
        val speed = settings.ttsSpeechRate.coerceIn(0.6f, 1.6f)
        val sampleRate = tts.sampleRate().coerceAtLeast(16000)

        val chunks = mutableListOf<FloatArray>()
        var totalLen = 0
        runCatching {
            tts.generateWithCallback(text, speakerId, speed) { samples ->
                if (stopFlag.get() || !isActive) return@generateWithCallback 0
                if (samples.isNotEmpty()) {
                    val copy = samples.copyOf()
                    chunks += copy
                    totalLen += copy.size
                }
                if (stopFlag.get() || !isActive) 0 else 1
            }
        }
        if (totalLen <= 0 || stopFlag.get()) return@withContext null
        val merged = FloatArray(totalLen)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(merged, offset)
            offset += chunk.size
        }
        SynthesizedPcm(merged, sampleRate)
    }

    /**
     * Plays a pre-synthesized PCM buffer immediately with zero ONNX inference latency.
     */
    fun playPcm(pcm: SynthesizedPcm, text: String): Flow<TtsEvent> = channelFlow {
        stopFlag.set(false)
        withContext(Dispatchers.IO) {
            val sampleRate = pcm.sampleRate.coerceAtLeast(16000)
            val track = buildAudioTrack(sampleRate)
            activeTrack = track
            val wordRanges = computeWordRanges(text)
            val totalSamples = pcm.samples.size.toLong()
            var highlightJob: Job? = null

            try {
                track.play()
                trySend(TtsEvent.Started)

                if (totalSamples > 0 && wordRanges.isNotEmpty()) {
                    highlightJob = launch {
                        var lastWordIdx = -1
                        while (isActive && !stopFlag.get()) {
                            val head = track.playbackHeadPosition.toLong().coerceAtLeast(0L)
                            val fraction = (head.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)
                            val wordIdx = ((wordRanges.size - 1) * fraction).toInt().coerceIn(0, wordRanges.lastIndex)
                            if (wordIdx != lastWordIdx) {
                                lastWordIdx = wordIdx
                                val r = wordRanges[wordIdx]
                                trySend(TtsEvent.WordRange(r.first, r.last + 1))
                            }
                            if (head >= totalSamples - (sampleRate / 25)) break
                            delay(30L)
                        }
                    }
                }

                // Write in 4096-sample slices so barge-in stops immediately without blocking
                var pos = 0
                val slice = 4096
                while (pos < pcm.samples.size && isActive && !stopFlag.get()) {
                    val count = (pcm.samples.size - pos).coerceAtMost(slice)
                    val written = track.write(pcm.samples, pos, count, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    pos += written
                }

                if (stopFlag.get() || !isActive) {
                    send(TtsEvent.Stopped)
                    return@withContext
                }

                val waitDeadline = System.currentTimeMillis() + 6000L
                while (!stopFlag.get() && isActive && System.currentTimeMillis() < waitDeadline) {
                    val head = track.playbackHeadPosition.toLong()
                    if (head >= totalSamples - (sampleRate / 30)) break
                    delay(15L)
                }

                if (stopFlag.get()) send(TtsEvent.Stopped) else send(TtsEvent.Done)
            } catch (_: CancellationException) {
                send(TtsEvent.Stopped)
            } catch (e: Exception) {
                send(TtsEvent.Error(e.localizedMessage ?: "Sherpa TTS playback failed"))
            } finally {
                highlightJob?.cancel()
                releaseAudioTrack(track)
            }
        }
    }

    override suspend fun checkCapabilities(settings: AgentSettings): TtsCapabilities {
        val spec = resolveSpec(settings) ?: return TtsCapabilities(
            engineName = "Sherpa-ONNX Neural TTS",
            isAvailable = false,
            voices = emptyList(),
            detail = "No Sherpa-ONNX TTS model selected"
        )
        val installed = downloadManager.isInstalled(spec)
        return TtsCapabilities(
            engineName = spec.displayName,
            isAvailable = installed,
            voices = spec.voices,
            detail = if (installed) {
                "Installed on-device (${spec.voices.size} voice(s) ready)"
            } else {
                "Not downloaded (~${spec.approxSizeMb} MB) — download in Settings"
            }
        )
    }

    override fun speak(text: String, settings: AgentSettings): Flow<TtsEvent> = channelFlow {
        val spec = resolveSpec(settings)
        if (spec == null || !downloadManager.isInstalled(spec)) {
            send(TtsEvent.Error("${spec?.displayName ?: "Sherpa TTS model"} is not downloaded yet."))
            return@channelFlow
        }

        val tts = getOrLoadTts(spec)
        if (tts == null) {
            send(TtsEvent.Error("Failed to load ${spec.displayName}"))
            return@channelFlow
        }

        stopFlag.set(false)
        val numSpeakers = tts.numSpeakers().coerceAtLeast(1)
        val speakerId = resolveSpeakerId(settings.preferredTtsVoiceName, spec, numSpeakers)
        val speed = settings.ttsSpeechRate.coerceIn(0.6f, 1.6f)
        val sampleRate = tts.sampleRate().coerceAtLeast(16000)

        withContext(Dispatchers.IO) {
            val track = buildAudioTrack(sampleRate)
            activeTrack = track
            val wordRanges = computeWordRanges(text)
            val totalSamplesWritten = AtomicLong(0L)
            val synthesisDone = AtomicBoolean(false)
            var startedEmitted = false
            var highlightJob: Job? = null

            try {
                track.play()

                tts.generateWithCallback(text, speakerId, speed) { samples ->
                    if (stopFlag.get() || !isActive) {
                        return@generateWithCallback 0 // Immediately abort native ONNX synthesis
                    }
                    if (!startedEmitted) {
                        startedEmitted = true
                        trySend(TtsEvent.Started)
                        if (wordRanges.isNotEmpty()) {
                            highlightJob = launch {
                                var lastWordIdx = -1
                                while (isActive && !stopFlag.get()) {
                                    val total = totalSamplesWritten.get().coerceAtLeast(1L)
                                    val head = track.playbackHeadPosition.toLong().coerceAtLeast(0L)
                                    val fraction = (head.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    val wordIdx = ((wordRanges.size - 1) * fraction).toInt().coerceIn(0, wordRanges.lastIndex)
                                    if (wordIdx != lastWordIdx) {
                                        lastWordIdx = wordIdx
                                        val r = wordRanges[wordIdx]
                                        trySend(TtsEvent.WordRange(r.first, r.last + 1))
                                    }
                                    if (synthesisDone.get() && head >= total - (sampleRate / 25)) break
                                    delay(35L)
                                }
                            }
                        }
                    }
                    if (samples.isNotEmpty()) {
                        val written = track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                        if (written > 0) totalSamplesWritten.addAndGet(written.toLong())
                    }
                    if (stopFlag.get() || !isActive) 0 else 1
                }
                synthesisDone.set(true)

                if (stopFlag.get() || !isActive) {
                    send(TtsEvent.Stopped)
                    return@withContext
                }

                // Wait for remaining audio frames to finish playing out
                val finalSamples = totalSamplesWritten.get()
                val waitDeadline = System.currentTimeMillis() + 6000L
                while (!stopFlag.get() && isActive && System.currentTimeMillis() < waitDeadline) {
                    val head = track.playbackHeadPosition.toLong()
                    if (head >= finalSamples - (sampleRate / 30)) break
                    delay(15L)
                }

                if (stopFlag.get()) {
                    send(TtsEvent.Stopped)
                } else {
                    send(TtsEvent.Done)
                }
            } catch (_: CancellationException) {
                send(TtsEvent.Stopped)
            } catch (e: Exception) {
                send(TtsEvent.Error(e.localizedMessage ?: "Sherpa TTS playback failed"))
            } finally {
                highlightJob?.cancel()
                releaseAudioTrack(track)
            }
        }
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack {
        val minBufBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(sampleRate / 4 * 4)

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBufBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun releaseAudioTrack(track: AudioTrack) {
        runCatching {
            track.pause()
            track.flush()
            track.stop()
            track.release()
        }
        if (activeTrack === track) activeTrack = null
    }

    override suspend fun stop() {
        stopNow()
    }

    override fun close() {
        stopNow()
        runCatching { cachedTts?.release() }
        cachedTts = null
        cachedModelId = null
    }

    private fun stopNow() {
        stopFlag.set(true)
        activeTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
        }
    }

    private suspend fun getOrLoadTts(spec: DownloadableModelSpec): OfflineTts? = ttsMutex.withLock {
        if (cachedTts != null && cachedModelId == spec.id) {
            return cachedTts
        }
        runCatching { cachedTts?.release() }
        cachedTts = null
        cachedModelId = null

        val root = downloadManager.getExtractedModelRoot(spec)
        val modelConfig = buildTtsModelConfig(spec, root) ?: return null
        val config = OfflineTtsConfig(
            model = modelConfig,
            maxNumSentences = 1
        )
        val created = runCatching {
            OfflineTts(assetManager = null, config = config)
        }.getOrNull() ?: return null

        cachedTts = created
        cachedModelId = spec.id
        created
    }

    private fun buildTtsModelConfig(
        spec: DownloadableModelSpec,
        root: File
    ): OfflineTtsModelConfig? {
        val files = root.walkTopDown().toList()
        val onnxModel = files.firstOrNull { it.isFile && it.name.endsWith(".onnx") } ?: return null
        val tokens = files.firstOrNull { it.isFile && it.name.endsWith("tokens.txt") } ?: return null
        val dataDir = files.firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }?.absolutePath ?: ""
        val voicesBin = files.firstOrNull { it.isFile && it.name == "voices.bin" }?.absolutePath ?: ""
        val lexiconFiles = files.filter { it.isFile && it.name.startsWith("lexicon") && it.name.endsWith(".txt") }
            .joinToString(",") { it.absolutePath }
        val dictDir = files.firstOrNull { it.isDirectory && it.name == "dict" }?.absolutePath ?: ""
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        return when (spec.ttsArch) {
            SherpaTtsArch.KOKORO -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = onnxModel.absolutePath,
                    voices = voicesBin,
                    tokens = tokens.absolutePath,
                    dataDir = dataDir,
                    lexicon = lexiconFiles,
                    dictDir = dictDir
                ),
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
            SherpaTtsArch.KITTEN -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = onnxModel.absolutePath,
                    voices = voicesBin,
                    tokens = tokens.absolutePath,
                    dataDir = dataDir
                ),
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
            SherpaTtsArch.VITS_PIPER -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = onnxModel.absolutePath,
                    tokens = tokens.absolutePath,
                    dataDir = dataDir,
                    lexicon = lexiconFiles,
                    dictDir = dictDir
                ),
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
            null -> null
        }
    }

    private fun resolveSpeakerId(
        preferredVoiceId: String,
        spec: DownloadableModelSpec,
        numSpeakers: Int
    ): Int {
        val direct = preferredVoiceId.toIntOrNull()
        if (direct != null && direct in 0 until numSpeakers) return direct
        val defaultFromSpec = spec.voices.firstOrNull()?.id?.toIntOrNull() ?: 0
        return defaultFromSpec.coerceIn(0, numSpeakers - 1)
    }

    private fun computeWordRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var idx = 0
        while (idx < text.length) {
            while (idx < text.length && text[idx].isWhitespace()) idx++
            if (idx >= text.length) break
            val start = idx
            while (idx < text.length && !text[idx].isWhitespace()) idx++
            ranges += start until idx
        }
        return ranges
    }
}
