package ir.sitophil.jafar

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class LocalAction(
    val text: String = "",
    val tool: String? = null,
    val args: JSONObject = JSONObject()
)

/**
 * Fast, fully-offline Persian intent parser for common phone/PC actions.
 * Works without any network and without a local LLM installed.
 */
object LocalCommands {

    fun normalize(input: String): String = buildString {
        for (c in input.trim()) {
            append(
                when (c) {
                    in '۰'..'۹' -> '0' + (c - '۰')
                    in '٠'..'٩' -> '0' + (c - '٠')
                    'ي' -> 'ی'
                    'ك' -> 'ک'
                    'ۀ' -> 'ه'
                    'ة' -> 'ه'
                    else -> c
                }
            )
        }
    }

    fun parse(input: String): LocalAction? {
        val raw = normalize(input).trim()
        if (raw.isEmpty()) return null
        val s = raw.replace(Regex("[؟?!.،,]+$"), "").trim()
        val compact = s.replace('‌', ' ')

        // ---- slash commands -----------------------------------------------------------------
        when {
            s == "/shot" || s == "/screenshot" ->
                return LocalAction(tool = "pc_screenshot")
            s.startsWith("/cmd ") ->
                return LocalAction(tool = "pc_run", args = JSONObject().put("command", s.removePrefix("/cmd ").trim()))
            s == "/agents" -> return LocalAction(tool = "pc_list_agents")
            s == "/sysinfo" -> return LocalAction(tool = "pc_sysinfo")
        }

        // ---- time & date --------------------------------------------------------------------
        if (Regex("^(ساعت چنده|ساعت چند است|ساعت چند است؟|چه ساعتیه|چه ساعت است|الان ساعت چنده)$").containsMatchIn(s)) {
            return LocalAction(text = "🕐 الان ساعت ${SimpleDateFormat("HH:mm", Locale.US).format(Date())} است.")
        }
        if (Regex("^(امروز چندمه|امروز چندم است|تاریخ امروز|تاریخ چنده|امروز چه روزیه|امروز چند شنبه است)$").containsMatchIn(s)) {
            val cal = Calendar.getInstance()
            val days = arrayOf("یکشنبه", "دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه", "شنبه")
            val day = days[cal.get(Calendar.DAY_OF_WEEK) - 1]
            val date = SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date())
            return LocalAction(text = "📅 امروز $day، $date است.")
        }

        // ---- alarm --------------------------------------------------------------------------
        if (Regex("آلارم|زنگ (بذار|بگذار|بزن)|بیدارم کن|یادآوری").containsMatchIn(s)) {
            val time = parseTime(s) ?: return LocalAction(
                text = "⏰ ساعت آلارم را بگو؛ مثلاً: «آلارم ۷ و نیم صبح»."
            )
            return LocalAction(
                tool = "set_alarm",
                args = JSONObject().put("hour", time.first).put("minute", time.second)
            )
        }

        // ---- timer --------------------------------------------------------------------------
        if (Regex("تایمر|شمارش معکوس|کرنومتر").containsMatchIn(s)) {
            val seconds = parseDuration(s)
                ?: return LocalAction(text = "⏱ مدت تایمر را بگو؛ مثلاً: «تایمر ۵ دقیقه‌ای».")
            return LocalAction(tool = "set_timer", args = JSONObject().put("seconds", seconds))
        }

        // ---- volume -------------------------------------------------------------------------
        if (Regex("(صدا|ولوم).*(قطع|بی.?صدا|خفه|ساکت)").containsMatchIn(compact) ||
            Regex("(بی.?صدا|ساکت) کن").containsMatchIn(compact)
        ) {
            return LocalAction(tool = "set_volume", args = JSONObject().put("action", "mute"))
        }
        Regex("(?:ولوم|صدا)(?: رو| را)?\\s*(\\d{1,3})(?:\\s*درصد)?").find(compact)?.let { m ->
            val level = m.groupValues[1].toIntOrNull()
            if (level != null && level in 0..100) {
                return LocalAction(tool = "set_volume", args = JSONObject().put("level", level))
            }
        }
        if (Regex("(صدا|ولوم).*(کم|آروم|پایین)").containsMatchIn(compact)) {
            return LocalAction(tool = "set_volume", args = JSONObject().put("action", "down"))
        }
        if (Regex("(صدا|ولوم).*(زیاد|بلند|بالا|بیشتر)").containsMatchIn(compact)) {
            return LocalAction(tool = "set_volume", args = JSONObject().put("action", "up"))
        }
        if (Regex("(صدا|ولوم).*(وصل|روشن|برگردون)").containsMatchIn(compact)) {
            return LocalAction(tool = "set_volume", args = JSONObject().put("action", "unmute"))
        }

