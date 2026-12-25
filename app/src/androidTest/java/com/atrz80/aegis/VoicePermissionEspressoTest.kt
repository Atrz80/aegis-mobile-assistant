package com.atrz80.aegis

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withSubstring
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.atrz80.aegis.android.MainActivity
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Explicit voice-button smoke (Pixel crash regression): tapping Listen /
 * burst-loop must never crash, with or without the mic permission.
 * Permissions are set via UiAutomation before launch (minSdk 29+), so no
 * extra test dependency is needed.
 */
private fun setMicPermission(granted: Boolean) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val pkg = ApplicationProvider.getApplicationContext<android.content.Context>().packageName
    val automation = instrumentation.uiAutomation
    listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        .forEach { permission ->
            if (granted) automation.grantRuntimePermission(pkg, permission)
            else automation.revokeRuntimePermission(pkg, permission)
        }
}

@RunWith(AndroidJUnit4::class)
class VoiceWithoutMicPermissionEspressoTest {

    @Test fun listenButtonsWithoutMicPermissionDoNotCrash() {
        setMicPermission(granted = false)
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Listen once")).perform(click())
            // System permission dialog appears; dismiss it without granting.
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
            onView(withSubstring("AEGIS")).check(matches(isDisplayed()))

            onView(withSubstring("burst-loop")).perform(click())
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
            onView(withSubstring("AEGIS")).check(matches(isDisplayed()))
        }
    }
}

@RunWith(AndroidJUnit4::class)
class VoiceWithMicPermissionEspressoTest {

    @Test fun listenButtonsWithMicPermissionDoNotCrash() {
        setMicPermission(granted = true)
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withText("Listen once")).perform(click())
            onView(withSubstring("AEGIS")).check(matches(isDisplayed()))
            onView(withText("Stop listening")).perform(click())

            onView(withSubstring("burst-loop")).perform(click())
            onView(withSubstring("AEGIS")).check(matches(isDisplayed()))
            onView(withText("Stop listening")).perform(click())
            onView(withSubstring("AEGIS")).check(matches(isDisplayed()))
        }
    }
}
