package com.arengineering.aegis.core

/**
 * Configurable speaking voice (pure Kotlin, unit-tested).
 *
 * [pitch] and [rate] map to Android TextToSpeech.setPitch/setSpeechRate
 * (1.0 = engine default). They are clamped to a sane range so a bad stored
 * value can never produce an inaudible or chipmunk voice. [voiceName] is
 * the Android TTS voice name the user picked, or null for the engine
 * default — availability depends on the device's TTS engine and installed
 * voice data, so selection is best-effort at runtime.
 */
data class VoiceConfig(
    val pitch: Float = 1.0f,
    val rate: Float = 1.0f,
    val voiceName: String? = null,
) {
    /** Clamped copy safe to hand to TextToSpeech. */
    fun sanitized(): VoiceConfig = copy(
        pitch = pitch.coerceIn(MIN_PITCH, MAX_PITCH),
        rate = rate.coerceIn(MIN_RATE, MAX_RATE),
        voiceName = voiceName?.trim()?.take(MAX_VOICE_NAME_CHARS)?.ifBlank { null },
    )

    companion object {
        const val MIN_PITCH = 0.5f
        const val MAX_PITCH = 2.0f
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2.0f
        const val MAX_VOICE_NAME_CHARS = 128

        /** Slightly deeper, unhurried "guardian" preset. */
        val GUARDIAN = VoiceConfig(pitch = 0.85f, rate = 0.95f)

        /** Build from persisted values, tolerating missing/corrupt entries. */
        fun fromStored(pitch: Float?, rate: Float?, voiceName: String?): VoiceConfig =
            VoiceConfig(
                pitch = pitch?.takeIf { it.isFinite() } ?: 1.0f,
                rate = rate?.takeIf { it.isFinite() } ?: 1.0f,
                voiceName = voiceName,
            ).sanitized()
    }
}
