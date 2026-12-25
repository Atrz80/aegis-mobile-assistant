package com.atrz80.aegis.android

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Activity creates without crashing and shows the core controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityRobolectricTest {

    @Test fun createsAndShowsControls() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = controller.get()
        assertNotNull(activity)
        val texts = mutableListOf<String>()
        fun walk(view: View) {
            if (view is TextView) texts += view.text?.toString().orEmpty()
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(activity.window.decorView)
        assertTrue(texts.any { it.contains("AEGIS") })
        assertTrue(texts.any { it.contains("Listen once") })
        assertTrue(texts.any { it.contains("Debug mode") })
        controller.pause().stop().destroy()
    }

    @Test fun stopButtonDoesNotCrashWithoutService() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()
        val activity = controller.get()
        var stop: Button? = null
        fun walk(view: View) {
            if (view is Button && view.text?.contains("Stop listening") == true) stop = view
            if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
        walk(activity.window.decorView)
        assertNotNull(stop)
        stop!!.performClick() // must not throw even if service never started
        controller.pause().stop().destroy()
    }
}
