package com.arengineering.aegis.core

/** What the on-screen avatar is doing. HIDDEN = service latent, waiting. */
enum class AvatarMode { HIDDEN, LISTENING, THINKING, SPEAKING, IDLE }

/**
 * Pure-Kotlin avatar visibility/state logic (no Android types, unit-tested).
 *
 * Rules: invoking AEGIS shows the avatar. Listening/speaking count as
 * interaction, so it never vanishes mid-sentence. Once interaction stops,
 * it auto-hides after [hideAfterMillis] (default 20 s). Hiding only hides
 * the face — the listening service stays latent waiting for the wake word.
 * Time is injected ([nowMillis] params) so tests need no sleeping.
 */
class AvatarController(val hideAfterMillis: Long = DEFAULT_HIDE_AFTER_MS) {

    var mode: AvatarMode = AvatarMode.HIDDEN
        private set

    private var lastInteractionMillis: Long = Long.MIN_VALUE

    val isVisible: Boolean get() = mode != AvatarMode.HIDDEN

    init {
        require(hideAfterMillis > 0) { "hideAfterMillis must be positive" }
    }

    /** Wake word heard / button pressed: show the face, listening. */
    fun onInvoked(nowMillis: Long) {
        mode = AvatarMode.LISTENING
        lastInteractionMillis = nowMillis
    }

    fun onListening(nowMillis: Long) = interact(AvatarMode.LISTENING, nowMillis)
    fun onThinking(nowMillis: Long) = interact(AvatarMode.THINKING, nowMillis)
    fun onSpeaking(nowMillis: Long) = interact(AvatarMode.SPEAKING, nowMillis)

    /** Speech/activity finished: stay visible, start the hide countdown. */
    fun onIdle(nowMillis: Long) {
        if (isVisible) {
            mode = AvatarMode.IDLE
            lastInteractionMillis = nowMillis
        }
    }

    /** Any user interaction (tap, new utterance) resets the countdown. */
    fun onInteraction(nowMillis: Long) {
        if (isVisible) lastInteractionMillis = nowMillis
    }

    /**
     * Advance time. Returns true if this tick hid the avatar.
     * Active modes (listening/thinking/speaking) never auto-hide; their
     * start already stamped [lastInteractionMillis], and [onIdle] restamps
     * it when activity ends, so the 20 s runs from the end of interaction.
     */
    fun tick(nowMillis: Long): Boolean {
        if (mode != AvatarMode.IDLE) return false
        if (nowMillis - lastInteractionMillis >= hideAfterMillis) {
            mode = AvatarMode.HIDDEN
            return true
        }
        return false
    }

    fun hideNow() {
        mode = AvatarMode.HIDDEN
    }

    /** Milliseconds until auto-hide, or null when not counting down. */
    fun millisUntilHide(nowMillis: Long): Long? =
        if (mode == AvatarMode.IDLE) {
            maxOf(0L, hideAfterMillis - (nowMillis - lastInteractionMillis))
        } else {
            null
        }

    private fun interact(newMode: AvatarMode, nowMillis: Long) {
        mode = newMode
        lastInteractionMillis = nowMillis
    }

    companion object {
        const val DEFAULT_HIDE_AFTER_MS = 20_000L
    }
}
