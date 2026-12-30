package com.nanoagent.app.tools

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.nanoagent.app.data.settings.AgentSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ToolCategory {
    DEVICE,
    NOTES,
    MEMORY,
    WEB
}

data class ToolExecutionResult(
    val payload: Map<String, Any>,
    val summary: String,
    val isError: Boolean = false
)

interface AgentTool {
    val name: String
    val category: ToolCategory
    val declaration: FunctionDeclaration
    suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult
}

fun Map<String, FunctionArgValue>.stringArg(key: String): String? =
    (this[key] as? FunctionArgValue.StringValue)?.value

fun Map<String, FunctionArgValue>.intArg(key: String): Int? =
    when (val value = this[key]) {
        is FunctionArgValue.IntValue -> value.value
        is FunctionArgValue.DoubleValue -> value.value.toInt()
        is FunctionArgValue.StringValue -> value.value.toIntOrNull()
        else -> null
    }

fun Map<String, FunctionArgValue>.doubleArg(key: String): Double? =
    when (val value = this[key]) {
        is FunctionArgValue.DoubleValue -> value.value
        is FunctionArgValue.IntValue -> value.value.toDouble()
        is FunctionArgValue.StringValue -> value.value.toDoubleOrNull()
        else -> null
    }

fun Map<String, FunctionArgValue>.boolArg(key: String): Boolean? =
    when (val value = this[key]) {
        is FunctionArgValue.BoolValue -> value.value
        is FunctionArgValue.StringValue -> value.value.lowercase().toBooleanStrictOrNull()
        else -> null
    }

class ToolRegistry(private val tools: List<AgentTool>) {

    fun getEnabledTools(settings: AgentSettings): List<AgentTool> {
        return tools.filter { tool ->
            when (tool.category) {
                ToolCategory.DEVICE -> settings.enableDeviceTools
                ToolCategory.NOTES -> settings.enableNotesTools
                ToolCategory.MEMORY -> settings.enableMemoryTools
                ToolCategory.WEB -> settings.enableWebSearchTools && !settings.strictOfflineMode
            }
        }
    }

    suspend fun execute(
        toolName: String,
        args: Map<String, FunctionArgValue>,
        settings: AgentSettings
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val enabled = getEnabledTools(settings)
        val tool = enabled.firstOrNull { it.name.equals(toolName, ignoreCase = true) }
            ?: return@withContext ToolExecutionResult(
                payload = mapOf(
                    "error" to "Tool '$toolName' is unavailable or disabled. Available tools: ${enabled.joinToString { it.name }}"
                ),
                summary = "Unavailable tool: $toolName",
                isError = true
            )

        runCatching { tool.execute(args) }.getOrElse { err ->
            ToolExecutionResult(
                payload = mapOf("error" to (err.localizedMessage ?: "Tool execution failed")),
                summary = "Error: ${err.localizedMessage ?: "failed"}",
                isError = true
            )
        }
    }

    fun formatArgValue(value: FunctionArgValue): String = when (value) {
        is FunctionArgValue.StringValue -> "\"${value.value}\""
        is FunctionArgValue.IntValue -> value.value.toString()
        is FunctionArgValue.DoubleValue -> value.value.toString()
        is FunctionArgValue.BoolValue -> value.value.toString()
        else -> value.toString()
    }
}
