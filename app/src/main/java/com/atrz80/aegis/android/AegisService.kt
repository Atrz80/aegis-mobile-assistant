package com.atrz80.aegis.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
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
import com.atrz80.aegis.core.ServiceGuard
import com.atrz80.aegis.core.SpeechInput
import com.atrz80.aegis.core.SpeechOutput
import com.atrz80.aegis.core.WakeDecision
import com.atrz80.aegis.core.WakeGate
import com.atrz80.aegis.core.OfflineModels
import com.atrz80.aegis.core.SpeechEngineKind
import com.atrz80.aegis.core.SpeechEnginePolicy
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
 * when burst-loop mode is on: [WakeGate] ignores ambient speech (never
 * stored as notes), mid-sentence wake mentions, post-command cooldown
 * retriggers and recogniser duplicates, so the avatar does not keep
 * activating on room conversation. A visible notification is always
 * shown while
 * the service runs — no covert listening.
 */
class AegisService : Service() {

    private var recognizer: SpeechRecognizer? = null
    private var voskInput: VoskSpeechInput? = null
    private val handler = Handler(Looper.getMainLooper())
    private var burstLoop = false
    private var store: MemoryStore? = null
    private var overlay: AvatarOverlay? = null
    private var speaker: SpeechOutput? = null
    private val wakeGate = WakeGate()
    private var debugLog: DebugLogStore? = null
    @Volatile private var destroyed = false
    private var consecutiveMisses = 0
    private var consecutiveDisconnects = 0
    // Last partial transcript of the current burst, for salvage when
    // the recogniser errors (7/6) after hearing a usable command.
    private var lastPartial: String = ""
    private var partialWakeLogged = false
    private var sessionStartedAt = 0L

    override fun onCreate() {
        super.onCreate()
        // Never let init crash the process: each piece is optional.
        runCatching { store = MemoryStore(this) }
        runCatching { debugLog = DebugLogStore(this) }
        runCatching { overlay = AvatarOverlay(this) }
        // Test seam (virtualised env): a FakeSpeechOutput records lines
        // instead of speaking; production always builds the real TTS.
        speechOutputOverride?.let { speaker = it }
        if (speaker == null) runCatching {
            speaker = AegisSpeaker(this) { speaking ->
                runCatching {
                    overlay?.setMode(if (speaking) AvatarMode.SPEAKING else AvatarMode.IDLE)
                }
            }
        }.onFailure { log("E", "tts", "init ${ServiceGuard.errorLabel(it)}") }
    }

