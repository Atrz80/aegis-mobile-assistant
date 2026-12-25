package com.atrz80.aegis.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.atrz80.aegis.core.AvatarMode
import com.atrz80.aegis.core.CommandParser
import com.atrz80.aegis.core.CommandType
import android.content.IntentFilter
import android.os.BatteryManager
import com.atrz80.aegis.core.BurstPolicy
import com.atrz80.aegis.core.Feedback
import com.atrz80.aegis.core.FileQueueBridge
import com.atrz80.aegis.core.MemorySearch
import com.atrz80.aegis.core.ReminderTime
import java.time.ZoneId
import com.atrz80.aegis.core.AegisTask
import java.io.File

/**
 * Foreground service that listens in BURSTS.
 *
 * Honest limits: Android does not let a normal app hold the microphone open
 * 24/7 in the background, and the battery cost would be unacceptable anyway.
 * AEGIS therefore listens in short recognizer sessions, pauses between them,
 * and only acts on utterances that start with the wake word ("Aegis, ...")
 * when burst-loop mode is on. A visible notification is always shown while
 * the service runs — no covert listening.
 */
class AegisService : Service() {

    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var burstLoop = false
    private lateinit var store: MemoryStore
    private lateinit var overlay: AvatarOverlay
    private lateinit var speaker: AegisSpeaker
    private lateinit var debugLog: DebugLogStore
    private var consecutiveMisses = 0
    private var sessionStartedAt = 0L

    override fun onCreate() {
        super.onCreate()
        store = MemoryStore(this)
        debugLog = DebugLogStore(this)
        overlay = AvatarOverlay(this)
        speaker = AegisSpeaker(this) { speaking ->
            // Mouth animates while speaking; then idle -> 20 s auto-hide.
            overlay.setMode(if (speaking) AvatarMode.SPEAKING else AvatarMode.IDLE)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        burstLoop = intent?.getBooleanExtra(EXTRA_BURST_LOOP, false) ?: false
        if (sessionStartedAt == 0L) sessionStartedAt = System.currentTimeMillis()
        debugLog.append("I", "service", "start burstLoop=$burstLoop")
        startForeground(NOTIFICATION_ID, buildNotification())
        startBurst()
        return START_STICKY
    }

    override fun onDestroy() {
        burstLoop = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        overlay.destroy()
        speaker.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startBurst() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            store.remember("error", "Speech recognition not available on this device")
            stopSelf()
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
            if (!burstLoop) overlay.show(AvatarMode.LISTENING)
            startListening(recognizerIntent())
        }
    }

    private fun recognizerIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // STT locale: user setting (es-ES/en-US/ja-JP) or device default.
            val tag = AppSettings(this@AegisService).load().languageTag
            if (tag.isNotBlank()) putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val heard = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (heard.isNotEmpty()) handleUtterance(heard)
            scheduleNextBurst()
        }

        override fun onError(error: Int) {
            // NO_MATCH / SPEECH_TIMEOUT are normal: back off and retry.
            consecutiveMisses++
            debugLog.append("W", "stt", "error=$error misses=$consecutiveMisses")
            scheduleNextBurst()
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { overlay.setLevel((rmsdB / 10f).coerceIn(0f, 1f)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun scheduleNextBurst() {
        if (!burstLoop) { stopSelf(); return }
        val settings = AppSettings(this).load()
        if (BurstPolicy.sessionExpired(sessionStartedAt, System.currentTimeMillis())) {
            debugLog.append("I", "service", "session cap reached, stopping")
            stopSelf(); return
        }
        val (level, charging) = batteryState()
        if (BurstPolicy.shouldStopForBattery(level, charging, settings.batteryGuard)) {
            debugLog.append("W", "battery", "low level=$level, stopping")
            if (settings.speakConfirmations) speaker.speak(Feedback.lowBattery())
            stopSelf(); return
        }
        handler.postDelayed({ startBurst() }, BurstPolicy.pauseAfterMisses(consecutiveMisses))
    }

    private fun batteryState(): Pair<Int, Boolean> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return 100 to true
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return percent to charging
    }

    private fun handleUtterance(heard: String) {
        // In burst-loop mode, ignore anything not addressed to AEGIS.
        if (burstLoop && !CommandParser.hasWakeWord(heard)) {
            consecutiveMisses++
            return
        }
        consecutiveMisses = 0
        // Invoked: face appears (overlay if granted, else nothing breaks —
        // MainActivity shows the in-app avatar) and AEGIS confirms aloud.
        overlay.show(AvatarMode.THINKING)
        val command = CommandParser.parse(heard)
        val settings = AppSettings(this).load()
        // Event only: type + language, never the transcript itself.
        debugLog.append("I", "command", "type=${command.type} lang=${command.language}")
        fun say(text: String) { if (settings.speakConfirmations) speaker.speak(text) }
        when (command.type) {
            CommandType.REMEMBER, CommandType.NOTE -> {
                store.remember(command.type.name.lowercase(), command.text)
                say(Feedback.stored(command.language))
            }
            CommandType.REMIND -> {
                val parsed = ReminderTime.extract(
                    command.text, System.currentTimeMillis(), ZoneId.systemDefault())
                val id = store.remember("remind", parsed.text, parsed.dueAtMillis)
                if (parsed.dueAtMillis != null) {
                    ReminderScheduler.schedule(this, id, parsed.text, parsed.dueAtMillis)
                    say(Feedback.reminderSet(command.language))
                } else {
                    say(Feedback.stored(command.language))
                }
            }
            CommandType.SEARCH -> {
                val hits = MemorySearch.search(
                    store.allMemory().map {
                        MemorySearch.Entry(it.id, it.kind, it.text, it.createdAtMillis)
                    }, command.text)
                say(hits.firstOrNull()?.text ?: Feedback.notFound(command.language))
            }
            CommandType.STATUS -> say(Feedback.taskStatus(store.taskCounts(), command.language))
            CommandType.DELEGATE -> {
                val id = store.enqueueTask(command.text)
                val ok = dispatchViaFileQueue(id, command.text)
                say(Feedback.delegated(command.language, ok))
            }
        }
        // If TTS is unavailable the speaking callback never fires; go idle
        // so the 20 s hide countdown still runs. Service stays latent.
        overlay.setMode(AvatarMode.IDLE)
    }

    /**
     * Default bridge: append to a local JSON-lines queue file. The user syncs
     * or shares that file with their external assistant however they choose.
     * See docs/bridge-options.md for email / HTTP / shared-space alternatives.
     */
    private fun dispatchViaFileQueue(id: Long, text: String): Boolean {
        val queueFile = File(getExternalFilesDir(null), "aegis-task-queue.jsonl")
        val result = FileQueueBridge(queueFile)
            .dispatch(AegisTask(id = id, text = text, createdAtMillis = System.currentTimeMillis()))
        store.setTaskStatus(
            id,
            if (result.ok) com.atrz80.aegis.core.TaskStatus.DISPATCHED
            else com.atrz80.aegis.core.TaskStatus.FAILED
        )
        debugLog.append("I", "delegate", "id=$id ok=${result.ok}")
        return result.ok
    }

    private fun buildNotification(): Notification {
        val channelId = "aegis-listening"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "AEGIS listening", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, channelId)
            .setContentTitle("AEGIS is listening in bursts")
            .setContentText(if (burstLoop) "Say \"Aegis, ...\" to give a command" else "Listening for one command")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_BURST_LOOP = "burst_loop"
        private const val NOTIFICATION_ID = 1001
    }
}