        // ---- device info --------------------------------------------------------------------
        if (Regex("(باتری چقدر|وضعیت باتری|مشخصات گوشی|اطلاعات گوشی|وضعیت گوشی)").containsMatchIn(s)) {
            return LocalAction(tool = "device_info")
        }

        // ---- SMS ----------------------------------------------------------------------------
        val sms1 = Regex("^(?:به\\s+)?(.+?)\\s+(?:پیامک|اس\\s*ام\\s*اس|پیام)\\s+(?:بده|بفرست)(?:\\s+(?:که|با متن|متن)\\s*(.+))?$")
            .matchEntire(s)
        if (sms1 != null) {
            val recipient = sms1.groupValues[1].trim().removeSuffix(" رو").removeSuffix(" را").trim()
            val message = sms1.groupValues[2].trim()
            if (recipient.isNotEmpty() && message.isNotEmpty()) {
                return LocalAction(
                    tool = "send_sms",
                    args = JSONObject().put("recipient", recipient).put("message", message)
                )
            }
            return LocalAction(text = "📩 متن پیامک را هم بگو؛ مثلاً: «به علی پیامک بده که سلام».")
        }
        val sms2 = Regex("^(?:پیامک|اس\\s*ام\\s*اس|پیام)\\s+(?:بده|بفرست)\\s+به\\s+(.+?)(?:\\s+(?:که|با متن|متن)\\s*(.+))?$")
            .matchEntire(s)
        if (sms2 != null) {
            val recipient = sms2.groupValues[1].trim()
            val message = sms2.groupValues[2].trim()
            if (recipient.isNotEmpty() && message.isNotEmpty()) {
                return LocalAction(
                    tool = "send_sms",
                    args = JSONObject().put("recipient", recipient).put("message", message)
                )
            }
            return LocalAction(text = "📩 متن پیامک را هم بگو؛ مثلاً: «پیامک بده به علی که سلام».")
        }

        // ---- call ---------------------------------------------------------------------------
        val call1 = Regex("^(?:به\\s+)?(.+?)\\s+(?:زنگ بزن|تماس بگیر|کال کن)$").matchEntire(s)
        if (call1 != null) {
            val recipient = call1.groupValues[1].trim().removeSuffix(" رو").removeSuffix(" را").trim()
            if (recipient.isNotEmpty()) {
                return LocalAction(tool = "call", args = JSONObject().put("recipient", recipient))
            }
        }
        val call2 = Regex("^(?:زنگ بزن|تماس بگیر)\\s+به\\s+(.+)$").matchEntire(s)
        if (call2 != null) {
            return LocalAction(tool = "call", args = JSONObject().put("recipient", call2.groupValues[1].trim()))
        }

        // ---- open settings ------------------------------------------------------------------
        Regex("^(?:برو\\s+)?(?:به\\s+)?تنظیمات\\s*(.*?)\\s*(?:رو\\s*|را\\s*)?(?:باز کن|باز کنه|باز شه)$")
            .matchEntire(s)?.let { m ->
                val section = m.groupValues[1].trim()
                return LocalAction(tool = "open_settings", args = JSONObject().put("section", section.ifEmpty { "main" }))
            }

        // ---- open app -----------------------------------------------------------------------
        val openExplicit = Regex("^(?:برنامه|اپ|اپلیکیشن)\\s+(.+?)\\s*(?:رو|را)?\\s*(?:باز کن|اجرا کن|باز کنه)$")
            .matchEntire(s)
        if (openExplicit != null) {
            val name = openExplicit.groupValues[1].trim()
            if (name.isNotEmpty()) return LocalAction(tool = "open_app", args = JSONObject().put("name", name))
        }
        val openShort = Regex("^(\\S{2,24})\\s+(?:رو|را)\\s+(?:باز کن|اجرا کن)$").matchEntire(s)
        if (openShort != null) {
            val name = openShort.groupValues[1].trim()
            if (name.isNotEmpty()) return LocalAction(tool = "open_app", args = JSONObject().put("name", name))
        }