    private fun log(level: String, tag: String, message: String) {
        runCatching { debugLog?.append(level, tag, message) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        burstLoop = intent?.getBooleanExtra(EXTRA_BURST_LOOP, false) ?: false
        if (sessionStartedAt == 0L) sessionStartedAt = System.currentTimeMillis()
        log("I", "service", "start burstLoop=$burstLoop sdk=${Build.VERSION.SDK_INT}")
        // Android 14/15: mic FGS without RECORD_AUDIO already granted throws
        // SecurityException in startForeground(). Check first, stop cleanly.
        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val recognizerAvailable = speechInputOverride != null ||
            offlineEngineKind() == SpeechEngineKind.VOSK_OFFLINE || runCatching {
            SpeechRecognizer.isRecognitionAvailable(this)
        }.getOrDefault(false)
        when (ServiceGuard.decideStart(hasMic, recognizerAvailable)) {
            ServiceGuard.StartDecision.STOP_NO_MIC_PERMISSION -> {
                log("E", "service", "no RECORD_AUDIO permission, stopping")
                stopSelf(); return START_NOT_STICKY
            }
            ServiceGuard.StartDecision.STOP_NO_RECOGNIZER -> {
                log("E", "service", "no speech recognizer, stopping")
                stopSelf(); return START_NOT_STICKY
            }
            ServiceGuard.StartDecision.START -> Unit
        }
        wakeGate.reset()
        if (!startForegroundSafely()) {
            stopSelf(); return START_NOT_STICKY
        }
        startBurst()
        // NOT_STICKY: a sticky background restart of a mic FGS is exactly
        // what Android 14/15 blocks (and crashes on). User restarts it.
        return START_NOT_STICKY
    }

    private fun startForegroundSafely(): Boolean = runCatching {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 30) {
            // Explicit type is required on Android 14+ (targetSdk 35).
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    }.getOrElse {
        log("E", "service", "startForeground ${ServiceGuard.errorLabel(it)}")
        false
    }

    override fun onDestroy() {
        destroyed = true
        burstLoop = false
        runCatching { handler.removeCallbacksAndMessages(null) }
        runCatching { speechInputOverride?.stop() }
        runCatching { voskInput?.stop() }
        voskInput = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        runCatching { overlay?.destroy() }
        runCatching { speaker?.shutdown() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Offline Vosk when its model is downloaded, else platform STT. */
    private fun offlineEngineKind(): SpeechEngineKind {
        val tag = AppSettings(this).load().languageTag
        val model = OfflineModels.forLanguage(tag)
        val installed = model != null &&
            runCatching { OfflineModelManager(this).isInstalled(model) }.getOrDefault(false)
        val platform = runCatching {
            SpeechRecognizer.isRecognitionAvailable(this)
        }.getOrDefault(false)
        return SpeechEnginePolicy.choose(tag, installed, platform)
    }

    private fun startBurst() {
        if (destroyed) return
        lastPartial = ""
        partialWakeLogged = false
        // SpeechRecognizer must be created/used on the main thread.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { startBurst() }; return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            log("E", "stt", "mic permission lost, stopping"); stopSelf(); return
        }
        // Test seam: scripted transcripts/errors, no microphone needed.
        speechInputOverride?.let { fake ->
            if (!burstLoop) runCatching { overlay?.show(AvatarMode.LISTENING) }
            runCatching {
                fake.start(
                    onResult = { heard ->
                        if (heard.isNotBlank()) handleUtterance(heard)
                        scheduleNextBurst()
                    },
                    onError = { error -> onSttError(error) },
                )
            }.onFailure {
                log("E", "stt", "fake start ${ServiceGuard.errorLabel(it)}")
                scheduleNextBurst(extraPauseMs = 3_000L)
            }
            return
        }
        // Offline first: Vosk streaming when its model was downloaded
        // on demand; platform recogniser is the fallback (see
        // docs/offline-speech.md). Engine kind only in the log.
        if (offlineEngineKind() == SpeechEngineKind.VOSK_OFFLINE) {
            val model = OfflineModels.forLanguage(AppSettings(this).load().languageTag)
            if (model != null) {
                log("I", "stt", "engine=vosk-offline lang=${model.languageTag}")
                if (!burstLoop) runCatching { overlay?.show(AvatarMode.LISTENING) }
                val vosk = VoskSpeechInput(OfflineModelManager(this).modelDir(model)) { partial ->
                    if (WakeGate.isAddressedOrClear(partial)) {
                        runCatching { overlay?.show(AvatarMode.LISTENING) }
                    }
                }
                voskInput = vosk
                runCatching {
                    vosk.start(
                        onResult = { heard ->
                            if (heard.isNotBlank()) handleUtterance(heard)
                            scheduleNextBurst()
                        },
                        onError = { error -> onSttError(error) },
                    )
                }.onFailure {
                    log("E", "stt", "vosk start ${ServiceGuard.errorLabel(it)}")
                    scheduleNextBurst(extraPauseMs = 3_000L)
                }
                return
            }
        }
        runCatching {
            recognizer?.cancel(); recognizer?.destroy(); recognizer = null
            val created = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = created
            created.setRecognitionListener(listener)
            if (!burstLoop) runCatching { overlay?.show(AvatarMode.LISTENING) }
            created.startListening(recognizerIntent())
        }.onFailure {
            log("E", "stt", "start ${ServiceGuard.errorLabel(it)}")
            recognizer = null
            scheduleNextBurst(extraPauseMs = 3_000L)
        }
    }

    private fun recognizerIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Partial results: show the listening face as soon as a
            // wake/clear-command prefix is heard, and salvage the
            // command if the recogniser then errors instead of
            // delivering a final result (seen on device: error 7/11).
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Several hypotheses: Spanish STT often ranks a mangled
            // wake word first; WakeGate.bestHypothesis picks a usable one.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Longer listen window (hints; recognisers may ignore them):
            // tolerate pauses mid-command instead of cutting off early.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_500L)
            // STT locale: es-ES by default, en-US/ja-JP if selected.
            val tag = AppSettings(this@AegisService).load().languageTag
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            runCatching {
                consecutiveDisconnects = 0
                val hypotheses = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                val heard = WakeGate.bestHypothesis(hypotheses).orEmpty()
                lastPartial = ""
                if (heard.isNotEmpty()) handleUtterance(heard)
            }.onFailure { log("E", "stt", "results ${ServiceGuard.errorLabel(it)}") }
            scheduleNextBurst()
        }

        override fun onError(error: Int) = onSttError(error)

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { runCatching { overlay?.setLevel((rmsdB / 10f).coerceIn(0f, 1f)) } }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            runCatching {
                val hypotheses = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                val partial = WakeGate.bestHypothesis(hypotheses).orEmpty()
                if (partial.isNotEmpty()) lastPartial = partial
                // Addressed speech heard: face up immediately, so the
                // user sees AEGIS reacted before the final result.
                if (partial.isNotEmpty() && WakeGate.isAddressedOrClear(partial)) {
                    runCatching { overlay?.show(AvatarMode.LISTENING) }
                    if (!partialWakeLogged) {
                        partialWakeLogged = true
                        log("I", "wake", "partial addressed")
                    }
                }
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onSttError(error: Int) {
        // Salvage: recogniser heard a usable command as a partial,
        // then errored (7 no-match / 6 speech timeout) with no final
        // result. Act on the partial instead of dropping the command.
        val salvage = lastPartial
        lastPartial = ""
        if ((error == ServiceGuard.ERROR_NO_MATCH ||
                error == ServiceGuard.ERROR_SPEECH_TIMEOUT) &&
            salvage.isNotEmpty() && WakeGate.hasCommandContent(salvage)
        ) {
            consecutiveDisconnects = 0
            log("I", "stt", "salvaged partial after error=$error")
            handleUtterance(salvage)
            scheduleNextBurst()
            return
        }
        if (ServiceGuard.isFatalRecognizerError(error)) {
            log("E", "stt", "fatal error=$error, stopping"); stopSelf(); return
        }
        // Error 11 (server disconnected) is transient on device:
        // quick-retry a few times without counting it as a miss, so
        // the loop does not back off into a long dead gap.
        if (error == ServiceGuard.ERROR_SERVER_DISCONNECTED) {
            consecutiveDisconnects++
            val quick = ServiceGuard.quickRetryDelayMs(error, consecutiveDisconnects)
            log("W", "stt", "error=$error disconnects=$consecutiveDisconnects quickRetry=${quick != null}")
            if (quick != null) {
                scheduleNextBurst(pauseOverrideMs = quick)
                return
            }
        } else {
            consecutiveDisconnects = 0
        }
        consecutiveMisses++
        log("W", "stt", "error=$error misses=$consecutiveMisses")
        scheduleNextBurst(extraPauseMs = ServiceGuard.extraPauseMs(error))
    }

    private fun scheduleNextBurst(extraPauseMs: Long = 0L, pauseOverrideMs: Long? = null) {
        if (destroyed) return
        if (!burstLoop) { stopSelf(); return }
        val settings = AppSettings(this).load()
        if (BurstPolicy.sessionExpired(sessionStartedAt, System.currentTimeMillis())) {
            log("I", "service", "session cap reached, stopping")
            stopSelf(); return
        }
        val (level, charging) = batteryState()
        if (BurstPolicy.shouldStopForBattery(level, charging, settings.batteryGuard)) {
            log("W", "battery", "low level=$level, stopping")
            if (settings.speakConfirmations) runCatching {
                speaker?.speak(Feedback.lowBattery(settings.commandLanguage))
            }
            stopSelf(); return
        }
        handler.postDelayed(
            { startBurst() },
            pauseOverrideMs ?: (BurstPolicy.pauseAfterMisses(consecutiveMisses) + extraPauseMs),
        )
    }

    private fun batteryState(): Pair<Int, Boolean> {
        val intent = runCatching {
            registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return 100 to true
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return percent to charging
    }

    private fun handleUtterance(heard: String) {
        // Burst-loop: strict wake gate. Ambient speech is ignored and
        // NEVER stored as a note; only a wake prefix (or the follow-up
        // window after a wake-only "Aegis") activates the avatar.
        // Listen-once bypasses the gate: the button tap is the invocation.
        if (burstLoop) {
            when (val decision = wakeGate.decide(heard, System.currentTimeMillis())) {
                WakeDecision.ACCEPT -> Unit
                WakeDecision.WAKE_ONLY -> {
                    consecutiveMisses = 0
                    log("I", "wake", "wake-only, follow-up window open")
                    runCatching { overlay?.show(AvatarMode.LISTENING) }
                    return
                }
                else -> {
                    consecutiveMisses++
                    // Decision only, never the transcript itself.
                    log("I", "wake", "ignored decision=$decision")
                    return
                }
            }
        }
        consecutiveMisses = 0
        // Invoked: face appears (overlay if granted, else nothing breaks —
        // MainActivity shows the in-app avatar) and AEGIS confirms aloud.
        runCatching { overlay?.show(AvatarMode.THINKING) }
        val settings = AppSettings(this).load()
        val command = CommandParser.parse(heard, settings.commandLanguage)
        // Event only: type + language, never the transcript itself.
        log("I", "command", "type=${command.type} lang=${command.language}")
        fun say(text: String) {
            if (settings.speakConfirmations) {
                runCatching { overlay?.setMode(AvatarMode.SPEAKING) }
                runCatching { speaker?.speak(text) }
            }
        }
        when (command.type) {
            CommandType.REMEMBER, CommandType.NOTE -> {
                store?.remember(command.type.name.lowercase(), command.text)
                say(Feedback.stored(command.language))
            }
            CommandType.REMIND -> {
                val parsed = ReminderTime.extract(
                    command.text, System.currentTimeMillis(), ZoneId.systemDefault())
                val id = store?.remember("remind", parsed.text, parsed.dueAtMillis) ?: -1L
                if (parsed.dueAtMillis != null) {
                    runCatching { ReminderScheduler.schedule(this, id, parsed.text, parsed.dueAtMillis) }
                    say(Feedback.reminderSet(command.language))
                } else {
                    say(Feedback.stored(command.language))
                }
            }
            CommandType.SEARCH -> {
                val hits = MemorySearch.search(
                    store?.allMemory().orEmpty().map {
                        MemorySearch.Entry(it.id, it.kind, it.text, it.createdAtMillis)
                    }, command.text)
                say(hits.firstOrNull()?.text ?: Feedback.notFound(command.language))
            }
            CommandType.STATUS -> say(Feedback.taskStatus(store?.taskCounts().orEmpty(), command.language))
            CommandType.DELEGATE -> {
                val id = store?.enqueueTask(command.text) ?: -1L
                val ok = dispatchViaFileQueue(id, command.text)
                say(Feedback.delegated(command.language, ok))
            }
        }
        // If TTS is unavailable the speaking callback never fires; go idle
        // so the 20 s hide countdown still runs. Service stays latent.
        runCatching { overlay?.setMode(AvatarMode.IDLE) }
    }

    /**
     * Default bridge: append to a local JSON-lines queue file. The user syncs
     * or shares that file with their external assistant however they choose.
     * See docs/bridge-options.md for email / HTTP / shared-space alternatives.
     */
    private fun dispatchViaFileQueue(id: Long, text: String): Boolean {
        val dir = runCatching { getExternalFilesDir(null) }.getOrNull() ?: filesDir
        val queueFile = File(dir, "aegis-task-queue.jsonl")
        val result = runCatching {
            FileQueueBridge(queueFile)
                .dispatch(AegisTask(id = id, text = text, createdAtMillis = System.currentTimeMillis()))
        }.getOrElse {
            log("E", "delegate", ServiceGuard.errorLabel(it))
            com.atrz80.aegis.core.BridgeResult(false, "bridge error")
        }
        runCatching { store?.setTaskStatus(
            id,
            if (result.ok) com.atrz80.aegis.core.TaskStatus.DISPATCHED
            else com.atrz80.aegis.core.TaskStatus.FAILED
        ) }
        log("I", "delegate", "id=$id ok=${result.ok}")
        return result.ok
    }

    private fun buildNotification(): Notification {
        val channelId = "aegis-listening"
        val manager = getSystemService(NotificationManager::class.java)
        runCatching { manager?.createNotificationChannel(
            NotificationChannel(channelId, "AEGIS listening", NotificationManager.IMPORTANCE_LOW)
        ) }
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

        /**
         * Virtualised-test seams. Null in production. Instrumented tests
         * install a FakeSpeechInput (synthetic Spanish corpus, no real
         * voice/microphone) and FakeSpeechOutput before starting the
         * service, then clear them afterwards. Never set by app code.
         */
        @Volatile var speechInputOverride: SpeechInput? = null
        @Volatile var speechOutputOverride: SpeechOutput? = null
    }
}
