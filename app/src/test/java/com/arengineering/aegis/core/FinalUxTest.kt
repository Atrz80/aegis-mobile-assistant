package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression: final UX must not show the options screen after setup. */
class FinalUxTest {
    @Test fun afterSetupLaunchStartsAndFinishes() {
        assertEquals(
            LaunchPolicy.Decision.START_AND_FINISH,
            LaunchPolicy.decide(true, micGranted = true, overlayGranted = true, forceSettings = false),
        )
    }

    @Test fun firstRunOrMissingGrantsShowSetupOnly() {
        assertEquals(LaunchPolicy.Decision.SHOW_SETUP,
            LaunchPolicy.decide(false, true, true, false))
        assertEquals(LaunchPolicy.Decision.SHOW_SETUP,
            LaunchPolicy.decide(true, micGranted = false, overlayGranted = true, forceSettings = false))
        assertEquals(LaunchPolicy.Decision.SHOW_SETUP,
            LaunchPolicy.decide(true, micGranted = true, overlayGranted = false, forceSettings = false))
    }

    @Test fun avatarLongPressOpensSettingsEvenAfterSetup() {
        assertEquals(LaunchPolicy.Decision.SHOW_SETTINGS,
            LaunchPolicy.decide(true, true, true, forceSettings = true))
    }

    @Test fun avatarGestures() {
        assertEquals(AvatarGesture.Kind.TAP, AvatarGesture.classify(120, dragged = false))
        assertEquals(AvatarGesture.Kind.LONG_PRESS, AvatarGesture.classify(500, dragged = false))
        assertEquals(AvatarGesture.Kind.DRAG, AvatarGesture.classify(900, dragged = true))
    }
}
