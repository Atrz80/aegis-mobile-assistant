package com.arengineering.aegis.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.arengineering.aegis.core.AudioConfig
import com.arengineering.aegis.core.DownloadProgress
import com.arengineering.aegis.core.OfflineModel
import com.arengineering.aegis.core.SafeZipEntry
import com.arengineering.aegis.core.SherpaKws
import com.arengineering.aegis.core.SpeechInput
import com.arengineering.aegis.core.VoskResultParser
import com.arengineering.aegis.core.WakeWordEngine
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Download-on-demand offline models (Vosk ES/JA, Apache-2.0).
 * Models live in app-private storage, never in the APK: ~40 MB (ES) /
 * ~50 MB (JA) only for the language the user actually downloads.
 * Unpacking is zip-slip guarded ([SafeZipEntry]) and staged in a
 * temp folder, renamed into place only when complete, so a dropped
 * connection never leaves a half model the engine would choke on.
 */
class OfflineModelManager(context: Context) {
    private val baseDir = File(context.applicationContext.filesDir, "models")

    fun modelDir(model: OfflineModel): File = File(baseDir, model.id)

    /** Installed = unpacked acoustic model present, not just a folder. */
    fun isInstalled(model: OfflineModel): Boolean {
        val dir = modelDir(model)
        return File(dir, "am/final.mdl").isFile || File(dir, "conf/model.conf").isFile
    }

    sealed interface DownloadResult {
        data object Ok : DownloadResult
        data class Failed(val reason: String) : DownloadResult
    }

