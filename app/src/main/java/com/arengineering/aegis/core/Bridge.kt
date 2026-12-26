package com.arengineering.aegis.core

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class BridgeResult(val ok: Boolean, val message: String)

/**
 * A bridge is how a queued task leaves the phone and reaches the external
 * assistant that actually executes it. There is no magic channel: the user
 * configures one of these explicitly. See docs/bridge-options.md.
 */
interface TaskBridge {
    val name: String
    fun dispatch(task: AegisTask): BridgeResult
}

/** Appends tasks as JSON lines to a file the user can sync/share however they like. */
class FileQueueBridge(private val file: File) : TaskBridge {
    override val name = "file-queue"
    override fun dispatch(task: AegisTask): BridgeResult = try {
        file.parentFile?.mkdirs()
        // Bounded disk: rotate past the cap, keeping exactly one backup.
        if (file.exists() && file.length() > Limits.MAX_BRIDGE_FILE_BYTES) {
            val backup = File(file.parentFile, file.name + ".1")
            backup.delete()
            file.renameTo(backup)
        }
        file.appendText(task.toJson() + "\n")
        BridgeResult(true, "Appended to ${file.name}")
    } catch (e: Exception) {
        BridgeResult(false, e.message ?: "file write failed")
    }
}

/**
 * POSTs the task JSON to a user-configured HTTPS endpoint (their own server,
 * webhook, automation service...). No endpoint is bundled or defaulted.
 */
class HttpBridge(private val endpoint: String, private val bearerToken: String? = null) : TaskBridge {
    override val name = "http"
    override fun dispatch(task: AegisTask): BridgeResult {
        if (!endpoint.startsWith("https://")) {
            return BridgeResult(false, "Endpoint must be https://")
        }
        return try {
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            if (!bearerToken.isNullOrBlank()) {
                connection.setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            connection.outputStream.use { it.write(task.toJson().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            connection.disconnect()
            if (code in 200..299) BridgeResult(true, "HTTP $code")
            else BridgeResult(false, "HTTP $code")
        } catch (e: Exception) {
            BridgeResult(false, e.message ?: "http dispatch failed")
        }
    }
}
