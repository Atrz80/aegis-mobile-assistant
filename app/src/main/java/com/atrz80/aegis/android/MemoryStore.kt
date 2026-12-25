package com.atrz80.aegis.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.atrz80.aegis.core.Limits
import com.atrz80.aegis.core.TaskStatus

data class MemoryEntry(val id: Long, val kind: String, val text: String, val createdAtMillis: Long)
data class StoredTask(val id: Long, val text: String, val createdAtMillis: Long, val status: TaskStatus)

/**
 * Local-only memory and task persistence (SQLite). Nothing leaves the phone
 * from here; dispatch happens only through an explicitly configured bridge.
 */
class MemoryStore(context: Context) :
    SQLiteOpenHelper(context, "aegis.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, " +
                "text TEXT NOT NULL, created_at INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE tasks(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, status TEXT NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1: no migrations yet. Never drop user memory silently.
    }

    fun remember(kind: String, text: String): Long {
        val values = ContentValues().apply {
            put("kind", kind); put("text", Limits.boundText(text)); put("created_at", System.currentTimeMillis())
        }
        val id = writableDatabase.insert("memory", null, values)
        // Bounded storage: prune oldest beyond the cap.
        writableDatabase.execSQL(
            "DELETE FROM memory WHERE id IN (SELECT id FROM memory ORDER BY id ASC LIMIT " +
                "MAX(0, (SELECT COUNT(*) FROM memory) - ${'$'}{Limits.MAX_MEMORY_ENTRIES}))"
        )
        return id
    }

    fun recentMemory(limit: Int = 50): List<MemoryEntry> {
        val out = mutableListOf<MemoryEntry>()
        readableDatabase.query("memory", null, null, null, null, null, "id DESC", Limits.clampRecent(limit).toString()).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryEntry(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3)))
            }
        }
        return out
    }

    fun enqueueTask(text: String): Long {
        val values = ContentValues().apply {
            put("text", Limits.boundText(text)); put("created_at", System.currentTimeMillis())
            put("status", TaskStatus.QUEUED.name)
        }
        val id = writableDatabase.insert("tasks", null, values)
        // Prune oldest finished tasks beyond the cap; never drop QUEUED ones.
        writableDatabase.execSQL(
            "DELETE FROM tasks WHERE id IN (SELECT id FROM tasks WHERE status != 'QUEUED' " +
                "ORDER BY id ASC LIMIT MAX(0, (SELECT COUNT(*) FROM tasks) - ${'$'}{Limits.MAX_STORED_TASKS}))"
        )
        return id
    }

    fun setTaskStatus(id: Long, status: TaskStatus) {
        val values = ContentValues().apply { put("status", status.name) }
        writableDatabase.update("tasks", values, "id=?", arrayOf(id.toString()))
    }

    fun tasks(limit: Int = 50): List<StoredTask> {
        val out = mutableListOf<StoredTask>()
        readableDatabase.query("tasks", null, null, null, null, null, "id DESC", Limits.clampRecent(limit).toString()).use { c ->
            while (c.moveToNext()) {
                out.add(StoredTask(c.getLong(0), c.getString(1), c.getLong(2),
                    runCatching { TaskStatus.valueOf(c.getString(3)) }.getOrDefault(TaskStatus.QUEUED)))
            }
        }
        return out
    }
}
