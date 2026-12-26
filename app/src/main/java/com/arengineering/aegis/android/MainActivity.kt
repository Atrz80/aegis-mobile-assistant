package com.arengineering.aegis.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import com.arengineering.aegis.R
import com.arengineering.aegis.core.MemorySearch
import com.arengineering.aegis.core.AvatarMode
import com.arengineering.aegis.core.LaunchPolicy

/**
 * Avatar-first final UX: after setup, launching starts burst-loop and
 * finishes with no options screen; the floating avatar appears on the
 * wake word / clear command. This activity is only first-run setup
 * (mic, overlay grant, optional model) or settings opened by
 * long-pressing the avatar ([EXTRA_SETTINGS]).
 */
class MainActivity : Activity() {

    private var store: MemoryStore? = null
    private var output: TextView? = null
    private var speaker: AegisSpeaker? = null
    private var avatar: AegisAvatarView? = null
    private var pendingBurstLoop: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { store = MemoryStore(this) }
        // Avatar first: TTS callback must never touch an uninitialised view.
        avatar = AegisAvatarView(this).apply {
            id = R.id.aegis_avatar
            mode = AvatarMode.IDLE
            layoutParams = LinearLayout.LayoutParams(360, 360)
            contentDescription = "AEGIS avatar face"
        }
        runCatching {
            speaker = AegisSpeaker(this) { speaking ->
                runOnUiThread {
                    runCatching {
                        avatar?.mode = if (speaking) AvatarMode.SPEAKING else AvatarMode.IDLE
                    }
                }
            }
        }

