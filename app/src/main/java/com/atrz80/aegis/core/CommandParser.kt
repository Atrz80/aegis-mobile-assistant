package com.atrz80.aegis.core

import java.text.Normalizer

enum class CommandType { REMEMBER, DELEGATE, REMIND, NOTE, SEARCH, STATUS }
enum class CommandLanguage { EN, ES, JA }

data class ParsedCommand(
    val type: CommandType,
    val text: String,
    val raw: String,
    val language: CommandLanguage = CommandLanguage.ES,
)

/**
 * Pure, deterministic command parsing in English, Spanish and Japanese.
 * No Android dependencies, fully unit-testable. It deliberately does NOT
 * pretend to understand free-form speech: explicit prefixes only, anything
 * else is a note. Matching is case/accent-insensitive for EN/ES (recognisers
 * drop accents); Japanese has no spaces, so prefixes match at the start and
 * trailing particles (、:：) are trimmed. Stored text keeps original wording.
 */
object CommandParser {
    // Includes spellings Spanish recognisers emit for "Aegis" (ejis/egis);
    // WakeGate decides whether an utterance is addressed at all, this
    // list only strips the prefix before command parsing. Folded forms.
    private val wakeWords = listOf(
        "hey aegis", "ok aegis", "okay aegis", "oye aegis", "hola aegis",
        "oye ejis", "oye egis", "ねえアエギス", "アエギス",
        "aegis", "ejis", "egis", "aeguis", "eguis",
    )

    fun fold(input: String): String =
        // Strip Latin accents; recompose so Japanese dakuten (ギ etc.)
        // survives as one char and lengths stay aligned with the original.
        Normalizer.normalize(
            Normalizer.normalize(input.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("""[\p{Mn}&&[^\x{3099}\x{309A}]]+"""), ""),
            Normalizer.Form.NFC,
        )

    /**
     * Strict prefix check (see WakeGate): the wake word must start the
     * utterance. A mid-sentence mention is conversation, not a command;
     * accepting it anywhere made the avatar activate constantly.
     */
    fun hasWakeWord(input: String): Boolean = WakeGate.hasWakePrefix(input)

    fun stripWakeWord(input: String): String {
        var text = input.trim()
        val folded = fold(text)
        for (wake in wakeWords) {
            if (folded.startsWith(wake)) {
                text = text.substring(wake.length).trim()
                    .trimStart(',', ':', '-', '、', '：').trim()
                break
            }
        }
        return text
    }

    private data class Prefix(val folded: String, val type: CommandType, val language: CommandLanguage)

