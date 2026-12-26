package com.arengineering.aegis.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.arengineering.aegis.core.Limits
import com.arengineering.aegis.core.TaskStatus

data class MemoryEntry(val id: Long, val kind: String, val text: String, val createdAtMillis: Long, val dueAtMillis: Long? = null)
data class StoredTask(val id: Long, val text: String, val createdAtMillis: Long, val status: TaskStatus)

/**
 * Local-only memory and task persistence (SQLite). Nothing leaves the phone
 * from here; dispatch happens only through an explicitly configured bridge.
 */
class MemoryStore(context: Context, dbName: String? = "aegis.db") :
    SQLiteOpenHelper(context, dbName, null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE memory(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, " +
                "text TEXT NOT NULL, created_at INTEGER NOT NULL, due_at INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE tasks(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, status TEXT NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 -> v2: reminder due times. Additive only; never drop memory.
        if (oldVersion < 2) db.execSQL("ALTER TABLE memory ADD COLUMN due_at INTEGER")
    }

    fun remember(kind: String, text: String, dueAtMillis: Long? = null): Long {
        val values = ContentValues().apply {
            put("kind", kind); put("text", Limits.boundText(text)); put("created_at", System.currentTimeMillis())
            if (dueAtMillis != null) put("due_at", dueAtMillis)
        }
        val id = writableDatabase.insert("memory", null, values)
        // Bounded storage: prune oldest beyond the cap.
        writableDatabase.execSQL(
            "DELETE FROM memory WHERE id IN (SELECT id FROM memory ORDER BY id ASC LIMIT " +
                "MAX(0, (SELECT COUNT(*) FROM memory) - ${Limits.MAX_MEMORY_ENTRIES}))"
        )
        return id
    }

    fun recentMemory(limit: Int = 50): List<MemoryEntry> {
        val out = mutableListOf<MemoryEntry>()
        readableDatabase.query("memory", null, null, null, null, null, "id DESC", Limits.clampRecent(limit).toString()).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryEntry(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4)))
            }
        }
        return out
    }

    /** Entries for core MemorySearch ranking (bounded by the store cap). */
    fun allMemory(): List<MemoryEntry> {
        val out = mutableListOf<MemoryEntry>()
        readableDatabase.query("memory", null, null, null, null, null, "id DESC",
            Limits.MAX_MEMORY_ENTRIES.toString()).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryEntry(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3),
                    if (c.isNull(4)) null else c.getLong(4)))
            }
        }
        return out
    }

    fun pendingReminders(): List<MemoryEntry> {
        val out = mutableListOf<MemoryEntry>()
        readableDatabase.query("memory", null, "due_at IS NOT NULL AND due_at > ?",
            arrayOf(System.currentTimeMillis().toString()), null, null, "due_at ASC", "100").use { c ->
            while (c.moveToNext()) {
                out.add(MemoryEntry(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3),
                    if (c.isNull(4)) null else c.getLong(4)))
            }
        }
        return out
    }

    fun markReminderFired(id: Long) {
        val values = ContentValues().apply { putNull("due_at") }
        writableDatabase.update("memory", values, "id=?", arrayOf(id.toString()))
    }

    fun taskCounts(): Map<TaskStatus, Int> {
        val counts = mutableMapOf<TaskStatus, Int>()
        readableDatabase.rawQuery("SELECT status, COUNT(*) FROM tasks GROUP BY status", null).use { c ->
            while (c.moveToNext()) {
                val status = runCatching { TaskStatus.valueOf(c.getString(0)) }
                    .getOrDefault(TaskStatus.QUEUED)
                counts[status] = (counts[status] ?: 0) + c.getInt(1)
            }
        }
        return counts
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
                "ORDER BY id ASC LIMIT MAX(0, (SELECT COUNT(*) FROM tasks) - ${Limits.MAX_STORED_TASKS}))"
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
