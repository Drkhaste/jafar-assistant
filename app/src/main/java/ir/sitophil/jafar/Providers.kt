package ir.sitophil.jafar

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

// ---------------------------------------------------------------------------------------------
// Conversation & tool protocol
// ---------------------------------------------------------------------------------------------

data class ToolCall(val id: String, val name: String, val args: JSONObject)

sealed class Msg {
    data class User(val text: String) : Msg()
    data class Assistant(val text: String) : Msg()
    data class AssistantTools(
        val calls: List<ToolCall>,
        val text: String = "",
        /** Gemini returns thought signatures on function-call parts; keep the raw content. */
        val rawContent: JSONObject? = null
    ) : Msg()

    data class ToolResult(
        val callId: String,
        val name: String,
        val result: JSONObject
    ) : Msg()
}

data class LlmReply(
    val text: String = "",
    val calls: List<ToolCall> = emptyList(),
    val rawContent: JSONObject? = null
)

class LlmException(message: String) : Exception(message)

// ---------------------------------------------------------------------------------------------
// HTTP helper
// ---------------------------------------------------------------------------------------------

object Http {
    data class Res(val code: Int, val body: String)

    fun postJson(url: String, headers: Map<String, String>, body: JSONObject): Res =
        request("POST", url, headers + ("Content-Type" to "application/json"), body.toString())

