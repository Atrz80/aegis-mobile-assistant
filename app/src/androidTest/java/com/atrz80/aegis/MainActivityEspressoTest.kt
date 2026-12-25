package com.atrz80.aegis

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withSubstring
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.atrz80.aegis.android.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Instrumented smoke: real device/emulator, real framework. */
@RunWith(AndroidJUnit4::class)
class MainActivityEspressoTest {

    @get:Rule
    val rule = ActivityScenarioRule(MainActivity::class.java)

    @Test fun titleAndControlsVisible() {
        onView(withSubstring("AEGIS")).check(matches(isDisplayed()))
        onView(withText("Listen once")).check(matches(isDisplayed()))
        onView(withSubstring("burst-loop")).check(matches(isDisplayed()))
    }

    @Test fun stopAndRefreshDoNotCrash() {
        onView(withText("Stop listening")).perform(click())
        onView(withText("Refresh memory & tasks")).perform(click())
        onView(withSubstring("MEMORY")).check(matches(isDisplayed()))
    }
}
