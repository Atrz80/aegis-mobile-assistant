package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceConfigTest {

    @Test fun defaultsAreEngineNeutral() {
        val c = VoiceConfig().sanitized()
        assertEquals(1.0f, c.pitch)
        assertEquals(1.0f, c.rate)
        assertNull(c.voiceName)
    }

    @Test fun pitchAndRateClamped() {
        val c = VoiceConfig(pitch = 99f, rate = 0.01f).sanitized()
        assertEquals(VoiceConfig.MAX_PITCH, c.pitch)
        assertEquals(VoiceConfig.MIN_RATE, c.rate)
        val d = VoiceConfig(pitch = -1f, rate = 99f).sanitized()
        assertEquals(VoiceConfig.MIN_PITCH, d.pitch)
        assertEquals(VoiceConfig.MAX_RATE, d.rate)
    }

    @Test fun inRangeValuesUntouched() {
        val c = VoiceConfig(pitch = 0.85f, rate = 1.4f, voiceName = "en-us-x-voice").sanitized()
        assertEquals(0.85f, c.pitch)
        assertEquals(1.4f, c.rate)
        assertEquals("en-us-x-voice", c.voiceName)
    }

    @Test fun blankVoiceNameBecomesNullAndLongNameBounded() {
        assertNull(VoiceConfig(voiceName = "   ").sanitized().voiceName)
        val long = VoiceConfig(voiceName = "v".repeat(500)).sanitized()
        assertEquals(VoiceConfig.MAX_VOICE_NAME_CHARS, long.voiceName!!.length)
    }

    @Test fun fromStoredToleratesMissingAndCorrupt() {
        assertEquals(VoiceConfig(), VoiceConfig.fromStored(null, null, null))
        val c = VoiceConfig.fromStored(Float.NaN, Float.POSITIVE_INFINITY, null)
        assertEquals(1.0f, c.pitch)
        assertEquals(1.0f, c.rate)
        val d = VoiceConfig.fromStored(0.8f, 1.2f, "voice-a")
        assertEquals(0.8f, d.pitch)
        assertEquals(1.2f, d.rate)
        assertEquals("voice-a", d.voiceName)
    }
}