        val micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val overlayGranted = runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)
        when (LaunchPolicy.decide(
            setupCompleted = AppSettings(this).setupCompleted(),
            micGranted = micGranted,
            overlayGranted = overlayGranted,
            forceSettings = intent?.getBooleanExtra(EXTRA_SETTINGS, false) == true,
        )) {
            LaunchPolicy.Decision.START_AND_FINISH -> {
                runCatching { ReminderScheduler.rescheduleAll(this) }
                startListening(burstLoop = true)
                finish()
                return
            }
            LaunchPolicy.Decision.SHOW_SETUP -> { showSetup(); return }
            LaunchPolicy.Decision.SHOW_SETTINGS -> Unit
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            id = R.id.aegis_title
            contentDescription = "AEGIS title"
            text = "AEGIS\nAlways-On Executive Guardian & Intelligence System"
            textSize = 20f
        }
        val listenOnce = Button(this).apply {
            id = R.id.aegis_listen_once
            contentDescription = "Listen once for a command"
            text = "Listen once"
            setOnClickListener { startListening(burstLoop = false) }
        }
        val burstLoop = Button(this).apply {
            id = R.id.aegis_burst_loop
            contentDescription = "Start burst loop listening"
            text = "Start burst-loop (say \"Aegis, ...\")"
            setOnClickListener { startListening(burstLoop = true) }
        }
        val stop = Button(this).apply {
            id = R.id.aegis_stop
            contentDescription = "Stop listening service"
            text = "Stop listening"
            setOnClickListener { stopService(Intent(this@MainActivity, AegisService::class.java)) }
        }
        val refresh = Button(this).apply {
            id = R.id.aegis_refresh
            contentDescription = "Refresh memory and tasks list"
            text = "Refresh memory & tasks"
            setOnClickListener { refresh() }
        }
        output = TextView(this).apply {
            id = R.id.aegis_output
            contentDescription = "Memory and delegated tasks"
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // In-app avatar: the fallback when overlay permission is not granted,
        // and a preview of the face that appears over other apps.
        root.addView(title); avatar?.let { root.addView(it) }
        root.addView(listenOnce); root.addView(burstLoop)
        root.addView(stop); root.addView(refresh)
        addOfflineModelControls(root)
        addSearchControls(root)
        addSettingsControls(root)
        addVoiceControls(root)
        addDebugControls(root)
        root.addView(Button(this).apply {
            id = R.id.aegis_overlay_permission
            contentDescription = "Allow avatar over other apps"
            text = "Allow avatar over other apps (optional)"
            setOnClickListener {
                // Special grant: only via system settings, never a popup.
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"),
                        )
                    )
                }.onFailure { output?.text = "Overlay settings unavailable on this device." }
            }
        })
        output?.let { root.addView(it) }
        // Whole screen scrolls: every control stays reachable on small
        // displays (and Espresso scrollTo can bring any of them on screen).
        setContentView(ScrollView(this).apply {
            id = R.id.aegis_scroll
            contentDescription = "AEGIS main screen"
            addView(root)
        })
        runCatching { ReminderScheduler.rescheduleAll(this) }
        runCatching { refresh() }
    }

    /** Minimal first-run setup: mic, overlay grant, optional model, done. */
    private fun showSetup() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            id = R.id.aegis_title
            contentDescription = "AEGIS title"
            text = "AEGIS setup\nAfter this, just say \"Aegis, ...\". Long-press the floating avatar for settings."
            textSize = 20f
        })
        avatar?.let { root.addView(it) }
        output = TextView(this).apply {
            id = R.id.aegis_output
            contentDescription = "Setup status"
        }
        root.addView(Button(this).apply {
            id = R.id.aegis_burst_loop
            contentDescription = "Allow microphone and start listening"
            text = "1. Allow microphone"
            setOnClickListener { startListening(burstLoop = true) }
        })
        root.addView(Button(this).apply {
            id = R.id.aegis_overlay_permission
            contentDescription = "Allow avatar over other apps"
            text = "2. Allow avatar over other apps"
            setOnClickListener {
                runCatching {
                    startActivity(Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ))
                }.onFailure { output?.text = "Overlay settings unavailable on this device." }
            }
        })
        addOfflineModelControls(root)
        root.addView(Button(this).apply {
            id = R.id.aegis_setup_start
            contentDescription = "Finish setup and start AEGIS"
            text = "3. Done — start AEGIS"
            setOnClickListener {
                val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                val overlayOk = runCatching { Settings.canDrawOverlays(this@MainActivity) }
                    .getOrDefault(false)
                if (!mic || !overlayOk) {
                    output?.text = "Still needed:" +
                        (if (!mic) " microphone" else "") +
                        (if (!overlayOk) " avatar-over-apps" else "")
                    return@setOnClickListener
                }
                AppSettings(this@MainActivity).setSetupCompleted(true)
                startListening(burstLoop = true)
                finish()
            }
        })
        root.addView(Button(this).apply {
            id = R.id.aegis_open_settings
            contentDescription = "Open all settings"
            text = "All settings"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, MainActivity::class.java)
                    .putExtra(EXTRA_SETTINGS, true))
            }
        })
        output?.let { root.addView(it) }
        setContentView(ScrollView(this).apply {
            id = R.id.aegis_scroll
            contentDescription = "AEGIS setup screen"
            addView(root)
        })
    }

    /**
     * Offline model download (Vosk ES/JA, on demand, ~40-50 MB).
     * Without it the platform recogniser is the fallback.
     */
    private fun addOfflineModelControls(root: LinearLayout) {
        val manager = OfflineModelManager(this)
        root.addView(Button(this).apply {
            id = R.id.aegis_offline_model
            contentDescription = "Download offline speech model"
            fun label() {
                val tag = AppSettings(this@MainActivity).load().languageTag
                val model = com.arengineering.aegis.core.OfflineModels.forLanguage(tag)
                text = when {
                    model == null -> "Offline model: none for $tag (platform STT)"
                    manager.isInstalled(model) ->
                        "Offline model ready (${model.languageTag}, Vosk)"
                    else -> "Download offline model ${model.languageTag} (~${model.approxSizeMb} MB)"
                }
            }
            label()
            setOnClickListener {
                val tag = AppSettings(this@MainActivity).load().languageTag
                val model = com.arengineering.aegis.core.OfflineModels.forLanguage(tag)
                if (model == null) {
                    output?.text = "No offline model for $tag; platform STT will be used."
                    return@setOnClickListener
                }
                if (manager.isInstalled(model)) { label(); return@setOnClickListener }
                isEnabled = false
                text = "Downloading offline model..."
                Thread {
                    val result = manager.download(model) { percent ->
                        runOnUiThread {
                            if (percent >= 0) text = "Downloading offline model... $percent%"
                        }
                    }
                    runOnUiThread {
                        isEnabled = true
                        label()
                        output?.text = when (result) {
                            is OfflineModelManager.DownloadResult.Ok ->
                                "Offline model ready. Listening now runs on-device (Vosk)."
                            is OfflineModelManager.DownloadResult.Failed ->
                                "Offline model download failed (${result.reason}). " +
                                    "Platform STT remains the fallback."
                        }
                    }
                }.start()
            }
        })
    }

    /** Local memory search (same ranking as the voice SEARCH command). */
    private fun addSearchControls(root: LinearLayout) {
        val query = EditText(this).apply {
            id = R.id.aegis_search_query
            hint = "Search memory"
            contentDescription = "Search memory query"
        }
        root.addView(query)
        root.addView(Button(this).apply {
            id = R.id.aegis_search_button
            text = "Search memory"
            contentDescription = "Search local memory"
            setOnClickListener {
                val hits = MemorySearch.search(
                    store?.allMemory().orEmpty().map {
                        MemorySearch.Entry(it.id, it.kind, it.text, it.createdAtMillis)
                    }, query.text.toString(), limit = 10)
                output?.text = if (hits.isEmpty()) "No matches."
                else hits.joinToString("\n") { "[${it.kind}] ${it.text}" }
            }
        })
    }

    /** Language (STT/TTS), battery guard, spoken confirmations. Persisted. */
    private fun addSettingsControls(root: LinearLayout) {
        val settingsStore = AppSettings(this)
        // Spanish is the default; English and Japanese stay selectable.
        val languages = listOf("es-ES" to "Language: Spanish (default)",
            "en-US" to "Language: English", "ja-JP" to "Language: Japanese")
        root.addView(Button(this).apply {
            id = R.id.aegis_language
            fun label() {
                val tag = settingsStore.load().languageTag
                text = languages.firstOrNull { it.first == tag }?.second ?: "Language: $tag"
            }
            label()
            contentDescription = "Cycle speech language"
            setOnClickListener {
                val current = settingsStore.load()
                val idx = languages.indexOfFirst { it.first == current.languageTag }
                val next = languages[(idx + 1).mod(languages.size)]
                settingsStore.save(current.copy(languageTag = next.first))
                label()
            }
        })
        fun toggle(viewId: Int, labelText: String, initial: Boolean, apply: (Boolean) -> Unit) {
            root.addView(CheckBox(this).apply {
                id = viewId
                text = labelText
                contentDescription = "Toggle: $labelText"
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> apply(checked) }
            })
        }
        val current = settingsStore.load()
        toggle(R.id.aegis_battery_guard, "Battery guard (stop burst-loop when low)", current.batteryGuard) {
            settingsStore.save(settingsStore.load().copy(batteryGuard = it))
        }
        toggle(R.id.aegis_speak_confirmations, "Speak confirmations", current.speakConfirmations) {
            settingsStore.save(settingsStore.load().copy(speakConfirmations = it))
        }
    }

    /**
     * Debug mode: bounded event log (no transcripts/memory/task text),
     * viewable here and exportable via share or app-external file.
     */
    private fun addDebugControls(root: LinearLayout) {
        val settingsStore = AppSettings(this)
        val debugLog = DebugLogStore(this)
        root.addView(CheckBox(this).apply {
            id = R.id.aegis_debug_toggle
            text = "Debug mode (event log)"
            contentDescription = "Enable debug event log"
            isChecked = settingsStore.load().debugEnabled
            setOnCheckedChangeListener { _, checked ->
                settingsStore.save(settingsStore.load().copy(debugEnabled = checked))
                if (checked) debugLog.append("I", "debug", "enabled")
            }
        })
        root.addView(Button(this).apply {
            id = R.id.aegis_debug_view
            text = "View debug log"
            contentDescription = "View debug log"
            setOnClickListener { output?.text = debugLog.tail() }
        })
        root.addView(Button(this).apply {
            id = R.id.aegis_debug_share
            text = "Share / export debug log"
            contentDescription = "Share or export debug log"
            setOnClickListener {
                val exported = debugLog.exportFile()
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "AEGIS debug log")
                    putExtra(Intent.EXTRA_TEXT, debugLog.tail(20_000))
                }
                output?.text = "Exported to: ${exported?.absolutePath ?: "(external storage unavailable)"}"
                runCatching { startActivity(Intent.createChooser(share, "Share AEGIS debug log")) }
            }
        })
        root.addView(Button(this).apply {
            id = R.id.aegis_debug_clear
            text = "Clear debug log"
            contentDescription = "Clear debug log"
            setOnClickListener { debugLog.clear(); output?.text = "Debug log cleared." }
        })
    }

    /** Pitch/rate sliders (0.5x-2.0x), voice cycling, and a spoken test. */
    private fun addVoiceControls(root: LinearLayout) {
        val config = speaker?.config() ?: com.arengineering.aegis.core.VoiceConfig()
        fun slider(labelId: Int, sliderId: Int, label: String, value: Float, apply: (Float) -> Unit) {
            root.addView(TextView(this).apply {
                id = labelId
                contentDescription = "$label label"
                text = label
            })
            root.addView(SeekBar(this).apply {
                id = sliderId
                contentDescription = "$label slider"
                max = 150 // 0..150 -> 0.50..2.00
                progress = ((value - 0.5f) * 100).toInt().coerceIn(0, 150)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) apply(0.5f + p / 100f)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) {}
                })
            })
        }
        slider(R.id.aegis_voice_pitch_label, R.id.aegis_voice_pitch, "Voice pitch", config.pitch) {
            speaker?.let { sp -> sp.updateConfig(sp.config().copy(pitch = it)) }
        }
        slider(R.id.aegis_voice_speed_label, R.id.aegis_voice_speed, "Voice speed", config.rate) {
            speaker?.let { sp -> sp.updateConfig(sp.config().copy(rate = it)) }
        }
        root.addView(Button(this).apply {
            id = R.id.aegis_next_voice
            contentDescription = "Cycle to next text to speech voice"
            text = "Next voice (engine permitting)"
            setOnClickListener {
                val names = speaker?.availableVoiceNames().orEmpty()
                if (names.isEmpty()) {
                    output?.text = "No TTS voices reported yet; default voice will speak."
                    return@setOnClickListener
                }
                val current = speaker?.config()?.voiceName
                val next = names[(names.indexOf(current) + 1).mod(names.size)]
                speaker?.let { sp -> sp.updateConfig(sp.config().copy(voiceName = next)) }
                output?.text = "Voice: $next"
                runCatching { speaker?.speak("At your service.") }
            }
        })
        // Test phrase deliberately has no wake prefix: "Aegis, ..."
        // spoken aloud while burst-loop runs is a self-trigger.
        root.addView(Button(this).apply {
            id = R.id.aegis_test_voice
            contentDescription = "Speak a test phrase"
            text = "Test voice"
            setOnClickListener { runCatching { speaker?.speak("At your service.") } }
        })
    }

    override fun onDestroy() {
        runCatching { speaker?.shutdown() }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MIC) return
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        val pending = pendingBurstLoop
        pendingBurstLoop = null
        if (granted && pending != null) startListening(pending)
        else if (!granted) output?.text =
            "Microphone permission denied. AEGIS cannot listen without it."
    }

    private fun startListening(burstLoop: Boolean) {
        // Mic permission MUST be granted before the mic FGS starts
        // (Android 14/15 throws otherwise). Ask, then start on grant.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            pendingBurstLoop = burstLoop
            val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
            runCatching { requestPermissions(wanted.toTypedArray(), REQUEST_MIC) }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            runCatching {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIF)
            }
        }
        val intent = Intent(this, AegisService::class.java)
            .putExtra(AegisService.EXTRA_BURST_LOOP, burstLoop)
        runCatching { startForegroundService(intent) }
            .onFailure {
                output?.text = "Could not start listening (${it.javaClass.simpleName}). " +
                    "Check microphone permission and try again."
            }
    }

    companion object {
        const val EXTRA_SETTINGS = "aegis_settings"
        private const val REQUEST_MIC = 1
        private const val REQUEST_NOTIF = 2
    }

    private fun refresh() {
        val memory = store?.recentMemory().orEmpty().joinToString("\n") { "[${it.kind}] ${it.text}" }
        val tasks = store?.tasks().orEmpty().joinToString("\n") { "#${it.id} [${it.status}] ${it.text}" }
        output?.text = "MEMORY\n${memory.ifBlank { "(empty)" }}\n\nDELEGATED TASKS\n${tasks.ifBlank { "(empty)" }}"
    }
}