    fun request(method: String, url: String, headers: Map<String, String>, body: String? = null): Res {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 120_000
            instanceFollowRedirects = false
            useCaches = false
            doInput = true
            if (body != null) {
                doOutput = true
            }
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Jafar-Android/1.0")
            headers.forEach { (k, v) -> if (v.isNotEmpty()) setRequestProperty(k, v) }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use(BufferedReader::readText)
            } ?: ""
            return Res(code, text)
        } finally {
            conn.disconnect()
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Providers
// ---------------------------------------------------------------------------------------------

interface LlmProvider {
    fun complete(system: String, history: List<Msg>, tools: List<ToolDef>): LlmReply
}

private fun schemaType(t: String): String = when (t.lowercase()) {
    "integer" -> "INTEGER"
    "number" -> "NUMBER"
    "boolean" -> "BOOLEAN"
    "array" -> "ARRAY"
    "object" -> "OBJECT"
    else -> "STRING"
}

private fun errorText(body: String, fallback: String): String {
    return try {
        val j = JSONObject(body)
        val err = j.optJSONObject("error")
        err?.optString("message")?.takeIf { it.isNotBlank() } ?: body.take(400)
    } catch (_: Exception) {
        body.take(400).ifBlank { fallback }
    }
}

/** Google Gemini native REST API, optionally routed through the Cloudflare Worker tunnel. */
class GeminiProvider(private val prefs: Prefs) : LlmProvider {

    private fun toGeminiContents(history: List<Msg>): JSONArray {
        val out = JSONArray()
        var i = 0
        while (i < history.size) {
            when (val m = history[i]) {
                is Msg.User -> {
                    out.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", m.text))))
                    i++
                }
                is Msg.Assistant -> {
                    out.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", m.text))))
                    i++
                }
                is Msg.AssistantTools -> {
                    val raw = m.rawContent
                    if (raw != null) {
                        out.put(JSONObject(raw.toString()).put("role", "model"))
                    } else {
                        val parts = JSONArray()
                        if (m.text.isNotBlank()) parts.put(JSONObject().put("text", m.text))
                        for (c in m.calls) {
                            parts.put(
                                JSONObject().put(
                                    "functionCall",
                                    JSONObject().put("name", c.name).put("args", c.args)
                                )
                            )
                        }
                        out.put(JSONObject().put("role", "model").put("parts", parts))
                    }
                    i++
                }
                is Msg.ToolResult -> {
                    // Group consecutive tool results into one user turn (required by Gemini).
                    val parts = JSONArray()
                    while (i < history.size && history[i] is Msg.ToolResult) {
                        val t = history[i] as Msg.ToolResult
                        parts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject().put("name", t.name).put("response", t.result)
                            )
                        )
                        i++
                    }
                    out.put(JSONObject().put("role", "user").put("parts", parts))
                }
            }
        }
        return out
    }

    private fun declarations(tools: List<ToolDef>): JSONArray {
        val arr = JSONArray()
        for (t in tools) {
            val props = JSONObject()
            val required = JSONArray()
            for (p in t.params) {
                val pj = JSONObject().put("type", schemaType(p.type)).put("description", p.description)
                if (p.enumValues.isNotEmpty()) {
                    pj.put("enum", JSONArray(p.enumValues))
                }
                props.put(p.name, pj)
                if (p.required) required.put(p.name)
            }
            val params = JSONObject().put("type", "OBJECT").put("properties", props)
            if (required.length() > 0) params.put("required", required)
            arr.put(
                JSONObject().put("name", t.name).put("description", t.description)
                    .put("parameters", params)
            )
        }
        return arr
    }

    override fun complete(system: String, history: List<Msg>, tools: List<ToolDef>): LlmReply {
        val model = prefs.geminiModel.trim().ifEmpty { Prefs.DEFAULT_GEMINI_MODEL }
        val base = prefs.geminiBase.trim().trimEnd('/').ifEmpty { Prefs.DEFAULT_GEMINI_BASE }
        val root = if (base.endsWith("/v1beta")) base else "$base/v1beta"
        val url = "$root/models/$model:generateContent"

        val body = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))
            )
            .put("contents", toGeminiContents(history))
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.6).put("maxOutputTokens", 2048)
            )
            .put(
                "safetySettings",
                JSONArray()
                    .put(safety("HARM_CATEGORY_HARASSMENT"))
                    .put(safety("HARM_CATEGORY_HATE_SPEECH"))
                    .put(safety("HARM_CATEGORY_SEXUALLY_EXPLICIT"))
                    .put(safety("HARM_CATEGORY_DANGEROUS_CONTENT"))
            )
        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations(tools))))
        }

        val headers = mutableMapOf<String, String>()
        if (prefs.geminiKey.isNotBlank()) headers["x-goog-api-key"] = prefs.geminiKey.trim()
        if (prefs.tunnelToken.isNotBlank()) headers["X-Jafar-Token"] = prefs.tunnelToken.trim()
        // Helps Cloudflare / proxies forward the request correctly.
        headers["Origin"] = "https://jafar.local"

        val res = try {
            Http.postJson(url, headers, body)
        } catch (e: Exception) {
            throw LlmException("خطا در اتصال به سرویس هوش مصنوعی: ${e.message ?: e.javaClass.simpleName}")
        }
        if (res.code !in 200..299) {
            throw LlmException("خطای سرور (${res.code}): ${errorText(res.body, "پاسخی دریافت نشد")}")
        }
        val json = try {
            JSONObject(res.body)
        } catch (_: Exception) {
            throw LlmException("پاسخ نامعتبر از سرور: ${res.body.take(200)}")
        }
        val candidates = json.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val feedback = json.optJSONObject("promptFeedback")?.optString("blockReason")
            throw LlmException("پاسخی تولید نشد${if (feedback != null) " ($feedback)" else ""}")
        }
        val content = candidates.getJSONObject(0).optJSONObject("content")
            ?: throw LlmException("پاسخ خالی از مدل دریافت شد")
        val parts = content.optJSONArray("parts") ?: JSONArray()
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            val fc = p.optJSONObject("functionCall")
            if (fc != null) {
                calls.add(
                    ToolCall(
                        id = "call_${System.nanoTime()}_$i",
                        name = fc.optString("name"),
                        args = fc.optJSONObject("args") ?: JSONObject()
                    )
                )
            } else if (!p.optBoolean("thought")) {
                val t = p.optString("text")
                if (t.isNotEmpty()) text.append(t)
            }
        }
        if (calls.isNotEmpty()) {
            return LlmReply(text = text.toString(), calls = calls, rawContent = content)
        }
        val answer = text.toString().trim()
        if (answer.isEmpty()) throw LlmException("جوابی از مدل دریافت نشد.")
        return LlmReply(text = answer)
    }

    private fun safety(category: String) = JSONObject()
        .put("category", category)
        .put("threshold", "BLOCK_ONLY_HIGH")
}

/** Any OpenAI-compatible chat-completions endpoint (OpenAI, OpenRouter, Groq, Ollama, ...). */
class OpenAiProvider(private val prefs: Prefs) : LlmProvider {

