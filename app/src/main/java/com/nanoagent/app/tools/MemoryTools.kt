package com.nanoagent.app.tools

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import com.nanoagent.app.data.db.MemoryDao
import com.nanoagent.app.data.db.MemoryEntity

fun createMemoryTools(memoryDao: MemoryDao): List<AgentTool> = listOf(
    SaveMemoryTool(memoryDao),
    SearchMemoriesTool(memoryDao),
    DeleteMemoryTool(memoryDao)
)

class SaveMemoryTool(private val memoryDao: MemoryDao) : AgentTool {
    override val name = "save_memory"
    override val category = ToolCategory.MEMORY
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Remember an important user fact, preference, or personal detail locally across future sessions.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "key" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Short unique topic key, e.g. 'user_name', 'favorite_coffee', 'home_city'."
                ),
                "fact" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "The fact or preference to remember."
                ),
                "category" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Category such as 'profile', 'preference', 'work', or 'general'."
                )
            ),
            required = listOf("key", "fact")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val key = args.stringArg("key")?.trim()?.lowercase().orEmpty()
        val fact = args.stringArg("fact")?.trim().orEmpty()
        if (key.isEmpty() || fact.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Both 'key' and 'fact' are required"),
                summary = "Missing memory fields",
                isError = true
            )
        }
        val category = args.stringArg("category")?.trim()?.takeIf { it.isNotEmpty() } ?: "general"
        val existing = memoryDao.findByKey(key)
        memoryDao.upsertMemory(
            MemoryEntity(
                id = existing?.id ?: 0L,
                key = key,
                fact = fact,
                category = category,
                updatedAt = System.currentTimeMillis()
            )
        )
        return ToolExecutionResult(
            payload = mapOf("status" to "remembered", "key" to key, "fact" to fact),
            summary = "Remembered [$key]: $fact"
        )
    }
}

class SearchMemoriesTool(private val memoryDao: MemoryDao) : AgentTool {
    override val name = "search_memories"
    override val category = ToolCategory.MEMORY
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Recall stored local user facts and preferences matching an optional query.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "query" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Optional keyword to search saved memories."
                )
            ),
            required = emptyList()
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val query = args.stringArg("query")?.trim().orEmpty()
        val memories = if (query.isEmpty()) memoryDao.getAllMemories() else memoryDao.searchMemories(query)
        val formatted = memories.take(15).joinToString("\n") { mem ->
            "- ${mem.key} (${mem.category}): ${mem.fact}"
        }
        return ToolExecutionResult(
            payload = mapOf(
                "count" to memories.size,
                "memories" to formatted.ifBlank { "No saved memories found." }
            ),
            summary = "Recalled ${memories.size} memory item(s)"
        )
    }
}

class DeleteMemoryTool(private val memoryDao: MemoryDao) : AgentTool {
    override val name = "delete_memory"
    override val category = ToolCategory.MEMORY
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Forget a previously stored user memory by its topic key.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "key" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "The memory key to delete."
                )
            ),
            required = listOf("key")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val key = args.stringArg("key")?.trim()?.lowercase().orEmpty()
        if (key.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Memory key is required"),
                summary = "Missing memory key",
                isError = true
            )
        }
        val deleted = memoryDao.deleteMemoryByKey(key)
        return if (deleted > 0) {
            ToolExecutionResult(
                payload = mapOf("status" to "deleted", "key" to key),
                summary = "Forgot memory: $key"
            )
        } else {
            ToolExecutionResult(
                payload = mapOf("error" to "No memory found with key '$key'"),
                summary = "Memory not found: $key",
                isError = true
            )
        }
    }
}
