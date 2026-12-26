package com.arengineering.aegis.core

/**
 * Hard resource bounds. AEGIS is designed to be as lightweight as possible:
 * no unbounded lists, no unbounded text, no unbounded files. Every store
 * in the app is capped by one of these constants, so worst-case memory and
 * disk use can be stated up front (see docs/footprint.md).
 */
object Limits {
    /** Max characters accepted from one voice transcript. */
    const val MAX_INPUT_CHARS = 4_000

    /** Max characters in one task / memory entry text. */
    const val MAX_TEXT_CHARS = 2_000

    /** Max tasks held in the in-memory queue. */
    const val MAX_QUEUE_TASKS = 500

    /** Max memory entries kept in SQLite (oldest pruned). */
    const val MAX_MEMORY_ENTRIES = 1_000

    /** Max task rows kept in SQLite (oldest finished pruned first). */
    const val MAX_STORED_TASKS = 500

    /** Max rows returned by any "recent" query, whatever the caller asks. */
    const val MAX_RECENT = 100

    /** File-queue bridge rotates (keeps one .1 backup) past this size. */
    const val MAX_BRIDGE_FILE_BYTES = 1_000_000L

    /** Clamp a caller-supplied limit into 1..MAX_RECENT. */
    fun clampRecent(limit: Int): Int = limit.coerceIn(1, MAX_RECENT)

    /** Truncate text to MAX_TEXT_CHARS (after trimming). */
    fun boundText(text: String): String = text.trim().take(MAX_TEXT_CHARS)

    /**
     * Pure pruning policy for the memory store: given current entry count,
     * how many oldest entries must be deleted after inserting one more?
     */
    fun memoryPruneCount(currentCount: Int): Int =
        maxOf(0, currentCount + 1 - MAX_MEMORY_ENTRIES)

    /** Rough worst-case bytes for the in-memory queue (UTF-16 chars + overhead). */
    fun estimatedQueueBytes(): Long =
        MAX_QUEUE_TASKS.toLong() * (MAX_TEXT_CHARS * 2L + 128L)
}