    private fun serialize(system: String, history: List<Msg>): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", system))
        for (m in history) {
            when (m) {
                is Msg.User -> arr.put(JSONObject().put("role", "user").put("content", m.text))
                is Msg.Assistant -> arr.put(JSONObject().put("role", "assistant").put("content", m.text))
                is Msg.AssistantTools -> {
                    val tc = JSONArray()
                    for (c in m.calls) {
                        tc.put(
                            JSONObject().put("id", c.id).put("type", "function").put(
                                "function",
                                JSONObject().put("name", c.name).put("arguments", c.args.toString())
                            )
                        )
                    }
                    val o = JSONObject().put("role", "assistant").put("tool_calls", tc)
                    if (m.text.isNotBlank()) o.put("content", m.text) else o.put("content", JSONObject.NULL)
                    arr.put(o)
                }
                is Msg.ToolResult -> arr.put(
                    JSONObject().put("role", "tool").put("tool_call_id", m.callId)
                        .put("content", m.result.toString())
                )
            }
        }
        return arr
    }

    private fun toolsJson(tools: List<ToolDef>): JSONArray {
        val arr = JSONArray()
        for (t in tools) {
            val props = JSONObject()
            val required = JSONArray()
            for (p in t.params) {
                val pj = JSONObject().put("type", p.type).put("description", p.description)
                if (p.enumValues.isNotEmpty()) pj.put("enum", JSONArray(p.enumValues))
                props.put(p.name, pj)
                if (p.required) required.put(p.name)
            }
            val parameters = JSONObject().put("type", "object").put("properties", props)
            if (required.length() > 0) parameters.put("required", required)
            arr.put(
                JSONObject().put("type", "function").put(
                    "function",
                    JSONObject().put("name", t.name).put("description", t.description)
                        .put("parameters", parameters)
                )
            )
        }
        return arr
    }

    override fun complete(system: String, history: List<Msg>, tools: List<ToolDef>): LlmReply {
        val base = prefs.openaiBase.trim().trimEnd('/').ifEmpty { "https://api.openai.com/v1" }
        val model = prefs.openaiModel.trim().ifEmpty { "gpt-4o-mini" }
        val body = JSONObject()
            .put("model", model)
            .put("messages", serialize(system, history))
            .put("temperature", 0.6)
        if (tools.isNotEmpty()) {
            body.put("tools", toolsJson(tools)).put("tool_choice", "auto")
        }
        val headers = mutableMapOf<String, String>()
        if (prefs.openaiKey.isNotBlank()) headers["Authorization"] = "Bearer ${prefs.openaiKey.trim()}"
        if (prefs.tunnelToken.isNotBlank()) headers["X-Jafar-Token"] = prefs.tunnelToken.trim()

        val res = try {
            Http.postJson("$base/chat/completions", headers, body)
        } catch (e: Exception) {
            throw LlmException("خطا در اتصال به سرویس: ${e.message ?: e.javaClass.simpleName}")
        }
        if (res.code !in 200..299) {
            throw LlmException("خطای سرور (${res.code}): ${errorText(res.body, "پاسخی دریافت نشد")}")
        }
        val json = try {
            JSONObject(res.body)
        } catch (_: Exception) {
            throw LlmException("پاسخ نامعتبر از سرور")
        }
        val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw LlmException("پاسخ خالی از مدل دریافت شد")
        val text = message.optString("content").takeIf { message.has("content") && !message.isNull("content") } ?: ""
        val tc = message.optJSONArray("tool_calls")
        val calls = mutableListOf<ToolCall>()
        if (tc != null) {
            for (i in 0 until tc.length()) {
                val o = tc.optJSONObject(i) ?: continue
                val fn = o.optJSONObject("function") ?: continue
                val argsRaw = fn.optString("arguments", "{}")
                val args = try {
                    JSONObject(argsRaw.ifBlank { "{}" })
                } catch (_: Exception) {
                    JSONObject()
                }
                calls.add(
                    ToolCall(
                        id = o.optString("id").ifBlank { "call_${System.nanoTime()}_$i" },
                        name = fn.optString("name"),
                        args = args
                    )
                )
            }
        }
        if (calls.isNotEmpty()) return LlmReply(text = text, calls = calls)
        if (text.isBlank()) throw LlmException("جوابی از مدل دریافت نشد.")
        return LlmReply(text = text.trim())
    }
}
