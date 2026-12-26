package com.arengineering.aegis.core

/**
 * Speech input/output seams (pure Kotlin) so the whole voice pipeline
 * can run in a virtualised test environment with NO real voice, NO
 * microphone and NO owner present:
 *
 * - Production: Android layer wraps SpeechRecognizer / TextToSpeech.
 * - Tests (JVM + emulator): [FakeSpeechInput] replays synthetic Spanish
 *   phrase-corpus transcripts and STT errors; [FakeSpeechOutput]
 *   records what would have been spoken instead of speaking it.
 *
 * No recordings are stored, cloned or shipped anywhere in this design;
 * fixtures are text transcripts only (see VoicePhraseCorpusTest).
 */
interface SpeechInput {
    /**
     * Start one recognition burst. [onPartial] may fire many times
     * (partial hypotheses); exactly one of [onResult]/[onError] fires
     * to end the burst.
     */
    fun start(
        onResult: (String) -> Unit,
        onError: (Int) -> Unit,
        onPartial: (String) -> Unit = {},
    )

    /** Cancel any in-flight burst; no callback fires after this. */
    fun stop()
}

interface SpeechOutput {
    fun speak(text: String)
    fun shutdown()
}

/**
 * Scripted recogniser for tests: each [start] consumes the next queued
 * event and delivers it synchronously, so a test can drive Listen /
 * burst-loop deterministically (transcript, then error 7, then error
 * 11, ...) without audio, timing sleeps or an emulator microphone.
 * An exhausted script reports [ERROR_NO_MATCH], like a silent room.
 */
class FakeSpeechInput(events: List<Event> = emptyList()) : SpeechInput {

    sealed interface Event {
        /** Partial hypothesis: delivered via onPartial, burst continues. */
        data class Partial(val text: String) : Event
        data class Transcript(val text: String) : Event
        data class Failure(val errorCode: Int) : Event
    }

    private val queue = ArrayDeque(events)

    /** How many bursts were started (asserts backoff/loop behaviour). */
    var burstsStarted: Int = 0
        private set

    var stopped: Boolean = false
        private set

    fun enqueue(event: Event) { queue.addLast(event) }
    fun enqueuePartial(text: String) = enqueue(Event.Partial(text))
    fun enqueueTranscript(text: String) = enqueue(Event.Transcript(text))
    fun enqueueError(errorCode: Int) = enqueue(Event.Failure(errorCode))

    override fun start(
        onResult: (String) -> Unit,
        onError: (Int) -> Unit,
        onPartial: (String) -> Unit,
    ) {
        burstsStarted++
        stopped = false
        // Partials belong to this burst: replay them in order, then
        // the transcript/error that ends it (partial-storm simulation).
        while (true) {
            when (val event = queue.removeFirstOrNull()) {
                is Event.Partial -> onPartial(event.text)
                is Event.Transcript -> { onResult(event.text); return }
                is Event.Failure -> { onError(event.errorCode); return }
                null -> { onError(ERROR_NO_MATCH); return }
            }
        }
    }

    override fun stop() { stopped = true }

    companion object {
        // Mirrors android.speech.SpeechRecognizer.ERROR_NO_MATCH without
        // dragging Android types into the core.
        const val ERROR_NO_MATCH = 7
    }
}

/** Recording TTS double: captures lines, speaks nothing. */
class FakeSpeechOutput : SpeechOutput {
    val spoken = mutableListOf<String>()
    var shutdownCalled: Boolean = false
        private set

    override fun speak(text: String) {
        val clean = text.trim()
        if (clean.isNotEmpty()) spoken += clean
    }

    override fun shutdown() { shutdownCalled = true }
}
