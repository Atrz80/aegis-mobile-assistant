package com.arengineering.aegis.core

/**
 * Single voice-session state machine (pure Kotlin, time injected).
 *
 * Why this exists: on device the voice loop "jumped constantly and did
 * weird things". The causes were structural, not recogniser quality:
 *
 * 1. **No single owner of the loop.** Every recogniser callback
 *    (result, error, salvage) scheduled another burst, pending
 *    runnables were never cancelled, and a second start command began
 *    a parallel loop. Stale callbacks from a dead recogniser could
 *    schedule bursts forever, so loops multiplied.
 * 2. **Mic reopened while TTS was still speaking.** The next burst
 *    started ~1 s after a command regardless of the spoken
 *    confirmation, so the recogniser heard AEGIS's own voice
 *    (echo partials/finals, errors 7/11 from TTS audio, and — when a
 *    search result was read back — clear-command-shaped echo that
 *    could re-trigger and re-store).
 * 3. **Avatar flapping.** Every addressed partial re-showed the
 *    listening face (Vosk/platform partials fire many times a second),
 *    and the handler forced IDLE immediately after queueing TTS, so
 *    the face flipped LISTENING -> THINKING -> SPEAKING -> IDLE ->
 *    SPEAKING -> IDLE for one command.
 *
 * The fix is one state machine that owns the microphone:
 *
 * ```
 * IDLE --requestStartBurst--> LISTENING --onFinal--> PROCESSING
 *  ^                            |  onError               |
 *  |                            v                        v
 *  +----------- IDLE <----------+            onSpeakingStarted
 *  ^                                                 |
 *  +-- onSpeakingFinished (+ echo guard) <--- SPEAKING (mic muted)
 * ```
 *
 * Rules:
 * - Only IDLE may start a burst, and only once: duplicate starts are
 *   refused, so loops cannot multiply. Each burst gets a generation
 *   number; callbacks carrying a stale generation are ignored and
 *   must not schedule anything.
 * - While SPEAKING (and for [echoGuardMs] after), the mic is muted:
 *   no burst may start. The caller schedules the next burst from the
 *   speaking-finished event, not from the command handler.
 * - Echo suppression: a final/partial that matches the last spoken
 *   line within [echoWindowMs] of speaking finishing is AEGIS hearing
 *   itself (recogniser latency/buffered audio) and is dropped before
 *   the wake gate ever sees it.
 * - Partials: only the first addressed partial per burst may show the
 *   listening face; the rest of the partial storm is debounced away,
 *   so the indicator is stable.
 *
 * [ModeDebouncer] additionally coalesces rapid avatar mode flips.
 * Time is injected so tests simulate echo/partials/errors with no
 * sleeping, no microphone and no real voice.
 */
enum class SessionState { IDLE, LISTENING, PROCESSING, SPEAKING }

enum class PartialDecision {
    /** First addressed partial of this burst: show listening face. */
    SHOW_LISTENING,

    /** Ambient, stale, muted or debounced partial: do nothing. */
    IGNORE,
}

enum class FinalDecision {
    /** Current burst, not echo: hand to the wake gate / parser. */
    PROCESS,

    /** Callback from a dead burst: ignore, schedule nothing. */
    IGNORE_STALE,

    /** AEGIS heard its own TTS: drop it, store nothing. */
    IGNORE_ECHO,

    /** Final arrived outside LISTENING (duplicate/late): ignore. */
    IGNORE_NOT_LISTENING,
}

