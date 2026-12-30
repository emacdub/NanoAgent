package com.nanoagent.app.data.memory

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * File-backed permanent memory workspace for the Main Control Agent (OpenClaw / Hermes style).
 * Persists two human-editable Markdown files under app-private storage:
 * - MEMORY.md: Permanent long-term memory (user profile, goals, preferences, standing rules, durable facts).
 * - CONTEXT_DIGEST.md: Rolling compacted summary of older Main Control Agent conversation turns,
 *   allowing unlimited conversation lifespan inside small 4K-8K on-device context windows.
 */
class PersistentMemoryStore(context: Context) {

    private val workspaceDir = File(context.filesDir, "agent_workspace").apply { mkdirs() }
    val memoryFile = File(workspaceDir, "MEMORY.md")
    val contextDigestFile = File(workspaceDir, "CONTEXT_DIGEST.md")
    private val metaFile = File(workspaceDir, "compaction_cursor.txt")

    private val mutex = Mutex()

    private val _memoryMarkdown = MutableStateFlow(loadOrInitMemorySync())
    val memoryMarkdown: StateFlow<String> = _memoryMarkdown.asStateFlow()

    private val _contextDigest = MutableStateFlow(loadDigestSync())
    val contextDigest: StateFlow<String> = _contextDigest.asStateFlow()

    private val _lastCompactedMessageId = MutableStateFlow(loadCursorSync())
    val lastCompactedMessageId: StateFlow<Long> = _lastCompactedMessageId.asStateFlow()

    fun getMemorySnapshot(): String = _memoryMarkdown.value

    fun getDigestSnapshot(): String = _contextDigest.value

    fun getLastCompactedMessageId(): Long = _lastCompactedMessageId.value

    suspend fun saveMemoryMarkdown(content: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val normalized = content.trim().ifEmpty { DEFAULT_MEMORY_TEMPLATE }
            memoryFile.writeText(normalized)
            _memoryMarkdown.value = normalized
        }
    }

    suspend fun appendToMemory(sectionHint: String, entry: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleanEntry = entry.trim()
            if (cleanEntry.isEmpty()) return@withLock _memoryMarkdown.value

            val current = _memoryMarkdown.value.ifBlank { DEFAULT_MEMORY_TEMPLATE }
            val timestamp = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
            val bullet = "- [$timestamp] $cleanEntry"

            // Avoid adding exact duplicate lines
            if (current.contains(cleanEntry, ignoreCase = true)) {
                return@withLock current
            }

            val heading = when (sectionHint.lowercase().trim()) {
                "profile", "user", "preferences" -> "## User Profile & Preferences"
                "project", "projects", "goals", "tasks" -> "## Active Projects & Goals"
                "rules", "instructions", "standing" -> "## Standing Instructions"
                else -> "## Distilled Facts & Decisions"
            }

            val updated = if (current.contains(heading)) {
                current.replaceFirst(heading, "$heading\n$bullet")
            } else {
                "$current\n\n$heading\n$bullet"
            }.trim()

            // Keep MEMORY.md bounded so it stays friendly to small on-device context windows
            val bounded = trimToBudget(updated, MAX_MEMORY_CHARS)
            memoryFile.writeText(bounded)
            _memoryMarkdown.value = bounded
            bounded
        }
    }

    suspend fun resetMemoryFile() = withContext(Dispatchers.IO) {
        mutex.withLock {
            memoryFile.writeText(DEFAULT_MEMORY_TEMPLATE)
            _memoryMarkdown.value = DEFAULT_MEMORY_TEMPLATE
        }
    }

    suspend fun saveContextDigest(digest: String, upToMessageId: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val bounded = trimToBudget(digest.trim(), MAX_DIGEST_CHARS)
            contextDigestFile.writeText(bounded)
            _contextDigest.value = bounded
            if (upToMessageId > _lastCompactedMessageId.value) {
                metaFile.writeText(upToMessageId.toString())
                _lastCompactedMessageId.value = upToMessageId
            }
        }
    }

    suspend fun clearContextDigest() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (contextDigestFile.exists()) contextDigestFile.delete()
            if (metaFile.exists()) metaFile.delete()
            _contextDigest.value = ""
            _lastCompactedMessageId.value = 0L
        }
    }

    /**
     * Builds a compact memory + rolling context block tailored to small on-device context windows.
     */
    fun buildCompactInjectionBlock(maxMemoryChars: Int = 2200, maxDigestChars: Int = 1200): String {
        val memory = _memoryMarkdown.value.trim()
        val digest = _contextDigest.value.trim()
        return buildString {
            if (memory.isNotBlank()) {
                append("\n\n=== PERMANENT MEMORY FILE (MEMORY.md) ===\n")
                append(trimToBudget(memory, maxMemoryChars))
                append("\n=== END MEMORY.md ===")
            }
            if (digest.isNotBlank()) {
                append("\n\n=== COMPACTED EARLIER CONVERSATION CONTEXT ===\n")
                append(trimToBudget(digest, maxDigestChars))
                append("\n=== END COMPACTED CONTEXT ===")
            }
        }
    }

    private fun loadOrInitMemorySync(): String {
        return runCatching {
            if (!memoryFile.exists()) {
                memoryFile.writeText(DEFAULT_MEMORY_TEMPLATE)
                DEFAULT_MEMORY_TEMPLATE
            } else {
                memoryFile.readText().ifBlank { DEFAULT_MEMORY_TEMPLATE }
            }
        }.getOrDefault(DEFAULT_MEMORY_TEMPLATE)
    }

    private fun loadDigestSync(): String {
        return runCatching {
            if (contextDigestFile.exists()) contextDigestFile.readText().trim() else ""
        }.getOrDefault("")
    }

    private fun loadCursorSync(): Long {
        return runCatching {
            if (metaFile.exists()) metaFile.readText().trim().toLongOrNull() ?: 0L else 0L
        }.getOrDefault(0L)
    }

    companion object {
        const val MAX_MEMORY_CHARS = 3600
        const val MAX_DIGEST_CHARS = 1600

        val DEFAULT_MEMORY_TEMPLATE = """
            # Main Control Agent — Permanent Memory (MEMORY.md)

            ## User Profile & Preferences
            - Keep responses concise, proactive, and helpful.

            ## Active Projects & Goals
            - (Your control agent and background memory model will track ongoing goals here.)

            ## Standing Instructions
            - Use tools and spawn sub-agents for deep or parallel tasks when helpful.

            ## Distilled Facts & Decisions
            - (Important long-term facts are persisted here automatically.)
        """.trimIndent()

        fun trimToBudget(text: String, maxChars: Int): String {
            if (text.length <= maxChars) return text
            return text.take(maxChars - 32).trimEnd() + "\n... [trimmed to context budget]"
        }
    }
}
