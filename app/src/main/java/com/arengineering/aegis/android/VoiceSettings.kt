package com.arengineering.aegis.android

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.arengineering.aegis.core.SpeechOutput
import com.arengineering.aegis.core.VoiceConfig
import java.util.Locale

/** Persists [VoiceConfig] in SharedPreferences (three small values). */
class VoiceSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): VoiceConfig = VoiceConfig.fromStored(
        pitch = if (prefs.contains(KEY_PITCH)) prefs.getFloat(KEY_PITCH, 1f) else null,
        rate = if (prefs.contains(KEY_RATE)) prefs.getFloat(KEY_RATE, 1f) else null,
        voiceName = prefs.getString(KEY_VOICE, null),
    )

    fun save(config: VoiceConfig) {
        val clean = config.sanitized()
        prefs.edit()
            .putFloat(KEY_PITCH, clean.pitch)
            .putFloat(KEY_RATE, clean.rate)
            .apply {
                if (clean.voiceName == null) remove(KEY_VOICE)
                else putString(KEY_VOICE, clean.voiceName)
            }
            .apply()
    }

    companion object {
        private const val PREFS = "aegis-voice"
        private const val KEY_PITCH = "pitch"
        private const val KEY_RATE = "rate"
        private const val KEY_VOICE = "voice_name"
    }
}

/**
 * Thin TextToSpeech wrapper applying the user's [VoiceConfig].
 *
 * Honest limits: available voices depend on the device's TTS engine and
 * downloaded voice data. Pitch/rate always apply; a named voice applies
 * only if the engine still offers it, otherwise the default voice speaks.
 * [onSpeakingChanged] lets the avatar animate its mouth while speaking.
 */
class AegisSpeaker(
    context: Context,
    private val onSpeakingChanged: (Boolean) -> Unit = {},
) : SpeechOutput {
    private val appContextForSettings = context.applicationContext
    private val settings = VoiceSettings(context)
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    init {
        // TTS engine may be missing/broken: never crash on init.
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                runCatching {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) {
                        applyConfig()
                        pending?.let { speak(it) }
                        pending = null
                    }
                }
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) =
                    runCatching { onSpeakingChanged(true) }.let { }
                override fun onDone(utteranceId: String?) =
                    runCatching { onSpeakingChanged(false) }.let { }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) =
                    runCatching { onSpeakingChanged(false) }.let { }
            })
        }.onFailure { ready = false; tts = null }
    }

    fun config(): VoiceConfig = settings.load()

    fun updateConfig(config: VoiceConfig) {
        settings.save(config)
        if (ready) applyConfig()
    }

    /** Voice names the engine offers right now (empty until TTS is ready). */
    fun availableVoiceNames(): List<String> =
        if (ready) runCatching { tts?.voices?.map { it.name }?.sorted().orEmpty() }
            .getOrDefault(emptyList()) else emptyList()

    override fun speak(text: String) {
        val clean = text.trim().take(MAX_SPOKEN_CHARS)
        if (clean.isEmpty()) return
        if (!ready) {
            pending = clean // speak once the engine finishes initialising
            return
        }
        runCatching {
            applyConfig()
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        }
    }

    override fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    private fun applyConfig() {
        runCatching { applyConfigUnsafe() }
    }

    private fun applyConfigUnsafe() {
        val engine = tts ?: return
        val config = settings.load()
        engine.setPitch(config.pitch)
        engine.setSpeechRate(config.rate)
        // Locale: es-ES by default, en-US/ja-JP if selected; if the
        // engine lacks that voice data it reports it and we keep default.
        val tag = AppSettings(appContextForSettings).load().languageTag
        val result = engine.setLanguage(Locale.forLanguageTag(tag))
        if (result == TextToSpeech.LANG_MISSING_DATA ||
            result == TextToSpeech.LANG_NOT_SUPPORTED) {
            DebugLogStore(appContextForSettings)
                .append("W", "tts", "locale $tag unsupported by engine")
        }
        val wanted: Voice? = config.voiceName?.let { name ->
            runCatching { engine.voices }.getOrNull()?.firstOrNull { it.name == name }
        }
        if (wanted != null) engine.voice = wanted
        // else: keep engine default voice; pitch/rate still apply.
    }

    companion object {
        private const val UTTERANCE_ID = "aegis-utterance"
        private const val MAX_SPOKEN_CHARS = 500
    }
}
