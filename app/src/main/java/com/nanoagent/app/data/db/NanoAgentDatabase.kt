package com.nanoagent.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        NoteEntity::class,
        MemoryEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class NanoAgentDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun noteDao(): NoteDao
    abstract fun memoryDao(): MemoryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN sessionType TEXT NOT NULL DEFAULT 'REGULAR_CHAT'")
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN modelTierName TEXT")
                db.execSQL("ALTER TABLE chat_sessions ADD COLUMN agentStatus TEXT")
            }
        }

        fun build(context: Context): NanoAgentDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                NanoAgentDatabase::class.java,
                "nano_agent.db"
            )
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
