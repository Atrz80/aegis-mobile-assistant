package com.arengineering.aegis.android

import android.content.Context
import android.provider.Settings
import com.arengineering.aegis.core.AvatarMode
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression (owner, 2026-12-26): invisible overlay trapped all touches.
 * Without overlay permission, show() must add no window at all; hiding
 * must leave no window attached.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AvatarOverlayRobolectricTest {

    @Test fun noPermissionNoWindowAndHideLeavesNothing() {
        val context = RuntimeEnvironment.getApplication()
        // Robolectric default: overlay permission not granted.
        assertFalse(Settings.canDrawOverlays(context))

        val overlay = AvatarOverlay(context)
        assertFalse(overlay.show(AvatarMode.LISTENING))
        assertFalse(overlay.isShowing)

        overlay.setMode(AvatarMode.HIDDEN)
        overlay.hide()
        overlay.destroy()
        assertFalse(overlay.isShowing)
    }
}
