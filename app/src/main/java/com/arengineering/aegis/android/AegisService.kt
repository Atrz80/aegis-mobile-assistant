package com.arengineering.aegis.android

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
import com.arengineering.aegis.core.AvatarMode
import com.arengineering.aegis.core.AvatarSurfacePolicy
import com.arengineering.aegis.core.CommandParser
import com.arengineering.aegis.core.CommandType
import android.content.IntentFilter
import android.os.BatteryManager
import com.arengineering.aegis.core.BurstPolicy
import com.arengineering.aegis.core.Feedback
import com.arengineering.aegis.core.FileQueueBridge
import com.arengineering.aegis.core.MemorySearch
import com.arengineering.aegis.core.ReminderTime
import com.arengineering.aegis.core.ServiceGuard
import com.arengineering.aegis.core.SpeechInput
import com.arengineering.aegis.core.SpeechOutput
import com.arengineering.aegis.core.FinalDecision
import com.arengineering.aegis.core.ModeDebouncer
import com.arengineering.aegis.core.PartialDecision
import com.arengineering.aegis.core.SessionState
import com.arengineering.aegis.core.VoiceSession
import com.arengineering.aegis.core.WakeDecision
import com.arengineering.aegis.core.WakeGate
import com.arengineering.aegis.core.OfflineModels
import com.arengineering.aegis.core.SpeechEngineKind
import com.arengineering.aegis.core.SpeechEnginePolicy
import java.time.ZoneId
import com.arengineering.aegis.core.AegisTask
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
 *
 * One [VoiceSession] state machine owns the microphone: only IDLE may
 * start a burst (duplicate starts/loops are refused), callbacks carry
 * the burst generation (stale ones schedule nothing), the mic stays
 * muted while TTS speaks plus an echo guard, echo of AEGIS's own
 * voice is dropped before the wake gate, partial storms show the
 * listening face once per burst, and avatar mode flips are debounced
 * ([ModeDebouncer]). That is the fix for the on-device report that
 * voice communication "jumped constantly and did weird things":
 * previously every callback scheduled another burst, the mic reopened
 * ~1 s after a command while the confirmation was still speaking,
 * and every partial re-showed the face.
 */
class AegisService : Service() {

    private var recognizer: SpeechRecognizer? = null
    private var voskInput: SpeechInput? = null
    private val handler = Handler(Looper.getMainLooper())
    private var burstLoop = false
    private var store: MemoryStore? = null
    private var overlay: AvatarOverlay? = null
    private var speaker: SpeechOutput? = null
    private val wakeGate = WakeGate()
    // Single owner of the mic/loop; see VoiceSession for the rules.
    private val session = VoiceSession()
    private val avatarDebouncer = ModeDebouncer()
    private var pendingBurst: Runnable? = null
    private var speakingWatchdog: Runnable? = null
    private var avatarFlush: Runnable? = null
    private var lastLevelAtMillis = 0L
    private var debugLog: DebugLogStore? = null
    @Volatile private var destroyed = false
    private var consecutiveMisses = 0
    private var consecutiveDisconnects = 0
    // Last partial transcript of the current burst, for salvage when
    // the recogniser errors (7/6) after hearing a usable command.
    private var lastPartial: String = ""
    private var sessionStartedAt = 0L

