package com.atrz80.aegis

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Light UI Automator smoke: launch the app by package and see its UI.
 * Kept deliberately tiny (one test) so the instrumented suite stays fast.
 */
@RunWith(AndroidJUnit4::class)
class AegisUiAutomatorTest {

    @Test fun launchesAndShowsTitle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertNotNull(launch)
        launch!!.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(launch)
        val found = device.wait(Until.hasObject(By.textContains("AEGIS")), 5_000)
        assertTrue("AEGIS title not visible after launch", found)
    }
}
