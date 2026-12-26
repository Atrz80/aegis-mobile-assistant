package com.arengineering.aegis.core

/**
 * Local memory search: accent/case-insensitive token matching with a simple
 * deterministic ranking (more matched query tokens first, then newest).
 * Pure Kotlin over already-loaded entries; the SQLite layer caps how many
 * rows are loaded (Limits.MAX_MEMORY_ENTRIES), so this stays cheap.
 */
object MemorySearch {

    data class Entry(val id: Long, val kind: String, val text: String, val createdAtMillis: Long)

    private val stopWords = setOf(
        "the", "a", "an", "of", "to", "in", "on", "my", "me", "i", "about",
        "el", "la", "los", "las", "de", "en", "mi", "que", "sobre", "un", "una",
    )

    fun tokens(text: String): List<String> =
        CommandParser.fold(text).split(Regex("""[^a-z0-9]+"""))
            .filter { it.length >= 2 && it !in stopWords }

    fun search(entries: List<Entry>, query: String, limit: Int = 5): List<Entry> {
        val wanted = tokens(query).toSet()
        if (wanted.isEmpty()) return emptyList()
        return entries
            .map { entry -> entry to tokens(entry.text).count { it in wanted } }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<Entry, Int>> { it.second }
                    .thenByDescending { it.first.createdAtMillis }
            )
            .take(Limits.clampRecent(limit))
            .map { it.first }
    }
}
