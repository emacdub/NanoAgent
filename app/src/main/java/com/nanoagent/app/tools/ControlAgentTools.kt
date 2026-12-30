package com.nanoagent.app.tools

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import com.nanoagent.app.ai.AgentRuntimeManager
import com.nanoagent.app.data.memory.PersistentMemoryStore
import com.nanoagent.app.data.settings.ModelTierPreference

/**
 * OpenClaw / Hermes-inspired control tools exposed exclusively to the Main Control Agent.
 * Enables direct management of the permanent MEMORY.md file and spawning/monitoring/cancelling
 * autonomous background sub-agents.
 */
fun createControlAgentTools(
    memoryStore: PersistentMemoryStore,
    agentRuntimeManager: AgentRuntimeManager
): List<AgentTool> = listOf(
    ReadPermanentMemoryTool(memoryStore),
    UpdatePermanentMemoryTool(memoryStore),
    SpawnSubAgentTool(agentRuntimeManager),
    ListAgentsTool(agentRuntimeManager),
    CancelSubAgentTool(agentRuntimeManager)
)

class ReadPermanentMemoryTool(
    private val memoryStore: PersistentMemoryStore
) : AgentTool {
    override val name = "read_permanent_memory"
    override val category = ToolCategory.AGENT_CONTROL
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Read the Main Control Agent's permanent MEMORY.md file and rolling context digest.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = emptyMap(),
            required = emptyList()
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val memory = memoryStore.getMemorySnapshot()
        val digest = memoryStore.getDigestSnapshot()
        return ToolExecutionResult(
            payload = mapOf(
                "memory_md" to memory,
                "context_digest" to digest.ifBlank { "(empty)" }
            ),
            summary = "Read MEMORY.md (${memory.length} chars)"
        )
    }
}

class UpdatePermanentMemoryTool(
    private val memoryStore: PersistentMemoryStore
) : AgentTool {
    override val name = "update_permanent_memory"
    override val category = ToolCategory.AGENT_CONTROL
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Persist an important long-term fact, user preference, project goal, or standing instruction into the permanent MEMORY.md file.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "section" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Target section: 'profile', 'projects', 'rules', or 'facts'."
                ),
                "entry" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Concise durable fact or standing instruction to save permanently."
                )
            ),
            required = listOf("entry")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val entry = args.stringArg("entry")?.trim().orEmpty()
        if (entry.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "'entry' is required"),
                summary = "Missing memory entry",
                isError = true
            )
        }
        val section = args.stringArg("section")?.trim().orEmpty().ifBlank { "facts" }
        memoryStore.appendToMemory(sectionHint = section, entry = entry)
        return ToolExecutionResult(
            payload = mapOf("status" to "saved_to_memory_md", "section" to section, "entry" to entry),
            summary = "Saved to MEMORY.md [$section]: ${entry.take(64)}"
        )
    }
}

class SpawnSubAgentTool(
    private val agentRuntimeManager: AgentRuntimeManager
) : AgentTool {
    override val name = "spawn_sub_agent"
    override val category = ToolCategory.AGENT_CONTROL
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Spin off an autonomous background sub-agent to work on a task independently. It appears in the left menu under Running Agents and reports back when finished.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "name" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Short descriptive role name for the sub-agent, e.g. 'Researcher', 'Trip Planner', 'Code Helper'."
                ),
                "task" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Clear, self-contained instructions for what the sub-agent should accomplish."
                ),
                "model" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Optional model choice: 'e4b', 'e2b', 'qwen3', or 'auto' (default)."
                )
            ),
            required = listOf("name", "task")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val name = args.stringArg("name")?.trim().orEmpty()
        val task = args.stringArg("task")?.trim().orEmpty()
        if (name.isEmpty() || task.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Both 'name' and 'task' are required to spawn a sub-agent."),
                summary = "Missing sub-agent parameters",
                isError = true
            )
        }

        val modelHint = args.stringArg("model")?.trim()?.lowercase().orEmpty()
        val tier = when {
            modelHint.contains("e2b") || modelHint.contains("fast") -> ModelTierPreference.GEMMA4_E2B_PREVIEW
            modelHint.contains("e4b") || modelHint.contains("full") -> ModelTierPreference.GEMMA4_E4B_PREVIEW
            modelHint.contains("qwen") -> ModelTierPreference.LITERT_QWEN3_0_6B
            else -> null
        }

        val record = agentRuntimeManager.spawnSubAgent(
            name = name,
            taskPrompt = task,
            modelTier = tier,
            reportBackToMainChat = true
        )
        return ToolExecutionResult(
            payload = mapOf(
                "status" to "spawned",
                "agent_id" to record.id,
                "name" to record.name,
                "model" to record.modelTier.shortName
            ),
            summary = "Spawned sub-agent '${record.name}' (${record.modelTier.shortName})"
        )
    }
}

class ListAgentsTool(
    private val agentRuntimeManager: AgentRuntimeManager
) : AgentTool {
    override val name = "list_agents"
    override val category = ToolCategory.AGENT_CONTROL
    override val declaration = FunctionDeclaration(
        name = name,
        description = "List all currently running, queued, and recently completed background sub-agents with their status and summaries.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = emptyMap(),
            required = emptyList()
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val agents = agentRuntimeManager.getAgentSnapshot()
        val summaryText = if (agents.isEmpty()) {
            "No background sub-agents have been spawned yet."
        } else {
            agents.take(12).joinToString("\n") { a ->
                val resultPart = a.resultSummary?.let { " | Result: ${it.take(100)}" }.orEmpty()
                "- ${a.name} (${a.id}): ${a.state.label} [${a.modelTier.shortName}] — ${a.liveStatus}$resultPart"
            }
        }
        return ToolExecutionResult(
            payload = mapOf("count" to agents.size, "agents" to summaryText),
            summary = "Listed ${agents.size} sub-agent(s)"
        )
    }
}

class CancelSubAgentTool(
    private val agentRuntimeManager: AgentRuntimeManager
) : AgentTool {
    override val name = "cancel_sub_agent"
    override val category = ToolCategory.AGENT_CONTROL
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Cancel a currently running or queued background sub-agent by its name or ID.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "agent" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Name or ID of the sub-agent to cancel."
                )
            ),
            required = listOf("agent")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val target = args.stringArg("agent")?.trim().orEmpty()
        if (target.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "'agent' name or ID is required"),
                summary = "Missing agent identifier",
                isError = true
            )
        }
        val cancelled = agentRuntimeManager.cancelAgent(target)
        return if (cancelled) {
            ToolExecutionResult(
                payload = mapOf("status" to "cancelled", "agent" to target),
                summary = "Cancelled sub-agent '$target'"
            )
        } else {
            ToolExecutionResult(
                payload = mapOf("error" to "No running sub-agent matched '$target'"),
                summary = "Sub-agent not running: $target",
                isError = true
            )
        }
    }
}
