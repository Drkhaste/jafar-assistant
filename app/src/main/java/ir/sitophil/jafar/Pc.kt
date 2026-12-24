package ir.sitophil.jafar

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** HTTP client that talks to the Cloudflare Worker relay which bridges to pc/agent.py. */
object Pc {
    private fun normalizeUrl(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (u.startsWith("wss://")) u = "https://" + u.removePrefix("wss://")
        if (u.startsWith("ws://")) u = "http://" + u.removePrefix("ws://")
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        return u
    }

    fun call(url: String, token: String, type: String, payload: JSONObject = JSONObject()): JSONObject {
        val endpoint = normalizeUrl(url)
        val body = JSONObject(payload.toString()).put("type", type)
        val c = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Jafar-Android/1.0")
        }
        return try {
            c.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
            when {
                code == 401 -> JSONObject().put("error", "توکن رله درست نیست.")
                code !in 200..299 -> JSONObject().put("error", "خطای رله ($code): ${text.take(200)}")
                else -> try {
                    JSONObject(text)
                } catch (_: Exception) {
                    JSONObject().put("out", text.take(2000))
                }
            }
        } catch (e: Exception) {
            JSONObject().put("error", "اتصال به رله ممکن نشد: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            c.disconnect()
        }
    }
}
