package com.arengineering.aegis.core

enum class TaskStatus { QUEUED, DISPATCHED, DONE, FAILED }

data class AegisTask(
    val id: Long,
    val text: String,
    val createdAtMillis: Long,
    var status: TaskStatus = TaskStatus.QUEUED,
    var lastError: String? = null
) {
    fun toJson(): String =
        """{"id":$id,"text":${jsonString(text)},"createdAtMillis":$createdAtMillis,"status":"$status"}"""

    companion object {
        fun jsonString(value: String): String {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            return "\"$escaped\""
        }
    }
}

/** In-memory queue logic. Persistence lives in the Android layer (SQLite). */
class TaskQueue {
    private val tasks = mutableListOf<AegisTask>()
    private var nextId = 1L

    fun enqueue(text: String, nowMillis: Long = System.currentTimeMillis()): AegisTask {
        require(text.isNotBlank()) { "Task text must not be blank" }
        // Bounded memory: evict oldest finished tasks when full; if every
        // slot holds a pending task, refuse rather than grow without limit.
        while (tasks.size >= Limits.MAX_QUEUE_TASKS) {
            val evictable = tasks.firstOrNull { it.status != TaskStatus.QUEUED }
                ?: throw IllegalStateException("Task queue full (${Limits.MAX_QUEUE_TASKS} pending)")
            tasks.remove(evictable)
        }
        val task = AegisTask(id = nextId++, text = Limits.boundText(text), createdAtMillis = nowMillis)
        tasks.add(task)
        return task
    }

    fun size(): Int = tasks.size

    fun pending(): List<AegisTask> = tasks.filter { it.status == TaskStatus.QUEUED }
    fun all(): List<AegisTask> = tasks.toList()

    fun markDispatched(id: Long) = update(id) { it.status = TaskStatus.DISPATCHED; it.lastError = null }
    fun markDone(id: Long) = update(id) { it.status = TaskStatus.DONE; it.lastError = null }
    fun markFailed(id: Long, error: String) = update(id) { it.status = TaskStatus.FAILED; it.lastError = error }

    private fun update(id: Long, change: (AegisTask) -> Unit) {
        tasks.firstOrNull { it.id == id }?.let(change)
    }

    fun pendingAsJsonLines(): String = pending().joinToString("\n") { it.toJson() }
}
