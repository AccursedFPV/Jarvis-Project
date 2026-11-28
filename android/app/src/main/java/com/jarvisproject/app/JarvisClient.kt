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

    /** Ask one question. Blocks until the full answer is back (can take a minute). */
    fun ask(message: String, chatId: String): Reply {
        val body = JSONObject().put("message", message).put("chat", chatId)
        val data = request("POST", "/chat", body, readTimeoutMs = 300_000)
        return Reply(data.optString("reply", ""), data.optString("chat", chatId))
    }

    /** Start a fresh conversation, for the server and for the brain. */
    fun newChat(): String = request("POST", "/chats", JSONObject()).optString("id", "")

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
