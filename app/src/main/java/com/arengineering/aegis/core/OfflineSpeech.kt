package com.arengineering.aegis.core

/**
 * Offline speech stack (pure Kotlin policy + parsing, unit-tested).
 *
 * Why: on-device logs showed the platform recogniser mangling the wake
 * word in Spanish and failing bursts with errors 7 (no match) and 11
 * (server disconnected). The fix is open-source on-device speech:
 *
 * - **Vosk** (Apache-2.0, Maven Central `com.alphacephei:vosk-android`)
 *   for streaming command recognition in Spanish/Japanese. Models are
 *   downloaded on demand into app-private storage, never bundled, so
 *   the APK does not grow by 40-50 MB per language.
 * - **Sherpa-ONNX keyword spotting** for a dedicated "Aegis" wake
 *   engine. That half is currently a seam, not a shipped engine: see
 *   [SherpaKws.BLOCKER]. Until it lands, wake detection runs on Vosk
 *   transcripts through [WakeGate], exactly as it did on platform STT.
 * - **Platform SpeechRecognizer** stays as the fallback whenever no
 *   offline model is installed (or the language has none, e.g. en-US).
 *
 * Nothing here fakes recognition: [FakeWakeWordEngine] exists only so
 * tests can drive the AudioRecord pipeline deterministically.
 */

enum class SpeechEngineKind { VOSK_OFFLINE, GOOGLE_FALLBACK, NONE }

/** One downloadable offline model. Sizes are the publisher's figures. */
data class OfflineModel(
    val id: String,
    val languageTag: String,
    val downloadUrl: String,
    val approxSizeMb: Int,
    val license: String,
    /** Top folder inside the zip; stripped on unpack. */
    val archiveRoot: String,
)

object OfflineModels {
    // Alpha Cephei small models, Apache-2.0 (code and these weights).
    // https://alphacephei.com/vosk/models
    val SPANISH = OfflineModel(
        id = "vosk-model-small-es-0.42",
        languageTag = "es-ES",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip",
        approxSizeMb = 40,
        license = "Apache-2.0",
        archiveRoot = "vosk-model-small-es-0.42",
    )
    val JAPANESE = OfflineModel(
        id = "vosk-model-small-ja-0.22",
        languageTag = "ja-JP",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip",
        approxSizeMb = 50,
        license = "Apache-2.0",
        archiveRoot = "vosk-model-small-ja-0.22",
    )

    val ALL = listOf(SPANISH, JAPANESE)

    /** Offline model for [languageTag], or null (en-US: platform STT). */
    fun forLanguage(languageTag: String): OfflineModel? =
        ALL.firstOrNull { it.languageTag.equals(languageTag, ignoreCase = true) }
}

object SpeechEnginePolicy {
    /**
     * Offline first when its model is on disk; platform recogniser as
     * fallback; NONE only when neither can run (service stops cleanly
     * via ServiceGuard instead of crash-looping).
     */
    fun choose(
        languageTag: String,
        offlineModelInstalled: Boolean,
        platformRecognizerAvailable: Boolean,
    ): SpeechEngineKind = when {
        offlineModelInstalled && OfflineModels.forLanguage(languageTag) != null ->
            SpeechEngineKind.VOSK_OFFLINE
        platformRecognizerAvailable -> SpeechEngineKind.GOOGLE_FALLBACK
        else -> SpeechEngineKind.NONE
    }
}

/** Wake phrases for the keyword spotter / transcript gate. */
object WakeKeywords {
    val PHRASES = listOf("aegis", "oye aegis", "ok aegis")

    /**
     * Plain-phrase keyword list. Sherpa-ONNX consumes tokenised lines
     * (its `text2token` step converts phrases with the model's token
     * table); this list is the input to that step, not a ready-made
     * keywords.txt. Do not ship it as one.
     */
    fun phrasesFileContent(): String = PHRASES.joinToString("\n") + "\n"
}

object SherpaKws {
    const val ENGINE_LICENSE = "Apache-2.0"
    // English GigaSpeech KWS model: Apache-2.0 per its model card.
    const val VERIFIED_MODEL = "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"

