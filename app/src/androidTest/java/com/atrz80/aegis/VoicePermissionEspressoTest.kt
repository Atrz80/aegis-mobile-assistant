package com.atrz80.aegis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.atrz80.aegis.android.MainActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Explicit voice-button smoke (Pixel crash regression): tapping Listen /
 * burst-loop must never crash, with or without the mic permission.
 *
 * NEVER revoke a runtime permission from inside instrumentation: Android
 * kills the app process when a granted permission is revoked, and the
 * instrumented tests run in that same process, so revokeRuntimePermission
 * crashes the whole suite (that was the process crash here). The
 * no-permission case therefore runs on a fresh install, before anything
 * grants RECORD_AUDIO: CI runs this class first in its own
 * connectedDebugAndroidTest invocation, then the rest of the suite.
 * Granting, by contrast, is safe in-process.
 */
private fun micGranted(): Boolean {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
}

private fun grantMicPermission() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val pkg = ApplicationProvider.getApplicationContext<Context>().packageName
    listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        .forEach { instrumentation.uiAutomation.grantRuntimePermission(pkg, it) }
}

/** Dismiss up to [maxDialogs] sequential system permission dialogs. */
private fun dismissPermissionDialogs(maxDialogs: Int = 3) {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val deny = By.text(Pattern.compile("(?i)don.t allow|deny"))
    repeat(maxDialogs) {
        val shown = device.wait(Until.hasObject(deny), 5_000)
        if (!shown) return
        device.findObject(deny)?.click()
        device.wait(Until.gone(deny), 5_000)
    }
}

@RunWith(AndroidJUnit4::class)
class VoiceWithoutMicPermissionEspressoTest {

    @Test fun listenButtonsWithoutMicPermissionDoNotCrash() {
        // Fresh-install state only; see class doc. In a combined local run
        // where another test already granted the mic, skip instead of
        // revoking (which would kill the instrumentation process). CI
        // runs this class first, alone, so the gate never skips it.
        assumeTrue(
            "RECORD_AUDIO already granted; run this class first on a fresh install",
            !micGranted(),
        )
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.aegis_listen_once)).perform(scrollTo(), click())
            dismissPermissionDialogs()
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))

            onView(withId(R.id.aegis_burst_loop)).perform(scrollTo(), click())
            dismissPermissionDialogs()
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class VoiceWithMicPermissionEspressoTest {

    @Test fun listenButtonsWithMicPermissionDoNotCrash() {
        grantMicPermission()
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.aegis_listen_once)).perform(scrollTo(), click())
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withId(R.id.aegis_stop)).perform(scrollTo(), click())

            onView(withId(R.id.aegis_burst_loop)).perform(scrollTo(), click())
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))
            onView(withId(R.id.aegis_stop)).perform(scrollTo(), click())
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))
        }
    }
}
