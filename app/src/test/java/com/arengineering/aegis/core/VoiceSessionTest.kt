package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Virtualised regression for the on-device report "voice
 * communication jumps constantly and does weird things".
 *
 * Simulated here with fake STT/TTS and injected time — no microphone,
 * no real voice: TTS echo into the mic, Vosk/platform partial storms,
 * recogniser errors (7/11), stale callbacks from dead bursts, and
 * duplicate starts. The session state machine must keep exactly one
 * loop, mute the mic while speaking, drop its own echo, and keep the
 * listening indicator stable.
 */
class VoiceSessionTest {

    @Test fun micStaysMutedWhileSpeakingAndThroughEchoGuard() {
        val session = VoiceSession()
        val gen = session.requestStartBurst(0L)!!
        assertEquals(
            FinalDecision.PROCESS,
            session.onFinal(gen, "aegis, recuerda comprar pilas", 1_000L),
        )
        val token = session.onSpeakingStarted("Guardado.", 1_100L)
        // The old bug: next burst ~1 s later, over the confirmation.
        assertNull(session.requestStartBurst(2_100L))
        assertTrue(session.micMuted(2_100L))
        assertNull(session.millisUntilMicFree(2_100L)) // until finish event

        assertTrue(session.onSpeakingFinished(token, 2_600L))
        // Echo guard: tail/reverb must not be recognised either.
        assertNull(session.requestStartBurst(2_700L))
        assertEquals(600L, session.millisUntilMicFree(2_700L))
        assertNotNull(session.requestStartBurst(2_600L + VoiceSession.ECHO_GUARD_MS))
        assertEquals(SessionState.LISTENING, session.state)
    }

