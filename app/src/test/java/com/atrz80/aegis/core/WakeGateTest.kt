package com.atrz80.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Burst-loop must not activate on ambient room conversation: only a
 * wake *prefix* counts, ambient NOTE-shaped speech is ignored, and
 * cooldown/duplicate rules stop retriggering. Synthetic transcripts
 * only — no real voice is stored or needed.
 */
class WakeGateTest {

    @Test fun wakePrefixCommandsAreAccepted() {
        val gate = WakeGate()
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("Aegis, recuerda que el coche está en el nivel 2", 0L),
        )
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("oye aegis, recuérdame en 1 minuto probar", 10_000L),
        )
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("アエギス、覚えて、車は2階", 20_000L),
        )
    }

    @Test fun spanishRecogniserVariantsCountAtStartOnly() {
        val gate = WakeGate()
        // Spanish STT hears "Aegis" as ejis/egis.
        assertEquals(WakeDecision.ACCEPT, gate.decide("ejis, recuerda comprar pilas", 0L))
        assertEquals(WakeDecision.ACCEPT, gate.decide("egis, estado de tareas", 10_000L))
        // ...but the parser also strips them before command parsing.
        assertEquals(
            CommandType.REMEMBER,
            CommandParser.parse("ejis, recuerda comprar pilas").type,
        )
    }

    @Test fun ambientSpeechIsIgnoredAndNeverANote() {
        val gate = WakeGate()
        val ambient = listOf(
            "comprar ingredientes para sukiyaki",
            "apunta que falta dashi y mirin",
            "nota comprar pan",
            "recuerda que mañana hay colegio", // addressed to a person, not AEGIS
            "¿has visto el estuche de la Nintendo?",
            "estado de tareas",
        )
        ambient.forEachIndexed { i, heard ->
            assertEquals(
                heard,
                WakeDecision.IGNORE_NO_WAKE,
                gate.decide(heard, i * 10_000L),
            )
        }
    }

    @Test fun wakeWordMidSentenceDoesNotActivate() {
        val gate = WakeGate()
        assertEquals(
            WakeDecision.IGNORE_NO_WAKE,
            gate.decide("le dije a aegis que viniera mañana", 0L),
        )
        assertEquals(
            WakeDecision.IGNORE_NO_WAKE,
            gate.decide("el aegis de la tele no funciona", 10_000L),
        )
        assertFalse(CommandParser.hasWakeWord("le dije a aegis que viniera"))
        assertTrue(CommandParser.hasWakeWord("aegis, ven"))
    }

    @Test fun wakeWordMustBeWholeToken() {
        val gate = WakeGate()
        assertEquals(
            WakeDecision.IGNORE_NO_WAKE,
            gate.decide("aegisxyz recuerda esto", 0L),
        )
    }

    @Test fun wakeOnlyOpensFollowUpWindow() {
        val gate = WakeGate()
        assertEquals(WakeDecision.WAKE_ONLY, gate.decide("Aegis", 0L))
        assertTrue(gate.followUpOpen(1_000L))
        // Next utterance needs no prefix inside the window...
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("recuerda comprar pilas", 2_000L),
        )
        // ...and the window is consumed by that command.
        assertFalse(gate.followUpOpen(3_000L))
        assertEquals(
            WakeDecision.IGNORE_NO_WAKE,
            gate.decide("y también pan", 20_000L),
        )
    }

    @Test fun followUpWindowExpires() {
        val gate = WakeGate()
        assertEquals(WakeDecision.WAKE_ONLY, gate.decide("oye aegis", 0L))
        assertEquals(
            WakeDecision.IGNORE_NO_WAKE,
            gate.decide("recuerda comprar pilas", WakeGate.FOLLOW_UP_WINDOW_MS + 1),
        )
    }

    @Test fun cooldownBlocksRetriggerAfterCommand() {
        val gate = WakeGate()
        assertEquals(WakeDecision.ACCEPT, gate.decide("aegis, recuerda uno", 0L))
        // Tail of the sentence / confirmation echo inside cooldown:
        assertEquals(
            WakeDecision.IGNORE_COOLDOWN,
            gate.decide("aegis, recuerda dos", 1_000L),
        )
        assertTrue(gate.inCooldown(2_999L))
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("aegis, recuerda dos", WakeGate.COOLDOWN_MS),
        )
    }

    @Test fun duplicateTranscriptIsSuppressed() {
        val gate = WakeGate()
        assertEquals(WakeDecision.ACCEPT, gate.decide("aegis, estado de tareas", 0L))
        // Recogniser re-emits the same transcript after cooldown:
        assertEquals(
            WakeDecision.IGNORE_DUPLICATE,
            gate.decide("aegis, estado de tareas", WakeGate.COOLDOWN_MS + 1),
        )
        // Same command again later is a real new request:
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("aegis, estado de tareas", WakeGate.DUPLICATE_WINDOW_MS + 1),
        )
    }

    @Test fun resetClearsCooldownAndWindow() {
        val gate = WakeGate()
        gate.decide("aegis, recuerda uno", 0L)
        gate.reset()
        assertFalse(gate.inCooldown(0L))
        assertEquals(WakeDecision.ACCEPT, gate.decide("aegis, recuerda uno", 0L))
    }

    @Test fun fakeSpeechDrivesGateWithoutMicrophone() {
        // Virtualised pipeline: scripted corpus + STT errors, no audio.
        val input = FakeSpeechInput(
            listOf(
                FakeSpeechInput.Event.Transcript("comprar pan"), // ambient
                FakeSpeechInput.Event.Transcript("aegis, recuerda comprar pan"),
                FakeSpeechInput.Event.Failure(11), // server disconnected
                FakeSpeechInput.Event.Failure(7), // no match
            ),
        )
        val gate = WakeGate()
        val decisions = mutableListOf<WakeDecision>()
        val errors = mutableListOf<Int>()
        repeat(4) { i ->
            input.start(
                onResult = { decisions += gate.decide(it, i * 10_000L) },
                onError = { errors += it },
            )
        }
        assertEquals(
            listOf(WakeDecision.IGNORE_NO_WAKE, WakeDecision.ACCEPT),
            decisions,
        )
        assertEquals(listOf(11, 7), errors)
        assertEquals(4, input.burstsStarted)
        // Exhausted script behaves like a silent room.
        var exhausted = -1
        input.start(onResult = {}, onError = { exhausted = it })
        assertEquals(FakeSpeechInput.ERROR_NO_MATCH, exhausted)
    }

    @Test fun fakeSpeechOutputRecordsInsteadOfSpeaking() {
        val output = FakeSpeechOutput()
        output.speak("Guardado.")
        output.speak("  ")
        output.shutdown()
        assertEquals(listOf("Guardado."), output.spoken)
        assertTrue(output.shutdownCalled)
    }
}