    override fun onCreate() {
        super.onCreate()
        // Never let init crash the process: each piece is optional.
        runCatching { store = MemoryStore(this) }
        runCatching { debugLog = DebugLogStore(this) }
        runCatching {
            overlay = AvatarOverlay(this).apply {
                onTap = { applyAvatar(AvatarMode.LISTENING) }
                onLongPress = {
                    runCatching {
                        startActivity(
                            Intent(this@AegisService, MainActivity::class.java)
                                .putExtra(MainActivity.EXTRA_SETTINGS, true)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
        }
        // Test seam (virtualised env): a FakeSpeechOutput records lines
        // instead of speaking; production always builds the real TTS.
        speechOutputOverride?.let { speaker = it }
        if (speaker == null) runCatching {
            speaker = AegisSpeaker(this) { speaking ->
                // Session entered SPEAKING before audio started (mic
                // muted in say()); the engine callback only ends it.
                // A watchdog in say() covers engines that never call.
                if (!speaking) handler.post { finishSpeaking() }
            }
        }.onFailure { log("E", "tts", "init ${ServiceGuard.errorLabel(it)}") }
    }

    private fun log(level: String, tag: String, message: String) {
        runCatching { debugLog?.append(level, tag, message) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requestedLoop = intent?.getBooleanExtra(EXTRA_BURST_LOOP, false) ?: false
        // One loop only: a second start (double tap, listen-once while
        // burst-loop runs) updates the mode but never starts a parallel
        // recogniser or resets the wake gate's cooldown.
        if (session.state != SessionState.IDLE || pendingBurst != null) {
            burstLoop = requestedLoop
            log("I", "service", "duplicate start ignored state=${session.state}")
            return START_NOT_STICKY
        }
        burstLoop = requestedLoop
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
        session.stop()
        avatarDebouncer.reset()
        pendingBurst = null
        speakingWatchdog = null
        avatarFlush = null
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
        // SpeechRecognizer must be created/used on the main thread.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { startBurst() }; return
        }
        // Never consume a burst inside the wake-gate cooldown: the
        // transcript would only be discarded as IGNORE_COOLDOWN, and
        // a legitimate command (e.g. the search whose read-back the
        // echo suppression depends on) would be lost. Reschedule past
        // the cooldown instead. Guarded here as well as in
        // scheduleNextBurst because Handler delays run on a monotonic
        // clock while the gate compares wall-clock millis, so a burst
        // can land a few ms before the cooldown actually ends.
        if (burstLoop && wakeGate.inCooldown(System.currentTimeMillis())) {
            val waitMs = wakeGate.millisUntilCooldownEnd(System.currentTimeMillis())
            log("I", "stt", "burst deferred for cooldown waitMs=$waitMs")
            scheduleNextBurst(pauseOverrideMs = waitMs + COOLDOWN_BUFFER_MS)
            return
        }
        // The session owns the mic: refused while listening/processing/
        // speaking or inside the echo guard. A refused start schedules
        // nothing new — speaking-finished or the pending burst drives
        // the loop, so loops can never multiply.
        val generation = session.requestStartBurst(System.currentTimeMillis())
        if (generation == null) {
            val waitMs = session.millisUntilMicFree(System.currentTimeMillis())
            log("I", "stt", "burst refused state=${session.state} micFreeInMs=$waitMs")
            if (waitMs != null && waitMs > 0) {
                if (burstLoop) {
                    scheduleNextBurst(pauseOverrideMs = waitMs)
                } else {
                    // Listen-once inside the echo guard: retry once the
                    // mic frees instead of hanging in the foreground.
                    pendingBurst?.let { handler.removeCallbacks(it) }
                    val retry = Runnable {
                        pendingBurst = null
                        startBurst()
                    }
                    pendingBurst = retry
                    handler.postDelayed(retry, waitMs)
                }
            }
            return
        }
        lastPartial = ""
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            session.onError(generation)
            log("E", "stt", "mic permission lost, stopping"); stopSelf(); return
        }
        // Never two inputs at once: stop the previous burst's engine.
        runCatching { voskInput?.stop() }; voskInput = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }; recognizer = null
        // Test seam: scripted transcripts/errors, no microphone needed.
        speechInputOverride?.let { fake ->
            if (!burstLoop) applyAvatar(AvatarMode.LISTENING)
            runCatching {
                fake.start(
                    onResult = { heard -> handleFinal(generation, heard) },
                    onError = { error -> onSttError(generation, error) },
                    onPartial = { partial -> handlePartial(generation, partial) },
                )
            }.onFailure {
                log("E", "stt", "fake start ${ServiceGuard.errorLabel(it)}")
                if (session.onError(generation)) {
                    scheduleNextBurst(extraPauseMs = 3_000L)
                }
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
                if (!burstLoop) applyAvatar(AvatarMode.LISTENING)
                // Burst-loop goes through the VAD duty-cycle gate so
                // ambient noise never holds the mic/recogniser open;
                // listen-once is user-invoked and starts directly.
                val vosk: SpeechInput = if (burstLoop) {
                    GatedVoskSpeechInput(this, OfflineModelManager(this).modelDir(model))
                } else {
                    VoskSpeechInput(OfflineModelManager(this).modelDir(model))
                }
                voskInput = vosk
                runCatching {
                    vosk.start(
                        onResult = { heard -> handleFinal(generation, heard) },
                        onError = { error -> onSttError(generation, error) },
                        onPartial = { partial -> handlePartial(generation, partial) },
                    )
                }.onFailure {
                    log("E", "stt", "vosk start ${ServiceGuard.errorLabel(it)}")
                    if (session.onError(generation)) {
                        scheduleNextBurst(extraPauseMs = 3_000L)
                    }
                }
                return
            }
        }
        runCatching {
            val created = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = created
            created.setRecognitionListener(makeListener(generation))
            if (!burstLoop) applyAvatar(AvatarMode.LISTENING)
            created.startListening(recognizerIntent())
        }.onFailure {
            log("E", "stt", "start ${ServiceGuard.errorLabel(it)}")
            recognizer = null
            if (session.onError(generation)) {
                scheduleNextBurst(extraPauseMs = 3_000L)
            }
        }
    }

    /**
     * Partial hypothesis: remember it for salvage, and let the session
     * decide whether it may show the listening face (first addressed
     * partial per burst only — partial storms must not flap the face,
     * and TTS echo partials never show it).
     */
    private fun handlePartial(generation: Int, partial: String) {
        if (partial.isBlank()) return
        if (generation == session.generation &&
            session.state == SessionState.LISTENING) {
            lastPartial = partial
        }
        if (session.onPartial(generation, partial, System.currentTimeMillis()) ==
            PartialDecision.SHOW_LISTENING) {
            log("I", "wake", "partial addressed")
            applyAvatar(AvatarMode.LISTENING)
        }
    }

    /**
     * Final transcript for burst [generation]. Stale/duplicate finals
     * schedule nothing; echo of AEGIS's own TTS is dropped; a real
     * command is handled, and the next burst is scheduled only once
     * any spoken confirmation has finished (scheduleNextBurst defers
     * while SPEAKING, finishSpeaking reschedules).
     */
    private fun handleFinal(generation: Int, heard: String) {
        lastPartial = ""
        when (session.onFinal(generation, heard, System.currentTimeMillis())) {
            FinalDecision.PROCESS -> {
                consecutiveDisconnects = 0
                if (heard.isNotBlank()) handleUtterance(heard)
                if (session.state == SessionState.PROCESSING) {
                    session.onProcessingDone()
                }
                scheduleNextBurst()
            }
            FinalDecision.IGNORE_ECHO -> {
                // Own voice coming back through the mic: not a command,
                // not a miss. Decision only in the log, never the text.
                log("I", "wake", "ignored echo of own TTS")
                scheduleNextBurst()
            }
            FinalDecision.IGNORE_STALE, FinalDecision.IGNORE_NOT_LISTENING -> {
                log("I", "stt", "stale final ignored gen=$generation")
            }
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

    /** Platform recogniser listener bound to one burst generation. */
    private fun makeListener(generation: Int) = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val heard = runCatching {
                WakeGate.bestHypothesis(
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty(),
                ).orEmpty()
            }.getOrElse {
                log("E", "stt", "results ${ServiceGuard.errorLabel(it)}")
                ""
            }
            handleFinal(generation, heard)
        }

        override fun onError(error: Int) = onSttError(generation, error)

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // Level callbacks fire constantly; throttle so the face
            // pulses smoothly instead of invalidating every callback,
            // and never from a stale burst.
            val now = System.currentTimeMillis()
            if (generation != session.generation ||
                session.state != SessionState.LISTENING ||
                now - lastLevelAtMillis < LEVEL_THROTTLE_MS) return
            lastLevelAtMillis = now
            runCatching { overlay?.setLevel((rmsdB / 10f).coerceIn(0f, 1f)) }
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            runCatching {
                val partial = WakeGate.bestHypothesis(
                    partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty(),
                ).orEmpty()
                if (partial.isNotEmpty()) handlePartial(generation, partial)
            }
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onSttError(generation: Int, error: Int) {
        // Salvage: recogniser heard a usable command as a partial,
        // then errored (7 no-match / 6 speech timeout) with no final
        // result. Act on the partial instead of dropping the command.
        // handleFinal still applies stale/echo checks to it.
        val salvage = lastPartial
        lastPartial = ""
        if ((error == ServiceGuard.ERROR_NO_MATCH ||
                error == ServiceGuard.ERROR_SPEECH_TIMEOUT) &&
            salvage.isNotEmpty() && WakeGate.hasCommandContent(salvage)
        ) {
            log("I", "stt", "salvaged partial after error=$error")
            handleFinal(generation, salvage)
            return
        }
        // Stale error from a dead burst: schedule nothing. This is
        // what used to keep extra loops alive.
        if (!session.onError(generation)) {
            log("I", "stt", "stale error ignored gen=$generation error=$error")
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

    /**
     * Schedule the next burst — at most one pending, ever. While TTS
     * is speaking this defers entirely: finishSpeaking() reschedules
     * after the echo guard, so the mic never reopens over AEGIS's own
     * voice. Listen-once stops only after any confirmation finished.
     */
    private fun scheduleNextBurst(extraPauseMs: Long = 0L, pauseOverrideMs: Long? = null) {
        if (destroyed) return
        pendingBurst?.let { handler.removeCallbacks(it) }
        pendingBurst = null
        if (session.state == SessionState.SPEAKING) return
        if (!burstLoop) { stopSelf(); return }
        val settings = AppSettings(this).load()
        if (BurstPolicy.sessionExpired(sessionStartedAt, System.currentTimeMillis())) {
            log("I", "service", "session cap reached, stopping")
            stopSelf(); return
        }
        val (level, charging) = batteryState()
        if (BurstPolicy.shouldStopForBattery(level, charging, settings.batteryGuard)) {
            log("W", "battery", "low level=$level, stopping")
            burstLoop = false
            if (settings.speakConfirmations) {
                say(settings, Feedback.lowBattery(settings.commandLanguage))
            }
            if (session.state != SessionState.SPEAKING) stopSelf()
            return
        }
        val pause = pauseOverrideMs
            ?: (BurstPolicy.pauseAfterMisses(consecutiveMisses) + extraPauseMs)
        // Echo guard: never reopen the mic over the TTS tail.
        val micFreeIn = session.millisUntilMicFree(System.currentTimeMillis()) ?: 0L
        // Cooldown: never start a burst the wake gate would only
        // discard (see startBurst). The short confirmation watchdog
        // plus the burst pause is shorter than the 3 s cooldown, so
        // without this the next real command is consumed and lost.
        val cooldownIn = if (burstLoop) {
            wakeGate.millisUntilCooldownEnd(System.currentTimeMillis())
                .let { if (it > 0) it + COOLDOWN_BUFFER_MS else 0L }
        } else {
            0L
        }
        val runnable = Runnable {
            pendingBurst = null
            startBurst()
        }
        pendingBurst = runnable
        handler.postDelayed(runnable, maxOf(pause, micFreeIn, cooldownIn))
    }

    /**
     * Speak [text] with the mic muted from before the first audio:
     * the session enters SPEAKING (and remembers the line for echo
     * suppression) before the engine is asked to speak. A watchdog
     * finishes the utterance if the engine never reports done (or a
     * fake output is installed in tests); the real callback and the
     * watchdog race through the session token, only one wins.
     */
    private fun say(settings: com.arengineering.aegis.core.AegisSettings, text: String) {
        if (!settings.speakConfirmations || speaker == null) return
        val token = session.onSpeakingStarted(text, System.currentTimeMillis())
        applyAvatar(AvatarMode.SPEAKING)
        runCatching { speaker?.speak(text) }
        speakingWatchdog?.let { handler.removeCallbacks(it) }
        val watchdog = Runnable {
            speakingWatchdog = null
            if (session.onSpeakingFinished(token, System.currentTimeMillis())) {
                log("W", "tts", "watchdog finished utterance")
                afterSpeakingFinished()
            }
        }
        speakingWatchdog = watchdog
        handler.postDelayed(watchdog, VoiceSession.estimatedSpeechMs(text))
    }

    /** Real TTS onDone/onError: end the utterance if still speaking. */
    private fun finishSpeaking() {
        if (destroyed) return
        if (session.onSpeakingFinished(System.currentTimeMillis())) {
            speakingWatchdog?.let { handler.removeCallbacks(it) }
            speakingWatchdog = null
            afterSpeakingFinished()
        }
    }

    private fun afterSpeakingFinished() {
        applyAvatar(AvatarMode.IDLE)
        // Burst-loop: next burst after pause + echo guard. Listen-once:
        // scheduleNextBurst stops the service now that speech is done
        // (stopping earlier used to cut the confirmation off).
        scheduleNextBurst()
    }

    /**
     * Stable listening indicator: avatar modes go through the
     * debouncer, so rapid LISTENING/THINKING/SPEAKING/IDLE flips
     * paint at most one change per dwell (SPEAKING/HIDDEN immediate).
     */
    private fun applyAvatar(mode: AvatarMode) {
        val now = System.currentTimeMillis()
        val paint = avatarDebouncer.offer(mode, now)
        if (paint != null) {
            paintAvatar(paint)
            return
        }
        avatarFlush?.let { handler.removeCallbacks(it) }
        val waitMs = avatarDebouncer.millisUntilFlush(now) ?: return
        val flush = Runnable {
            avatarFlush = null
            avatarDebouncer.flush(System.currentTimeMillis())?.let { paintAvatar(it) }
        }
        avatarFlush = flush
        handler.postDelayed(flush, waitMs)
    }

    private fun paintAvatar(mode: AvatarMode) {
        runCatching {
            // Overlay only if already granted; otherwise Bubble /
            // notification avatar. Never require restricted settings.
            when (BubbleAvatar.surface(this, overlay?.canDrawOverlays == true)) {
                AvatarSurfacePolicy.Surface.OVERLAY -> {
                    BubbleAvatar.hide(this)
                    if (mode == AvatarMode.HIDDEN) {
                        // Remove the window outright: a hidden overlay
                        // must never stay attached trapping touches.
                        overlay?.hide()
                    } else if (mode == AvatarMode.IDLE) {
                        overlay?.setMode(mode)
                    } else {
                        overlay?.show(mode)
                    }
                }
                else -> {
                    overlay?.hide()
                    if (mode == AvatarMode.HIDDEN) BubbleAvatar.hide(this)
                    else BubbleAvatar.show(this, mode)
                }
            }
        }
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
                    applyAvatar(AvatarMode.LISTENING)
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
        applyAvatar(AvatarMode.THINKING)
        val settings = AppSettings(this).load()
        val command = CommandParser.parse(heard, settings.commandLanguage)
        // Event only: type + language, never the transcript itself.
        log("I", "command", "type=${command.type} lang=${command.language}")
        // say() mutes the mic (session SPEAKING) before audio starts;
        // the next burst waits for speaking-finished + echo guard.
        fun say(text: String) = say(settings, text)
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
        // Nothing spoken (confirmations off / no speaker): go idle so
        // the 20 s hide countdown runs. While SPEAKING, idle comes
        // from afterSpeakingFinished — forcing it here used to flap
        // the face SPEAKING -> IDLE -> SPEAKING for one command.
        if (session.state == SessionState.PROCESSING) {
            applyAvatar(AvatarMode.IDLE)
        }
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
            com.arengineering.aegis.core.BridgeResult(false, "bridge error")
        }
        runCatching { store?.setTaskStatus(
            id,
            if (result.ok) com.arengineering.aegis.core.TaskStatus.DISPATCHED
            else com.arengineering.aegis.core.TaskStatus.FAILED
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
            .setContentIntent(BubbleAvatar.avatarPendingIntent(this))
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_BURST_LOOP = "burst_loop"
        private const val NOTIFICATION_ID = 1001
        private const val LEVEL_THROTTLE_MS = 100L

        // Past-the-boundary buffer when deferring a burst for the
        // wake-gate cooldown (Handler monotonic vs wall-clock gate).
        private const val COOLDOWN_BUFFER_MS = 50L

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
