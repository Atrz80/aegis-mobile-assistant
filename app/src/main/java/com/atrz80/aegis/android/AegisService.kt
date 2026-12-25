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
import com.atrz80.aegis.core.FileQueueBridge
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

    override fun onCreate() {
        super.onCreate()
        store = MemoryStore(this)
        overlay = AvatarOverlay(this)
        speaker = AegisSpeaker(this) { speaking ->
            // Mouth animates while speaking; then idle -> 20 s auto-hide.
            overlay.setMode(if (speaking) AvatarMode.SPEAKING else AvatarMode.IDLE)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        burstLoop = intent?.getBooleanExtra(EXTRA_BURST_LOOP, false) ?: false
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
            // NO_MATCH / SPEECH_TIMEOUT are normal in burst mode: just pause and retry.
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
        if (burstLoop) {
            handler.postDelayed({ startBurst() }, BURST_PAUSE_MS)
        } else {
            stopSelf()
        }
    }

    private fun handleUtterance(heard: String) {
        // In burst-loop mode, ignore anything not addressed to AEGIS.
        if (burstLoop && !heard.lowercase().contains("aegis")) {
            return
        }
        // Invoked: face appears (overlay if granted, else nothing breaks —
        // MainActivity shows the in-app avatar) and AEGIS confirms aloud.
        overlay.show(AvatarMode.THINKING)
        val command = CommandParser.parse(heard)
        when (command.type) {
            CommandType.REMEMBER, CommandType.NOTE, CommandType.REMIND -> {
                store.remember(command.type.name.lowercase(), command.text)
                speaker.speak("Stored.")
            }
            CommandType.DELEGATE -> {
                val id = store.enqueueTask(command.text)
                dispatchViaFileQueue(id, command.text)
                speaker.speak("Delegated.")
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
    private fun dispatchViaFileQueue(id: Long, text: String) {
        val queueFile = File(getExternalFilesDir(null), "aegis-task-queue.jsonl")
        val result = FileQueueBridge(queueFile)
            .dispatch(AegisTask(id = id, text = text, createdAtMillis = System.currentTimeMillis()))
        store.setTaskStatus(
            id,
            if (result.ok) com.atrz80.aegis.core.TaskStatus.DISPATCHED
            else com.atrz80.aegis.core.TaskStatus.FAILED
        )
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
        private const val BURST_PAUSE_MS = 1500L
    }
}