        // ---- gallery & files ----------------------------------------------------------------
        if (Regex("(عکس‌ها|عکسها|عکس های|گالری)").containsMatchIn(s) &&
            Regex("(نشون|نشان|لیست|ببینم|چی دارم)").containsMatchIn(s)
        ) {
            return LocalAction(tool = "list_photos", args = JSONObject().put("limit", 20))
        }
        if (Regex("(فایل‌ها|فایل‌ها|فایل ها|فایلهای)").containsMatchIn(s) &&
            Regex("(لیست|نشون|نشان|ببینم)").containsMatchIn(s)
        ) {
            val path = Regex("(?:توی|تو|در|داخل|پوشه)\\s+([^\\s،]+)").find(s)?.groupValues?.get(1) ?: ""
            return LocalAction(tool = "list_files", args = JSONObject().put("path", path))
        }

        // ---- PC -----------------------------------------------------------------------------
        if (Regex("اسکرین\\s*شات").containsMatchIn(s) &&
            Regex("(لپ.?تاپ|کامپیوتر|سیستم|پی\\s*سی)").containsMatchIn(s)
        ) {
            return LocalAction(tool = "pc_screenshot")
        }
        val pcRun = Regex("^(?:دستور\\s+)?(.+?)\\s+(?:رو\\s+|را\\s+)?(?:توی|تو|در|روی)\\s+(?:لپ.?تاپ|کامپیوتر|سیستم)\\s+(?:اجرا|بزن|بزنش)\\s*کن$")
            .matchEntire(s)
        if (pcRun != null) {
            return LocalAction(
                tool = "pc_run",
                args = JSONObject().put("command", pcRun.groupValues[1].trim().trim('"', '\''))
            )
        }
        Regex("^(?:توی|تو|در|روی)\\s+(?:لپ.?تاپ|کامپیوتر|سیستم)\\s+(?:این دستور\\s+)?(?:رو\\s+)?(?:اجرا|بزن|بزنش)[: ]*(.+)$")
            .matchEntire(s)?.let { m ->
                val cmd = m.groupValues[1].trim().trim('"', '\'')
                if (cmd.isNotEmpty()) return LocalAction(tool = "pc_run", args = JSONObject().put("command", cmd))
            }

        return null
    }

    // ---- Persian time helpers ---------------------------------------------------------------

    private fun parseTime(s: String): Pair<Int, Int>? {
        val text = s.replace(Regex("ساعت"), " ")
        val m = Regex("(\\d{1,2})(?:\\s*(?::|و)\\s*(\\d{1,2}|نیم|ربع))?").find(text) ?: return null
        var h = m.groupValues[1].toIntOrNull() ?: return null
        val minPart = m.groupValues[2]
        val min = when (minPart) {
            "", null -> 0
            "نیم" -> 30
            "ربع" -> 15
            else -> minPart.toIntOrNull() ?: 0
        }
        if (h !in 0..23 || min !in 0..59) return null
        val pm = Regex("(شب|عصر|بعدازظهر|بعد از ظهر|غروب)").containsMatchIn(s)
        val am = Regex("(صبح|بامداد|سحر)").containsMatchIn(s)
        if (pm) {
            if (h == 12) h = 0 else if (h < 12) h += 12
        } else if (am) {
            if (h == 12) h = 0
        } else if (Regex("ظهر").containsMatchIn(s)) {
            if (h < 11) h += 12
        }
        return h to min
    }

    private fun parseDuration(s: String): Int? {
        var total = 0
        if (Regex("نیم\\s*ساعت").containsMatchIn(s)) total += 30 * 60
        if (Regex("یک\\s*ساعت|یه\\s*ساعت").containsMatchIn(s)) total += 3600
        if (Regex("یک\\s*دقیقه|یه\\s*دقیقه").containsMatchIn(s)) total += 60
        val num = mapOf(
            "یک" to 1, "یه" to 1, "دو" to 2, "سه" to 3, "چهار" to 4, "پنج" to 5,
            "شش" to 6, "هفت" to 7, "هشت" to 8, "نه" to 9, "ده" to 10,
            "پانزده" to 15, "بیست" to 20, "سی" to 30, "چهل" to 40, "پنجاه" to 50
        )
        Regex("(\\d+|یک|یه|دو|سه|چهار|پنج|شش|هفت|هشت|نه|ده|پانزده|بیست|سی|چهل|پنجاه)\\s*(ساعت|دقیقه|ثانیه)")
            .findAll(s).forEach { m ->
                val n = m.groupValues[1].toIntOrNull() ?: num[m.groupValues[1]] ?: 0
                total += when (m.groupValues[2]) {
                    "ساعت" -> n * 3600
                    "دقیقه" -> n * 60
                    else -> n
                }
            }
        return total.takeIf { it > 0 }
    }
}
