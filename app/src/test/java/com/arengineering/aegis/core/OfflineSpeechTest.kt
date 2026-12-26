package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSpeechTest {

    @Test fun catalogHasSpanishAndJapaneseApacheModels() {
        assertEquals("es-ES", OfflineModels.SPANISH.languageTag)
        assertEquals("ja-JP", OfflineModels.JAPANESE.languageTag)
        assertTrue(OfflineModels.ALL.all { it.license == "Apache-2.0" })
        assertTrue(OfflineModels.ALL.all { it.downloadUrl.startsWith("https://") })
        assertNull(OfflineModels.forLanguage("en-US"))
        assertEquals(OfflineModels.SPANISH, OfflineModels.forLanguage("es-es"))
    }

    @Test fun enginePolicyOfflineFirstGoogleFallback() {
        assertEquals(SpeechEngineKind.VOSK_OFFLINE,
            SpeechEnginePolicy.choose("es-ES", true, true))
        assertEquals(SpeechEngineKind.VOSK_OFFLINE,
            SpeechEnginePolicy.choose("ja-JP", true, false))
        assertEquals(SpeechEngineKind.GOOGLE_FALLBACK,
            SpeechEnginePolicy.choose("es-ES", false, true))
        // No offline model exists for English: never claim Vosk there.
        assertEquals(SpeechEngineKind.GOOGLE_FALLBACK,
            SpeechEnginePolicy.choose("en-US", true, true))
        assertEquals(SpeechEngineKind.NONE,
            SpeechEnginePolicy.choose("es-ES", false, false))
    }

    @Test fun wakeKeywordsCoverAddressForms() {
        assertEquals(listOf("aegis", "oye aegis", "ok aegis"), WakeKeywords.PHRASES)
        assertTrue(WakeKeywords.phrasesFileContent().contains("oye aegis\n"))
    }

    @Test fun voskJsonParsing() {
        assertEquals("recuerda comprar pilas",
            VoskResultParser.text("""{"text" : "recuerda comprar pilas"}"""))
        assertEquals("oye aegis",
            VoskResultParser.partial("""{"partial" : "oye aegis"}"""))
        assertEquals("", VoskResultParser.text("""{"partial" : "oye"}"""))
        assertEquals("", VoskResultParser.text(null))
        assertEquals("", VoskResultParser.text("not json"))
        assertEquals("a \"b\" c",
            VoskResultParser.text("""{"text":"a \"b\" c"}"""))
        assertEquals("águis",
            VoskResultParser.text("""{"text":"águis"}"""))
    }

    @Test fun voskTranscriptDrivesWakeGateAndParser() {
        // Corpus path: Vosk JSON -> transcript -> gate -> command.
        val heard = VoskResultParser.text(
            """{"text" : "oye aegis recuerda comprar pilas"}""")
        val gate = WakeGate()
        assertEquals(WakeDecision.ACCEPT, gate.decide(heard, 1_000L))
        val command = CommandParser.parse(heard, CommandLanguage.ES)
        assertEquals(CommandType.REMEMBER, command.type)
        assertTrue(command.text.contains("pilas"))
        // Ambient Vosk transcript stays ignored, never stored.
        assertEquals(WakeDecision.IGNORE_NO_WAKE,
            WakeGate().decide("apunta comprar pan", 1_000L))
    }

    @Test fun pcm16ConversionAndLevel() {
        val silence = AudioConfig.pcm16ToFloat(ByteArray(AudioConfig.FRAME_BYTES))
        assertEquals(AudioConfig.FRAME_SAMPLES, silence.size)
        assertEquals(0f, AudioConfig.rmsLevel(silence), 0.001f)
        // Full-scale positive sample: 0x7FFF little-endian.
        val loud = AudioConfig.pcm16ToFloat(byteArrayOf(0xFF.toByte(), 0x7F))
        assertEquals(0.99997f, loud[0], 0.001f)
        assertEquals(16_000, AudioConfig.SAMPLE_RATE_HZ)
    }

    @Test fun safeZipEntriesRejectTraversal() {
        assertTrue(SafeZipEntry.isSafe("vosk-model-small-es-0.42/am/final.mdl"))
        assertFalse(SafeZipEntry.isSafe("../evil"))
        assertFalse(SafeZipEntry.isSafe("a/../../evil"))
        assertFalse(SafeZipEntry.isSafe("/etc/passwd"))
        assertFalse(SafeZipEntry.isSafe("C:\\evil"))
        assertEquals("am/final.mdl", SafeZipEntry.relativePath(
            "vosk-model-small-es-0.42/am/final.mdl", "vosk-model-small-es-0.42"))
        assertNull(SafeZipEntry.relativePath(
            "vosk-model-small-es-0.42/", "vosk-model-small-es-0.42"))
        assertNull(SafeZipEntry.relativePath("../evil", "vosk-model-small-es-0.42"))
    }

    @Test fun fakeWakeEngineFiresAndResets() {
        val engine = FakeWakeWordEngine(fireOnFrame = 3)
        assertNull(engine.feed(FloatArray(10)))
        assertNull(engine.feed(FloatArray(10)))
        assertEquals("aegis", engine.feed(FloatArray(10)))
        engine.reset()
        assertEquals(0, engine.framesFed)
        engine.close()
        assertTrue(engine.closed)
    }

    @Test fun downloadProgress() {
        assertEquals(50, DownloadProgress.percent(50, 100))
        assertEquals(100, DownloadProgress.percent(200, 100))
        assertEquals(-1, DownloadProgress.percent(10, -1))
    }
}