    /**
     * Documented blocker (verified 2026-12-25): sherpa-onnx publishes
     * no Maven Central Android artifact; the official AAR ships only
     * via GitHub releases and bundles ONNX Runtime, which grows the
     * APK by tens of MB. The Spanish open-vocabulary KWS model's
     * weight licence could not be verified from an official source,
     * so it must not be redistributed/downloaded by the app yet.
     * Shipping path when unblocked: fetch the AAR at build time with
     * a pinned SHA-256, download the KWS model on demand like Vosk,
     * tokenise [WakeKeywords.PHRASES] with text2token, and implement
     * [WakeWordEngine] over KeywordSpotter. Until then the seam below
     * is the integration point and wake runs on Vosk transcripts.
     */
    const val BLOCKER =
        "No Maven AAR (GitHub-release AAR + ONNX Runtime APK growth); " +
            "Spanish KWS model weight licence unverified."
}

/**
 * Dedicated wake-word engine seam. Production implementation will be
 * Sherpa-ONNX KeywordSpotter (see [SherpaKws.BLOCKER]); tests use
 * [FakeWakeWordEngine]. Feed 16 kHz mono float frames from the
 * AudioRecord pipeline; returns the spotted keyword or null.
 */
interface WakeWordEngine {
    fun feed(samples: FloatArray): String?
    fun reset()
    fun close()
}

/** Scripted wake engine for tests: fires on the Nth fed frame. */
class FakeWakeWordEngine(
    private val fireOnFrame: Int = 1,
    private val keyword: String = "aegis",
) : WakeWordEngine {
    var framesFed: Int = 0
        private set
    var closed: Boolean = false
        private set

    override fun feed(samples: FloatArray): String? {
        framesFed++
        return if (framesFed == fireOnFrame) keyword else null
    }

    override fun reset() { framesFed = 0 }
    override fun close() { closed = true }
}

/** 16 kHz mono PCM16: what Vosk and Sherpa-ONNX both consume. */
object AudioConfig {
    const val SAMPLE_RATE_HZ = 16_000
    const val FRAME_SAMPLES = 1_600 // 100 ms
    const val FRAME_BYTES = FRAME_SAMPLES * 2

    /** Little-endian PCM16 bytes -> float samples in [-1, 1]. */
    fun pcm16ToFloat(bytes: ByteArray, length: Int = bytes.size): FloatArray {
        val samples = length / 2
        val out = FloatArray(samples)
        for (i in 0 until samples) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo) / 32768f
        }
        return out
    }

    /** RMS level 0..1 for the avatar listening pulse. */
    fun rmsLevel(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s * s
        return kotlin.math.sqrt(sum / samples.size).toFloat().coerceIn(0f, 1f)
    }
}

/** Vosk emits JSON hypotheses: {"text": "..."} / {"partial": "..."}. */
object VoskResultParser {
    fun text(json: String?): String = field(json, "text")
    fun partial(json: String?): String = field(json, "partial")

    private fun field(json: String?, name: String): String {
        if (json.isNullOrBlank()) return ""
        val key = "\"$name\""
        val keyAt = json.indexOf(key)
        if (keyAt < 0) return ""
        val colon = json.indexOf(':', keyAt + key.length)
        if (colon < 0) return ""
        var i = colon + 1
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return ""
        i++
        val out = StringBuilder()
        while (i < json.length) {
            val c = json[i]
            when {
                c == '"' -> return out.toString().trim()
                c == '\\' && i + 1 < json.length -> {
                    when (val esc = json[i + 1]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        'u' -> {
                            val hex = json.substring(i + 2, minOf(i + 6, json.length))
                            hex.toIntOrNull(16)?.let { out.append(it.toChar()) }
                            i += 4
                        }
                        else -> out.append(esc)
                    }
                    i += 2
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString().trim()
    }
}

/** Zip-slip guard for model unpacking (downloaded archives). */
object SafeZipEntry {
    fun isSafe(entryName: String): Boolean {
        if (entryName.isBlank()) return false
        if (entryName.startsWith("/") || entryName.startsWith("\\")) return false
        // Windows drive / absolute-ish names have no place in a model zip.
        if (entryName.length >= 2 && entryName[1] == ':') return false
        return entryName.split('/', '\\').none { it == ".." }
    }

    /** Strip the archive's top folder; null when nothing remains. */
    fun relativePath(entryName: String, archiveRoot: String): String? {
        val clean = entryName.trimStart('/')
        val rel = when {
            clean == archiveRoot || clean == "$archiveRoot/" -> return null
            clean.startsWith("$archiveRoot/") -> clean.removePrefix("$archiveRoot/")
            else -> clean
        }
        return rel.takeIf { it.isNotBlank() && isSafe(it) }
    }
}

/** Download progress for the model button (0..100, -1 = unknown size). */
object DownloadProgress {
    fun percent(downloadedBytes: Long, totalBytes: Long): Int =
        if (totalBytes <= 0) -1
        else ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
}
