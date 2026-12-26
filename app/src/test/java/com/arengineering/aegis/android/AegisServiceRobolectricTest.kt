package com.arengineering.aegis.android

import android.Manifest
import android.app.Service
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Regression test for the Pixel crash: starting the mic foreground
 * service without RECORD_AUDIO must stop cleanly, never throw, and
 * never be sticky (background mic restart is blocked on Android 14/15).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AegisServiceRobolectricTest {

    @Test fun noMicPermissionStopsCleanlyNotSticky() {
        val controller = Robolectric.buildService(AegisService::class.java).create()
        val service = controller.get()
        shadowOf(service.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val result = service.onStartCommand(
            Intent(service, AegisService::class.java), 0, 1,
        )
        assertEquals(Service.START_NOT_STICKY, result)
        controller.destroy()
    }

    @Test fun destroyWithoutStartDoesNotCrash() {
        val controller = Robolectric.buildService(AegisService::class.java).create()
        controller.destroy() // lateinit-free teardown must not throw
    }
}
