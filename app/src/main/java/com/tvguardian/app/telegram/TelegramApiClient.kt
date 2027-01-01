package com.tvguardian.app.telegram

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class TelegramApiClient(private val token: String) {

    private fun baseUrl(method: String): String =
        "https://api.telegram.org/bot$token/$method"

    fun getMe(): JSONObject? = postJson("getMe", JSONObject(), readTimeoutMs = 15_000)

    fun getUpdates(offset: Long, timeoutSec: Int = 25): JSONObject? {
        val body = JSONObject().apply {
            put("offset", offset)
            put("timeout", timeoutSec)
            put("allowed_updates", JSONArray().apply {
                put("message")
                put("callback_query")
            })
        }
        return postJson("getUpdates", body, readTimeoutMs = (timeoutSec + 10) * 1000)
    }

    fun sendMessage(
        chatId: String,
        text: String,
        replyMarkup: JSONObject? = null
    ): JSONObject? {
        val body = JSONObject().apply {
            put("chat_id", chatId)
            put("text", text)
            if (replyMarkup != null) {
                put("reply_markup", replyMarkup)
            }
        }
        return postJson("sendMessage", body, readTimeoutMs = 15_000)
    }

    fun editMessageText(
        chatId: String,
        messageId: Long,
        text: String,
        replyMarkup: JSONObject? = null
    ): JSONObject? {
        val body = JSONObject().apply {
            put("chat_id", chatId)
            put("message_id", messageId)
            put("text", text)
            if (replyMarkup != null) {
                put("reply_markup", replyMarkup)
            }
        }
        return postJson("editMessageText", body, readTimeoutMs = 15_000)
    }

    fun answerCallbackQuery(callbackQueryId: String, toastText: String = ""): JSONObject? {
        val body = JSONObject().apply {
            put("callback_query_id", callbackQueryId)
            if (toastText.isNotEmpty()) {
                put("text", toastText)
            }
        }
        return postJson("answerCallbackQuery", body, readTimeoutMs = 10_000)
    }

    fun downloadDocumentText(fileId: String): String? {
        val info = postJson("getFile", JSONObject().apply { put("file_id", fileId) }, readTimeoutMs = 15_000)
            ?: return null
        if (!info.optBoolean("ok", false)) return null
        val filePath = info.optJSONObject("result")?.optString("file_path", "") ?: ""
        if (filePath.isBlank()) return null

        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://api.telegram.org/file/bot$token/$filePath")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
            }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun postJson(method: String, payload: JSONObject, readTimeoutMs: Int): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(baseUrl(method))
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() }
            } ?: ""
            if (respText.isBlank()) null else JSONObject(respText)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
