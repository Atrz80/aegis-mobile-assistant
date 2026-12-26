package com.arengineering.aegis.core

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
            gate.decide("apunta comprar pilas", WakeGate.FOLLOW_UP_WINDOW_MS + 1),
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

    @Test fun cooldownRemainingLetsServiceDeferBurstInsteadOfEatingCommand() {
        // Emulator regression (ttsEchoPartialStormAndErrorsDoNotRetrigger,
        // expected 1 stored, was 2): after "recuerda recuerda comprar
        // pilas" the "Guardado." watchdog (~1.5 s) + burst pause (~1 s)
        // reopened the mic at ~2.5 s, inside the 3 s cooldown. The
        // search command was consumed and discarded, its read-back
        // never spoken, so the echo that followed matched no spoken
        // line and was accepted as a fresh clear command, re-storing
        // the note. The service now defers the burst by
        // millisUntilCooldownEnd instead of consuming it.
        val gate = WakeGate()
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("aegis, recuerda recuerda comprar pilas", 0L),
        )
        val micReopensAt = VoiceSession.estimatedSpeechMs("Guardado.") +
            BurstPolicy.pauseAfterMisses(0)
        assertTrue(
            "scenario must reopen inside cooldown: $micReopensAt",
            micReopensAt < WakeGate.COOLDOWN_MS,
        )
        assertEquals(
            WakeGate.COOLDOWN_MS - micReopensAt,
            gate.millisUntilCooldownEnd(micReopensAt),
        )
        // Deferred past the cooldown, the search is accepted (and its
        // read-back spoken, which is what echo suppression matches).
        val deferredAt = micReopensAt + gate.millisUntilCooldownEnd(micReopensAt) + 50L
        assertEquals(0L, gate.millisUntilCooldownEnd(deferredAt))
        assertEquals(
            WakeDecision.ACCEPT,
            gate.decide("aegis, busca pilas", deferredAt),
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

    @Test fun allSpanishPhoneticWakeVariantsAreAccepted() {
        // Real on-device log: Spanish STT mangled "Aegis" and every
        // command died as IGNORE_NO_WAKE. All plausible spellings at
        // the start (optionally after oye/ok/hey) must wake AEGIS.
        val variants = listOf(
            "aegis, recuerda comprar pilas",
            "ejis, recuerda comprar pilas",
            "egis, recuerda comprar pilas",
            "ayis, recuerda comprar pilas",
            "aeguis, recuerda comprar pilas",
            "eguis, recuerda comprar pilas",
            "águis, recuerda comprar pilas",
            "oye aegis, recuerda comprar pilas",
            "ok aegis, recuerda comprar pilas",
            "hey aegis, recuerda comprar pilas",
            "oye ejis, recuerda comprar pilas",
            "ok ayis, recuerda comprar pilas",
            "hey águis, recuerda comprar pilas",
        )
        variants.forEachIndexed { i, heard ->
            val gate = WakeGate()
            assertEquals(heard, WakeDecision.ACCEPT, gate.decide(heard, i * 10_000L))
            // Parser strips the variant too, so the command survives.
            val cmd = CommandParser.parse(heard)
            assertEquals(heard, CommandType.REMEMBER, cmd.type)
            assertTrue(heard, cmd.text.contains("pilas"))
        }
        // Wake-only variants open the follow-up window as well.
        assertEquals(WakeDecision.WAKE_ONLY, WakeGate().decide("ayis", 0L))
        assertEquals(WakeDecision.WAKE_ONLY, WakeGate().decide("ok aegis", 0L))
    }

    @Test fun clearCommandVerbsWorkWithoutWakeWord() {
        // Dead-assistant fix: clear imperatives are accepted in burst
        // mode even when the wake word was mangled/dropped entirely.
        val clear = listOf(
            "recuerda comprar pilas" to CommandType.REMEMBER,
            "recuerda que mañana hay colegio" to CommandType.REMEMBER,
            "recuérdame en 1 minuto probar" to CommandType.REMIND,
            "recuerdame llamar a mamá" to CommandType.REMIND,
            "delega revisar mi correo" to CommandType.DELEGATE,
            "busca el estuche de la Nintendo" to CommandType.SEARCH,
            "busca en mi memoria la dirección" to CommandType.SEARCH,
        )
        clear.forEachIndexed { i, (heard, type) ->
            val gate = WakeGate()
            assertEquals(heard, WakeDecision.ACCEPT, gate.decide(heard, i * 10_000L))
            assertEquals(heard, type, CommandParser.parse(heard).type)
        }
    }

    @Test fun noteVerbsAndBareVerbsStayAmbient() {
        val gate = WakeGate()
        val ambient = listOf(
            "apunta que falta dashi",
            "nota comprar pan",
            "recuerda", // bare verb, no content
            "busca", // bare verb, no content
            "delega",
            "estado de tareas",
            "comprar ingredientes para sukiyaki",
        )
        ambient.forEachIndexed { i, heard ->
            assertEquals(
                heard,
                WakeDecision.IGNORE_NO_WAKE,
                gate.decide(heard, i * 10_000L),
            )
        }
    }

    @Test fun clearCommandsStillRespectCooldownAndDuplicates() {
        val gate = WakeGate()
        assertEquals(WakeDecision.ACCEPT, gate.decide("recuerda comprar pilas", 0L))
        assertEquals(
            WakeDecision.IGNORE_COOLDOWN,
            gate.decide("busca el estuche", 1_000L),
        )
        assertEquals(
            WakeDecision.IGNORE_DUPLICATE,
            gate.decide("recuerda comprar pilas", WakeGate.COOLDOWN_MS + 1),
        )
    }

    @Test fun bestHypothesisPrefersAddressedSpelling() {
        // Mangled wake ranked first, usable spelling second.
        assertEquals(
            "ejis, recuerda comprar pilas",
            WakeGate.bestHypothesis(
                listOf("eh, recuerda comprar pilas", "ejis, recuerda comprar pilas"),
            ),
        )
        assertEquals(
            "recuerda comprar pilas",
            WakeGate.bestHypothesis(listOf("comprar pilas", "recuerda comprar pilas")),
        )
        // Nothing addressed: fall back to the top hypothesis (gate
        // will ignore it as ambient in burst mode).
        assertEquals(
            "comprar pan",
            WakeGate.bestHypothesis(listOf("comprar pan", "comprar sal")),
        )
        assertEquals(null, WakeGate.bestHypothesis(emptyList()))
        assertEquals(null, WakeGate.bestHypothesis(listOf(" ", "")))
    }

    @Test fun partialSalvageNeedsRealCommandContent() {
        assertTrue(WakeGate.hasCommandContent("ejis, recuerda comprar pilas"))
        assertTrue(WakeGate.hasCommandContent("recuerda comprar pilas"))
        assertTrue(WakeGate.hasCommandContent("ok aegis, busca el estuche"))
        assertFalse(WakeGate.hasCommandContent("aegis"))
        assertFalse(WakeGate.hasCommandContent("oye aegis"))
        assertFalse(WakeGate.hasCommandContent("apunta comprar pan"))
        assertFalse(WakeGate.hasCommandContent("comprar pan"))
        assertTrue(WakeGate.isAddressedOrClear("ayis, estado de tareas"))
        assertFalse(WakeGate.isAddressedOrClear("estado de tareas"))
    }
}
