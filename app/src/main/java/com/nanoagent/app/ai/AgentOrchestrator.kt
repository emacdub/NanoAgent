package com.nanoagent.app.ai

import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.StreamingCallback
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.content
import com.nanoagent.app.data.attachments.AttachmentManager
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.AttachmentType
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.MemoryDao
import com.nanoagent.app.data.db.ToolTrace
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.Json
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

sealed interface AgentStreamEvent {
    data class ThoughtChunk(val delta: String) : AgentStreamEvent
    data class TextChunk(val delta: String) : AgentStreamEvent
    data class SentenceReady(val sentence: String) : AgentStreamEvent
    data class ToolStarted(val toolName: String, val argsSummary: String) : AgentStreamEvent
    data class ToolFinished(val trace: ToolTrace) : AgentStreamEvent
    data class Completed(
        val finalText: String,
        val thoughtProcess: String?,
        val toolTraces: List<ToolTrace>
    ) : AgentStreamEvent
    data class Error(val message: String, val recoverable: Boolean = true) : AgentStreamEvent
}

/**
 * Multi-turn on-device agentic orchestrator running on Gemma 4 E4B via Android AICore.
 * Supports streaming thoughts, streaming tokens, sentence chunking for low-latency TTS,
 * multimodal photo/PDF/file inputs, persistent memories, and multi-step tool calling.
 */
