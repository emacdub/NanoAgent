package com.nanoagent.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
enum class AttachmentType {
    IMAGE,
    PDF,
    TEXT_FILE,
    OTHER_FILE
}

@Serializable
data class AttachmentRef(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val localPath: String,
    val type: AttachmentType,
    val sizeBytes: Long = 0L,
    val extractedText: String? = null,
    val renderedPagePaths: List<String> = emptyList()
)

@Serializable
data class ToolTrace(
    val name: String,
    val argsSummary: String,
    val resultSummary: String,
    val isError: Boolean = false
)

object SessionType {
    const val MAIN_CONTROL = "MAIN_CONTROL"
    const val REGULAR_CHAT = "REGULAR_CHAT"
    const val SUB_AGENT = "SUB_AGENT"

    const val MAIN_CONTROL_SESSION_ID = "main_control_agent"
}

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val sessionType: String = SessionType.REGULAR_CHAT,
    val modelTierName: String? = null,
    val agentStatus: String? = null
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String,
    val role: String, // "user" or "model"
    val content: String,
    val thoughtProcess: String? = null,
    val attachmentsJson: String = "[]",
    val toolTracesJson: String = "[]",
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val body: String,
    val isTask: Boolean = false,
    val isCompleted: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val key: String,
    val fact: String,
    val category: String = "general",
    val updatedAt: Long = System.currentTimeMillis()
)
