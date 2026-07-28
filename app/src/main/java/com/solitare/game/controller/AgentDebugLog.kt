package com.solitare.game.controller

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Debug-mode NDJSON logger (session c6495b).
 * Sync-writes to app files; async POST to host ingest (via adb reverse tcp:7423).
 */
object AgentDebugLog {
    private const val TAG = "AgentDebug"
    private const val SESSION = "c6495b"
    private const val INGEST = "http://127.0.0.1:7423/ingest/bf5b1ab6-9a93-46ef-9d2f-bf700ed8dc4e"
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var file: File? = null

    fun init(filesDir: File) {
        file = File(filesDir, "debug-c6495b.ndjson")
    }

    fun log(hypothesisId: String, location: String, message: String, data: Map<String, Any?> = emptyMap()) {
        val payload = JSONObject()
        payload.put("sessionId", SESSION)
        payload.put("hypothesisId", hypothesisId)
        payload.put("location", location)
        payload.put("message", message)
        payload.put("timestamp", System.currentTimeMillis())
        payload.put("runId", "post-fix")
        val dataObj = JSONObject()
        data.forEach { (k, v) -> dataObj.put(k, v ?: JSONObject.NULL) }
        payload.put("data", dataObj)
        val line = payload.toString()
        Log.i(TAG, line)
        // Sync file write so pull works even if process is killed mid-run.
        try {
            file?.appendText(line + "\n")
        } catch (_: Throwable) { }
        io.execute {
            try {
                val conn = (URL(INGEST).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Debug-Session-Id", SESSION)
                    doOutput = true
                    connectTimeout = 800
                    readTimeout = 800
                }
                conn.outputStream.use { it.write(line.toByteArray()) }
                conn.responseCode
                conn.disconnect()
            } catch (_: Throwable) { }
        }
    }
}
