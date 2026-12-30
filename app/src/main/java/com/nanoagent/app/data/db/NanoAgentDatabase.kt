package com.nanoagent.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        NoteEntity::class,
        MemoryEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class NanoAgentDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun noteDao(): NoteDao
    abstract fun memoryDao(): MemoryDao

    companion object {
        fun build(context: Context): NanoAgentDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                NanoAgentDatabase::class.java,
                "nano_agent.db"
            )
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
