package com.arengineering.aegis.core

/**
 * Strict wake-word gate for burst-loop mode (pure logic, unit-tested).
 *
 * Why this exists: the first burst-loop accepted the wake word anywhere
 * in an utterance and stored ambient speech as notes, so in a lived-in
 * room the avatar kept activating on conversation that was never
 * addressed to AEGIS. The gate fixes that with four rules:
 *
 * 1. **Prefix only.** In burst mode an utterance counts only when it
 *    *starts* with the wake word (optionally after oye/hola/hey/ok).
 *    "Aegis" mentioned mid-sentence is conversation, not a command.
 *    Ambient speech without the prefix — including NOTE-shaped speech
 *    ("apunta que...", "comprar pan") — is ignored, never stored.
 *    One deliberate exception, from a real on-device log where Spanish
 *    STT mangled the wake word and every command died as
 *    IGNORE_NO_WAKE: a *clear command verb* at the start
 *    (recuerda/recuérdame/delega/busca + content) is accepted without
 *    the wake word. NOTE verbs (apunta/nota) stay ambient-ignored.
 * 2. **Wake-only opens a follow-up window.** Saying just "Aegis" shows
 *    the listening face and accepts the next utterance without a prefix
 *    for [FOLLOW_UP_WINDOW_MS], then the window closes.
 * 3. **Cooldown.** After an accepted command, new activations are
 *    ignored for [COOLDOWN_MS] so the tail of one sentence (or the
 *    spoken confirmation echoing back) cannot retrigger the avatar.
 * 4. **Duplicate suppression.** The recogniser sometimes re-emits the
 *    same transcript; an identical accepted transcript inside
 *    [DUPLICATE_WINDOW_MS] is ignored.
 *
 * Listen-once mode bypasses the gate entirely: the user tapped a button,
 * that tap *is* the invocation, and unprefixed speech is a note there.
 *
 * Recogniser variants: Spanish STT regularly hears "Aegis" as
 * ejis/egis/ayis/aeguis/eguis/águis. Those spellings count as the wake
 * word *at the start* only (optionally after oye/ok/hey), which keeps
 * false positives rare (nobody starts ambient sentences with them).
 * Time is injected so tests need no sleeping.
 */
enum class WakeDecision {
    /** Addressed command: parse and act on it. */
    ACCEPT,

    /** Wake word alone: show listening face, open follow-up window. */
    WAKE_ONLY,

    /** No wake prefix (ambient speech): ignore, store nothing. */
    IGNORE_NO_WAKE,

    /** Inside post-command cooldown: ignore. */
    IGNORE_COOLDOWN,

    /** Same transcript re-emitted by the recogniser: ignore. */
    IGNORE_DUPLICATE,
}