class VoiceSession(
    val echoGuardMs: Long = ECHO_GUARD_MS,
    val echoWindowMs: Long = ECHO_WINDOW_MS,
) {
    var state: SessionState = SessionState.IDLE
        private set

    /** Current burst generation; callbacks must carry this to count. */
    var generation: Int = 0
        private set

    private var partialShownForGeneration: Int = -1
    private var lastSpokenNormalized: String? = null
    private var speakingFinishedAtMillis: Long = Long.MIN_VALUE
    private var micMutedUntilMillis: Long = Long.MIN_VALUE
    private var speakingToken: Int = 0

    /** Mic must stay closed: TTS playing or echo guard still running. */
    fun micMuted(nowMillis: Long): Boolean =
        state == SessionState.SPEAKING || nowMillis < micMutedUntilMillis

    /**
     * Milliseconds until a burst may start, 0 when it may start now,
     * or null while SPEAKING (the finish event drives scheduling;
     * TTS duration is not known up front).
     */
    fun millisUntilMicFree(nowMillis: Long): Long? = when {
        state == SessionState.SPEAKING -> null
        nowMillis < micMutedUntilMillis -> micMutedUntilMillis - nowMillis
        else -> 0L
    }

    /**
     * Start the one and only burst. Returns its generation, or null
     * when refused (already listening/processing/speaking, or the
     * echo guard is still muting the mic). Refusal is what stops
     * duplicate loops from double taps and stale schedulers.
     */
    fun requestStartBurst(nowMillis: Long): Int? {
        if (state != SessionState.IDLE) return null
        if (nowMillis < micMutedUntilMillis) return null
        generation++
        state = SessionState.LISTENING
        return generation
    }

    /**
     * A recogniser partial. Only the first addressed, non-echo
     * partial of the current burst shows the listening face; Vosk and
     * platform partials arrive many times a second and must not make
     * the avatar jump.
     */
    fun onPartial(generation: Int, text: String, nowMillis: Long): PartialDecision {
        if (generation != this.generation || state != SessionState.LISTENING) {
            return PartialDecision.IGNORE
        }
        if (partialShownForGeneration == generation) return PartialDecision.IGNORE
        if (!WakeGate.isAddressedOrClear(text)) return PartialDecision.IGNORE
        if (isEcho(text, nowMillis)) return PartialDecision.IGNORE
        partialShownForGeneration = generation
        return PartialDecision.SHOW_LISTENING
    }

    /**
     * A recogniser final (or a salvaged partial after error 7/6).
     * Moves LISTENING -> PROCESSING; the caller must then either
     * [onSpeakingStarted] or [onProcessingDone].
     */
    fun onFinal(generation: Int, text: String, nowMillis: Long): FinalDecision {
        if (generation != this.generation) return FinalDecision.IGNORE_STALE
        if (state != SessionState.LISTENING) return FinalDecision.IGNORE_NOT_LISTENING
        if (isEcho(text, nowMillis)) {
            state = SessionState.IDLE
            return FinalDecision.IGNORE_ECHO
        }
        state = SessionState.PROCESSING
        return FinalDecision.PROCESS
    }

    /**
     * A recogniser error for [generation]. True when it belonged to
     * the current burst (now IDLE; caller applies backoff). Stale
     * errors return false and must schedule nothing — that is how
     * dead recognisers used to keep extra loops alive.
     */
    fun onError(generation: Int): Boolean {
        if (generation != this.generation || state != SessionState.LISTENING) {
            return false
        }
        state = SessionState.IDLE
        return true
    }

    /** Command handled with nothing to say: PROCESSING -> IDLE. */
    fun onProcessingDone() {
        if (state == SessionState.PROCESSING) state = SessionState.IDLE
    }

    /**
     * TTS is about to speak [text]: mute the mic BEFORE audio starts
     * (not when the engine's onStart fires) and remember the line for
     * echo suppression. Returns a token for [onSpeakingFinished] so a
     * watchdog and the real TTS callback cannot double-finish.
     */
    fun onSpeakingStarted(text: String, nowMillis: Long): Int {
        speakingToken++
        state = SessionState.SPEAKING
        lastSpokenNormalized = normalize(text)
        speakingFinishedAtMillis = Long.MIN_VALUE
        return speakingToken
    }

    /**
     * TTS finished (real callback or watchdog, whichever first; the
     * other is a no-op). Mic stays muted for the echo guard so the
     * tail/reverb of AEGIS's own voice is never recognised.
     */
    fun onSpeakingFinished(token: Int, nowMillis: Long): Boolean {
        if (state != SessionState.SPEAKING || token != speakingToken) return false
        state = SessionState.IDLE
        speakingFinishedAtMillis = nowMillis
        micMutedUntilMillis = nowMillis + echoGuardMs
        return true
    }

    /** Finish the current utterance (TTS callback without a token). */
    fun onSpeakingFinished(nowMillis: Long): Boolean =
        onSpeakingFinished(speakingToken, nowMillis)

    /**
     * True when [heard] is AEGIS hearing its own last spoken line:
     * during SPEAKING, or within [echoWindowMs] after it finished
     * (recogniser latency means the echo final can land seconds
     * later, after the mic legitimately reopened). Matching is
     * folded/punctuation-free: equality, containment, or >=80% token
     * overlap. A genuinely repeated command inside the window is
     * already blocked by the wake gate's cooldown/duplicates, so
     * dropping it here costs nothing.
     */
    fun isEcho(heard: String, nowMillis: Long): Boolean {
        val spoken = lastSpokenNormalized ?: return false
        if (spoken.isEmpty()) return false
        val inWindow = state == SessionState.SPEAKING ||
            (speakingFinishedAtMillis != Long.MIN_VALUE &&
                nowMillis - speakingFinishedAtMillis <= echoWindowMs)
        if (!inWindow) return false
        val heardNorm = normalize(heard)
        if (heardNorm.isEmpty()) return false
        if (heardNorm == spoken) return true
        if (minOf(heardNorm.length, spoken.length) >= 4 &&
            (heardNorm.contains(spoken) || spoken.contains(heardNorm))
        ) {
            return true
        }
        val heardTokens = heardNorm.split(' ').toSet()
        val spokenTokens = spoken.split(' ').toSet()
        val smaller = minOf(heardTokens.size, spokenTokens.size)
        if (smaller < 2) return false
        val overlap = heardTokens.intersect(spokenTokens).size
        return overlap * 5 >= smaller * 4 // >= 80% of the smaller side
    }

    /** Service stopping: forget everything, invalidate callbacks. */
    fun stop() {
        state = SessionState.IDLE
        generation++
        speakingToken++
        partialShownForGeneration = -1
        lastSpokenNormalized = null
        speakingFinishedAtMillis = Long.MIN_VALUE
        micMutedUntilMillis = Long.MIN_VALUE
    }

    companion object {
        /** Mic stays closed this long after TTS ends (tail/reverb). */
        const val ECHO_GUARD_MS = 700L

        /** Echo finals are recognised as echo for this long after TTS. */
        const val ECHO_WINDOW_MS = 4_000L

        /**
         * Watchdog estimate for spoken [text] when the TTS engine
         * never reports done (missing engine, fake output in tests):
         * ~75 ms/char plus a base, bounded so the loop can neither
         * reopen mid-sentence nor stall. The real onDone normally
         * finishes first.
         */
        fun estimatedSpeechMs(text: String): Long =
            (900L + text.trim().length * 75L).coerceIn(1_200L, 12_000L)

        /** Folded, punctuation-free, single-spaced form for matching. */
        fun normalize(text: String): String =
            CommandParser.fold(text)
                .replace(Regex("""[^\p{L}\p{N} ]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
    }
}

/**
 * Coalesces rapid avatar mode flips into a stable indicator.
 *
 * A mode must dwell [minDwellMs] before the next one replaces it,
 * except SPEAKING and HIDDEN which apply immediately (the mouth must
 * move when audio starts; hiding must never lag). Rapid sequences
 * like LISTENING -> THINKING -> SPEAKING therefore paint LISTENING
 * then SPEAKING, never a one-frame THINKING flicker. [offer] returns
 * the mode to paint now, or null when debounced; the caller calls
 * [flush] after [millisUntilFlush] to paint the pending mode.
 */
class ModeDebouncer(val minDwellMs: Long = MIN_DWELL_MS) {
    var displayed: AvatarMode? = null
        private set

    private var displayedAtMillis: Long = Long.MIN_VALUE
    private var pending: AvatarMode? = null

    fun offer(mode: AvatarMode, nowMillis: Long): AvatarMode? {
        if (mode == displayed) {
            pending = null
            return null
        }
        val immediate = displayed == null ||
            mode == AvatarMode.SPEAKING || mode == AvatarMode.HIDDEN ||
            nowMillis - displayedAtMillis >= minDwellMs
        if (!immediate) {
            pending = mode
            return null
        }
        displayed = mode
        displayedAtMillis = nowMillis
        pending = null
        return mode
    }

    /** Paint the pending mode if its dwell has elapsed. */
    fun flush(nowMillis: Long): AvatarMode? {
        val next = pending ?: return null
        if (nowMillis - displayedAtMillis < minDwellMs) return null
        displayed = next
        displayedAtMillis = nowMillis
        pending = null
        return next
    }

    /** Milliseconds until [flush] can paint, or null if nothing pending. */
    fun millisUntilFlush(nowMillis: Long): Long? {
        if (pending == null) return null
        return maxOf(0L, minDwellMs - (nowMillis - displayedAtMillis))
    }

    fun reset() {
        displayed = null
        displayedAtMillis = Long.MIN_VALUE
        pending = null
    }

    companion object {
        const val MIN_DWELL_MS = 500L
    }
}
