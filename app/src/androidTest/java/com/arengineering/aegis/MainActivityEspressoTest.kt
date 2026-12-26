package com.arengineering.aegis

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.action.ViewActions.click
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.action.ViewActions.scrollTo
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.assertion.ViewAssertions.matches
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.matcher.ViewMatchers.withId
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.matcher.ViewMatchers.withSubstring
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arengineering.aegis.android.MainActivity
import org.hamcrest.Matchers.allOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented smoke: real device/emulator, real framework.
 * Views are matched by unique ID only: substring matchers were ambiguous
 * ("AEGIS" and "burst-loop" each appear in several views' text).
 */
@RunWith(AndroidJUnit4::class)
class MainActivityEspressoTest {

    @get:Rule
    val rule = ActivityScenarioRule<MainActivity>(Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(MainActivity.EXTRA_SETTINGS, true))

    @Test fun titleAndControlsVisible() {
        onView(withId(R.id.aegis_title)).check(matches(isDisplayed()))
        onView(withId(R.id.aegis_avatar)).check(matches(isDisplayed()))
        onView(withId(R.id.aegis_listen_once)).check(matches(isDisplayed()))
        onView(withId(R.id.aegis_burst_loop)).check(matches(isDisplayed()))
    }

    @Test fun stopAndRefreshDoNotCrash() {
        onView(withId(R.id.aegis_stop)).perform(scrollTo(), click())
        onView(withId(R.id.aegis_refresh)).perform(scrollTo(), click())
        onView(allOf(withId(R.id.aegis_output), withSubstring("MEMORY")))
            .perform(scrollTo())
            .check(matches(isDisplayed()))
    }
}
