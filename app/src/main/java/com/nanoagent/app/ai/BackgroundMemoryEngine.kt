package com.nanoagent.app.ai

import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.content
import com.nanoagent.app.data.db.ChatDao
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.SessionType
import com.nanoagent.app.data.memory.PersistentMemoryStore
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.LlmRuntimeBackend
import com.nanoagent.app.data.settings.SettingsRepository
import com.nanoagent.app.tools.ToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class BackgroundMemoryStatus(
    val isSyncing: Boolean = false,
    val modelLabel: String = "Gemma 4 E2B",
    val statusText: String = "Watching Main Control Agent",
    val lastSyncAt: Long? = null,
    val totalCompactedMessages: Int = 0
)

/**
 * Background persistent memory & context compaction daemon for the Main Control Agent.
 * Designed specifically for small on-device context windows (4K-8K tokens):
 * - Periodically distills durable user facts/preferences/goals from older turns into MEMORY.md.
 * - Compacts older Main Chat turns beyond the recent sliding window into CONTEXT_DIGEST.md.
 * - Runs on a lightweight selectable background model (default: Gemma 4 E2B Fast) with
 *   graceful extractive fallback if AICore is busy or offline.
 */
class BackgroundMemoryEngine(
    private val chatDao: ChatDao,
    private val memoryStore: PersistentMemoryStore,
    private val settingsRepository: SettingsRepository,
    private val aiCoreModelManager: AiCoreModelManager,
    private val liteRtModelManager: LiteRtModelManager,
    private val toolRegistry: ToolRegistry
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val syncMutex = Mutex()
    private var scheduledJob: Job? = null

    private val _status = MutableStateFlow(BackgroundMemoryStatus())
    val status: StateFlow<BackgroundMemoryStatus> = _status.asStateFlow()

    /**
     * Schedules an automatic background compaction shortly after a Main Control Agent turn
     * completes, giving foreground generation/voice priority before compacting.
     */
    fun notifyMainAgentTurnCompleted() {
        scheduledJob?.cancel()
        scheduledJob = scope.launch {
            val settings = settingsRepository.getCurrent()
            _status.update { it.copy(modelLabel = settings.backgroundMemoryModelTier.shortName) }
            if (!settings.enableAutoBackgroundMemory) return@launch
            // Yield to foreground UX/voice before starting background model distillation
            delay(2800L)
            runCompaction(force = false)
        }
    }

    /**
     * Triggers an immediate manual memory distillation & context compaction pass.
     */
    fun triggerManualSync() {
        scheduledJob?.cancel()
        scheduledJob = scope.launch {
            runCompaction(force = true)
        }
    }

    @OptIn(ExperimentalGenAiApi::class)
    suspend fun runCompaction(force: Boolean) = syncMutex.withLock {
        val settings = settingsRepository.getCurrent()
        val bgTier = settings.backgroundMemoryModelTier
        _status.update { it.copy(modelLabel = bgTier.shortName) }

        val lastCursor = memoryStore.getLastCompactedMessageId()
        val uncompacted = chatDao.getMessagesAfter(SessionType.MAIN_CONTROL_SESSION_ID, lastCursor)

        // Keep the newest 4 messages raw in the active sliding window unless user forced full sync
        val keepRawCount = if (force) 2 else 4
        val minBatchToCompact = if (force) 2 else 6
        if (uncompacted.size < minBatchToCompact) {
            if (force) {
                _status.update {
                    it.copy(
                        isSyncing = false,
                        statusText = "Memory is up to date (${uncompacted.size} recent msg(s) in active window)"
                    )
                }
            }
            return@withLock
        }

        val sliceToCompact = uncompacted.dropLast(keepRawCount.coerceAtMost(uncompacted.size - 1))
        if (sliceToCompact.isEmpty()) return@withLock

        _status.update {
            it.copy(
                isSyncing = true,
                statusText = "Compacting ${sliceToCompact.size} messages with ${bgTier.shortName}..."
            )
        }

        val transcriptBlock = buildString {
            for (msg in sliceToCompact) {
                val speaker = if (msg.role == "user") "User" else "Agent"
                append(speaker).append(": ")
                append(msg.content.replace("\n", " ").take(450))
                append('\n')
            }
        }

        val existingDigest = memoryStore.getDigestSnapshot()
        val existingMemory = memoryStore.getMemorySnapshot()

        val systemPrompt = """
            You are a silent background memory & context compaction model for an on-device Android AI agent with a small context window.
            Your job is to compress older chat messages into two ultra-concise sections:
            1) [DIGEST]: A tight 3-6 bullet rolling summary of prior conversation state, unresolved tasks, and context (max 1200 chars).
            2) [MEMORY_UPDATES]: Zero to 3 durable, long-term facts, user preferences, active projects, or standing instructions NOT already in MEMORY.md (one per line starting with "- ", or "NONE" if nothing new is worth remembering permanently).
            Output ONLY the [DIGEST] and [MEMORY_UPDATES] blocks. No extra chatter.
        """.trimIndent()

        val userPrompt = buildString {
            if (existingDigest.isNotBlank()) {
                append("Existing context digest:\n").append(existingDigest.take(900)).append("\n\n")
            }
            append("Current MEMORY.md (avoid duplicates):\n").append(existingMemory.take(1200)).append("\n\n")
            append("New messages to compact:\n").append(transcriptBlock.take(2600))
        }

        val rawModelOutput = runCatching {
            runBackgroundModelInference(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                settings = settings
            )
        }.getOrNull()

        val parsed = if (!rawModelOutput.isNullOrBlank()) {
            parseCompactionOutput(rawModelOutput)
        } else {
            // Deterministic extractive fallback when AICore is busy or background model isn't downloaded
            buildExtractiveFallback(existingDigest, sliceToCompact)
        }

        val upToId = sliceToCompact.last().id
        if (parsed.digest.isNotBlank()) {
            memoryStore.saveContextDigest(parsed.digest, upToId)
        }
        var addedFacts = 0
        for (fact in parsed.memoryBullets) {
            memoryStore.appendToMemory("facts", fact)
            addedFacts++
        }

        _status.update { prev ->
            prev.copy(
                isSyncing = false,
                lastSyncAt = System.currentTimeMillis(),
                totalCompactedMessages = prev.totalCompactedMessages + sliceToCompact.size,
                statusText = if (addedFacts > 0) {
                    "Synced: compacted ${sliceToCompact.size} msgs, +$addedFacts memory fact(s)"
                } else {
                    "Synced: compacted ${sliceToCompact.size} msgs into rolling context"
                }
            )
        }
    }

    @OptIn(ExperimentalGenAiApi::class)
    private suspend fun runBackgroundModelInference(
        systemPrompt: String,
        userPrompt: String,
        settings: AgentSettings
    ): String? {
        val bgTier = settings.backgroundMemoryModelTier
        if (bgTier.runtime == LlmRuntimeBackend.LITERT_LM) {
            val bgSettings = settings.copy(
                modelTier = bgTier,
                enableThinking = false,
                temperature = 0.2f,
                maxOutputTokens = 360,
                enableDeviceTools = false,
                enableNotesTools = false,
                enableMemoryTools = false,
                enableWebSearchTools = false
            )
            // Only use LiteRT background model if already downloaded locally
            if (liteRtModelManager.resolveModelPath(bgSettings) != null) {
                val sb = StringBuilder()
                liteRtModelManager.runTurn(
                    systemPromptText = systemPrompt,
                    historyMessages = emptyList(),
                    userText = userPrompt,
                    attachments = emptyList(),
                    settings = bgSettings,
                    toolRegistry = toolRegistry,
                    voiceMode = true,
                    sessionId = "" // Stateless background compaction pass
                ).collect { event ->
                    if (event is AgentStreamEvent.TextChunk) {
                        sb.append(event.delta)
                    }
                }
                return sb.toString().trim().takeIf { it.isNotBlank() }
            }
        }

        // Default / fallback: use AICore fast tier (or active AICore model) without thinking/tools
        val aiCoreTier = if (bgTier.runtime == LlmRuntimeBackend.AICORE) {
            bgTier
        } else {
            settings.modelTier.takeIf { it.runtime == LlmRuntimeBackend.AICORE }
                ?: com.nanoagent.app.data.settings.ModelTierPreference.GEMMA4_E2B_PREVIEW
        }
        val model = aiCoreModelManager.ensureInitialized(aiCoreTier, allowFallback = true) ?: return null
        val req = GenerateContentRequest.Builder(
            listOf(
                content(Content.Role.USER) {
                    addPart(TextPart(userPrompt))
                }
            )
        ).apply {
            this.systemInstruction = SystemInstruction(systemPrompt)
            this.temperature = 0.2f
            this.topK = 24
            this.maxOutputTokens = 360
            this.enableThinking = false
        }.build()

        val resp = model.generateContent(req)
        return resp.candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotBlank() }
    }

    fun close() {
        scheduledJob?.cancel()
    }

    internal data class CompactionParseResult(
        val digest: String,
        val memoryBullets: List<String>
    )

    companion object {
        internal fun parseCompactionOutput(raw: String): CompactionParseResult {
            val digestIdx = raw.indexOf("[DIGEST]", ignoreCase = true)
            val memIdx = raw.indexOf("[MEMORY_UPDATES]", ignoreCase = true)

            val digestRaw = when {
                digestIdx >= 0 && memIdx > digestIdx -> raw.substring(digestIdx + 8, memIdx)
                digestIdx >= 0 -> raw.substring(digestIdx + 8)
                memIdx > 0 -> raw.substring(0, memIdx)
                else -> raw
            }.trim()

            val memRaw = if (memIdx >= 0) {
                raw.substring(memIdx + 16).trim()
            } else {
                ""
            }

            val bullets = memRaw.lines()
                .map { it.trim().removePrefix("-").removePrefix("*").trim() }
                .filter { line ->
                    line.length >= 6 &&
                        !line.equals("NONE", ignoreCase = true) &&
                        !line.startsWith("No new", ignoreCase = true)
                }
                .take(4)

            return CompactionParseResult(
                digest = PersistentMemoryStore.trimToBudget(digestRaw, PersistentMemoryStore.MAX_DIGEST_CHARS),
                memoryBullets = bullets
            )
        }

        internal fun buildExtractiveFallback(
            existingDigest: String,
            messages: List<ChatMessageEntity>
        ): CompactionParseResult {
            val newLines = messages.map { msg ->
                val who = if (msg.role == "user") "User" else "Agent"
                "- $who: ${msg.content.replace("\n", " ").trim().take(140)}"
            }
            val merged = buildString {
                if (existingDigest.isNotBlank()) {
                    append(existingDigest.takeLast(700)).append('\n')
                }
                append(newLines.joinToString("\n"))
            }.trim()
            return CompactionParseResult(
                digest = PersistentMemoryStore.trimToBudget(merged, PersistentMemoryStore.MAX_DIGEST_CHARS),
                memoryBullets = emptyList()
            )
        }
    }
}