class WakeGate(
    val cooldownMs: Long = COOLDOWN_MS,
    val followUpWindowMs: Long = FOLLOW_UP_WINDOW_MS,
    val duplicateWindowMs: Long = DUPLICATE_WINDOW_MS,
) {
    private var followUpUntilMillis: Long = Long.MIN_VALUE
    private var cooldownUntilMillis: Long = Long.MIN_VALUE
    private var lastAcceptedFolded: String? = null
    private var lastAcceptedAtMillis: Long = Long.MIN_VALUE

    /** True while a wake-only follow-up window is open at [nowMillis]. */
    fun followUpOpen(nowMillis: Long): Boolean = nowMillis < followUpUntilMillis

    fun inCooldown(nowMillis: Long): Boolean = nowMillis < cooldownUntilMillis

    /**
     * Milliseconds until the cooldown ends (0 when not cooling down).
     * The service must not start a burst before this elapses: a burst
     * started inside the cooldown would consume a legitimate next
     * command only for [decide] to discard it as IGNORE_COOLDOWN.
     * That is exactly what happened on the emulator — the "Guardado."
     * watchdog (~1.5 s) plus the burst pause (~1 s) reopened the mic
     * at ~2.5 s, inside the 3 s cooldown, so the search command was
     * eaten, its read-back never spoken, and the following echo was
     * then accepted as a fresh clear command and re-stored.
     */
    fun millisUntilCooldownEnd(nowMillis: Long): Long =
        if (inCooldown(nowMillis)) cooldownUntilMillis - nowMillis else 0L

    /** Forget all gate state (service restart / explicit stop). */
    fun reset() {
        followUpUntilMillis = Long.MIN_VALUE
        cooldownUntilMillis = Long.MIN_VALUE
        lastAcceptedFolded = null
        lastAcceptedAtMillis = Long.MIN_VALUE
    }

    /**
     * Decide what burst-loop mode should do with [heard] at [nowMillis].
     * Only [WakeDecision.ACCEPT] utterances may be parsed/stored, and
     * only ACCEPT/WAKE_ONLY may show the avatar face.
     */
    fun decide(heard: String, nowMillis: Long): WakeDecision {
        val folded = CommandParser.fold(heard).trim()
            .trimStart('¿', '¡', '"', '\'').trim()
        if (folded.isEmpty()) return WakeDecision.IGNORE_NO_WAKE

        val wake = wakePrefixLength(folded)
        val addressed = wake != null
        val followUp = followUpOpen(nowMillis)
        val clearCommand = !addressed && isClearCommand(folded)
        if (!addressed && !followUp && !clearCommand) {
            return WakeDecision.IGNORE_NO_WAKE
        }

        if (addressed && isWakeOnly(folded, wake!!)) {
            // Wake-only is an invocation, not a command: it must work
            // even right after a command (user wants attention again),
            // but it does not reset the duplicate/cooldown bookkeeping.
            followUpUntilMillis = nowMillis + followUpWindowMs
            return WakeDecision.WAKE_ONLY
        }

        if (inCooldown(nowMillis)) return WakeDecision.IGNORE_COOLDOWN

        if (folded == lastAcceptedFolded &&
            nowMillis - lastAcceptedAtMillis < duplicateWindowMs
        ) {
            return WakeDecision.IGNORE_DUPLICATE
        }

        lastAcceptedFolded = folded
        lastAcceptedAtMillis = nowMillis
        cooldownUntilMillis = nowMillis + cooldownMs
        followUpUntilMillis = Long.MIN_VALUE // window consumed by the command
        return WakeDecision.ACCEPT
    }

    private fun isWakeOnly(folded: String, wakeLength: Int): Boolean =
        folded.substring(wakeLength).trim()
            .trim(',', ':', '-', '、', '：', '.', '。', '!', '?').isBlank()

    companion object {
        const val COOLDOWN_MS = 3_000L
        const val FOLLOW_UP_WINDOW_MS = 8_000L
        const val DUPLICATE_WINDOW_MS = 10_000L

        // Optional attention words before the wake word, folded form.
        private val LEAD_INS = listOf("oye", "hola", "hey", "ok", "okay", "ねえ")
        // Wake spellings a recogniser plausibly emits, folded form.
        // Folded forms (águis folds to aguis). Order longest-first is
        // not required: boundaryAfter rejects partial-token matches.
        private val WAKE_SPELLINGS = listOf(
            "aegis", "ejis", "egis", "ayis", "aeguis", "eguis", "aguis",
            "アエギス",
        )

        // Clear imperative command verbs (folded) accepted in burst
        // mode without a wake word when followed by actual content.
        // NOTE verbs (apunta/nota) are deliberately absent: ambient
        // note-shaped speech must never be stored.
        private val CLEAR_COMMAND_VERBS = listOf(
            "recuerdame", "recuerda", "delega", "busca",
        )

        /**
         * True when [folded] starts with a clear command verb followed
         * by content ("recuerda comprar pilas", "busca el estuche").
         * The bare verb alone is not a command.
         */
        fun isClearCommand(folded: String): Boolean {
            for (verb in CLEAR_COMMAND_VERBS) {
                if (folded.startsWith(verb) && boundaryAfter(folded, verb.length)) {
                    val rest = folded.substring(verb.length)
                        .trim().trim(',', ':', '-', '、', '：').trim()
                    if (rest.isNotBlank()) return true
                }
            }
            return false
        }

        /** True when [heard] is addressed (wake prefix) or a clear command. */
        fun isAddressedOrClear(heard: String): Boolean {
            val folded = CommandParser.fold(heard).trim()
                .trimStart('¿', '¡', '"', '\'').trim()
            return wakePrefixLength(folded) != null || isClearCommand(folded)
        }

        /**
         * True when [heard] carries an actual command, not just the
         * wake word: wake prefix + remainder, or a clear command verb.
         * Used to salvage a partial transcript when the recogniser then
         * errors out (error 7) instead of delivering a final result.
         */
        fun hasCommandContent(heard: String): Boolean {
            val folded = CommandParser.fold(heard).trim()
                .trimStart('¿', '¡', '"', '\'').trim()
            if (isClearCommand(folded)) return true
            val wake = wakePrefixLength(folded) ?: return false
            return folded.substring(wake).trim()
                .trim(',', ':', '-', '、', '：', '.', '。', '!', '?')
                .isNotBlank()
        }

        /**
         * Pick the recogniser hypothesis most likely addressed to
         * AEGIS: the first with a wake prefix or clear command verb,
         * else the first non-blank. Spanish STT often ranks a mangled
         * wake word first and a usable spelling second.
         */
        fun bestHypothesis(hypotheses: List<String>): String? {
            val clean = hypotheses.map { it.trim() }.filter { it.isNotEmpty() }
            return clean.firstOrNull { isAddressedOrClear(it) } ?: clean.firstOrNull()
        }

        /**
         * Length of the wake prefix in [folded] (already folded via
         * [CommandParser.fold]), or null when the utterance does not
         * *start* with the wake word. The wake word must be a whole
         * token: "aegisxyz" and "... aegis ..." do not count.
         */
        fun wakePrefixLength(folded: String): Int? {
            var rest = folded
            var consumed = 0
            for (lead in LEAD_INS) {
                if (rest.startsWith(lead) && boundaryAfter(rest, lead.length)) {
                    val after = rest.substring(lead.length).trimStart(' ', ',', '、')
                    consumed += rest.length - after.length
                    rest = after
                    break
                }
            }
            for (wake in WAKE_SPELLINGS) {
                val foldedWake = CommandParser.fold(wake)
                if (rest.startsWith(foldedWake) && boundaryAfter(rest, foldedWake.length)) {
                    return consumed + foldedWake.length
                }
            }
            return null
        }

        /** True when [heard] starts with the wake word (strict prefix). */
        fun hasWakePrefix(heard: String): Boolean =
            wakePrefixLength(CommandParser.fold(heard).trim()) != null

        private fun boundaryAfter(text: String, index: Int): Boolean {
            if (index >= text.length) return true
            val c = text[index]
            return c.isWhitespace() || c in ",:.-、：。!?¿¡" ||
                c in '\u3040'..'\u30FF' || c in '\u4E00'..'\u9FFF'
        }
    }
}
