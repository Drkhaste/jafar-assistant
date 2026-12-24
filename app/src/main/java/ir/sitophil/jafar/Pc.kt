package ir.sitophil.jafar

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Pc {
    fun call(url: String, token: String, type: String, cmd: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000
            c.readTimeout = 65000
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(JSONObject().put("type", type).put("cmd", cmd).toString().toByteArray()) }
            if (c.responseCode != 200) return JSONObject().put("out", "خطا ${c.responseCode}")
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }
}