class AgentOrchestrator(
    private val modelManager: AiCoreModelManager,
    private val liteRtModelManager: LiteRtModelManager,
    private val toolRegistry: ToolRegistry,
    private val memoryDao: MemoryDao,
    private val attachmentManager: AttachmentManager
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun cancelActiveGeneration() {
        liteRtModelManager.cancelActiveGeneration()
    }

    /**
     * Pre-warms the active on-device LLM (AICore or LiteRT-LM) when entering Voice Mode
     * so weights are hot in NPU/RAM before the user finishes their first sentence.
     */
    suspend fun warmupForVoice(settings: AgentSettings) {
        if (settings.modelTier.runtime == com.nanoagent.app.data.settings.LlmRuntimeBackend.LITERT_LM) {
            runCatching { liteRtModelManager.checkAndPrepare(settings) }
        } else {
            runCatching {
                val model = modelManager.ensureInitialized(settings.modelTier)
                if (model != null) {
                    modelManager.warmup()
                }
            }
        }
    }

    @OptIn(ExperimentalGenAiApi::class)
    fun runTurn(
        historyMessages: List<ChatMessageEntity>,
        userText: String,
        attachments: List<AttachmentRef>,
        settings: AgentSettings,
        voiceMode: Boolean = false,
        sessionId: String = ""
    ): Flow<AgentStreamEvent> = channelFlow {
        if (settings.modelTier.runtime == com.nanoagent.app.data.settings.LlmRuntimeBackend.LITERT_LM) {
            val systemText = buildSystemPromptText(settings, voiceMode)
            liteRtModelManager.runTurn(
                systemPromptText = systemText,
                historyMessages = historyMessages,
                userText = userText,
                attachments = attachments,
                settings = settings,
                toolRegistry = toolRegistry,
                voiceMode = voiceMode,
                sessionId = sessionId
            ).collect { event -> send(event) }
            return@channelFlow
        }

        val model = modelManager.ensureInitialized(settings.modelTier)
        if (model == null) {
            send(
                AgentStreamEvent.Error(
                    message = modelManager.status.value.statusDetail,
                    recoverable = false
                )
            )
            return@channelFlow
        }

        val activeTools = toolRegistry.getEnabledTools(settings)
        val declarations = activeTools.map { it.declaration }
        val useTools = declarations.isNotEmpty() && modelManager.status.value.supportsFunctionCalling

        val systemInstruction = SystemInstruction(buildSystemPromptText(settings, voiceMode))
        val conversationContents = buildConversationHistory(
            historyMessages = historyMessages,
            currentUserText = userText,
            currentAttachments = attachments,
            maxHistoryMessages = if (voiceMode) 6 else 12
        )
        val toolTraces = mutableListOf<ToolTrace>()
        val thoughtBuilder = StringBuilder()
        val finalTextBuilder = StringBuilder()
        val sentenceChunker = SentenceChunker(
            minChunkChars = if (voiceMode) 18 else 24,
            fastFirstClause = voiceMode
        )

        var turnCount = 0
        val maxTurns = settings.maxAgentTurns.coerceIn(1, if (voiceMode) 4 else 12)
        // Skip chain-of-thought reasoning in live voice mode to eliminate 2-6s silent pre-speech delay
        val effectiveThinking = if (voiceMode) false else settings.enableThinking
        val effectiveMaxTokens = if (voiceMode) {
            settings.maxOutputTokens.coerceIn(96, 280)
        } else {
            settings.maxOutputTokens
        }

        try {
            while (turnCount < maxTurns) {
                turnCount++
                val turnTextBuilder = StringBuilder()

                val requestBuilder = GenerateContentRequest.Builder(conversationContents.toList()).apply {
                    this.systemInstruction = systemInstruction
                    this.temperature = settings.temperature
                    this.topK = settings.topK
                    this.maxOutputTokens = effectiveMaxTokens
                    this.enableThinking = effectiveThinking
                    if (useTools) {
                        setTools(declarations)
                    }
                }

                val callback = object : StreamingCallback {
                    override fun onNewText(additionalText: String) {
                        if (additionalText.isEmpty()) return
                        turnTextBuilder.append(additionalText)
                        finalTextBuilder.append(additionalText)
                        trySend(AgentStreamEvent.TextChunk(additionalText))
                        for (sentence in sentenceChunker.append(additionalText)) {
                            trySend(AgentStreamEvent.SentenceReady(sentence))
                        }
                    }

                    override fun onNewThought(additionalThought: String) {
                        if (additionalThought.isEmpty()) return
                        thoughtBuilder.append(additionalThought)
                        trySend(AgentStreamEvent.ThoughtChunk(additionalThought))
                    }
                }

                val response = model.generateContent(requestBuilder.build(), callback)
                val candidate = response.candidates.firstOrNull()
                val functionCalls = candidate?.functionCalls.orEmpty()

                if (functionCalls.isNotEmpty()) {
                    // Model requested tool execution(s)
                    val responseParts = mutableListOf<FunctionResponsePart>()
                    for (call in functionCalls) {
                        val argsSummary = call.arguments.entries.joinToString(", ") { (k, v) ->
                            "$k=${toolRegistry.formatArgValue(v)}"
                        }
                        send(AgentStreamEvent.ToolStarted(call.name, argsSummary))

                        val execution = toolRegistry.execute(
                            toolName = call.name,
                            args = call.arguments,
                            settings = settings
                        )
                        val trace = ToolTrace(
                            name = call.name,
                            argsSummary = argsSummary,
                            resultSummary = execution.summary,
                            isError = execution.isError
                        )
                        toolTraces += trace
                        send(AgentStreamEvent.ToolFinished(trace))

                        responseParts += FunctionResponsePart(
                            id = call.id,
                            name = call.name,
                            response = execution.payload
                        )
                    }

                    // Append model's tool calls + app's tool responses to context and continue loop
                    conversationContents += content(Content.Role.MODEL) {
                        for (call in functionCalls) {
                            addPart(FunctionCallPart(call))
                        }
                    }
                    conversationContents += content(Content.Role.USER) {
                        for (part in responseParts) {
                            addPart(part)
                        }
                    }
                } else {
                    // Non-tool final response: ensure any non-streamed text is captured
                    val candidateText = candidate?.text.orEmpty()
                    if (turnTextBuilder.isEmpty() && candidateText.isNotEmpty()) {
                        finalTextBuilder.append(candidateText)
                        send(AgentStreamEvent.TextChunk(candidateText))
                        for (sentence in sentenceChunker.append(candidateText)) {
                            send(AgentStreamEvent.SentenceReady(sentence))
                        }
                    }
                    if (thoughtBuilder.isEmpty() && response.thoughtProcess.isNotEmpty()) {
                        val fullThought = response.thoughtProcess.joinToString("\n") { it.text }
                        if (fullThought.isNotBlank()) {
                            thoughtBuilder.append(fullThought)
                            send(AgentStreamEvent.ThoughtChunk(fullThought))
                        }
                    }
                    break
                }
            }

            sentenceChunker.flush()?.let { lastSentence ->
                send(AgentStreamEvent.SentenceReady(lastSentence))
            }

            send(
                AgentStreamEvent.Completed(
                    finalText = finalTextBuilder.toString().trim().ifEmpty {
                        if (toolTraces.isNotEmpty()) "Done." else "I couldn't generate a response."
                    },
                    thoughtProcess = thoughtBuilder.toString().trim().takeIf { it.isNotEmpty() },
                    toolTraces = toolTraces
                )
            )
        } catch (e: GenAiException) {
            val friendly = when (e.errorCode) {
                GenAiException.ErrorCode.BUSY ->
                    "AICore is busy or hit a short burst quota. Please wait a moment and try again."
                GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED ->
                    "AICore battery quota reached. You can toggle 'Bypass quota limits' in AICore Settings during testing."
                GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED ->
                    "AICore requires NanoAgent to stay in the foreground during inference."
                GenAiException.ErrorCode.NOT_AVAILABLE ->
                    "Gemma 4 / Gemini Nano is not available yet on this device. Open Settings to check AICore status."
                else -> e.localizedMessage ?: "AICore error (${e.errorCode})"
            }
            send(AgentStreamEvent.Error(friendly))
        } catch (e: Exception) {
            send(AgentStreamEvent.Error(e.localizedMessage ?: "Agent execution failed"))
        }
    }

    private suspend fun buildSystemPromptText(
        settings: AgentSettings,
        voiceMode: Boolean
    ): String {
        val now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy h:mm a z"))
        val maxMemories = if (voiceMode) 6 else 12
        val memories = if (settings.enableMemoryTools) {
            memoryDao.getAllMemories().take(maxMemories)
        } else {
            emptyList()
        }

        val sb = StringBuilder()
        sb.append(settings.systemPrompt.trim())
        sb.append("\nCurrent local time: ").append(now).append('.')
        if (voiceMode) {
            sb.append("\nLive voice mode: answer immediately in 1-2 short, natural spoken sentences without markdown or preamble.")
        }
        if (memories.isNotEmpty()) {
            sb.append("\nKnown user memories:")
            for (memory in memories) {
                sb.append("\n- ").append(memory.key).append(": ").append(memory.fact)
            }
        }
        return sb.toString()
    }

    private suspend fun buildConversationHistory(
        historyMessages: List<ChatMessageEntity>,
        currentUserText: String,
        currentAttachments: List<AttachmentRef>,
        maxHistoryMessages: Int = 12
    ): MutableList<Content> {
        val result = mutableListOf<Content>()
        // Keep recent turns to stay fast on prompt prefill and comfortably within AICore's context window
        val recentHistory = historyMessages.takeLast(maxHistoryMessages)
        for (msg in recentHistory) {
            val role = if (msg.role == "user") Content.Role.USER else Content.Role.MODEL
            val text = buildTextWithAttachmentContext(msg.content, parseAttachments(msg.attachmentsJson))
            if (text.isNotBlank()) {
                result += content(role) {
                    addPart(TextPart(text))
                }
            }
        }

        // Current turn supports multimodal images + rendered PDF pages + extracted text files
        val bitmaps = mutableListOf<android.graphics.Bitmap>()
        for (attachment in currentAttachments) {
            if (bitmaps.size >= 4) break
            bitmaps += attachmentManager.loadBitmapsForAttachment(attachment)
        }

        val currentPromptText = buildTextWithAttachmentContext(
            userText = currentUserText.ifBlank {
                if (bitmaps.isNotEmpty()) "Please inspect the attached image(s) and help me with them."
                else "Please inspect the attached file(s)."
            },
            attachments = currentAttachments
        )

        result += content(Content.Role.USER) {
            for (bitmap in bitmaps.take(4)) {
                addPart(ImagePart(bitmap))
            }
            addPart(TextPart(currentPromptText))
        }
        return result
    }

    private fun buildTextWithAttachmentContext(
        userText: String,
        attachments: List<AttachmentRef>
    ): String {
        if (attachments.isEmpty()) return userText
        val sb = StringBuilder(userText)
        for (att in attachments) {
            when (att.type) {
                AttachmentType.TEXT_FILE -> {
                    val snippet = att.extractedText?.take(3500).orEmpty()
                    sb.append("\n\n[Attached file: ${att.displayName}]\n")
                    sb.append(snippet.ifBlank { "(empty file)" })
                }
                AttachmentType.PDF -> {
                    sb.append("\n\n[Attached PDF: ${att.displayName} (${att.renderedPagePaths.size} page image(s) attached)]")
                }
                AttachmentType.IMAGE -> {
                    sb.append("\n\n[Attached image: ${att.displayName}]")
                }
                AttachmentType.OTHER_FILE -> {
                    sb.append("\n\n[Attached file: ${att.displayName}, type=${att.mimeType}, size=${att.sizeBytes} bytes]")
                }
            }
        }
        return sb.toString().trim()
    }

    private fun parseAttachments(jsonStr: String): List<AttachmentRef> {
        return runCatching { json.decodeFromString<List<AttachmentRef>>(jsonStr) }
            .getOrDefault(emptyList())
    }
}
