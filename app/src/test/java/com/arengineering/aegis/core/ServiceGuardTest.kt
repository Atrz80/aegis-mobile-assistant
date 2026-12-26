package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceGuardTest {

    @Test fun noMicPermissionStopsBeforeForeground() {
        assertEquals(
            ServiceGuard.StartDecision.STOP_NO_MIC_PERMISSION,
            ServiceGuard.decideStart(hasMicPermission = false, recognizerAvailable = true),
        )
        // Permission check wins even if recognizer is also missing.
        assertEquals(
            ServiceGuard.StartDecision.STOP_NO_MIC_PERMISSION,
            ServiceGuard.decideStart(hasMicPermission = false, recognizerAvailable = false),
        )
    }

    @Test fun noRecognizerStops() {
        assertEquals(
            ServiceGuard.StartDecision.STOP_NO_RECOGNIZER,
            ServiceGuard.decideStart(hasMicPermission = true, recognizerAvailable = false),
        )
    }

    @Test fun grantedAndAvailableStarts() {
        assertEquals(
            ServiceGuard.StartDecision.START,
            ServiceGuard.decideStart(hasMicPermission = true, recognizerAvailable = true),
        )
    }

    @Test fun fatalRecognizerErrors() {
        assertTrue(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_INSUFFICIENT_PERMISSIONS))
        assertTrue(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_LANGUAGE_NOT_SUPPORTED))
        assertTrue(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_LANGUAGE_UNAVAILABLE))
        assertFalse(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_NO_MATCH))
        assertFalse(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_SPEECH_TIMEOUT))
        assertFalse(ServiceGuard.isFatalRecognizerError(999))
    }

    @Test fun busyAndNetworkBackOffLonger() {
        assertTrue(ServiceGuard.extraPauseMs(ServiceGuard.ERROR_RECOGNIZER_BUSY) > 0)
        assertTrue(ServiceGuard.extraPauseMs(ServiceGuard.ERROR_NETWORK) > 0)
        assertEquals(0L, ServiceGuard.extraPauseMs(ServiceGuard.ERROR_NO_MATCH))
    }

    @Test fun errorLabelIsClassNameOnly() {
        assertEquals("SecurityException", ServiceGuard.errorLabel(SecurityException("secret text")))
        assertEquals("unknown", ServiceGuard.errorLabel(null))
    }

    @Test fun serverDisconnectedQuickRetriesThenBacksOff() {
        // Error 11 seen repeatedly on device: retry fast a few times
        // instead of backing off into a long dead gap, then give up
        // to normal backoff so a dead recogniser cannot spin.
        for (n in 1..ServiceGuard.QUICK_RETRY_LIMIT) {
            assertEquals(
                ServiceGuard.QUICK_RETRY_DELAY_MS,
                ServiceGuard.quickRetryDelayMs(ServiceGuard.ERROR_SERVER_DISCONNECTED, n),
            )
        }
        org.junit.Assert.assertNull(
            ServiceGuard.quickRetryDelayMs(
                ServiceGuard.ERROR_SERVER_DISCONNECTED,
                ServiceGuard.QUICK_RETRY_LIMIT + 1,
            ),
        )
        org.junit.Assert.assertNull(ServiceGuard.quickRetryDelayMs(ServiceGuard.ERROR_NO_MATCH, 1))
        assertTrue(ServiceGuard.extraPauseMs(ServiceGuard.ERROR_SERVER_DISCONNECTED) > 0)
    }
}
