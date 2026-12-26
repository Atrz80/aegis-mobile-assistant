package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression (owner, 2026-12-26): invisible avatar overlay blocked all
 * screen touches. Hidden / permission-less states must have no window,
 * and the window must be exactly avatar-sized, never full-screen.
 */
class OverlayWindowPolicyTest {

    @Test fun hiddenAvatarHasNoWindow() {
        assertFalse(OverlayWindowPolicy.shouldHaveWindow(AvatarMode.HIDDEN, true))
        assertTrue(OverlayWindowPolicy.mustRemoveWindow(AvatarMode.HIDDEN, true))
    }

    @Test fun missingOverlayPermissionNeverAddsWindow() {
        for (mode in AvatarMode.entries) {
            assertFalse(
                "$mode without permission must not add a window",
                OverlayWindowPolicy.shouldHaveWindow(mode, canDrawOverlays = false),
            )
            assertTrue(OverlayWindowPolicy.mustRemoveWindow(mode, false))
        }
    }

    @Test fun visibleModesWithPermissionShowAvatar() {
        for (mode in listOf(
            AvatarMode.LISTENING, AvatarMode.THINKING,
            AvatarMode.SPEAKING, AvatarMode.IDLE,
        )) {
            assertTrue(OverlayWindowPolicy.shouldHaveWindow(mode, true))
            assertFalse(OverlayWindowPolicy.mustRemoveWindow(mode, true))
        }
    }

    @Test fun windowIsExactlyAvatarSizedNeverFullScreen() {
        assertEquals(120, OverlayWindowPolicy.sizePx(1f))
        assertEquals(360, OverlayWindowPolicy.sizePx(3f))
        assertTrue(OverlayWindowPolicy.sizePx(0f) >= 1)
        // Outside touches pass through; avatar itself stays touchable.
        assertTrue(OverlayWindowPolicy.passOutsideTouches)
        assertTrue(OverlayWindowPolicy.avatarTouchable)
    }
}
