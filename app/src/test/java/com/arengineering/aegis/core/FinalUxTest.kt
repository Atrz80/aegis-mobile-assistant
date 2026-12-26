package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression: final UX must not show the options screen after setup. */
class FinalUxTest {
    @Test fun afterSetupLaunchStartsAndFinishes() {
        assertEquals(
            LaunchPolicy.Decision.START_AND_FINISH,
            LaunchPolicy.decide(true, micGranted = true, forceSettings = false),
        )
    }

    @Test fun firstRunOrMissingGrantsShowSetupOnly() {
        assertEquals(LaunchPolicy.Decision.SHOW_SETUP,
            LaunchPolicy.decide(false, micGranted = true, forceSettings = false))
        assertEquals(LaunchPolicy.Decision.SHOW_SETUP,
            LaunchPolicy.decide(true, micGranted = false, forceSettings = false))
    }

    @Test fun avatarLongPressOpensSettingsEvenAfterSetup() {
        assertEquals(LaunchPolicy.Decision.SHOW_SETTINGS,
            LaunchPolicy.decide(true, micGranted = true, forceSettings = true))
    }

    // Regression (owner, 2026-12-26): restricted-settings overlay
    // permission must never block setup/start or be re-asked.
    @Test fun setupCompletesWithoutOverlay() {
        assertEquals(AvatarSurfacePolicy.Surface.BUBBLE,
            AvatarSurfacePolicy.decide(overlayGranted = false, bubblesAllowed = true))
        assertEquals(AvatarSurfacePolicy.Surface.NOTIFICATION,
            AvatarSurfacePolicy.decide(overlayGranted = false, bubblesAllowed = false))
        assertEquals(AvatarSurfacePolicy.Surface.OVERLAY,
            AvatarSurfacePolicy.decide(overlayGranted = true, bubblesAllowed = false))
        assertEquals(false, AvatarSurfacePolicy.shouldPost(AvatarMode.HIDDEN))
        assertEquals(true, AvatarSurfacePolicy.shouldPost(AvatarMode.LISTENING))
    }

    @Test fun avatarGestures() {
        assertEquals(AvatarGesture.Kind.TAP, AvatarGesture.classify(120, dragged = false))
        assertEquals(AvatarGesture.Kind.LONG_PRESS, AvatarGesture.classify(500, dragged = false))
        assertEquals(AvatarGesture.Kind.DRAG, AvatarGesture.classify(900, dragged = true))
    }
}
