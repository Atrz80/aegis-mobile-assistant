package com.arengineering.aegis.core

/**
 * Final UX policy (pure, unit-tested): the floating avatar is the
 * primary UI. The options screen exists only for first-run setup
 * (microphone / optional model download) and when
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
        forceSettings: Boolean,
    ): Decision = when {
        forceSettings -> Decision.SHOW_SETTINGS
        // Overlay (SYSTEM_ALERT_WINDOW) is OPTIONAL: sideloaded builds
        // hit Android restricted-settings friction for it, so setup
        // must complete without it. AvatarSurfacePolicy falls back to
        // an Android Bubble, then to the notification.
        !setupCompleted || !micGranted -> Decision.SHOW_SETUP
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

/** Where the floating avatar is shown; overlay never required. */
object AvatarSurfacePolicy {
    enum class Surface { OVERLAY, BUBBLE, NOTIFICATION }
    fun decide(overlayGranted: Boolean, bubblesAllowed: Boolean): Surface = when {
        overlayGranted -> Surface.OVERLAY
        bubblesAllowed -> Surface.BUBBLE
        else -> Surface.NOTIFICATION
    }
    /** Bubble/notification avatar only while the face is visible. */
    fun shouldPost(mode: AvatarMode): Boolean = mode != AvatarMode.HIDDEN
}
