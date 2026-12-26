package com.arengineering.aegis

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.PerformException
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
import com.arengineering.aegis.android.MainActivity
import org.junit.Assert.fail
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
 *
 * Focus flake: tapping a voice button raises the system permission
 * dialog, which steals window focus from the activity. Espresso then
 * fails the *next* click/check with NoMatchingViewException /
 * RootViewWithoutFocus ("window focus = false") if focus has not come
 * back yet after the dialog is dismissed, especially on a slow
 * emulator. All clicks here therefore go through [robustClick]: wait
 * for window focus, dismiss any permission dialog first, retry the
 * Espresso click, and fall back to a UiAutomator click (which does not
 * need the activity window to hold Espresso focus).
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

private fun device(): UiDevice =
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

/**
 * Dismiss up to [maxDialogs] sequential system permission dialogs.
 * Returns true if at least one dialog was actually dismissed, which
 * also proves the tap that raised it landed.
 */
private fun dismissPermissionDialogs(maxDialogs: Int = 3, waitMs: Long = 5_000): Boolean {
    val deny = By.text(Pattern.compile("(?i)don.t allow|deny"))
    var dismissed = false
    repeat(maxDialogs) {
        if (!device().wait(Until.hasObject(deny), waitMs)) return dismissed
        device().findObject(deny)?.click()
        device().wait(Until.gone(deny), 5_000)
        dismissed = true
    }
    return dismissed
}

/** Poll until the activity window holds focus again (or time out). */
private fun waitForWindowFocus(
    scenario: ActivityScenario<MainActivity>,
    timeoutMs: Long = 10_000,
): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        var focused = false
        scenario.onActivity { focused = it.window.decorView.hasWindowFocus() }
        if (focused) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            return true
        }
        Thread.sleep(200)
    }
    return false
}

/**
 * Click [viewId] (resource name [resName]) tolerating permission-dialog
 * focus theft: dismiss dialogs, wait for focus, try Espresso, and on
 * NoMatchingView/Perform failure either accept the click if it raised
 * a dialog (tap landed) or fall back to UiAutomator, retrying the
 * whole sequence a few times before failing.
 */
private fun robustClick(
    scenario: ActivityScenario<MainActivity>,
    viewId: Int,
    resName: String,
) {
    val pkg = ApplicationProvider.getApplicationContext<Context>().packageName
    var lastError: Throwable? = null
    repeat(3) {
        // A leftover dialog from a previous tap owns focus; clear it.
        dismissPermissionDialogs(waitMs = 1_500)
        waitForWindowFocus(scenario)
        try {
            onView(withId(viewId)).perform(scrollTo(), click())
            return
        } catch (e: NoMatchingViewException) {
            lastError = e
        } catch (e: PerformException) {
            lastError = e
        }
        // The Espresso click may still have landed and raised the
        // permission dialog, which is what stole focus. If so, done.
        if (dismissPermissionDialogs(waitMs = 2_000)) return
        // UiAutomator fallback: works without Espresso window focus.
        val target = device().wait(Until.findObject(By.res(pkg, resName)), 5_000)
        if (target != null) { target.click()
            device().waitForIdle(2_000)
            return
        }
        Thread.sleep(500)
    }
    fail("Could not click $resName after retries: $lastError")
}

/** Title visibility with the same focus/dialog tolerance as clicks. */
private fun assertTitleDisplayed(scenario: ActivityScenario<MainActivity>) {
    var lastError: Throwable? = null
    repeat(3) {
        dismissPermissionDialogs(waitMs = 1_500)
        waitForWindowFocus(scenario)
        try {
            onView(withId(R.id.aegis_title)).perform(scrollTo())
                .check(matches(isDisplayed()))
            return
        } catch (e: NoMatchingViewException) {
            lastError = e
        } catch (e: PerformException) {
            lastError = e
        } catch (e: AssertionError) {
            lastError = e
        }
        Thread.sleep(500)
    }
    fail("Title not displayed after retries: $lastError")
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
        ActivityScenario.launch<MainActivity>(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(MainActivity.EXTRA_SETTINGS, true)).use { scenario ->
            robustClick(scenario, R.id.aegis_listen_once, "aegis_listen_once")
            dismissPermissionDialogs()
            assertTitleDisplayed(scenario)

            robustClick(scenario, R.id.aegis_burst_loop, "aegis_burst_loop")
            dismissPermissionDialogs()
            assertTitleDisplayed(scenario)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class VoiceWithMicPermissionEspressoTest {

    @Test fun listenButtonsWithMicPermissionDoNotCrash() {
        grantMicPermission()
        ActivityScenario.launch<MainActivity>(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(MainActivity.EXTRA_SETTINGS, true)).use { scenario ->
            robustClick(scenario, R.id.aegis_listen_once, "aegis_listen_once")
            assertTitleDisplayed(scenario)
            robustClick(scenario, R.id.aegis_stop, "aegis_stop")

            robustClick(scenario, R.id.aegis_burst_loop, "aegis_burst_loop")
            assertTitleDisplayed(scenario)
            robustClick(scenario, R.id.aegis_stop, "aegis_stop")
            assertTitleDisplayed(scenario)
        }
    }
}
