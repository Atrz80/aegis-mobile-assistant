package com.arengineering.aegis.core

/**
 * Bounded debug log (pure logic). Privacy by design: callers log EVENTS
 * only (service started, recogniser error code, command type, delegation
 * result) — never transcripts, memory text, task text or credentials.
 * [sanitize] additionally truncates and strips control characters, and
 * [redact] masks anything that looks like a token/email just in case a
 * future caller passes one.
 *
 * Bounds: at most [MAX_ENTRIES] entries in memory, each message capped at
 * [MAX_MESSAGE_CHARS]; the Android layer rotates the file at
 * [MAX_FILE_BYTES] keeping one backup.
 */
class DebugLog(private val maxEntries: Int = MAX_ENTRIES) {

    data class Entry(val atMillis: Long, val level: String, val tag: String, val message: String) {
        fun format(): String = "$atMillis $level/$tag ${sanitize(message)}"
    }

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun add(atMillis: Long, level: String, tag: String, message: String) {
        entries.addLast(Entry(atMillis, level.take(1).uppercase(), tag.take(24), sanitize(message)))
        while (entries.size > maxEntries) entries.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<Entry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()

    fun render(): String = snapshot().joinToString("\n") { it.format() }

    companion object {
        const val MAX_ENTRIES = 500
        const val MAX_MESSAGE_CHARS = 200
        const val MAX_FILE_BYTES = 256_000L

        fun sanitize(message: String): String =
            redact(message.replace(Regex("""[\p{Cc}\n\r\t]+"""), " ").trim())
                .take(MAX_MESSAGE_CHARS)

        fun redact(message: String): String = message
            .replace(Regex("""[\w.+-]+@[\w-]+\.[\w.]+"""), "<email>")
            .replace(Regex("""(?i)(bearer|token|password|secret)[=:\s]+\S+"""), "$1=<redacted>")
            .replace(Regex("""\b[A-Za-z0-9_-]{32,}\b"""), "<redacted>")
    }
}
