package com.nanoagent.app.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.AttachmentType
import com.nanoagent.app.data.db.ChatMessageEntity
import com.nanoagent.app.data.db.ToolTrace
import com.nanoagent.app.data.models.ModelDownloadManager
import com.nanoagent.app.data.models.OnDeviceModelCatalog
import com.nanoagent.app.data.settings.AgentSettings
import com.nanoagent.app.data.settings.LiteRtHardwareBackend
import com.nanoagent.app.data.settings.ModelTierPreference
import com.nanoagent.app.tools.AgentTool
import com.nanoagent.app.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.Executors

/**
 * Manages standalone on-device LiteRT-LM models (.litertlm files such as Gemma 4 E4B,
 * Gemma 4 E2B, Qwen 3 0.6B, or user-imported models) on a dedicated single-thread executor.
 */
class LiteRtModelManager(
    private val context: Context,
    private val downloadManager: ModelDownloadManager
) {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LiteRtLm-Engine").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private var engine: Engine? = null
    private var loadedModelPath: String? = null
    private var loadedBackend: LiteRtHardwareBackend? = null
    @Volatile
    private var activeConversation: Conversation? = null

    private val _status = MutableStateFlow(AiCoreStatus())
    val status: StateFlow<AiCoreStatus> = _status.asStateFlow()

    fun resolveModelPath(settings: AgentSettings): String? {
        return when (settings.modelTier) {
            ModelTierPreference.LITERT_CUSTOM -> {
                settings.customLiteRtModelPath.takeIf { it.isNotBlank() && File(it).exists() }
            }
            else -> {
                val catalogId = settings.modelTier.catalogModelId ?: return null
                val spec = OnDeviceModelCatalog.findById(catalogId) ?: return null
                val file = downloadManager.getSingleFilePath(spec)
                if (file.exists() && file.length() > 100_000L) file.absolutePath else null
            }
        }
    }

    suspend fun checkAndPrepare(settings: AgentSettings): Boolean = withContext(dispatcher) {
        mutex.withLock {
            val tier = settings.modelTier
            val path = resolveModelPath(settings)
            if (path == null) {
                val downloadable = tier.catalogModelId != null
                _status.update {
                    AiCoreStatus(
                        availability = if (downloadable) ModelAvailability.DOWNLOADABLE else ModelAvailability.UNAVAILABLE,
                        requestedTier = tier,
                        activeTier = tier,
                        baseModelName = tier.shortName,
                        supportsFunctionCalling = true,
                        tokenLimit = 8192,
                        statusDetail = if (downloadable) {
                            "${tier.label} is not downloaded yet. Tap Download to fetch on-device."
                        } else {
                            "Import a .litertlm file from Settings -> Models to use Custom LiteRT-LM."
                        }
                    )
                }
                return@withLock false
            }

            if (engine != null && loadedModelPath == path && loadedBackend == settings.liteRtBackend) {
                _status.update {
                    it.copy(
                        availability = ModelAvailability.AVAILABLE,
                        requestedTier = tier,
                        activeTier = tier,
                        baseModelName = "${tier.shortName} (${settings.liteRtBackend.name})",
                        supportsFunctionCalling = true,
                        statusDetail = "Loaded locally via LiteRT-LM (${settings.liteRtBackend.name})"
                    )
                }
                return@withLock true
            }

            releaseEngineLocked()
            _status.update {
                AiCoreStatus(
                    availability = ModelAvailability.CHECKING,
                    requestedTier = tier,
                    activeTier = tier,
                    baseModelName = tier.shortName,
                    statusDetail = "Loading ${tier.shortName} into LiteRT-LM (${settings.liteRtBackend.name})..."
                )
            }

            // Try preferred hardware backend; fall back from GPU to CPU automatically if needed
            val backendsToTry = if (settings.liteRtBackend == LiteRtHardwareBackend.GPU) {
                listOf(LiteRtHardwareBackend.GPU, LiteRtHardwareBackend.CPU)
            } else {
                listOf(LiteRtHardwareBackend.CPU)
            }

            var lastErr: Throwable? = null
            for (hw in backendsToTry) {
                val backendObj = if (hw == LiteRtHardwareBackend.GPU) Backend.GPU() else Backend.CPU()
                val visionBackend = if (hw == LiteRtHardwareBackend.GPU) Backend.GPU() else Backend.CPU()
                val candidateEngine = Engine(
                    EngineConfig(
                        modelPath = path,
                        backend = backendObj,
                        visionBackend = visionBackend,
                        cacheDir = context.cacheDir.path
                    )
                )
                try {
                    candidateEngine.initialize()
                    engine = candidateEngine
                    loadedModelPath = path
                    loadedBackend = hw
                    _status.update {
                        AiCoreStatus(
                            availability = ModelAvailability.AVAILABLE,
                            requestedTier = tier,
                            activeTier = tier,
                            baseModelName = "${tier.shortName} (${hw.name})",
                            supportsFunctionCalling = true,
                            tokenLimit = 8192,
                            usedFallback = hw != settings.liteRtBackend,
                            statusDetail = "Ready locally via LiteRT-LM (${hw.name})"
                        )
                    }
                    return@withLock true
                } catch (e: Throwable) {
                    lastErr = e
                    // Do NOT close candidateEngine if initialize() threw per LiteRT-LM lifecycle mandate
                }
            }

            _status.update {
                AiCoreStatus(
                    availability = ModelAvailability.UNAVAILABLE,
                    requestedTier = tier,
                    activeTier = tier,
                    baseModelName = tier.shortName,
                    statusDetail = "Failed to load LiteRT-LM model: ${lastErr?.localizedMessage ?: "unknown error"}"
                )
            }
            false
        }
    }

    fun runTurn(
        systemPromptText: String,
        historyMessages: List<ChatMessageEntity>,
        userText: String,
        attachments: List<AttachmentRef>,
        settings: AgentSettings,
        toolRegistry: ToolRegistry
    ): Flow<AgentStreamEvent> = channelFlow {
        val ready = checkAndPrepare(settings)
        if (!ready) {
            send(AgentStreamEvent.Error(_status.value.statusDetail, recoverable = false))
            return@channelFlow
        }

        withContext(dispatcher) {
            mutex.withLock {
                val currentEngine = engine ?: run {
                    send(AgentStreamEvent.Error("LiteRT-LM engine not initialized", recoverable = false))
                    return@withLock
                }

                val enabledTools = toolRegistry.getEnabledTools(settings)
                val toolTraces = mutableListOf<ToolTrace>()
                val thoughtBuilder = StringBuilder()
                val finalTextBuilder = StringBuilder()
                val sentenceChunker = SentenceChunker()

                val wrappedTools = enabledTools.map { agentTool ->
                    tool(
                        BridgedOpenApiTool(
                            agentTool = agentTool,
                            toolRegistry = toolRegistry,
                            settings = settings,
                            json = json,
                            onStarted = { name, argsSummary ->
                                trySend(AgentStreamEvent.ToolStarted(name, argsSummary))
                            },
                            onFinished = { trace ->
                                toolTraces += trace
                                trySend(AgentStreamEvent.ToolFinished(trace))
                            }
                        )
                    )
                }

                val initialMessages = historyMessages.takeLast(10).mapNotNull { msg ->
                    val text = msg.content.trim()
                    if (text.isEmpty()) null
                    else if (msg.role == "user") Message.user(text) else Message.model(text)
                }

                val conversationConfig = ConversationConfig(
                    systemInstruction = Contents.of(systemPromptText),
                    initialMessages = initialMessages,
                    tools = wrappedTools,
                    samplerConfig = SamplerConfig(
                        topK = settings.topK.coerceIn(1, 100),
                        topP = 0.95,
                        temperature = settings.temperature.toDouble().coerceIn(0.0, 1.5)
                    ),
                    thinkingConfig = ThinkingConfig(
                        enableThinking = settings.enableThinking,
                        thinkingTokenBudget = if (settings.enableThinking) 512 else 0
                    ),
                    maxOutputToken = settings.maxOutputTokens.coerceIn(128, 4096)
                )

                val conversation = currentEngine.createConversation(conversationConfig)
                activeConversation = conversation
                try {
                    val contentParts = mutableListOf<Content>()
                    for (att in attachments) {
                        when (att.type) {
                            AttachmentType.IMAGE -> {
                                if (File(att.localPath).exists()) {
                                    contentParts += Content.ImageFile(att.localPath)
                                }
                            }
                            AttachmentType.PDF -> {
                                att.renderedPagePaths.take(2).forEach { pagePath ->
                                    if (File(pagePath).exists()) {
                                        contentParts += Content.ImageFile(pagePath)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }

                    val textWithFiles = buildString {
                        append(userText.ifBlank { "Please inspect the attached item(s) and help me." })
                        for (att in attachments) {
                            if (att.type == AttachmentType.TEXT_FILE && !att.extractedText.isNullOrBlank()) {
                                append("\n\n[Attached file: ${att.displayName}]\n")
                                append(att.extractedText.take(3500))
                            }
                        }
                    }
                    contentParts += Content.Text(textWithFiles)

                    conversation.sendMessageStream(Contents.of(contentParts)).collect { chunk ->
                        val thoughtDelta = chunk.channels["thought"].orEmpty()
                        if (thoughtDelta.isNotEmpty()) {
                            thoughtBuilder.append(thoughtDelta)
                            trySend(AgentStreamEvent.ThoughtChunk(thoughtDelta))
                        }

                        val textDelta = chunk.toString()
                        if (textDelta.isNotEmpty()) {
                            finalTextBuilder.append(textDelta)
                            trySend(AgentStreamEvent.TextChunk(textDelta))
                            for (sentence in sentenceChunker.append(textDelta)) {
                                trySend(AgentStreamEvent.SentenceReady(sentence))
                            }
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
                } catch (e: CancellationException) {
                    runCatching { conversation.cancelProcess() }
                    throw e
                } catch (e: Exception) {
                    send(AgentStreamEvent.Error(e.localizedMessage ?: "LiteRT-LM generation failed"))
                } finally {
                    activeConversation = null
                    runCatching { conversation.close() }
                }
            }
        }
    }

    fun cancelActiveGeneration() {
        runCatching { activeConversation?.cancelProcess() }
    }

    fun close() {
        executor.execute {
            runCatching { activeConversation?.cancelProcess() }
            runCatching { activeConversation?.close() }
            activeConversation = null
            releaseEngineLocked()
        }
        executor.shutdown()
    }

    private fun releaseEngineLocked() {
        val current = engine ?: return
        engine = null
        loadedModelPath = null
        loadedBackend = null
        runCatching { current.close() }
    }

    private class BridgedOpenApiTool(
        private val agentTool: AgentTool,
        private val toolRegistry: ToolRegistry,
        private val settings: AgentSettings,
        private val json: Json,
        private val onStarted: (String, String) -> Unit,
        private val onFinished: (ToolTrace) -> Unit
    ) : OpenApiTool {

        override fun getToolDescriptionJsonString(): String {
            val decl = agentTool.declaration
            val obj = buildJsonObject {
                put("name", decl.name)
                put("description", decl.description)
                decl.parameters?.let { params ->
                    put("parameters", schemaToJson(params))
                }
            }
            return obj.toString()
        }

        override fun execute(paramsJsonString: String): String {
            val parsedObj = runCatching {
                json.parseToJsonElement(paramsJsonString) as? JsonObject
            }.getOrNull() ?: JsonObject(emptyMap())

            val argMap = mutableMapOf<String, FunctionArgValue>()
            for ((k, v) in parsedObj) {
                jsonToFunctionArg(v)?.let { argMap[k] = it }
            }
            val argsSummary = argMap.entries.joinToString(", ") { (k, v) ->
                "$k=${toolRegistry.formatArgValue(v)}"
            }
            onStarted(agentTool.name, argsSummary)

            val result = runBlocking {
                toolRegistry.execute(agentTool.name, argMap, settings)
            }
            onFinished(
                ToolTrace(
                    name = agentTool.name,
                    argsSummary = argsSummary,
                    resultSummary = result.summary,
                    isError = result.isError
                )
            )
            return buildJsonObject {
                for ((k, v) in result.payload) {
                    when (v) {
                        is Number -> put(k, v.toDouble())
                        is Boolean -> put(k, v)
                        else -> put(k, v.toString())
                    }
                }
            }.toString()
        }

        private fun schemaToJson(schema: FunctionSchema): JsonObject = buildJsonObject {
            put(
                "type",
                when (schema.type) {
                    FunctionType.OBJECT -> "object"
                    FunctionType.STRING -> "string"
                    FunctionType.INTEGER -> "integer"
                    FunctionType.NUMBER -> "number"
                    FunctionType.BOOLEAN -> "boolean"
                    FunctionType.ARRAY -> "array"
                    else -> "string"
                }
            )
            val desc = schema.description
            if (!desc.isNullOrBlank()) {
                put("description", desc)
            }
            val props = schema.properties.orEmpty()
            if (props.isNotEmpty()) {
                put(
                    "properties",
                    buildJsonObject {
                        for ((propName, propSchema) in props) {
                            put(propName, schemaToJson(propSchema))
                        }
                    }
                )
            }
            val req = schema.required.orEmpty()
            if (req.isNotEmpty()) {
                put(
                    "required",
                    buildJsonArray {
                        req.forEach { add(JsonPrimitive(it)) }
                    }
                )
            }
        }

        private fun jsonToFunctionArg(el: JsonElement): FunctionArgValue? {
            return when (el) {
                is JsonPrimitive -> {
                    when {
                        el.isString -> FunctionArgValue.StringValue(el.content)
                        el.booleanOrNull != null -> FunctionArgValue.BoolValue(el.booleanOrNull!!)
                        el.intOrNull != null -> FunctionArgValue.IntValue(el.intOrNull!!)
                        el.doubleOrNull != null -> FunctionArgValue.DoubleValue(el.doubleOrNull!!)
                        else -> FunctionArgValue.StringValue(el.content)
                    }
                }
                is JsonArray -> FunctionArgValue.StringValue(el.toString())
                is JsonObject -> FunctionArgValue.StringValue(el.toString())
            }
        }
    }
}
