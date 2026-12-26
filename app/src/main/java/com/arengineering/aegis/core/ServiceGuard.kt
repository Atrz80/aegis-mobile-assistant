package com.arengineering.aegis.core

/**
 * Pure crash-avoidance decisions for the Android layer (unit-tested).
 *
 * Android 14/15 (targetSdk 35) is strict about microphone foreground
 * services: RECORD_AUDIO must already be granted before startForeground()
 * with the microphone type, the type must be passed explicitly, and a
 * sticky restart from the background can throw
 * ForegroundServiceStartNotAllowedException / SecurityException. The
 * service therefore checks first and stops cleanly instead of crashing.
 */
object ServiceGuard {

    enum class StartDecision { START, STOP_NO_MIC_PERMISSION, STOP_NO_RECOGNIZER }

    fun decideStart(hasMicPermission: Boolean, recognizerAvailable: Boolean): StartDecision = when {
        !hasMicPermission -> StartDecision.STOP_NO_MIC_PERMISSION
        !recognizerAvailable -> StartDecision.STOP_NO_RECOGNIZER
        else -> StartDecision.START
    }

    // SpeechRecognizer error codes (android.speech.SpeechRecognizer).
    const val ERROR_NETWORK_TIMEOUT = 1
    const val ERROR_NETWORK = 2
    const val ERROR_AUDIO = 3
    const val ERROR_SERVER = 4
    const val ERROR_CLIENT = 5
    const val ERROR_SPEECH_TIMEOUT = 6
    const val ERROR_NO_MATCH = 7
    const val ERROR_RECOGNIZER_BUSY = 8
    const val ERROR_INSUFFICIENT_PERMISSIONS = 9
    const val ERROR_TOO_MANY_REQUESTS = 10
    const val ERROR_SERVER_DISCONNECTED = 11
    const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    const val ERROR_LANGUAGE_UNAVAILABLE = 13

    /** Errors retrying will never fix: stop instead of looping/crashing. */
    fun isFatalRecognizerError(error: Int): Boolean = error in setOf(
        ERROR_INSUFFICIENT_PERMISSIONS,
        ERROR_LANGUAGE_NOT_SUPPORTED,
        ERROR_LANGUAGE_UNAVAILABLE,
    )

    /**
     * Quick retry for transient recogniser disconnects (error 11,
     * seen repeatedly on device): retry after a short fixed delay for
     * the first [QUICK_RETRY_LIMIT] consecutive disconnects instead of
     * backing off into a long silent gap. Returns null when the error
     * is not quick-retryable or the limit is exhausted (normal backoff
     * then applies via [extraPauseMs] + BurstPolicy).
     */
    const val QUICK_RETRY_LIMIT = 3
    const val QUICK_RETRY_DELAY_MS = 800L

    fun quickRetryDelayMs(error: Int, consecutiveSameError: Int): Long? =
        if (error == ERROR_SERVER_DISCONNECTED &&
            consecutiveSameError in 1..QUICK_RETRY_LIMIT
        ) QUICK_RETRY_DELAY_MS else null

    /** Busy/too-many-requests need a longer pause than a plain no-match. */
    fun extraPauseMs(error: Int): Long = when (error) {
        ERROR_RECOGNIZER_BUSY, ERROR_TOO_MANY_REQUESTS -> 5_000L
        ERROR_NETWORK, ERROR_NETWORK_TIMEOUT, ERROR_SERVER,
        ERROR_SERVER_DISCONNECTED -> 3_000L
        else -> 0L
    }

    /** Safe one-line label for debug logs: class name only, no message text. */
    fun errorLabel(error: Throwable?): String =
        error?.javaClass?.simpleName?.take(64)?.ifBlank { "Throwable" } ?: "unknown"
}
