package com.atrz80.aegis.core

enum class CommandType { REMEMBER, DELEGATE, REMIND, NOTE }

data class ParsedCommand(val type: CommandType, val text: String, val raw: String)

/**
 * Pure, deterministic command parsing. No Android dependencies, fully unit-testable.
 * It deliberately does NOT pretend to understand free-form speech: it only
 * recognises a small set of explicit prefixes and treats everything else as a note.
 */
object CommandParser {
    private val wakeWords = listOf("aegis", "hey aegis", "ok aegis")

    fun stripWakeWord(input: String): String {
        var text = input.trim()
        for (wake in wakeWords) {
            if (text.lowercase().startsWith(wake)) {
                text = text.substring(wake.length).trim().trimStart(',', ':', '-').trim()
                break
            }
        }
        return text
    }

    fun parse(input: String): ParsedCommand {
        val raw = input.trim().take(Limits.MAX_INPUT_CHARS)
        val text = stripWakeWord(raw)
        val lower = text.lowercase()

        fun after(prefix: String): String = text.substring(prefix.length).trim().trimStart(':', ',').trim()

        return when {
            lower.startsWith("remember that ") -> ParsedCommand(CommandType.REMEMBER, after("remember that"), raw)
            lower.startsWith("remember ") -> ParsedCommand(CommandType.REMEMBER, after("remember"), raw)
            lower.startsWith("delegate ") -> ParsedCommand(CommandType.DELEGATE, after("delegate"), raw)
            lower.startsWith("ask my assistant to ") -> ParsedCommand(CommandType.DELEGATE, after("ask my assistant to"), raw)
            lower.startsWith("send task ") -> ParsedCommand(CommandType.DELEGATE, after("send task"), raw)
            lower.startsWith("remind me to ") -> ParsedCommand(CommandType.REMIND, after("remind me to"), raw)
            lower.startsWith("remind me ") -> ParsedCommand(CommandType.REMIND, after("remind me"), raw)
            lower.startsWith("note ") -> ParsedCommand(CommandType.NOTE, after("note"), raw)
            else -> ParsedCommand(CommandType.NOTE, text, raw)
        }
    }
}
