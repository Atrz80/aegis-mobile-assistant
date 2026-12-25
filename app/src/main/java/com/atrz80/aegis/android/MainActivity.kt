package com.atrz80.aegis.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.atrz80.aegis.core.AvatarMode

/**
 * Minimal, dependency-free UI: start/stop listening, and see local memory
 * and the delegated-task queue. Deliberately plain so the skeleton compiles
 * without a UI framework; swap in Compose when polishing.
 */
class MainActivity : Activity() {

    private lateinit var store: MemoryStore
    private lateinit var output: TextView
    private lateinit var speaker: AegisSpeaker
    private lateinit var avatar: AegisAvatarView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = MemoryStore(this)
        speaker = AegisSpeaker(this) { speaking ->
            runOnUiThread {
                avatar.mode = if (speaking) AvatarMode.SPEAKING else AvatarMode.IDLE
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
        output = TextView(this)
        // In-app avatar: the fallback when overlay permission is not granted,
        // and a preview of the face that appears over other apps.
        avatar = AegisAvatarView(this).apply {
            mode = AvatarMode.IDLE
            layoutParams = LinearLayout.LayoutParams(360, 360)
        }
        root.addView(title); root.addView(avatar)
        root.addView(listenOnce); root.addView(burstLoop)
        root.addView(stop); root.addView(refresh)
        addVoiceControls(root)
        root.addView(Button(this).apply {
            text = "Allow avatar over other apps (optional)"
            setOnClickListener {
                // Special grant: only via system settings, never a popup.
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    )
                )
            }
        })
        root.addView(ScrollView(this@MainActivity).apply { addView(output) })
        setContentView(root)
        refresh()
    }

    /** Pitch/rate sliders (0.5x-2.0x), voice cycling, and a spoken test. */
    private fun addVoiceControls(root: LinearLayout) {
        val config = speaker.config()
        fun slider(label: String, value: Float, apply: (Float) -> Unit) {
            root.addView(TextView(this).apply { text = label })
            root.addView(SeekBar(this).apply {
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
            speaker.updateConfig(speaker.config().copy(pitch = it))
        }
        slider("Voice speed", config.rate) {
            speaker.updateConfig(speaker.config().copy(rate = it))
        }
        root.addView(Button(this).apply {
            text = "Next voice (engine permitting)"
            setOnClickListener {
                val names = speaker.availableVoiceNames()
                if (names.isEmpty()) {
                    output.text = "No TTS voices reported yet; default voice will speak."
                    return@setOnClickListener
                }
                val current = speaker.config().voiceName
                val next = names[(names.indexOf(current) + 1).mod(names.size)]
                speaker.updateConfig(speaker.config().copy(voiceName = next))
                output.text = "Voice: $next"
                speaker.speak("Aegis at your service.")
            }
        })
        root.addView(Button(this).apply {
            text = "Test voice"
            setOnClickListener { speaker.speak("Aegis at your service.") }
        })
    }

    override fun onDestroy() {
        speaker.shutdown()
        super.onDestroy()
    }

    private fun startListening(burstLoop: Boolean) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        val intent = Intent(this, AegisService::class.java)
            .putExtra(AegisService.EXTRA_BURST_LOOP, burstLoop)
        startForegroundService(intent)
    }

    private fun refresh() {
        val memory = store.recentMemory().joinToString("\n") { "[${it.kind}] ${it.text}" }
        val tasks = store.tasks().joinToString("\n") { "#${it.id} [${it.status}] ${it.text}" }
        output.text = "MEMORY\n${memory.ifBlank { "(empty)" }}\n\nDELEGATED TASKS\n${tasks.ifBlank { "(empty)" }}"
    }
}
