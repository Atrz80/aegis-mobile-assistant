package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarStateTest {

    @Test fun startsHidden() {
        val c = AvatarController()
        assertEquals(AvatarMode.HIDDEN, c.mode)
        assertFalse(c.isVisible)
        assertFalse(c.tick(1_000_000L))
    }

    @Test fun invocationShowsListening() {
        val c = AvatarController()
        c.onInvoked(1_000L)
        assertEquals(AvatarMode.LISTENING, c.mode)
        assertTrue(c.isVisible)
    }

    @Test fun hidesAfter20SecondsIdle() {
        val c = AvatarController()
        c.onInvoked(0L)
        c.onIdle(5_000L)
        assertFalse(c.tick(24_999L)) // 19.999 s idle: still there
        assertTrue(c.isVisible)
        assertTrue(c.tick(25_000L)) // exactly 20 s idle: gone
        assertEquals(AvatarMode.HIDDEN, c.mode)
    }

    @Test fun neverHidesWhileSpeakingOrListening() {
        val c = AvatarController()
        c.onInvoked(0L)
        assertFalse(c.tick(10_000_000L))
        c.onSpeaking(10_000_000L)
        assertFalse(c.tick(20_000_000L))
        assertEquals(AvatarMode.SPEAKING, c.mode)
        // Countdown runs from the END of speech, not its start.
        c.onIdle(20_000_000L)
        assertFalse(c.tick(20_019_999L))
        assertTrue(c.tick(20_020_000L))
    }

    @Test fun interactionResetsCountdown() {
        val c = AvatarController()
        c.onInvoked(0L)
        c.onIdle(0L)
        c.onInteraction(19_000L) // tap at 19 s
        assertFalse(c.tick(38_999L))
        assertTrue(c.tick(39_000L))
    }

    @Test fun reinvocationAfterHideShowsAgain() {
        val c = AvatarController()
        c.onInvoked(0L); c.onIdle(0L)
        assertTrue(c.tick(20_000L))
        c.onInvoked(30_000L)
        assertEquals(AvatarMode.LISTENING, c.mode)
        c.onIdle(31_000L)
        assertFalse(c.tick(50_999L))
        assertTrue(c.tick(51_000L))
    }

    @Test fun idleWhenHiddenDoesNotShow() {
        val c = AvatarController()
        c.onIdle(1_000L)
        assertEquals(AvatarMode.HIDDEN, c.mode)
    }

    @Test fun millisUntilHideOnlyWhenIdle() {
        val c = AvatarController()
        assertNull(c.millisUntilHide(0L))
        c.onInvoked(0L)
        assertNull(c.millisUntilHide(0L))
        c.onIdle(10_000L)
        assertEquals(20_000L, c.millisUntilHide(10_000L))
        assertEquals(5_000L, c.millisUntilHide(25_000L))
        assertEquals(0L, c.millisUntilHide(99_000L))
    }

    @Test fun customHideDelayRespected() {
        val c = AvatarController(hideAfterMillis = 5_000L)
        c.onInvoked(0L); c.onIdle(0L)
        assertFalse(c.tick(4_999L))
        assertTrue(c.tick(5_000L))
    }
}
