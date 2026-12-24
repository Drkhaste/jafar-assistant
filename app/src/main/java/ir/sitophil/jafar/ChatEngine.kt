package ir.sitophil.jafar

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Orchestrates the conversation: offline fast commands, cloud providers with a tool-calling
 * loop, and the on-device MediaPipe LLM with a JSON tool protocol.
 */
class ChatEngine(
    private val context: Context,
    private val prefs: Prefs,
    private val tools: ToolExecutor,
    private val listener: Listener
) {
    interface Listener {
        fun onAssistantMessage(text: String)
        fun onError(message: String)
        /** Non-null = show typing/status; null = clear it. */
        fun onStatus(text: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val history = mutableListOf<Msg>()

    fun reset() {
        history.clear()
    }

    /** Called from a worker thread. */
    fun handle(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return
        history.add(Msg.User(text))
        trimHistory()
        try {
            // 1) Deterministic offline commands (always available, no network/model needed)
            LocalCommands.parse(text)?.let { action ->
                if (action.tool == null) {
                    history.add(Msg.Assistant(action.text))
                    trimHistory()
                    finish(action.text)
                    return
                }
                status("در حال انجام…")
                val result = tools.execute(action.tool, action.args)
                val answer = ToolDescriber.describe(action.tool, result)
                history.add(Msg.Assistant(answer))
                trimHistory()
                finish(answer)
                return
            }

            // 2) LLM provider
            when (prefs.provider) {
                "local" -> runLocal()
                "openai" -> {
                    if (prefs.openaiKey.isBlank() && prefs.openaiBase.contains("openai.com")) {
                        fail("کلید API سرویس OpenAI در تنظیمات وارد نشده است.")
                        return
                    }
                    runCloud(OpenAiProvider(prefs))
                }
                else -> {
                    if (prefs.geminiKey.isBlank() && prefs.geminiBase.contains("googleapis.com")) {
                        fail("کلید Gemini API وارد نشده است. در تنظیمات کلید رایگان Google AI Studio را وارد کن یا از تونل/مدل لوکال استفاده کن.")
                        return
                    }
                    runCloud(GeminiProvider(prefs))
                }
            }
        } catch (e: LlmException) {
            fail(e.message ?: "خطای مدل")
        } catch (e: Exception) {
            fail("خطا: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            status(null)
        }
    }

    // ---- cloud tool loop --------------------------------------------------------------------

    private fun runCloud(provider: LlmProvider) {
        var lastText = ""
        val maxRounds = 6
        for (round in 0..maxRounds) {
            status(if (round == 0) "در حال فکر کردن…" else "در حال پردازش نتیجه…")
            val reply = provider.complete(systemPrompt(), history, ToolSpecs.ALL)
            if (reply.calls.isEmpty()) {
                val answer = reply.text.trim().ifBlank { lastText.trim() }
                    .ifBlank { "جوابی از مدل دریافت نشد." }
                history.add(Msg.Assistant(answer))
                trimHistory()
                finish(answer)
                return
            }
            if (reply.text.isNotBlank()) lastText = reply.text
            history.add(Msg.AssistantTools(reply.calls, reply.text, reply.rawContent))
            for (call in reply.calls) {
                status("در حال اجرای «${toolTitle(call.name)}»…")
                val result = tools.execute(call.name, call.args)
                history.add(Msg.ToolResult(call.id, call.name, result))
            }
            trimHistory()
        }
        val fallback = lastText.trim().ifBlank {
            "برای انجام این درخواست مراحل زیادی لازم شد؛ لطفاً دقیق‌تر بگو چه کاری انجام شود."
        }
        history.add(Msg.Assistant(fallback))
        finish(fallback)
    }

    // ---- local on-device LLM ----------------------------------------------------------------

    private fun runLocal() {
        if (!prefs.hasLocalModel()) {
            fail(
                "مدل لوکال روی گوشی نصب نیست. در تنظیمات یک فایل مدل .task (مثلاً Gemma) انتخاب کن، " +
                    "یا از حالت آنلاین Gemini استفاده کن."
            )
            return
        }
        var lastText = ""
        val maxRounds = 5
        for (round in 0..maxRounds) {
            status(if (round == 0) "در حال فکر کردن با مدل لوکال…" else "در حال پردازش نتیجه…")
            val raw = LocalLlm.generate(context, prefs.localModelFile, buildLocalPrompt(), prefs.localMaxTokens)
            val parsed = parseLocalReply(raw)
            if (parsed.calls.isEmpty()) {
                val answer = parsed.text.trim().ifBlank { raw.trim() }
                if (answer.isBlank()) {
                    fail("جوابی از مدل لوکال دریافت نشد.")
                } else {
                    history.add(Msg.Assistant(answer))
                    trimHistory()
                    finish(answer)
                }
                return
            }
            val call = parsed.calls.first()
            val known = ToolSpecs.ALL.any { it.name == call.name }
            history.add(Msg.AssistantTools(parsed.calls))
            val result = if (known) {
                status("در حال اجرای «${toolTitle(call.name)}»…")
                tools.execute(call.name, call.args)
            } else {
                JSONObject().put("ok", false).put("error", "ابزار «${call.name}» وجود ندارد.")
            }
            history.add(Msg.ToolResult(call.id, call.name, result))
            trimHistory()
            if (parsed.text.isNotBlank()) lastText = parsed.text
        }
        val fallback = lastText.trim().ifBlank { "مدل لوکال نتوانست درخواست را کامل کند." }
        history.add(Msg.Assistant(fallback))
        finish(fallback)
    }

    private fun buildLocalPrompt(): String {
        val sb = StringBuilder()
        sb.appendLine("تو «${prefs.assistantName}» هستی؛ یک دستیار شخصی فارسی‌زبان روی گوشی اندروید.")
        sb.appendLine("کوتاه، دقیق و طبیعی فارسی جواب بده. برای کارهای گوشی و لپ‌تاپ از ابزارها استفاده کن.")
        sb.appendLine("هیچ‌وقت شماره تلفن یا نام مخاطب را حدس نزن. اگر اطلاعات لازم نیست، سؤال کوتاه بپرس.")
        sb.appendLine("ابزارهای موجود (نام و پارامترها):")
        for (t in ToolSpecs.ALL) {
            val params = t.params.joinToString(", ") { p ->
                val req = if (p.required) "" else "?"
                "${p.name}:${p.type}$req"
            }
            sb.appendLine("- ${t.name}($params) : ${t.description}")
        }
        sb.appendLine()
        sb.appendLine("قانون مهم: اگر برای انجام درخواست به یکی از ابزارها نیاز داری، فقط یک JSON برگردان:")
        sb.appendLine("{\"tool\":\"نام_ابزار\",\"args\":{...}}")
        sb.appendLine("در غیر این صورت جواب متنی فارسی بده. هرگز همزمان متن و JSON را با هم برنگردان.")
        sb.appendLine()
        sb.appendLine("تاریخ و ساعت: ${SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date())}")
        sb.appendLine("گفتگو:")
        for (m in history.takeLast(6)) {
            when (m) {
                is Msg.User -> sb.appendLine("کاربر: ${m.text.take(1500)}")
                is Msg.Assistant -> sb.appendLine("دستیار: ${m.text.take(1500)}")
                is Msg.AssistantTools -> {
                    for (c in m.calls) sb.appendLine("دستیار: [فراخوانی ابزار ${c.name} ${c.args.toString().take(600)}]")
                }
                is Msg.ToolResult -> sb.appendLine("نتیجه ابزار ${m.name}: ${m.result.toString().take(1200)}")
            }
        }
        sb.appendLine("پاسخ:")
        val prompt = sb.toString()
        return if (prompt.length > 6500) prompt.takeLast(6500) else prompt
    }

    private fun parseLocalReply(raw: String): LlmReply {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return LlmReply(text = "")
        val candidates = extractJsonCandidates(cleaned)
        for (cand in candidates) {
            try {
                val j = JSONObject(cand)
                val tool = j.optString("tool").ifBlank {
                    if (j.optJSONObject("function") != null) j.optJSONObject("function")!!.optString("name")
                    else j.optString("name")
                }
                if (tool.isNotBlank()) {
                    var args = j.optJSONObject("args") ?: j.optJSONObject("arguments")
                    if (args == null && j.has("args") && j.opt("args") is String) {
                        args = try {
                            JSONObject(j.optString("args"))
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (args == null) j.optJSONObject("function")?.let { args = it.optJSONObject("arguments") }
                    return LlmReply(
                        text = j.optString("text"),
                        calls = listOf(
                            ToolCall(
                                id = "local_${System.nanoTime()}",
                                name = tool.trim(),
                                args = args ?: JSONObject()
                            )
                        )
                    )
                }
                if (j.has("answer")) return LlmReply(text = j.optString("answer"))
                if (j.has("response")) return LlmReply(text = j.optString("response"))
            } catch (_: Exception) {
            }
        }
        // Strip markdown fences / leading labels from plain answers.
        var text = cleaned
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (text.startsWith("پاسخ:")) text = text.removePrefix("پاسخ:").trim()
        return LlmReply(text = text)
    }

    private fun extractJsonCandidates(text: String): List<String> {
        val out = mutableListOf<String>()
        // 1) fenced block content
        Regex("```(?:json)?\\s*([\\s\\S]*?)```").findAll(text).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.startsWith("{") && inner.endsWith("}")) out.add(inner)
        }
        if (text.startsWith("{") && text.endsWith("}")) out.add(text)
        // 2) balanced JSON objects inside text
        var i = 0
        while (i < text.length) {
            if (text[i] == '{') {
                var depth = 0
                var inString = false
                var escape = false
                var j = i
                while (j < text.length) {
                    val c = text[j]
                    if (inString) {
                        if (escape) escape = false
                        else if (c == '\\') escape = true
                        else if (c == '"') inString = false
                    } else {
                        if (c == '"') inString = true
                        else if (c == '{') depth++
                        else if (c == '}') {
                            depth--
                            if (depth == 0) {
                                out.add(text.substring(i, j + 1))
                                break
                            }
                        }
                    }
                    j++
                }
                if (depth == 0 && j < text.length) {
                    // skip past this object only if it looked like JSON
                    i = j + 1
                    continue
                }
            }
            i++
        }
        return out.distinct()
    }

    // ---- prompt & helpers -------------------------------------------------------------------

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date())
        val base = buildString {
            append("تو «${prefs.assistantName}» هستی؛ یک دستیار صوتی شخصی فارسی‌زبان روی گوشی اندروید")
            append(" (${Build.MANUFACTURER} ${Build.MODEL}).\n")
            append("زمان فعلی: $now\n")
            append("قواعد:\n")
            append("- همیشه کوتاه، دقیق، محترمانه و فارسی جواب بده. از جدول طولانی و مقدمه اضافه پرهیز کن.\n")
            append("- برای انجام کارهای گوشی و لپ‌تاپ حتماً از ابزارهای ارائه‌شده استفاده کن و نتیجه ابزار را خلاصه بگو.\n")
            append("- هیچ‌وقت شماره تلفن، نام مخاطب یا مسیر فایل را حدس نزن؛ اگر نداری از کاربر بپرس.\n")
            append("- مسیر فایل‌های گوشی را نسبت به حافظه اصلی بده، مثل Download یا DCIM/Camera.\n")
            append("- اگر کاربر درباره «اسکرین‌شات» گفت و منظور گوشی نبود، از ابزار لپ‌تاپ استفاده کن.\n")
            append("- توضیحات پزشکی/علمی را روشن و قابل فهم بده و در موارد خطرناک توصیه به پزشک را اضافه کن.\n")
            val extra = prefs.customSystemPrompt.trim()
            if (extra.isNotEmpty()) append("\nدستور سفارشی کاربر: $extra\n")
        }
        return base
    }

    private fun toolTitle(name: String): String = when (name) {
        "set_alarm" -> "تنظیم آلارم"
        "set_timer" -> "تنظیم تایمر"
        "send_sms" -> "ارسال پیامک"
        "call" -> "تماس تلفنی"
        "open_app" -> "باز کردن برنامه"
        "open_url" -> "باز کردن لینک"
        "open_settings" -> "تنظیمات گوشی"
        "set_volume" -> "تنظیم صدا"
        "device_info" -> "اطلاعات گوشی"
        "list_files" -> "لیست فایل‌ها"
        "search_files" -> "جستجوی فایل"
        "create_folder" -> "ساخت پوشه"
        "rename_file" -> "تغییر نام فایل"
        "delete_file" -> "حذف فایل"
        "list_photos" -> "گالری عکس‌ها"
        "pc_run" -> "اجرای دستور روی لپ‌تاپ"
        "pc_screenshot" -> "اسکرین‌شات لپ‌تاپ"
        "pc_open_app" -> "باز کردن برنامه روی لپ‌تاپ"
        "pc_open_terminal" -> "ترمینال لپ‌تاپ"
        "pc_list_agents" -> "لیست ایجنت‌ها"
        "pc_start_agent" -> "اجرای ایجنت"
        "pc_stop_agent" -> "توقف ایجنت"
        "pc_agent_log" -> "لاگ ایجنت"
        "pc_sysinfo" -> "اطلاعات سیستم"
        else -> name
    }

    private fun trimHistory() {
        while (history.size > 30) {
            val userIndices = history.withIndex().filter { it.value is Msg.User }.map { it.index }
            if (userIndices.size >= 2) {
                val cut = userIndices[1]
                if (cut > 0) repeat(cut) { history.removeAt(0) } else history.removeAt(0)
            } else {
                history.removeAt(0)
                if (history.isNotEmpty() && history[0] is Msg.ToolResult) history.removeAt(0)
            }
        }
    }

    private fun finish(text: String) {
        status(null)
        main.post { listener.onAssistantMessage(text) }
    }

    private fun fail(message: String) {
        status(null)
        main.post { listener.onError(message) }
    }

    private fun status(text: String?) {
        main.post { listener.onStatus(text) }
    }
}