    @Test fun ttsEchoFinalIsDroppedBeforeWakeGate() {
        val session = VoiceSession()
        val gate = WakeGate()
        // Search read-back is clear-command-shaped: without echo
        // suppression it would re-trigger and re-store itself.
        val gen1 = session.requestStartBurst(0L)!!
        assertEquals(FinalDecision.PROCESS, session.onFinal(gen1, "aegis, busca pilas", 100L))
        val token = session.onSpeakingStarted("recuerda comprar pilas", 200L)
        assertTrue(session.onSpeakingFinished(token, 2_000L))

        val gen2 = session.requestStartBurst(2_000L + VoiceSession.ECHO_GUARD_MS)!!
        // Recogniser latency: echo final lands after the mic reopened.
        assertEquals(
            FinalDecision.IGNORE_ECHO,
            session.onFinal(gen2, "recuerda comprar pilas", 3_000L),
        )
        assertEquals(SessionState.IDLE, session.state)
        // And a mangled echo ("guardado" style containment) too.
        val gen3 = session.requestStartBurst(3_100L)!!
        assertEquals(
            FinalDecision.IGNORE_ECHO,
            session.onFinal(gen3, "comprar pilas", 3_200L),
        )
        // A genuinely new command after the echo window processes.
        val gen4 = session.requestStartBurst(3_300L)!!
        assertEquals(
            FinalDecision.PROCESS,
            session.onFinal(gen4, "aegis, recuerda comprar pan", 7_000L),
        )
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("aegis, recuerda comprar pan", 7_000L),
        )
    }

    @Test fun echoMatchingIsFoldedAndBounded() {
        val session = VoiceSession()
        val token = session.onSpeakingStarted("Guardado.", 0L)
        assertTrue(session.isEcho("guardado", 500L)) // while speaking
        assertTrue(session.onSpeakingFinished(token, 1_000L))
        assertTrue(session.isEcho("¡Guardado!", 2_000L))
        assertFalse(session.isEcho("recuerda comprar pan", 2_000L))
        // After the echo window the same words are the user's again.
        assertFalse(
            session.isEcho("guardado", 1_000L + VoiceSession.ECHO_WINDOW_MS + 1),
        )
    }

    @Test fun partialStormShowsListeningFaceOncePerBurst() {
        val session = VoiceSession()
        val gen = session.requestStartBurst(0L)!!
        var shows = 0
        // Vosk/platform partials: many per second, growing hypothesis.
        val partials = listOf(
            "aegis", "aegis recuerda", "aegis recuerda comprar",
            "aegis recuerda comprar pilas", "aegis recuerda comprar pilas",
            "ejis recuerda comprar pilas",
        )
        partials.forEachIndexed { i, partial ->
            if (session.onPartial(gen, partial, i * 100L) ==
                PartialDecision.SHOW_LISTENING) shows++
        }
        assertEquals(1, shows)
        // Ambient partials never show it; next burst may show again.
        assertEquals(
            FinalDecision.PROCESS,
            session.onFinal(gen, "aegis, recuerda comprar pilas", 1_000L),
        )
        session.onProcessingDone()
        val gen2 = session.requestStartBurst(2_000L)!!
        assertEquals(
            PartialDecision.IGNORE,
            session.onPartial(gen2, "comprar pan para cenar", 2_100L),
        )
        assertEquals(
            PartialDecision.SHOW_LISTENING,
            session.onPartial(gen2, "recuerda comprar pan", 2_200L),
        )
    }

    @Test fun staleCallbacksAndDuplicateStartsCannotMultiplyLoops() {
        val session = VoiceSession()
        val gen1 = session.requestStartBurst(0L)!!
        // Double tap / second start command while listening: refused.
        assertNull(session.requestStartBurst(100L))
        assertTrue(session.onError(gen1)) // error 7 ends burst 1
        val gen2 = session.requestStartBurst(1_000L)!!
        assertTrue(gen2 > gen1)
        // Dead recogniser from burst 1 fires late: ignored entirely.
        assertEquals(
            FinalDecision.IGNORE_STALE,
            session.onFinal(gen1, "aegis, recuerda esto", 1_100L),
        )
        assertFalse(session.onError(gen1))
        assertEquals(
            PartialDecision.IGNORE,
            session.onPartial(gen1, "aegis, recuerda esto", 1_100L),
        )
        // Burst 2 is untouched by all of that.
        assertEquals(SessionState.LISTENING, session.state)
        assertEquals(
            FinalDecision.PROCESS,
            session.onFinal(gen2, "aegis, recuerda esto", 1_200L),
        )
        // Duplicate final for the same burst: not listening any more.
        assertEquals(
            FinalDecision.IGNORE_NOT_LISTENING,
            session.onFinal(gen2, "aegis, recuerda esto", 1_300L),
        )
    }

    @Test fun speakingFinishIsIdempotentAcrossCallbackAndWatchdog() {
        val session = VoiceSession()
        val token = session.onSpeakingStarted("Te avisaré.", 0L)
        assertTrue(session.onSpeakingFinished(token, 1_500L)) // real onDone
        assertFalse(session.onSpeakingFinished(token, 3_000L)) // watchdog late
        assertFalse(session.onSpeakingFinished(3_100L)) // stray callback
        assertEquals(SessionState.IDLE, session.state)
        // Watchdog estimate is bounded: never instant, never a stall.
        assertTrue(VoiceSession.estimatedSpeechMs("Guardado.") in 1_200L..3_000L)
        assertTrue(VoiceSession.estimatedSpeechMs("x".repeat(500)) <= 12_000L)
    }

    @Test fun modeDebouncerCoalescesAvatarFlips() {
        val debouncer = ModeDebouncer()
        val painted = mutableListOf<AvatarMode>()
        fun offer(mode: AvatarMode, at: Long) {
            debouncer.offer(mode, at)?.let { painted += it }
        }
        offer(AvatarMode.LISTENING, 0L)
        offer(AvatarMode.THINKING, 100L) // debounced: no flicker
        offer(AvatarMode.SPEAKING, 200L) // immediate: mouth must move
        offer(AvatarMode.IDLE, 300L) // debounced behind speaking dwell
        assertEquals(
            listOf(AvatarMode.LISTENING, AvatarMode.SPEAKING),
            painted,
        )
        assertEquals(400L, debouncer.millisUntilFlush(300L))
        assertNull(debouncer.flush(600L))
        assertEquals(AvatarMode.IDLE, debouncer.flush(700L))
        // Same mode re-offered paints nothing (stable indicator).
        assertNull(debouncer.offer(AvatarMode.IDLE, 5_000L))
    }

    /**
     * End-to-end virtualised simulation: fake STT replays a partial
     * storm + command + TTS echo + errors 11/7; fake TTS records the
     * confirmation. Exactly one command must be processed, the echo
     * dropped, errors must not kill or duplicate the loop.
     */
    @Test fun virtualisedEchoPartialAndErrorSimulation() {
        val session = VoiceSession()
        val gate = WakeGate()
        val output = FakeSpeechOutput()
        val input = FakeSpeechInput()
        // Burst 1: partial storm, then the command.
        repeat(5) { input.enqueuePartial("aegis, recuerda comprar pilas") }
        input.enqueueTranscript("aegis, recuerda comprar pilas")
        // Burst 2: the confirmation echo coming back through the mic.
        input.enqueueTranscript("guardado")
        // Burst 3/4: recogniser errors; burst 5: a real new command.
        input.enqueueError(11)
        input.enqueueError(7)
        input.enqueueTranscript("aegis, recuerda comprar pan")

        var now = 0L
        var listeningShows = 0
        val processed = mutableListOf<String>()
        repeat(5) {
            val gen = session.requestStartBurst(now)
            assertNotNull("burst refused at t=$now state=${session.state}", gen)
            input.start(
                onResult = { heard ->
                    when (session.onFinal(gen!!, heard, now)) {
                        FinalDecision.PROCESS -> {
                            if (gate.decide(heard, now) == WakeDecision.ACCEPT) {
                                processed += heard
                                // Confirmation spoken with mic muted.
                                val token = session.onSpeakingStarted("Guardado.", now)
                                output.speak("Guardado.")
                                now += VoiceSession.estimatedSpeechMs("Guardado.")
                                assertTrue(session.onSpeakingFinished(token, now))
                                now += VoiceSession.ECHO_GUARD_MS
                            } else {
                                session.onProcessingDone()
                            }
                        }
                        else -> Unit // echo/stale: dropped, nothing stored
                    }
                },
                onError = { error ->
                    assertTrue(session.onError(gen!!))
                    now += if (error == 11) 800L else 2_000L // backoff
                },
                onPartial = { partial ->
                    if (session.onPartial(gen!!, partial, now) ==
                        PartialDecision.SHOW_LISTENING) listeningShows++
                },
            )
            now += 1_000L // burst pause
        }
        assertEquals(
            listOf(
                "aegis, recuerda comprar pilas",
                "aegis, recuerda comprar pan",
            ),
            processed,
        )
        assertEquals(listOf("Guardado.", "Guardado."), output.spoken)
        assertEquals(1, listeningShows) // partial storm -> one face show
        assertEquals(5, input.burstsStarted) // one loop, no multiplication
    }
}
