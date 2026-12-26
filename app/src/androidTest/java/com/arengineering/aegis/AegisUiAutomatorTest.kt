package com.arengineering.aegis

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
 * Matches the title by resource ID (text "AEGIS" is not unique) and
 * finishes the activity afterwards so no second MainActivity instance
 * lingers for the Espresso tests.
 */
@RunWith(AndroidJUnit4::class)
class AegisUiAutomatorTest {

    @Test fun launchesAndShowsTitle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertNotNull(launch)
        launch!!.addFlags(
            android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK or
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        )
        context.startActivity(launch)
        val title = By.res(context.packageName, "aegis_title")
        val found = device.wait(Until.hasObject(title), 5_000)
        assertTrue("AEGIS title not visible after launch", found)
        device.pressBack()
        device.wait(Until.gone(title), 5_000)
    }
}
