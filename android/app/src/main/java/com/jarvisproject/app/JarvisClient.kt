package com.jarvisproject.app

import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Talks to the Jarvis server on the VPS: the same /chat, /chats and /health
 * endpoints the web page uses, with the same bearer token.
 */
class JarvisClient(private val baseUrl: String, private val token: String) {

    class ServerError(message: String) : IOException(message)

    data class Reply(val text: String, val chatId: String)

    /** A file the server stored: its stored name and "image" or "file". */
    data class Uploaded(val name: String, val kind: String)

    /** Upload one photo or file; the server keeps it for the next message. */
    fun upload(name: String, bytes: ByteArray): Uploaded {
        val conn = URL(baseUrl + "/upload?name=" + Uri.encode(name)).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 401) throw ServerError("Wrong token (401). Check Settings.")
            if (code !in 200..299) throw ServerError("Upload failed: HTTP $code")
            val data = JSONObject(text)
            return Uploaded(data.getString("name"), data.optString("kind", "file"))
        } finally {
            conn.disconnect()
        }
    }

    /** The reply read out by the server's voice: WAV, or Ogg Opus (~10x smaller) with format "opus". */
    fun speak(text: String, voice: String, format: String = "wav"): ByteArray {
        val conn = URL("$baseUrl/speak").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use {
                it.write(JSONObject().put("text", text).put("voice", voice).put("format", format).toString().toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val reason = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw ServerError("server voice: HTTP $code ${runCatching { JSONObject(reason).optString("error") }.getOrDefault("")}".trim())
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** Ask one question. Blocks until the full answer is back (can take a minute). */
    fun ask(message: String, chatId: String, files: List<Uploaded> = emptyList()): Reply {
        val list = org.json.JSONArray()
        for (f in files) list.put(JSONObject().put("name", f.name).put("kind", f.kind))
        val body = JSONObject().put("message", message).put("chat", chatId).put("files", list)
        val data = request("POST", "/chat", body, readTimeoutMs = 300_000)
        return Reply(data.optString("reply", ""), data.optString("chat", chatId))
    }

    /** Start a fresh conversation, for the server and for the brain. */
    fun newChat(): String = request("POST", "/chats", JSONObject()).optString("id", "")

    /** Every message from every chat as one timeline: the page before [before] ("" = newest). */
    fun history(before: String = "", limit: Int = 60): JSONObject =
        request("GET", "/history?limit=$limit" + (if (before.isNotEmpty()) "&before=" + Uri.encode(before) else ""), null, readTimeoutMs = 30_000)

    /** One work week of the time log (any day in it, or "today"). */
    fun timelog(week: String = "today"): JSONObject = request("GET", "/timelog?week=" + Uri.encode(week), null, readTimeoutMs = 20_000)

    /** Save or change one day; returns that day's week. */
    fun saveDay(day: JSONObject): JSONObject = request("POST", "/timelog", day, readTimeoutMs = 20_000)

    /** Remove one day; returns that day's week. */
    fun deleteDay(date: String): JSONObject = request("DELETE", "/timelog/" + Uri.encode(date), null, readTimeoutMs = 20_000)

    /** Server version and setup, to check the address and token work. */
    fun health(): JSONObject = request("GET", "/health", null, readTimeoutMs = 15_000)

    private fun request(method: String, path: String, body: JSONObject?, readTimeoutMs: Int = 60_000): JSONObject {
        val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 401) throw ServerError("Wrong token (401). Check Settings.")
            if (code !in 200..299) {
                val reason = runCatching { JSONObject(text).optString("error") }.getOrNull()
                throw ServerError("Server said HTTP $code${if (!reason.isNullOrBlank()) ": $reason" else ""}")
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /**
         * Accept what the user is most likely to paste: the web page's full
         * address (which may carry ?token=...), a bare host:port, or a URL.
         * Returns (baseUrl, tokenFromUrl or null).
         */
        fun parseAddress(raw: String): Pair<String, String?> {
            var text = raw.trim()
            if (text.isEmpty()) return "" to null
            if (!text.startsWith("http://") && !text.startsWith("https://")) text = "http://$text"
            val uri = Uri.parse(text)
            val token = uri.getQueryParameter("token")?.takeIf { it.isNotBlank() }
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val base = "${uri.scheme}://${uri.host}$port"
            return base to token
        }
    }
}
