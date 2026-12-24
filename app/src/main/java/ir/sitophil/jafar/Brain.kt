package ir.sitophil.jafar

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Reply(val text: String = "", val tool: String? = null, val args: JSONObject = JSONObject())

object Local {
    private fun digits(s: String) = s.map { c ->
        when (c) { in '۰'..'۹' -> '0' + (c - '۰'); in '٠'..'٩' -> '0' + (c - '٠'); else -> c }
    }.joinToString("")

    /** فرمان‌های ساده بدون اینترنت: «آلارم ۷ و ۳۰» ، «برنامه تلگرام رو باز کن» */
    fun parse(input: String): Reply? {
        val s = digits(input).trim()
        if (s.contains("آلارم") || s.contains("زنگ بذار")) {
            val m = Regex("(\\d{1,2})(?:\\s*(?::|و)\\s*(\\d{1,2}|نیم|ربع))?").find(s) ?: return null
            val min = when (val v = m.groupValues[2]) { "نیم" -> 30; "ربع" -> 15; else -> v.toIntOrNull() ?: 0 }
            var h = m.groupValues[1].toInt()
            if ((s.contains("شب") || s.contains("عصر")) && h < 12) h += 12
            if (h > 23 || min > 59) return null
            return Reply(tool = "set_alarm", args = JSONObject().put("hour", h).put("minute", min))
        }
        val open = Regex("^(?:برنامه |اپ )?(.+?) (?:رو |را )?باز کن$").find(s) ?: return null
        return Reply(tool = "open_app", args = JSONObject().put("name", open.groupValues[1]))
    }
}

object Gemini {
    private fun fn(name: String, desc: String, vararg params: Pair<String, String>): JSONObject {
        val props = JSONObject()
        params.forEach { props.put(it.first, JSONObject().put("type", it.second)) }
        val f = JSONObject().put("name", name).put("description", desc)
        return if (params.isEmpty()) f else f.put("parameters",
            JSONObject().put("type", "OBJECT").put("properties", props)
                .put("required", JSONArray(params.map { it.first })))
    }

    private fun text(t: String) = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))

    fun ask(base: String, key: String, model: String, history: List<Pair<String, String>>): Reply {
        val tools = JSONArray()
            .put(fn("set_alarm", "Set an alarm, 24h clock", "hour" to "INTEGER", "minute" to "INTEGER"))
            .put(fn("send_sms", "Draft an SMS to a phone number given by the user", "number" to "STRING", "message" to "STRING"))
            .put(fn("dial", "Open the dialer with a phone number given by the user", "number" to "STRING"))
            .put(fn("pc_run", "Run a shell command on the user's Linux laptop", "command" to "STRING"))
            .put(fn("pc_screenshot", "Take a screenshot of the user's laptop"))
            .put(fn("open_app", "Open an installed app by its label", "name" to "STRING"))
        val body = JSONObject()
            .put("systemInstruction", text("تو «جعفر»، دستیار گوشی هستی. کوتاه و فارسی جواب بده. شماره تلفن را حدس نزن. جدول نساز. اگر کاربر شماره نداد، number را خالی بگذار."))
            .put("contents", JSONArray(history.map { text(it.second).put("role", it.first) }))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
        val c = URL("${base.trimEnd('/')}/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15000
            c.readTimeout = 60000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code != 200) return Reply("خطا $code: " + (c.errorStream?.bufferedReader()?.readText()?.take(300) ?: ""))
            val parts = JSONObject(c.inputStream.bufferedReader().readText())
                .getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            val out = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                p.optJSONObject("functionCall")?.let {
                    return Reply(tool = it.getString("name"), args = it.optJSONObject("args") ?: JSONObject())
                }
                if (!p.optBoolean("thought")) out.append(p.optString("text"))
            }
            return Reply(out.toString().ifBlank { "جوابی نگرفتم." })
        } finally { c.disconnect() }
    }
}
