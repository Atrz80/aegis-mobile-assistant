package com.atrz80.aegis.android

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
import com.atrz80.aegis.core.MemorySearch
import com.atrz80.aegis.core.AvatarMode

/**
 * Minimal, dependency-free UI: start/stop listening, and see local memory
 * and the delegated-task queue. Deliberately plain so the skeleton compiles
 * without a UI framework; swap in Compose when polishing.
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

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "AEGIS\nAlways-On Executive Guardian & Intelligence System"
            textSize = 20f
        }
        val listenOnce = Button(this).apply {
            text = "Listen once"
            setOnClickListener { startListening(burstLoop = false) }
        }
        val burstLoop = Button(this).apply {
            text = "Start burst-loop (say \"Aegis, ...\")"
            setOnClickListener { startListening(burstLoop = true) }
        }
        val stop = Button(this).apply {
            text = "Stop listening"
            setOnClickListener { stopService(Intent(this@MainActivity, AegisService::class.java)) }
        }
        val refresh = Button(this).apply {
            text = "Refresh memory & tasks"
            setOnClickListener { refresh() }
        }
        output = TextView(this).apply {
            contentDescription = "Memory and delegated tasks"
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // In-app avatar: the fallback when overlay permission is not granted,
        // and a preview of the face that appears over other apps.
        root.addView(title); avatar?.let { root.addView(it) }
        root.addView(listenOnce); root.addView(burstLoop)
        root.addView(stop); root.addView(refresh)
        addSearchControls(root)
        addSettingsControls(root)
        addVoiceControls(root)
        addDebugControls(root)
        root.addView(Button(this).apply {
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
        root.addView(ScrollView(this@MainActivity).apply { output?.let { addView(it) } })
        setContentView(root)
        runCatching { ReminderScheduler.rescheduleAll(this) }
        runCatching { refresh() }
    }

    /** Local memory search (same ranking as the voice SEARCH command). */
    private fun addSearchControls(root: LinearLayout) {
        val query = EditText(this).apply {
            hint = "Search memory"
            contentDescription = "Search memory query"
        }
        root.addView(query)
        root.addView(Button(this).apply {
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
        val languages = listOf("" to "Language: device default",
            "es-ES" to "Language: Spanish", "en-US" to "Language: English",
            "ja-JP" to "Language: Japanese")
        root.addView(Button(this).apply {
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
        fun toggle(labelText: String, initial: Boolean, apply: (Boolean) -> Unit) {
            root.addView(CheckBox(this).apply {
                text = labelText
                contentDescription = labelText
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> apply(checked) }
            })
        }
        val current = settingsStore.load()
        toggle("Battery guard (stop burst-loop when low)", current.batteryGuard) {
            settingsStore.save(settingsStore.load().copy(batteryGuard = it))
        }
        toggle("Speak confirmations", current.speakConfirmations) {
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
            text = "Debug mode (event log)"
            contentDescription = "Enable debug event log"
            isChecked = settingsStore.load().debugEnabled
            setOnCheckedChangeListener { _, checked ->
                settingsStore.save(settingsStore.load().copy(debugEnabled = checked))
                if (checked) debugLog.append("I", "debug", "enabled")
            }
        })
        root.addView(Button(this).apply {
            text = "View debug log"
            contentDescription = "View debug log"
            setOnClickListener { output?.text = debugLog.tail() }
        })
        root.addView(Button(this).apply {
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
            text = "Clear debug log"
            contentDescription = "Clear debug log"
            setOnClickListener { debugLog.clear(); output?.text = "Debug log cleared." }
        })
    }

    /** Pitch/rate sliders (0.5x-2.0x), voice cycling, and a spoken test. */
    private fun addVoiceControls(root: LinearLayout) {
        val config = speaker?.config() ?: com.atrz80.aegis.core.VoiceConfig()
        fun slider(label: String, value: Float, apply: (Float) -> Unit) {
            root.addView(TextView(this).apply { text = label })
            root.addView(SeekBar(this).apply {
                contentDescription = label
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
        slider("Voice pitch", config.pitch) {
            speaker?.let { sp -> sp.updateConfig(sp.config().copy(pitch = it)) }
        }
        slider("Voice speed", config.rate) {
            speaker?.let { sp -> sp.updateConfig(sp.config().copy(rate = it)) }
        }
        root.addView(Button(this).apply {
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
                runCatching { speaker?.speak("Aegis at your service.") }
            }
        })
        root.addView(Button(this).apply {
            text = "Test voice"
            setOnClickListener { runCatching { speaker?.speak("Aegis at your service.") } }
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
        private const val REQUEST_MIC = 1
        private const val REQUEST_NOTIF = 2
    }

    private fun refresh() {
        val memory = store?.recentMemory().orEmpty().joinToString("\n") { "[${it.kind}] ${it.text}" }
        val tasks = store?.tasks().orEmpty().joinToString("\n") { "#${it.id} [${it.status}] ${it.text}" }
        output?.text = "MEMORY\n${memory.ifBlank { "(empty)" }}\n\nDELEGATED TASKS\n${tasks.ifBlank { "(empty)" }}"
    }
}