    /**
     * Blocking download+unpack; call from a background thread.
     * [onProgress] receives 0..100 (-1 unknown) on the calling thread.
     */
    fun download(model: OfflineModel, onProgress: (Int) -> Unit = {}): DownloadResult {
        if (isInstalled(model)) return DownloadResult.Ok
        val staging = File(baseDir, model.id + ".staging")
        return runCatching {
            staging.deleteRecursively()
            staging.mkdirs()
            val connection = (URL(model.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            try {
                if (connection.responseCode !in 200..299) {
                    return DownloadResult.Failed("HTTP ${connection.responseCode}")
                }
                val total = connection.contentLengthLong
                var downloaded = 0L
                ZipInputStream(connection.inputStream.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val rel = SafeZipEntry.relativePath(entry.name, model.archiveRoot)
                        if (rel != null) {
                            val target = File(staging, rel)
                            if (entry.isDirectory) {
                                target.mkdirs()
                            } else {
                                target.parentFile?.mkdirs()
                                FileOutputStream(target).use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val read = zip.read(buffer)
                                        if (read < 0) break
                                        out.write(buffer, 0, read)
                                        downloaded += read
                                        onProgress(DownloadProgress.percent(downloaded, total))
                                    }
                                }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } finally {
                connection.disconnect()
            }
            val dest = modelDir(model)
            dest.deleteRecursively()
            check(staging.renameTo(dest)) { "could not move model into place" }
            check(isInstalled(model)) { "downloaded archive is not a Vosk model" }
            DownloadResult.Ok
        }.getOrElse {
            staging.deleteRecursively()
            DownloadResult.Failed(it.javaClass.simpleName)
        }
    }
}

/**
 * Vosk streaming recogniser as a [SpeechInput] burst: start, first
 * non-blank final hypothesis wins, then stop. Partials go to
 * [onPartial] so the avatar face reacts before the final result,
 * mirroring the platform recogniser path. The native [Model] is
 * cached per path: reloading 40 MB per burst would be absurd.
 */
class VoskSpeechInput(
    private val modelDir: File,
) : SpeechInput {

    private var speechService: SpeechService? = null
    private var recognizer: Recognizer? = null
    @Volatile private var delivered = false

    override fun start(
        onResult: (String) -> Unit,
        onError: (Int) -> Unit,
        onPartial: (String) -> Unit,
    ) {
        delivered = false
        runCatching {
            val model = cachedModel(modelDir)
            val rec = Recognizer(model, AudioConfig.SAMPLE_RATE_HZ.toFloat())
            recognizer = rec
            val service = SpeechService(rec, AudioConfig.SAMPLE_RATE_HZ.toFloat())
            speechService = service
            val started = service.startListening(object : RecognitionListener {
                override fun onPartialResult(hypothesis: String?) {
                    val partial = VoskResultParser.partial(hypothesis)
                    if (partial.isNotEmpty()) runCatching { onPartial(partial) }
                }
                override fun onResult(hypothesis: String?) =
                    deliver(VoskResultParser.text(hypothesis), onResult, onError)
                override fun onFinalResult(hypothesis: String?) =
                    deliver(VoskResultParser.text(hypothesis), onResult, onError)
                override fun onError(exception: Exception?) {
                    if (!delivered) { delivered = true; stop(); onError(ERROR_SERVER) }
                }
                override fun onTimeout() {
                    if (!delivered) { delivered = true; stop(); onError(ERROR_NO_MATCH) }
                }
            })
            check(started) { "Vosk SpeechService refused to start" }
        }.onFailure {
            if (!delivered) { delivered = true; stop(); onError(ERROR_SERVER) }
        }
    }

    private fun deliver(text: String, onResult: (String) -> Unit, onError: (Int) -> Unit) {
        if (delivered) return
        // Blank final = silence segment; keep listening for real speech
        // instead of ending the burst as a miss.
        if (text.isBlank()) return
        delivered = true
        stop()
        onResult(text)
    }

    override fun stop() {
        runCatching { speechService?.stop() }
        runCatching { speechService?.shutdown() }
        speechService = null
        runCatching { recognizer?.close() }
        recognizer = null
    }

    companion object {
        // Same codes the service already handles for platform STT.
        const val ERROR_NO_MATCH = 7
        const val ERROR_SERVER = 11

        private var cachedPath: String? = null
        private var cached: Model? = null

        @Synchronized
        private fun cachedModel(dir: File): Model {
            val path = dir.absolutePath
            cached?.takeIf { cachedPath == path }?.let { return it }
            runCatching { cached?.close() }
            val model = Model(path)
            cached = model
            cachedPath = path
            return model
        }
    }
}

/**
 * 16 kHz mono AudioRecord pipeline feeding a [WakeWordEngine]
 * (Sherpa-ONNX KeywordSpotter once unblocked) and reporting RMS level
 * for the avatar pulse. Not started while no engine exists: wake
 * detection currently runs on Vosk transcripts via WakeGate.
 */
class AudioRecordPipeline(
    private val context: Context,
    private val engine: WakeWordEngine,
    private val onKeyword: (String) -> Unit,
    private val onLevel: (Float) -> Unit = {},
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var recorder: AudioRecord? = null

    fun start(): Boolean {
        if (running) return true
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) return false
        val minBuffer = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return false
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                AudioConfig.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, AudioConfig.FRAME_BYTES * 4),
            )
        }.getOrNull() ?: return false
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return false
        }
        recorder = rec
        running = true
        thread = Thread({
            val buffer = ByteArray(AudioConfig.FRAME_BYTES)
            runCatching { rec.startRecording() }
            while (running) {
                val read = runCatching { rec.read(buffer, 0, buffer.size) }.getOrDefault(-1)
                if (read <= 0) continue
                val samples = AudioConfig.pcm16ToFloat(buffer, read)
                runCatching { onLevel(AudioConfig.rmsLevel(samples)) }
                val keyword = runCatching { engine.feed(samples) }.getOrNull()
                if (keyword != null) runCatching { onKeyword(keyword) }
            }
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }, "aegis-audio-pipeline").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running = false
        runCatching { recorder?.stop() }
        thread?.interrupt()
        thread = null
        recorder = null
    }
}

/**
 * Sherpa-ONNX keyword-spotter factory: intentionally returns null
 * today. See [SherpaKws.BLOCKER] — no Maven AAR and the Spanish KWS
 * model licence is unverified, so shipping it would mean either a
 * tens-of-MB APK jump via a GitHub-release binary or redistributing
 * weights of unknown licence. The seam ([WakeWordEngine] +
 * [AudioRecordPipeline]) is ready; wake runs on Vosk transcripts
 * through WakeGate until the blocker clears. This is not a stub
 * detector: nothing here pretends to spot keywords.
 */
object SherpaWakeEngineFactory {
    val blocker: String = SherpaKws.BLOCKER
    fun create(): WakeWordEngine? = null
}
