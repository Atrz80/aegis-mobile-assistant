package com.arengineering.aegis.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Extracts a due time from a reminder phrase, English or Spanish:
 * "call Ana in 10 minutes", "llamar a Ana en 2 horas",
 * "dentist at 18:30", "dentista a las 18:30",
 * "tomorrow at 9", "mañana a las 9".
 *
 * Pure and deterministic: [nowMillis]/[zone] are injected. Returns the due
 * epoch millis (or null = no time mentioned, reminder stays a plain note)
 * plus the text with the time phrase removed. Deliberately small grammar —
 * no fake natural-language understanding.
 */
object ReminderTime {

    data class Result(val dueAtMillis: Long?, val text: String)

    private val relative = Regex(
        """\b(?:in|en)\s+(\d{1,4})\s*(minutes?|mins?|minutos?|hours?|hrs?|horas?|days?|dias?)\b"""
    )
    private val relativeJa = Regex("""(\d{1,4})\s*(分後|時間後|日後)""")
    private val clockJa = Regex("""(午前|午後)?\s*(\d{1,2})時(?:(\d{1,2})分)?""")
    private val clock = Regex(
        """\b(?:at|a las|a la)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b"""
    )

    /** Cap: nothing scheduled further than a year out, nothing in the past. */
    private const val MAX_AHEAD_MS = 366L * 24 * 3600 * 1000

    fun extract(text: String, nowMillis: Long, zone: ZoneId): Result {
        val folded = CommandParser.fold(text)

        relative.find(folded)?.let { m ->
            val amount = m.groupValues[1].toLong()
            val unitMs = when {
                m.groupValues[2].startsWith("min") -> 60_000L
                m.groupValues[2].startsWith("h") -> 3_600_000L
                else -> 86_400_000L // days / dias
            }
            val due = nowMillis + amount * unitMs
            if (amount > 0 && due - nowMillis <= MAX_AHEAD_MS) {
                return Result(due, removeSpan(text, m.range))
            }
        }

        relativeJa.find(text)?.let { m ->
            val amount = m.groupValues[1].toLong()
            val unitMs = when (m.groupValues[2]) {
                "分後" -> 60_000L
                "時間後" -> 3_600_000L
                else -> 86_400_000L
            }
            val due = nowMillis + amount * unitMs
            if (amount > 0 && due - nowMillis <= MAX_AHEAD_MS) {
                return Result(due, removeSpan(text, m.range).trim('に', '、', ' '))
            }
        }
        clockJa.find(text)?.let { m ->
            var hour = m.groupValues[2].toInt()
            val minute = m.groupValues[3].toIntOrNull() ?: 0
            if (m.groupValues[1] == "午後" && hour < 12) hour += 12
            if (m.groupValues[1] == "午前" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
                var due = now.toLocalDate().atTime(hour, minute)
                if (text.contains("明日") || !due.isAfter(now)) due = due.plusDays(1)
                val cleaned = removeSpan(text, m.range).replace("明日", "").replace("に", " ")
                    .replace(Regex("""\s+"""), " ").trim('、', ' ')
                return Result(due.atZone(zone).toInstant().toEpochMilli(), cleaned.ifBlank { text })
            }
        }
        clock.find(folded)?.let { m ->
            var hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            when (m.groupValues[3]) {
                "pm" -> if (hour < 12) hour += 12
                "am" -> if (hour == 12) hour = 0
            }
            if (hour in 0..23 && minute in 0..59) {
                val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
                val tomorrow = folded.contains("tomorrow") || folded.contains("manana")
                var due = now.toLocalDate().atTime(hour, minute)
                if (tomorrow || !due.isAfter(now)) due = due.plusDays(1)
                val dueMs = due.atZone(zone).toInstant().toEpochMilli()
                val cleaned = removeSpan(text, m.range)
                    .replace(Regex("""(?i)\b(tomorrow|mañana|manana)\b"""), "")
                    .replace(Regex("""\s+"""), " ").trim()
                return Result(dueMs, cleaned.ifBlank { text })
            }
        }
        return Result(null, text)
    }

    private fun removeSpan(text: String, range: IntRange): String {
        // Folded text can differ in length only where accents were stripped
        // 1:1, so indices line up for the phrases matched here; guard anyway.
        if (range.last >= text.length) return text
        return (text.substring(0, range.first) + text.substring(range.last + 1))
            .replace(Regex("""\s+"""), " ").trim().trim(',', ' ')
    }
}
