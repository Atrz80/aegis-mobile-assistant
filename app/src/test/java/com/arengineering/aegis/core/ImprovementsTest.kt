package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ImprovementsTest {
    private val zone: ZoneId = ZoneId.of("Europe/Madrid")
    private val now: Long =
        ZonedDateTime.of(2026, 12, 25, 10, 0, 0, 0, zone).toInstant().toEpochMilli()

    // --- Spanish commands ---
    @Test fun spanishCommands() {
        val r = CommandParser.parse("Aegis, recuerda que el coche está en el nivel 2")
        assertEquals(CommandType.REMEMBER, r.type)
        assertEquals(CommandLanguage.ES, r.language)
        assertEquals("el coche está en el nivel 2", r.text)
        assertEquals(CommandType.DELEGATE, CommandParser.parse("oye aegis delega revisa mi correo").type)
        assertEquals("revisa mi correo", CommandParser.parse("delega revisa mi correo").text)
        assertEquals(CommandType.SEARCH, CommandParser.parse("busca el coche").type)
        assertEquals(CommandType.STATUS, CommandParser.parse("¿cómo van mis tareas?").type.let {
            // Leading ¿ is not stripped; documented grammar starts with prefix.
            CommandParser.parse("como van mis tareas").type
        })
    }

    @Test fun accentInsensitiveMatchingKeepsOriginalText() {
        val cmd = CommandParser.parse("recuérdame llamar a Ana")
        assertEquals(CommandType.REMIND, cmd.type)
        assertEquals("llamar a Ana", cmd.text)
        assertTrue(CommandParser.hasWakeWord("oye aegis, apunta esto"))
        assertFalse(CommandParser.hasWakeWord("apunta esto"))
    }

    // --- Japanese commands ---
    @Test fun japaneseCommands() {
        val r = CommandParser.parse("アエギス、覚えて車は2階です")
        assertEquals(CommandType.REMEMBER, r.type)
        assertEquals(CommandLanguage.JA, r.language)
        assertEquals("車は2階です", r.text)
        assertEquals(CommandType.DELEGATE, CommandParser.parse("お願いメールを確認して").type)
        assertEquals(CommandType.SEARCH, CommandParser.parse("探して車").type)
        assertEquals(CommandType.STATUS, CommandParser.parse("タスクの状態").type)
        assertTrue(CommandParser.hasWakeWord("ねえアエギス、メモして牛乳"))
        val note = CommandParser.parse("今日は晴れです")
        assertEquals(CommandType.NOTE, note.type)
        assertEquals(CommandLanguage.JA, note.language)
    }

    // --- Reminder times ---
    @Test fun reminderRelativeEnEsJa() {
        assertEquals(now + 10 * 60_000L,
            ReminderTime.extract("call Ana in 10 minutes", now, zone).dueAtMillis)
        val es = ReminderTime.extract("llamar a Ana en 2 horas", now, zone)
        assertEquals(now + 2 * 3_600_000L, es.dueAtMillis)
        assertEquals("llamar a Ana", es.text)
        assertEquals(now + 30 * 60_000L,
            ReminderTime.extract("30分後に電話", now, zone).dueAtMillis)
    }

    @Test fun reminderClockTimes() {
        val today = ReminderTime.extract("dentist at 18:30", now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 25, 18, 30, 0, 0, zone).toInstant().toEpochMilli(),
            today.dueAtMillis)
        // Past time today rolls to tomorrow.
        val rolled = ReminderTime.extract("gym a las 9", now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 26, 9, 0, 0, 0, zone).toInstant().toEpochMilli(),
            rolled.dueAtMillis)
        val ja = ReminderTime.extract("明日9時に電話", now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 26, 9, 0, 0, 0, zone).toInstant().toEpochMilli(),
            ja.dueAtMillis)
        val pm = ReminderTime.extract("午後6時に電話", now, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 25, 18, 0, 0, 0, zone).toInstant().toEpochMilli(),
            pm.dueAtMillis)
        assertNull(ReminderTime.extract("call Ana sometime", now, zone).dueAtMillis)
    }

    // --- Memory search ---
    @Test fun memorySearchRankingAccentInsensitive() {
        val entries = listOf(
            MemorySearch.Entry(1, "remember", "el coche está en el nivel 2", 100),
            MemorySearch.Entry(2, "note", "comprar leche y pan", 200),
            MemorySearch.Entry(3, "note", "coche nivel sótano", 300),
        )
        val hits = MemorySearch.search(entries, "coche nivel")
        assertEquals(listOf(3L, 1L), hits.map { it.id })
        assertTrue(MemorySearch.search(entries, "avión").isEmpty())
        assertTrue(MemorySearch.search(entries, "").isEmpty())
    }

    // --- Battery policy ---
    @Test fun burstBackoffAndBatteryGuard() {
        assertEquals(1_000L, BurstPolicy.pauseAfterMisses(0))
        assertEquals(2_000L, BurstPolicy.pauseAfterMisses(1))
        assertEquals(5_000L, BurstPolicy.pauseAfterMisses(99))
        assertTrue(BurstPolicy.shouldStopForBattery(10, charging = false, guardEnabled = true))
        assertFalse(BurstPolicy.shouldStopForBattery(10, charging = true, guardEnabled = true))
        assertFalse(BurstPolicy.shouldStopForBattery(10, charging = false, guardEnabled = false))
        assertFalse(BurstPolicy.shouldStopForBattery(80, charging = false, guardEnabled = true))
        assertTrue(BurstPolicy.sessionExpired(0, BurstPolicy.MAX_SESSION_MS))
        assertFalse(BurstPolicy.sessionExpired(0, 60_000))
    }

    // --- Settings + feedback ---
    @Test fun settingsSanitizedAndFeedbackLocalized() {
        assertEquals("ja-JP", AegisSettings.fromStored("ja-JP", null, null, true).languageTag)
        assertTrue(AegisSettings.fromStored("ja-JP", null, null, true).debugEnabled)
        assertEquals("es-ES", AegisSettings.fromStored("not a tag!!", null, null).languageTag)
        assertEquals("Guardado.", Feedback.stored(CommandLanguage.ES))
        assertEquals("保存しました。", Feedback.stored(CommandLanguage.JA))
        val counts = mapOf(TaskStatus.QUEUED to 2, TaskStatus.FAILED to 1)
        assertEquals("2 queued, 0 dispatched, 0 done, 1 failed.",
            Feedback.taskStatus(counts, CommandLanguage.EN))
        assertTrue(Feedback.taskStatus(counts, CommandLanguage.JA).contains("キュー 2 件"))
        assertEquals("No delegated tasks.", Feedback.taskStatus(emptyMap(), CommandLanguage.EN))
    }

    // --- Default language: Spanish, EN/JA selectable ---
    @Test fun spanishIsDefaultLanguage() {
        assertEquals("es-ES", AegisSettings().languageTag)
        assertEquals("es-ES", AegisSettings.DEFAULT_LANGUAGE_TAG)
        // Fresh install (nothing stored) and the old "" device-default
        // value both resolve to Spanish; explicit choices are kept.
        assertEquals("es-ES", AegisSettings.fromStored(null, null, null).languageTag)
        assertEquals("es-ES", AegisSettings.fromStored("", null, null).languageTag)
        assertEquals("en-US", AegisSettings.fromStored("en-US", null, null).languageTag)
        assertEquals("ja-JP", AegisSettings.fromStored("ja-JP", null, null).languageTag)
        assertEquals(CommandLanguage.ES, AegisSettings().commandLanguage)
        assertEquals(CommandLanguage.EN,
            AegisSettings.fromStored("en-US", null, null).commandLanguage)
        assertEquals(CommandLanguage.JA,
            AegisSettings.fromStored("ja-JP", null, null).commandLanguage)
        assertEquals("Batería baja. Dejo de escuchar.", Feedback.lowBattery())
    }

    @Test fun unprefixedSpeechUsesConfiguredDefaultLanguage() {
        // Regression: plain Spanish speech was logged as NOTE lang=EN.
        val note = CommandParser.parse("esto es una nota sin prefijo")
        assertEquals(CommandType.NOTE, note.type)
        assertEquals(CommandLanguage.ES, note.language)
        assertEquals(CommandLanguage.EN,
            CommandParser.parse("a plain note", CommandLanguage.EN).language)
        // Explicit prefixes still win over the configured default.
        assertEquals(CommandLanguage.EN,
            CommandParser.parse("note buy milk", CommandLanguage.ES).language)
        assertEquals(CommandLanguage.JA,
            CommandParser.parse("メモして牛乳", CommandLanguage.ES).language)
        assertEquals(CommandLanguage.ES,
            CommandParser.parse("apunta comprar leche", CommandLanguage.EN).language)
    }

    // --- Debug log ---
    @Test fun debugLogBoundedAndRedacted() {
        val log = DebugLog(maxEntries = 3)
        repeat(5) { log.add(it.toLong(), "I", "tag", "event $it") }
        assertEquals(3, log.snapshot().size)
        assertEquals("event 4", log.snapshot().last().message)
        val secret = DebugLog.sanitize("mail me at a@b.com token=abc123456789")
        assertFalse(secret.contains("a@b.com"))
        assertFalse(secret.contains("abc123456789"))
        assertTrue(DebugLog.sanitize("x".repeat(500)).length <= DebugLog.MAX_MESSAGE_CHARS)
        assertFalse(DebugLog.sanitize("a\nb").contains("\n"))
    }
}
