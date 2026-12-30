package com.nanoagent.app.tools

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionDeclaration
import com.google.mlkit.genai.schema.tools.FunctionSchema
import com.google.mlkit.genai.schema.tools.FunctionType
import com.nanoagent.app.data.db.NoteDao
import com.nanoagent.app.data.db.NoteEntity

fun createNotesTools(noteDao: NoteDao): List<AgentTool> = listOf(
    CreateNoteTool(noteDao),
    ListNotesTool(noteDao),
    ToggleTaskTool(noteDao),
    DeleteNoteTool(noteDao)
)

class CreateNoteTool(private val noteDao: NoteDao) : AgentTool {
    override val name = "create_note"
    override val category = ToolCategory.NOTES
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Create and save a local note or to-do task on the device.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "title" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Short title for the note or task."
                ),
                "body" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Detailed content or checklist items."
                ),
                "isTask" to FunctionSchema(
                    type = FunctionType.BOOLEAN,
                    description = "True if this is an actionable to-do task, false for a general note."
                )
            ),
            required = listOf("title")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val title = args.stringArg("title")?.trim().orEmpty()
        if (title.isEmpty()) {
            return ToolExecutionResult(
                payload = mapOf("error" to "Title is required"),
                summary = "Missing note title",
                isError = true
            )
        }
        val body = args.stringArg("body")?.trim().orEmpty()
        val isTask = args.boolArg("isTask") ?: false
        val id = noteDao.upsertNote(
            NoteEntity(
                title = title,
                body = body,
                isTask = isTask,
                isCompleted = false,
                updatedAt = System.currentTimeMillis()
            )
        )
        val kind = if (isTask) "Task" else "Note"
        return ToolExecutionResult(
            payload = mapOf("id" to id, "title" to title, "isTask" to isTask, "status" to "saved"),
            summary = "Saved $kind #$id: $title"
        )
    }
}

class ListNotesTool(private val noteDao: NoteDao) : AgentTool {
    override val name = "list_notes"
    override val category = ToolCategory.NOTES
    override val declaration = FunctionDeclaration(
        name = name,
        description = "List or search saved local notes and to-do tasks.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "query" to FunctionSchema(
                    type = FunctionType.STRING,
                    description = "Optional keyword to filter notes and tasks."
                )
            ),
            required = emptyList()
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val query = args.stringArg("query")?.trim().orEmpty()
        val notes = if (query.isEmpty()) noteDao.getAllNotes() else noteDao.searchNotes(query)
        val formatted = notes.take(15).joinToString("\n") { note ->
            val tag = when {
                note.isTask && note.isCompleted -> "[DONE]"
                note.isTask -> "[TODO]"
                else -> "[NOTE]"
            }
            val bodyPart = if (note.body.isNotBlank()) " — ${note.body.take(120)}" else ""
            "#${note.id} $tag ${note.title}$bodyPart"
        }
        return ToolExecutionResult(
            payload = mapOf(
                "count" to notes.size,
                "items" to formatted.ifBlank { "No notes or tasks found." }
            ),
            summary = "Found ${notes.size} note(s)/task(s)"
        )
    }
}

class ToggleTaskTool(private val noteDao: NoteDao) : AgentTool {
    override val name = "complete_task"
    override val category = ToolCategory.NOTES
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Mark a saved to-do task as completed or incomplete by its numeric ID.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "id" to FunctionSchema(
                    type = FunctionType.INTEGER,
                    description = "Numeric ID of the task from list_notes."
                ),
                "completed" to FunctionSchema(
                    type = FunctionType.BOOLEAN,
                    description = "True to mark complete, false to reopen."
                )
            ),
            required = listOf("id")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val id = args.intArg("id")?.toLong()
            ?: return ToolExecutionResult(
                payload = mapOf("error" to "Valid task ID required"),
                summary = "Invalid task ID",
                isError = true
            )
        val completed = args.boolArg("completed") ?: true
        val updated = noteDao.setCompleted(id, completed)
        return if (updated > 0) {
            ToolExecutionResult(
                payload = mapOf("id" to id, "completed" to completed),
                summary = "Task #$id marked ${if (completed) "done" else "open"}"
            )
        } else {
            ToolExecutionResult(
                payload = mapOf("error" to "Task #$id not found"),
                summary = "Task #$id not found",
                isError = true
            )
        }
    }
}

class DeleteNoteTool(private val noteDao: NoteDao) : AgentTool {
    override val name = "delete_note"
    override val category = ToolCategory.NOTES
    override val declaration = FunctionDeclaration(
        name = name,
        description = "Delete a saved note or task by its numeric ID.",
        parameters = FunctionSchema(
            type = FunctionType.OBJECT,
            properties = mapOf(
                "id" to FunctionSchema(
                    type = FunctionType.INTEGER,
                    description = "Numeric ID of the note or task to delete."
                )
            ),
            required = listOf("id")
        )
    )

    override suspend fun execute(args: Map<String, FunctionArgValue>): ToolExecutionResult {
        val id = args.intArg("id")?.toLong()
            ?: return ToolExecutionResult(
                payload = mapOf("error" to "Valid note ID required"),
                summary = "Invalid note ID",
                isError = true
            )
        val deleted = noteDao.deleteNote(id)
        return if (deleted > 0) {
            ToolExecutionResult(
                payload = mapOf("deleted" to true, "id" to id),
                summary = "Deleted note #$id"
            )
        } else {
            ToolExecutionResult(
                payload = mapOf("error" to "Note #$id not found"),
                summary = "Note #$id not found",
                isError = true
            )
        }
    }
}
