package com.arengineering.aegis.android

import android.content.Context
import com.arengineering.aegis.core.AegisSettings
import com.arengineering.aegis.core.AvatarPosition
import com.arengineering.aegis.core.DebugLog
import java.io.File

/** Persists [AegisSettings] (four small values) in SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): AegisSettings = AegisSettings.fromStored(
        languageTag = prefs.getString(KEY_LANG, null),
        batteryGuard = if (prefs.contains(KEY_BATTERY)) prefs.getBoolean(KEY_BATTERY, true) else null,
        speak = if (prefs.contains(KEY_SPEAK)) prefs.getBoolean(KEY_SPEAK, true) else null,
        debug = if (prefs.contains(KEY_DEBUG)) prefs.getBoolean(KEY_DEBUG, false) else null,
    )

    fun save(settings: AegisSettings) {
        val clean = settings.sanitized()
        prefs.edit()
            .putString(KEY_LANG, clean.languageTag)
            .putBoolean(KEY_BATTERY, clean.batteryGuard)
            .putBoolean(KEY_SPEAK, clean.speakConfirmations)
            .putBoolean(KEY_DEBUG, clean.debugEnabled)
            .apply()
    }

    /** Persisted floating-avatar position; null = default corner. */
    fun loadAvatarPosition(): AvatarPosition? =
        AvatarPosition.decode(prefs.getString(KEY_AVATAR_POS, null))

    /** First-run setup done: launcher then goes avatar-first. */
    fun setupCompleted(): Boolean = prefs.getBoolean(KEY_SETUP_DONE, false)
    fun setSetupCompleted(done: Boolean) {
        prefs.edit().putBoolean(KEY_SETUP_DONE, done).apply()
    }

    fun saveAvatarPosition(position: AvatarPosition) {
        prefs.edit().putString(KEY_AVATAR_POS, position.encode()).apply()
    }

    companion object {
        private const val PREFS = "aegis-settings"
        private const val KEY_LANG = "language_tag"
        private const val KEY_BATTERY = "battery_guard"
        private const val KEY_SPEAK = "speak_confirmations"
        private const val KEY_DEBUG = "debug_enabled"
        private const val KEY_AVATAR_POS = "avatar_position"
        private const val KEY_SETUP_DONE = "setup_completed"
    }
}

/**
 * App-private debug log file with bounded rotation (one backup).
 * Events only — never transcripts/memory/task text (see core DebugLog).
 * [exportFile] copies it to the app-specific external folder so the user
 * (or their assistant, via share/file access) can read it; the share
 * button in MainActivity sends the same text through ACTION_SEND.
 */
class DebugLogStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "aegis-debug.log")

    @Synchronized
    fun append(level: String, tag: String, message: String) {
        runCatching {
            if (!AppSettings(appContext).load().debugEnabled) return
            if (file.exists() && file.length() > DebugLog.MAX_FILE_BYTES) {
                val backup = File(appContext.filesDir, "aegis-debug.log.1")
                backup.delete()
                file.renameTo(backup)
            }
            val entry = DebugLog.Entry(System.currentTimeMillis(), level, tag, message)
            file.appendText(entry.format() + "\n")
        }
    }

    fun tail(maxChars: Int = 4_000): String = runCatching {
        if (!file.exists()) "(debug log empty)"
        else file.readText().takeLast(maxChars)
    }.getOrDefault("(debug log unreadable)")

    /** Copy to app-specific external storage; returns the exported file. */
    fun exportFile(): File? = runCatching {
        val dir = appContext.getExternalFilesDir(null) ?: return null
        val out = File(dir, "aegis-debug.log")
        out.writeText(tail(DebugLog.MAX_FILE_BYTES.toInt()))
        out
    }.getOrNull()

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
        runCatching { File(appContext.filesDir, "aegis-debug.log.1").delete() }
    }
}
