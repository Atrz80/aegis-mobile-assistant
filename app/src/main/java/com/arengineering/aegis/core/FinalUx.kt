package com.arengineering.aegis.core

/**
 * Final UX policy (pure, unit-tested): the floating avatar is the
 * primary UI. The options screen exists only for first-run setup
 * (permissions / overlay grant / optional model download) and when
 * explicitly opened from the avatar (long-press). After setup, a
 * launcher tap starts burst-loop listening and finishes immediately;
 * the avatar appears on wake word / clear command and hides after
 * the existing 20 s idle rule (AvatarController).
 */
object LaunchPolicy {
    enum class Decision { SHOW_SETUP, SHOW_SETTINGS, START_AND_FINISH }

    fun decide(
        setupCompleted: Boolean,
        micGranted: Boolean,
        overlayGranted: Boolean,
        forceSettings: Boolean,
    ): Decision = when {
        forceSettings -> Decision.SHOW_SETTINGS
        // Overlay is required for the avatar-first UX; without it the
        // user would see nothing, so setup must explain/grant it.
        !setupCompleted || !micGranted || !overlayGranted -> Decision.SHOW_SETUP
        else -> Decision.START_AND_FINISH
    }
}

/** Avatar touch classification: drag moves, tap invokes, long-press opens settings. */
object AvatarGesture {
    enum class Kind { TAP, LONG_PRESS, DRAG }
    const val LONG_PRESS_MS = 500L

    fun classify(durationMs: Long, dragged: Boolean): Kind = when {
        dragged -> Kind.DRAG
        durationMs >= LONG_PRESS_MS -> Kind.LONG_PRESS
        else -> Kind.TAP
    }
}
