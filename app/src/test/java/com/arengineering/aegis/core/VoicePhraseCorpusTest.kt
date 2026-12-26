package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synthetic voice fixtures: text phrases only.
 *
 * No user voice recordings are stored, cloned or shipped. These are the
 * transcripts a Spanish (es-ES, the default) recogniser is expected to
 * produce for the owner's everyday commands, plus Japanese variants and
 * accent-dropped forms recognisers commonly emit. A synthetic TTS voice
 * can speak any line for on-device smoke checks; the gate itself runs
 * on text, so nobody has to manually test by talking to the phone.
 */
class VoicePhraseCorpusTest {

    private data class Phrase(
        val spoken: String,
        val type: CommandType,
        val language: CommandLanguage,
        val textContains: String,
    )

    private val corpus = listOf(
        // recuerda / remember
        Phrase("Aegis, recuerda que el coche está en el nivel 2", CommandType.REMEMBER, CommandLanguage.ES, "coche"),
        Phrase("oye aegis recuerda que mañana hay colegio", CommandType.REMEMBER, CommandLanguage.ES, "colegio"),
        // Spanish STT phonetic variants of the wake word
        Phrase("ejis, recuerda comprar pilas", CommandType.REMEMBER, CommandLanguage.ES, "pilas"),
        Phrase("egis, busca el estuche", CommandType.SEARCH, CommandLanguage.ES, "estuche"),
        Phrase("ayis, delega revisar el correo", CommandType.DELEGATE, CommandLanguage.ES, "correo"),
        Phrase("aeguis, recuérdame en 1 minuto probar", CommandType.REMIND, CommandLanguage.ES, "1 minuto"),
        Phrase("eguis, recuerda la dirección", CommandType.REMEMBER, CommandLanguage.ES, "dirección"),
        Phrase("águis, recuerda comprar pan", CommandType.REMEMBER, CommandLanguage.ES, "pan"),
        Phrase("ok aegis, estado de tareas", CommandType.STATUS, CommandLanguage.ES, ""),
        Phrase("hey aegis, recuerda comprar sal", CommandType.REMEMBER, CommandLanguage.ES, "sal"),
        Phrase("recuerda comprar pilas", CommandType.REMEMBER, CommandLanguage.ES, "pilas"),
        Phrase("recuerda que la Switch está cargando", CommandType.REMEMBER, CommandLanguage.ES, "Switch"),
        // recuérdame en X / remind (accent-dropped forms included)
        Phrase("Aegis, recuérdame en 1 minuto probar", CommandType.REMIND, CommandLanguage.ES, "1 minuto"),
        Phrase("recuerdame en 10 minutos poner los electrodomésticos", CommandType.REMIND, CommandLanguage.ES, "electrodomésticos"),
        Phrase("recuérdame en 2 horas llamar a mamá", CommandType.REMIND, CommandLanguage.ES, "2 horas"),
        Phrase("avísame a las 9", CommandType.REMIND, CommandLanguage.ES, "9"),
        Phrase("recuerdame que mañana es festivo", CommandType.REMIND, CommandLanguage.ES, "festivo"),
        // delega / delegate
        Phrase("Aegis, delega revisar mi correo", CommandType.DELEGATE, CommandLanguage.ES, "correo"),
        Phrase("delega buscar ofertas de trabajo", CommandType.DELEGATE, CommandLanguage.ES, "ofertas"),
        Phrase("pídele a mi asistente que revise el calendario", CommandType.DELEGATE, CommandLanguage.ES, "calendario"),
        Phrase("manda la tarea de mirar el Mario Kart", CommandType.DELEGATE, CommandLanguage.ES, "Mario Kart"),
        // busca / search
        Phrase("busca el estuche de la Nintendo", CommandType.SEARCH, CommandLanguage.ES, "estuche"),
        Phrase("busca en mi memoria la dirección de Yonago", CommandType.SEARCH, CommandLanguage.ES, "Yonago"),
        Phrase("qué dije sobre el sukiyaki", CommandType.SEARCH, CommandLanguage.ES, "sukiyaki"),
        // estado / status
        Phrase("estado de tareas", CommandType.STATUS, CommandLanguage.ES, ""),
        Phrase("cómo van mis tareas", CommandType.STATUS, CommandLanguage.ES, ""),
        Phrase("Aegis, estado de tareas", CommandType.STATUS, CommandLanguage.ES, ""),
        // nota / note + unprefixed Spanish defaults to ES, never EN
        Phrase("apunta que falta dashi y mirin", CommandType.NOTE, CommandLanguage.ES, "dashi"),
        Phrase("nota comprar pan", CommandType.NOTE, CommandLanguage.ES, "pan"),
        Phrase("comprar ingredientes para sukiyaki", CommandType.NOTE, CommandLanguage.ES, "sukiyaki"),
        // Japanese variants
        Phrase("アエギス、覚えて、車は2階", CommandType.REMEMBER, CommandLanguage.JA, "車"),
        Phrase("思い出させて、30分後", CommandType.REMIND, CommandLanguage.JA, "30分後"),
        Phrase("メモして、牛乳を買う", CommandType.NOTE, CommandLanguage.JA, "牛乳"),
        Phrase("タスクの状態", CommandType.STATUS, CommandLanguage.JA, ""),
        Phrase("お願い、メールを見て", CommandType.DELEGATE, CommandLanguage.JA, "メール"),
        Phrase("探して、鍵", CommandType.SEARCH, CommandLanguage.JA, "鍵"),
    )

    @Test fun everyCorpusPhraseParsesAsExpected() {
        for (phrase in corpus) {
            val cmd = CommandParser.parse(phrase.spoken)
            assertEquals(phrase.spoken, phrase.type, cmd.type)
            assertEquals(phrase.spoken, phrase.language, cmd.language)
            assertTrue(phrase.spoken, cmd.text.contains(phrase.textContains))
        }
    }

    @Test fun spanishIsTheDefaultForUnprefixedSpeech() {
        assertEquals("es-ES", AegisSettings.DEFAULT_LANGUAGE_TAG)
        assertEquals(CommandLanguage.ES, CommandParser.parse("comprar pan").language)
    }

    // STT resilience: errors seen on device (7 = no match, 11 = server
    // disconnected) must retry with backoff, never crash or loop tight.
    @Test fun noMatchAndServerDisconnectedAreRetryable() {
        assertFalse(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_NO_MATCH))
        assertFalse(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_SERVER_DISCONNECTED))
        assertTrue(ServiceGuard.extraPauseMs(ServiceGuard.ERROR_SERVER_DISCONNECTED) > 0)
    }

    @Test fun repeatedSttMissesBackOffExponentiallyToCap() {
        var previous = 0L
        for (misses in 1..14) {
            val pause = BurstPolicy.pauseAfterMisses(misses)
            assertTrue("misses=$misses", pause >= previous)
            assertTrue("misses=$misses", pause <= BurstPolicy.MAX_PAUSE_MS)
            previous = pause
        }
        assertEquals(BurstPolicy.MAX_PAUSE_MS, BurstPolicy.pauseAfterMisses(14))
    }

    @Test fun fatalSttErrorsStillStopCleanly() {
        assertTrue(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_INSUFFICIENT_PERMISSIONS))
        assertTrue(ServiceGuard.isFatalRecognizerError(ServiceGuard.ERROR_LANGUAGE_NOT_SUPPORTED))
    }
}
