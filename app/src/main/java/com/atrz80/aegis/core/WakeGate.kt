package com.atrz80.aegis.core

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
 * Recogniser variants: Spanish STT regularly hears "Aegis" as ejis/egis.
 * Those spellings count as the wake word *at the start* only, which
 * keeps false positives rare (nobody starts ambient sentences with them).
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
        if (!addressed && !followUp) return WakeDecision.IGNORE_NO_WAKE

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
        private val WAKE_SPELLINGS = listOf(
            "aegis", "ejis", "egis", "aeguis", "eguís", "アエギス",
        )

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