    private val prefixes = listOf(
        // English
        Prefix("ask my assistant to", CommandType.DELEGATE, CommandLanguage.EN),
        Prefix("what did i say about", CommandType.SEARCH, CommandLanguage.EN),
        Prefix("search memory for", CommandType.SEARCH, CommandLanguage.EN),
        Prefix("remember that", CommandType.REMEMBER, CommandLanguage.EN),
        Prefix("remind me to", CommandType.REMIND, CommandLanguage.EN),
        Prefix("remind me about", CommandType.REMIND, CommandLanguage.EN),
        Prefix("send task", CommandType.DELEGATE, CommandLanguage.EN),
        Prefix("task status", CommandType.STATUS, CommandLanguage.EN),
        Prefix("how are my tasks", CommandType.STATUS, CommandLanguage.EN),
        Prefix("remember", CommandType.REMEMBER, CommandLanguage.EN),
        Prefix("delegate", CommandType.DELEGATE, CommandLanguage.EN),
        Prefix("remind me", CommandType.REMIND, CommandLanguage.EN),
        Prefix("search for", CommandType.SEARCH, CommandLanguage.EN),
        Prefix("note that", CommandType.NOTE, CommandLanguage.EN),
        Prefix("note", CommandType.NOTE, CommandLanguage.EN),
        // Spanish
        Prefix("pidele a mi asistente que", CommandType.DELEGATE, CommandLanguage.ES),
        Prefix("que dije sobre", CommandType.SEARCH, CommandLanguage.ES),
        Prefix("busca en mi memoria", CommandType.SEARCH, CommandLanguage.ES),
        Prefix("recuerda que", CommandType.REMEMBER, CommandLanguage.ES),
        Prefix("recuerdame que", CommandType.REMIND, CommandLanguage.ES),
        Prefix("recuerdame", CommandType.REMIND, CommandLanguage.ES),
        Prefix("manda la tarea", CommandType.DELEGATE, CommandLanguage.ES),
        Prefix("estado de tareas", CommandType.STATUS, CommandLanguage.ES),
        Prefix("como van mis tareas", CommandType.STATUS, CommandLanguage.ES),
        Prefix("recuerda", CommandType.REMEMBER, CommandLanguage.ES),
        Prefix("delega", CommandType.DELEGATE, CommandLanguage.ES),
        Prefix("avisame", CommandType.REMIND, CommandLanguage.ES),
        Prefix("busca", CommandType.SEARCH, CommandLanguage.ES),
        Prefix("apunta que", CommandType.NOTE, CommandLanguage.ES),
        Prefix("apunta", CommandType.NOTE, CommandLanguage.ES),
        Prefix("nota", CommandType.NOTE, CommandLanguage.ES),
        // Japanese (no spaces; verb-first forms recognisers produce)
        Prefix("アシスタントにお願い", CommandType.DELEGATE, CommandLanguage.JA),
        Prefix("タスクを送って", CommandType.DELEGATE, CommandLanguage.JA),
        Prefix("タスクの状態", CommandType.STATUS, CommandLanguage.JA),
        Prefix("思い出させて", CommandType.REMIND, CommandLanguage.JA),
        Prefix("リマインドして", CommandType.REMIND, CommandLanguage.JA),
        Prefix("覚えておいて", CommandType.REMEMBER, CommandLanguage.JA),
        Prefix("メモして", CommandType.NOTE, CommandLanguage.JA),
        Prefix("探して", CommandType.SEARCH, CommandLanguage.JA),
        Prefix("検索して", CommandType.SEARCH, CommandLanguage.JA),
        Prefix("覚えて", CommandType.REMEMBER, CommandLanguage.JA),
        Prefix("委任して", CommandType.DELEGATE, CommandLanguage.JA),
        Prefix("お願い", CommandType.DELEGATE, CommandLanguage.JA),
    ).sortedByDescending { it.folded.length }

    /**
     * [defaultLanguage] (Spanish unless the user selected otherwise)
     * tags unprefixed speech, so a plain note spoken in the configured
     * language is not misreported as English. Explicit EN/ES/JA
     * prefixes always win over the default.
     */
    fun parse(input: String, defaultLanguage: CommandLanguage = CommandLanguage.ES): ParsedCommand {
        val raw = input.trim().take(Limits.MAX_INPUT_CHARS)
        val text = stripWakeWord(raw)
        val folded = fold(text)
        for (prefix in prefixes) {
            val japanese = prefix.language == CommandLanguage.JA
            val matches = if (japanese) {
                folded.startsWith(prefix.folded)
            } else {
                folded == prefix.folded || folded.startsWith(prefix.folded + " ")
            }
            if (matches) {
                val rest = if (japanese) {
                    text.substring(prefix.folded.length)
                        .trim().trimStart(',', ':', '、', '：', 'て').trim()
                } else {
                    dropWords(text, prefix.folded.split(' ').size)
                }
                return ParsedCommand(prefix.type, rest, raw, prefix.language)
            }
        }
        // Unprefixed Japanese speech is still Japanese: reply in kind.
        val lang = if (text.any { it in '\u3040'..'\u30FF' || it in '\u4E00'..'\u9FFF' }) {
            CommandLanguage.JA
        } else {
            defaultLanguage
        }
        return ParsedCommand(CommandType.NOTE, text, raw, lang)
    }

    private fun dropWords(text: String, count: Int): String {
        var idx = 0
        var dropped = 0
        while (dropped < count && idx < text.length) {
            while (idx < text.length && text[idx].isWhitespace()) idx++
            while (idx < text.length && !text[idx].isWhitespace()) idx++
            dropped++
        }
        return text.substring(idx).trim().trimStart(':', ',').trim()
    }
}
