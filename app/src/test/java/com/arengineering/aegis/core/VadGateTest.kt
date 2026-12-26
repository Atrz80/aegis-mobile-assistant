package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VadGateTest {

    private val ambientBroadband = FrameStats(rms = 0.05f, zeroCrossingRate = 0.45f)
    private val steadyHum = FrameStats(rms = 0.04f, zeroCrossingRate = 0.005f)
    private val quietRoom = FrameStats(rms = 0.01f, zeroCrossingRate = 0.1f)
    private val speech = FrameStats(rms = 0.12f, zeroCrossingRate = 0.12f)

    /** Owner regression 2026-12-26: any noise kept the mic on. */
    @Test fun ambientNoiseNeverStartsRecognizerOrKeepsMicOn() {
        for (noise in listOf(ambientBroadband, steadyHum, quietRoom)) {
            val gate = DutyCycleVad()
            var now = 0L
            var sleeps = 0
            var action = VadAction.NONE
            repeat(500) {
                action = gate.feed(noise, now)
                if (action == VadAction.SLEEP_MIC) {
                    sleeps++
                    now += DutyCycleVad.SLEEP_MS
                    assertEquals(VadAction.START_PROBE, gate.tick(now))
                }
                now += 100
                if (action == VadAction.GIVE_UP) return@repeat
            }
            assertEquals("noise=$noise", 0, gate.recognizerStarts)
            assertTrue("mic must duty-cycle off, sleeps=$sleeps", sleeps > 0)
            assertEquals(DutyCycleVad.State.DONE, gate.state)
        }
    }

    @Test fun speechStartsRecognizerOnceThenSilenceStopsIt() {
        val gate = DutyCycleVad()
        var now = 0L
        var action = VadAction.NONE
        repeat(EnergyVad.REQUIRED_SPEECH_FRAMES) {
            action = gate.feed(speech, now); now += 100
        }
        assertEquals(VadAction.START_RECOGNIZER, action)
        assertEquals(1, gate.recognizerStarts)
        repeat(EnergyVad.SILENCE_FRAMES) {
            action = gate.feed(quietRoom, now); now += 100
        }
        assertEquals(VadAction.STOP_RECOGNIZER, action)
    }

    @Test fun singleNoiseBlipDoesNotTrigger() {
        val gate = DutyCycleVad()
        assertEquals(VadAction.NONE, gate.feed(speech, 0))
        assertEquals(VadAction.NONE, gate.feed(ambientBroadband, 100))
        assertEquals(VadAction.NONE, gate.feed(speech, 200))
        assertEquals(0, gate.recognizerStarts)
    }

    @Test fun longSpeechIsCapped() {
        val gate = DutyCycleVad()
        var now = 0L
        repeat(EnergyVad.REQUIRED_SPEECH_FRAMES) { gate.feed(speech, now); now += 100 }
        var action = VadAction.NONE
        while (action != VadAction.STOP_RECOGNIZER && now < 30_000) {
            action = gate.feed(speech, now); now += 100
        }
        assertEquals(VadAction.STOP_RECOGNIZER, action)
        assertTrue(now <= DutyCycleVad.MAX_SPEECH_MS + 1_000)
    }
}
