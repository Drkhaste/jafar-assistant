package ir.sitophil.jafar

import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// Tool specifications (shared with Gemini / OpenAI function-calling and the local prompt)
// ---------------------------------------------------------------------------------------------

data class ToolParam(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true,
    val enumValues: List<String> = emptyList()
)

data class ToolDef(
    val name: String,
    val description: String,
    val params: List<ToolParam> = emptyList()
)

object ToolSpecs {
    val ALL: List<ToolDef> = listOf(
        ToolDef("set_alarm", "Set an alarm clock on the phone (24-hour clock).", listOf(
            ToolParam("hour", "integer", "Hour 0-23"),
            ToolParam("minute", "integer", "Minute 0-59"),
            ToolParam("label", "string", "Optional alarm label", required = false)
        )),
        ToolDef("set_timer", "Start a countdown timer on the phone.", listOf(
            ToolParam("seconds", "integer", "Duration in seconds"),
            ToolParam("label", "string", "Optional timer label", required = false)
        )),
        ToolDef("send_sms", "Send an SMS directly to a phone number or a contact name.", listOf(
            ToolParam("recipient", "string", "Contact name on the phone or a phone number"),
            ToolParam("message", "string", "SMS text")
        )),
        ToolDef("call", "Place a phone call to a contact name or phone number.", listOf(
            ToolParam("recipient", "string", "Contact name on the phone or a phone number")
        )),
        ToolDef("open_app", "Launch an installed Android app by its (partial) label.", listOf(
            ToolParam("name", "string", "App name, e.g. تلگرام or Settings")
        )),
        ToolDef("open_url", "Open a web URL in the default browser.", listOf(
            ToolParam("url", "string", "http or https URL")
        )),
        ToolDef("open_settings", "Open an Android settings screen.", listOf(
            ToolParam("section", "string", "wifi, bluetooth, sound, display, location, battery, notifications, storage, apps or main")
        )),
        ToolDef("set_volume", "Change media volume. Use action up/down/mute/unmute or level 0-100.", listOf(
            ToolParam("action", "string", "up, down, mute, unmute (optional)", required = false,
                enumValues = listOf("up", "down", "mute", "unmute")),
            ToolParam("level", "integer", "Absolute volume level 0-100 (optional)", required = false)
        )),
        ToolDef("device_info", "Get phone battery, current time/date and device model."),
        ToolDef("list_files", "List files and folders inside the phone storage.", listOf(
            ToolParam("path", "string", "Relative folder such as Download, DCIM/Camera or blank for storage root", required = false)
        )),
        ToolDef("search_files", "Search files and folders by name on phone storage.", listOf(
            ToolParam("query", "string", "Part of the file or folder name"),
            ToolParam("path", "string", "Optional folder to search in (default whole storage)", required = false)
        )),
        ToolDef("create_folder", "Create a new folder in phone storage.", listOf(
            ToolParam("path", "string", "Folder path to create, e.g. Download/MyFolder")
        )),
        ToolDef("rename_file", "Rename a file or folder in phone storage.", listOf(
            ToolParam("path", "string", "Existing file/folder path"),
            ToolParam("new_name", "string", "New name (without slashes)")
        )),
        ToolDef("delete_file", "Delete a file or folder in phone storage (asks for confirmation).", listOf(
            ToolParam("path", "string", "Path of the file/folder to delete")
        )),
        ToolDef("list_photos", "List recent photos from the phone gallery.", listOf(
            ToolParam("limit", "integer", "How many photos, default 20, max 60", required = false)
        )),
        ToolDef("pc_run", "Run a shell command on the user's laptop via the PC relay.", listOf(
            ToolParam("command", "string", "Shell command to execute on the laptop")
        )),
        ToolDef("pc_screenshot", "Take a screenshot of the user's laptop screen."),
        ToolDef("pc_open_app", "Open an application, file or URL on the user's laptop.", listOf(
            ToolParam("app", "string", "Application command, file path or URL")
        )),
        ToolDef("pc_open_terminal", "Open a terminal window on the user's laptop, optionally running a command.", listOf(
            ToolParam("command", "string", "Optional command to run in the new terminal", required = false)
        )),
        ToolDef("pc_list_agents", "List coding agents (OpenCode, Hermes, Claude, ...) running or installed on the laptop."),
        ToolDef("pc_start_agent", "Start a coding agent on the laptop.", listOf(
            ToolParam("kind", "string", "Agent kind: opencode, hermes, shell or a custom command name"),
            ToolParam("prompt", "string", "Optional task/prompt for the agent", required = false),
            ToolParam("command", "string", "Optional full command override", required = false),
            ToolParam("cwd", "string", "Optional working directory", required = false)
        )),
        ToolDef("pc_stop_agent", "Stop a running agent started by Jafar.", listOf(
            ToolParam("id", "string", "Agent id from pc_list_agents / pc_start_agent")
        )),
        ToolDef("pc_agent_log", "Read the recent log output of a managed laptop agent.", listOf(
            ToolParam("id", "string", "Agent id")
        )),
        ToolDef("pc_sysinfo", "Get system information from the user's laptop (hostname, uptime, memory, load).")
    )
}

interface ToolBridge {
    /** Blocking yes/no dialog (called from a worker thread). */
    fun confirm(title: String, message: String): Boolean
    fun hasPermission(permission: String): Boolean
    /** Blocking runtime-permission request. Returns true if all were granted. */
    fun requestRuntimePermissions(permissions: Array<String>): Boolean
    /** Opens the "all files access" settings page; the user must re-ask afterwards. */
    fun requestAllFilesAccess()
    fun showImage(bytes: ByteArray)
}

// ---------------------------------------------------------------------------------------------
// Tool executor
// ---------------------------------------------------------------------------------------------

class ToolExecutor(
    private val activity: Activity,
    private val prefs: Prefs,
    private val bridge: ToolBridge
) {
    private val ctx = activity.applicationContext

    fun execute(name: String, args: JSONObject): JSONObject {
        return try {
            when (name) {
                "set_alarm" -> setAlarm(args)
                "set_timer" -> setTimer(args)
                "send_sms" -> sendSms(args)
                "call" -> call(args)
                "open_app" -> openApp(args)
                "open_url" -> openUrl(args)
                "open_settings" -> openSettings(args)
                "set_volume" -> setVolume(args)
                "device_info" -> deviceInfo()
                "list_files" -> listFiles(args)
                "search_files" -> searchFiles(args)
                "create_folder" -> createFolder(args)
                "rename_file" -> renameFile(args)
                "delete_file" -> deleteFile(args)
                "list_photos" -> listPhotos(args)
                "pc_run" -> pcRun(args)
                "pc_screenshot" -> pcScreenshot()
                "pc_open_app" -> pcOpenApp(args)
                "pc_open_terminal" -> pcOpenTerminal(args)
                "pc_list_agents" -> pcSimple("list_agents", JSONObject(), "لیست ایجنت‌های لپ‌تاپ دریافت شد.")
                "pc_start_agent" -> pcStartAgent(args)
                "pc_stop_agent" -> pcStopAgent(args)
                "pc_agent_log" -> pcAgentLog(args)
                "pc_sysinfo" -> pcSimple("sysinfo", JSONObject(), "اطلاعات سیستم لپ‌تاپ دریافت شد.")
                else -> err("ابزار «$name» شناخته نشد.")
            }
        } catch (e: Exception) {
            err("خطا در اجرای $name: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun ok(message: String, extra: JSONObject.() -> Unit = {}): JSONObject =
        JSONObject().put("ok", true).put("message", message).apply(extra)

    private fun err(message: String): JSONObject =
        JSONObject().put("ok", false).put("error", message)

    private fun normalizeDigits(s: String): String = buildString {
        for (c in s) {
            append(
                when (c) {
                    in '۰'..'۹' -> '0' + (c - '۰')
                    in '٠'..'٩' -> '0' + (c - '٠')
                    'ي' -> 'ی'
                    'ك' -> 'ک'
                    else -> c
                }
            )
        }
    }

    private fun looksLikePhone(s: String): Boolean {
        val t = normalizeDigits(s).filter { it.isDigit() || it == '+' || it == ' ' || it == '-' || it == '(' || it == ')' }
        return t.count { it.isDigit() } >= 4
    }

    private fun onlyPhone(s: String): String =
        normalizeDigits(s).filter { it.isDigit() || it == '+' }

    private fun resolveContact(recipient: String, askPermission: Boolean = true): String? {
        val input = normalizeDigits(recipient).trim()
        if (input.isBlank()) return null
        if (looksLikePhone(input)) return onlyPhone(input)
        if (!bridge.hasPermission(android.Manifest.permission.READ_CONTACTS)) {
            if (!askPermission) return null
            if (!bridge.requestRuntimePermissions(arrayOf(android.Manifest.permission.READ_CONTACTS))) return null
        }
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI,
                Uri.encode(input)
            )
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
            )
            var found: String? = null
            ctx.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                var count = 0
                while (c.moveToNext() && count < 8) {
                    count++
                    val name = if (nameIdx >= 0) c.getString(nameIdx) ?: "" else ""
                    val number = if (numIdx >= 0) c.getString(numIdx) ?: "" else ""
                    if (number.isNotBlank()) {
                        if (found == null) found = number
                        if (name.contains(input, ignoreCase = true)) {
                            found = number
                            break
                        }
                    }
                }
            }
            found
        } catch (_: Exception) {
            null
        }
    }

    // --- phone actions -----------------------------------------------------------------------

    private fun setAlarm(args: JSONObject): JSONObject {
        var hour = args.optInt("hour", -1)
        var minute = args.optInt("minute", -1)
        if (hour < 0) {
            val time = args.optString("time")
            val m = Regex("(\\d{1,2})(?:[:\\s]+(\\d{1,2}))?").find(normalizeDigits(time))
            if (m != null) {
                hour = m.groupValues[1].toIntOrNull() ?: -1
                minute = m.groupValues[2].toIntOrNull() ?: 0
            }
        }
        if (minute < 0) minute = 0
        if (hour !in 0..23 || minute !in 0..59) return err("ساعت یا دقیقه نامعتبر است.")
        val label = args.optString("label").trim()
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            return err("برنامه ساعت روی گوشی پیدا نشد.")
        }
        return ok("⏰ آلارم برای ساعت %02d:%02d تنظیم شد.".format(hour, minute))
    }

    private fun setTimer(args: JSONObject): JSONObject {
        val seconds = args.optInt("seconds", args.optInt("duration", -1))
        if (seconds <= 0) return err("مدت تایمر نامعتبر است.")
        val label = args.optString("label").trim()
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        try {
            activity.startActivity(intent)
        } catch (e: Exception) {
            return err("برنامه ساعت روی گوشی پیدا نشد.")
        }
        val desc = if (seconds >= 60) "${seconds / 60} دقیقه" else "${seconds} ثانیه"
        return ok("⏱ تایمر برای $desc تنظیم شد.")
    }

    private fun sendSms(args: JSONObject): JSONObject {
        val recipient = args.optString("recipient").ifBlank { args.optString("number") }
            .ifBlank { args.optString("to") }.trim()
        val message = args.optString("message").ifBlank { args.optString("text") }
        if (recipient.isEmpty()) return err("گیرنده پیامک مشخص نیست.")
        if (message.isBlank()) return err("متن پیامک خالی است.")
        val number = resolveContact(recipient)
            ?: return err("مخاطب «$recipient» پیدا نشد یا دسترسی مخاطبان داده نشد. شماره را مستقیم بگو.")
        if (!bridge.confirm("ارسال پیامک", "به: $number\n\n$message")) {
            return err("ارسال پیامک لغو شد.")
        }
        if (!bridge.requestRuntimePermissions(arrayOf(android.Manifest.permission.SEND_SMS))) {
            return err("مجوز ارسال پیامک داده نشد.")
        }
        try {
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ctx.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = sms.divideMessage(message)
            if (parts.size > 1) {
                sms.sendMultipartTextMessage(number, null, parts, null, null)
            } else {
                sms.sendTextMessage(number, null, message, null, null)
            }
        } catch (e: Exception) {
            return err("ارسال پیامک ناموفق بود: ${e.message}")
        }
        return ok("✅ پیامک به $number ارسال شد.")
    }

    private fun call(args: JSONObject): JSONObject {
        val recipient = args.optString("recipient").ifBlank { args.optString("number") }
            .ifBlank { args.optString("to") }.trim()
        if (recipient.isEmpty()) return err("شماره یا نام مخاطب مشخص نیست.")
        val number = resolveContact(recipient)
            ?: return err("مخاطب «$recipient» پیدا نشد یا دسترسی مخاطبان داده نشد.")
        if (!bridge.confirm("تماس تلفنی", "تماس با $number")) {
            return err("تماس لغو شد.")
        }
        val canCall = bridge.requestRuntimePermissions(arrayOf(android.Manifest.permission.CALL_PHONE))
        try {
            if (canCall) {
                activity.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number))))
                return ok("📞 در حال تماس با $number…")
            } else {
                activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
                return ok("مجوز تماس مستقیم داده نشد؛ شماره‌گیر با شماره $number باز شد.")
            }
        } catch (e: Exception) {
            return err("امکان تماس نبود: ${e.message}")
        }
    }

    private fun openApp(args: JSONObject): JSONObject {
        val query = normalizeDigits(args.optString("name").ifBlank { args.optString("app") }).trim()
        if (query.isEmpty()) return err("نام برنامه مشخص نیست.")
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = ctx.packageManager.queryIntentActivities(main, 0)
        val q = query.lowercase(Locale.ROOT)
        val match = apps.firstOrNull {
            val label = normalizeDigits(it.loadLabel(ctx.packageManager).toString()).lowercase(Locale.ROOT)
            val pkg = it.activityInfo.packageName.lowercase(Locale.ROOT)
            pkg == q || label == q
        } ?: apps.firstOrNull {
            val label = normalizeDigits(it.loadLabel(ctx.packageManager).toString()).lowercase(Locale.ROOT)
            val pkg = it.activityInfo.packageName.lowercase(Locale.ROOT)
            label.contains(q) || pkg.contains(q)
        } ?: return err("برنامه‌ای با نام «$query» پیدا نشد.")
        val launch = ctx.packageManager.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return err("برنامه «$query» قابل اجرا نیست.")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(launch)
        } catch (e: Exception) {
            return err("اجرای برنامه ناموفق بود: ${e.message}")
        }
        val label = match.loadLabel(ctx.packageManager).toString()
        return ok("📱 برنامه «$label» باز شد.")
    }

    private fun openUrl(args: JSONObject): JSONObject {
        var url = args.optString("url").trim()
        if (url.isEmpty()) return err("آدرس مشخص نیست.")
        if (!url.contains("://")) url = "https://$url"
        val scheme = Uri.parse(url).scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return err("فقط لینک‌های http/https مجاز هستند.")
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            ok("🌐 لینک باز شد.")
        } catch (e: Exception) {
            err("مرورگر پیدا نشد.")
        }
    }

    private fun openSettings(args: JSONObject): JSONObject {
        val section = normalizeDigits(args.optString("section")).lowercase(Locale.ROOT).trim()
        val action = when {
            section.contains("wifi") || section.contains("وای") || section.contains("نت") -> Settings.ACTION_WIFI_SETTINGS
            section.contains("blue") || section.contains("بلوتوث") -> Settings.ACTION_BLUETOOTH_SETTINGS
            section.contains("sound") || section.contains("صدا") -> Settings.ACTION_SOUND_SETTINGS
            section.contains("display") || section.contains("نمایش") -> Settings.ACTION_DISPLAY_SETTINGS
            section.contains("loc") || section.contains("موقعیت") || section.contains("مکان") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            section.contains("batt") || section.contains("باتری") -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            section.contains("notif") || section.contains("اعلان") -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            section.contains("stor") || section.contains("حافظه") -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            section.contains("app") || section.contains("برنامه") -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            val intent = Intent(action)
            if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            }
            activity.startActivity(intent)
            ok("⚙️ تنظیمات باز شد.")
        } catch (e: Exception) {
            err("باز کردن تنظیمات ممکن نشد.")
        }
    }

    private fun setVolume(args: JSONObject): JSONObject {
        val am = ctx.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val action = args.optString("action").lowercase(Locale.ROOT)
        val level = if (args.has("level")) args.optInt("level", -1) else -1
        val target = when {
            level >= 0 -> (max * level.coerceIn(0, 100) / 100f).toInt()
            action == "mute" -> 0
            action == "unmute" -> max / 2
            action == "up" -> (current + (max / 5).coerceAtLeast(1)).coerceAtMost(max)
            action == "down" -> (current - (max / 5).coerceAtLeast(1)).coerceAtLeast(0)
            else -> return err("سطح صدا یا عملیات صدا مشخص نیست.")
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        val percent = if (max == 0) 0 else target * 100 / max
        return ok("🔊 صدای رسانه روی $percent٪ تنظیم شد.", { put("level", percent) })
    }

    private fun deviceInfo(): JSONObject {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val now = Date()
        val dateFmt = SimpleDateFormat("yyyy/MM/dd", Locale.US).format(now)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US).format(now)
        return ok(
            "🔋 باتری: $battery٪\n🕐 ساعت: $timeFmt\n📅 تاریخ: $dateFmt\n📱 دستگاه: ${Build.MANUFACTURER} ${Build.MODEL}",
            {
                put("battery_percent", battery)
                put("time", timeFmt)
                put("date", dateFmt)
                put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            }
        )
    }

    // --- phone file manager ------------------------------------------------------------------

    private val aliases = mapOf(
        "دانلود" to "Download", "دانلودها" to "Download", "downloads" to "Download",
        "عکس" to "DCIM", "عکس‌ها" to "DCIM", "عکسها" to "DCIM", "تصاویر" to "DCIM", "دوربین" to "DCIM",
        "اسناد" to "Documents", "مدارک" to "Documents", "document" to "Documents",
        "موسیقی" to "Music", "آهنگ" to "Music", "آهنگ‌ها" to "Music", "music" to "Music",
        "فیلم" to "Movies", "فیلم‌ها" to "Movies", "ویدیو" to "Movies", "movies" to "Movies",
        "دسکتاپ" to "Desktop", "desktop" to "Desktop",
        "حافظه داخلی" to "", "حافظه" to "", "internal storage" to ""
    )

    private fun checkFileAccess(): JSONObject? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                bridge.requestAllFilesAccess()
                return err("برای کار با فایل‌ها باید «دسترسی به همه فایل‌ها» را فعال کنی؛ صفحه تنظیمات باز شد. بعد دوباره درخواست بده.")
            }
        } else {
            val perms = arrayOf(
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
            if (!bridge.requestRuntimePermissions(perms)) {
                return err("مجوز دسترسی به حافظه داده نشد.")
            }
        }
        return null
    }

    private fun resolvePath(raw: String): File? {
        val root = Environment.getExternalStorageDirectory()
        var s = normalizeDigits(raw.trim()).trim('"', '\'', '`', '«', '»')
        s = s.replace('\\', '/')
        if (s.isBlank()) return root
        s = Regex("^(/?(sdcard|internal storage|حافظه داخلی|حافظه|storage/emulated/0)/?)", RegexOption.IGNORE_CASE)
            .replace(s, "")
        val segments = s.split('/').filter { it.isNotBlank() && it != "." }
        if (segments.any { it == ".." }) return null
        val mapped = segments.map { seg -> aliases[seg.lowercase(Locale.ROOT)] ?: aliases[seg] ?: seg }
            .filter { it.isNotBlank() }
        val f = if (mapped.isEmpty()) root else File(root, mapped.joinToString(File.separator))
        return try {
            val canonicalRoot = root.canonicalPath
            val canonical = f.canonicalPath
            if (canonical == canonicalRoot || canonical.startsWith(canonicalRoot + File.separator)) f else null
        } catch (_: Exception) {
            null
        }
    }

    private fun rel(f: File): String {
        val root = Environment.getExternalStorageDirectory().absolutePath
        val p = f.absolutePath
        return if (p == root) "/" else p.removePrefix(root).trimStart('/')
    }

    private fun fmtDate(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    private fun listFiles(args: JSONObject): JSONObject {
        checkFileAccess()?.let { return it }
        val dir = resolvePath(args.optString("path")) ?: return err("مسیر نامعتبر است.")
        if (!dir.exists()) return err("پوشه «${rel(dir)}» وجود ندارد.")
        if (!dir.isDirectory) return err("«${rel(dir)}» پوشه نیست.")
        val children = dir.listFiles()?.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
        ) ?: emptyList()
        val limit = 60
        val shown = children.take(limit)
        val arr = JSONArray()
        val lines = StringBuilder()
        for (f in shown) {
            val isDir = f.isDirectory
            arr.put(
                JSONObject()
                    .put("name", f.name)
                    .put("type", if (isDir) "folder" else "file")
                    .put("size", if (isDir) 0 else f.length())
                    .put("modified", fmtDate(f.lastModified()))
            )
            val icon = if (isDir) "📁" else "📄"
            val size = if (isDir) "" else " (${formatSize(f.length())})"
            lines.append("$icon ${f.name}$size\n")
        }
        val pathText = rel(dir).ifEmpty { "/" }
        val msg = if (children.isEmpty()) "پوشه «$pathText» خالی است."
        else "📂 محتویات $pathText (${children.size} مورد):\n${lines.toString().trimEnd()}" +
            if (children.size > limit) "\n… و ${children.size - limit} مورد دیگر" else ""
        return ok(msg, {
            put("path", pathText)
            put("count", children.size)
            put("entries", arr)
            put("truncated", children.size > limit)
        })
    }

    private fun searchFiles(args: JSONObject): JSONObject {
        checkFileAccess()?.let { return it }
        val query = normalizeDigits(args.optString("query")).trim()
        if (query.isEmpty()) return err("عبارت جستجو خالی است.")
        val start = resolvePath(args.optString("path")) ?: return err("مسیر نامعتبر است.")
        if (!start.isDirectory) return err("مسیر جستجو پوشه نیست.")
        val q = query.lowercase(Locale.ROOT)
        val results = mutableListOf<File>()
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(start to 0)
        var visited = 0
        val maxDepth = 10
        val maxVisited = 6000
        val maxResults = 50
        while (queue.isNotEmpty() && visited < maxVisited && results.size < maxResults) {
            val (dir, depth) = queue.removeFirst()
            val children = try {
                dir.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue
            for (f in children) {
                visited++
                if (visited > maxVisited) break
                val name = normalizeDigits(f.name)
                if (name.lowercase(Locale.ROOT).contains(q)) results.add(f)
                if (f.isDirectory && depth < maxDepth && !f.name.startsWith(".") &&
                    !(f.parentFile?.name == "Android" && (f.name == "data" || f.name == "obb"))
                ) {
                    queue.add(f to depth + 1)
                }
            }
        }
        val arr = JSONArray()
        val lines = StringBuilder()
        for (f in results) {
            arr.put(
                JSONObject().put("path", rel(f))
                    .put("type", if (f.isDirectory) "folder" else "file")
                    .put("size", if (f.isDirectory) 0 else f.length())
            )
            lines.append(if (f.isDirectory) "📁 " else "📄 ").append(rel(f)).append('\n')
        }
        val msg = if (results.isEmpty()) "🔎 چیزی با نام «$query» پیدا نشد."
        else "🔎 ${results.size} نتیجه برای «$query»:\n${lines.toString().trimEnd()}"
        return ok(msg, { put("query", query); put("count", results.size); put("results", arr) })
    }

    private fun createFolder(args: JSONObject): JSONObject {
        checkFileAccess()?.let { return it }
        val dir = resolvePath(args.optString("path")) ?: return err("مسیر نامعتبر است.")
        if (dir.exists()) return if (dir.isDirectory) ok("📁 پوشه «${rel(dir)}» از قبل وجود دارد.") else err("فایلی با همین نام وجود دارد.")
        if (dir == Environment.getExternalStorageDirectory()) return err("مسیر نامعتبر است.")
        return if (dir.mkdirs()) ok("📁 پوشه «${rel(dir)}» ساخته شد.")
        else err("ساخت پوشه ناموفق بود.")
    }

    private fun renameFile(args: JSONObject): JSONObject {
        checkFileAccess()?.let { return it }
        val src = resolvePath(args.optString("path")) ?: return err("مسیر مبدأ نامعتبر است.")
        val newName = normalizeDigits(args.optString("new_name").ifBlank { args.optString("to") }).trim()
        if (!src.exists()) return err("فایل یا پوشه «${rel(src)}» وجود ندارد.")
        if (newName.isEmpty() || newName.contains('/') || newName.contains('\\') || newName == "." || newName == "..") {
            return err("نام جدید نامعتبر است.")
        }
        val dst = File(src.parentFile, newName)
        if (dst == src) return ok("نام تغییری نکرد.")
        if (dst.exists()) return err("فایلی با نام «$newName» از قبل وجود دارد.")
        if (!bridge.confirm("تغییر نام", "${rel(src)} ← $newName")) return err("تغییر نام لغو شد.")
        return if (src.renameTo(dst)) ok("✏️ نام به «$newName» تغییر کرد.")
        else err("تغییر نام ناموفق بود.")
    }

    private fun deleteFile(args: JSONObject): JSONObject {
        checkFileAccess()?.let { return it }
        val target = resolvePath(args.optString("path")) ?: return err("مسیر نامعتبر است.")
        val root = Environment.getExternalStorageDirectory()
        if (!target.exists()) return err("«${rel(target)}» وجود ندارد.")
        if (target.canonicalPath == root.canonicalPath) return err("حذف ریشه حافظه مجاز نیست.")
        val isDir = target.isDirectory
        if (!bridge.confirm("حذف", "«${rel(target)}»${if (isDir) " و تمام محتویاتش" else ""} حذف شود؟")) {
            return err("حذف لغو شد.")
        }
        val deleted = if (isDir) target.deleteRecursively() else target.delete()
        return if (deleted) ok("🗑 «${rel(target)}» حذف شد.") else err("حذف ناموفق بود.")
    }

    private fun listPhotos(args: JSONObject): JSONObject {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (!bridge.requestRuntimePermissions(perms)) return err("مجوز دسترسی به گالری داده نشد.")
        val limit = args.optInt("limit", 20).coerceIn(1, 60)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_MODIFIED
        )
        val arr = JSONArray()
        val lines = StringBuilder()
        var count = 0
        try {
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val albumIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val dateIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                while (c.moveToNext() && count < limit) {
                    count++
                    val name = c.getString(nameIdx) ?: "photo"
                    val album = c.getString(albumIdx) ?: ""
                    val size = c.getLong(sizeIdx)
                    val date = fmtDate(c.getLong(dateIdx) * 1000)
                    arr.put(
                        JSONObject().put("name", name).put("album", album)
                            .put("size", size).put("date", date)
                    )
                    lines.append("🖼 $name${if (album.isNotBlank()) " ($album)" else ""}\n")
                }
            }
        } catch (e: Exception) {
            return err("خواندن گالری ناموفق بود: ${e.message}")
        }
        val msg = if (count == 0) "🖼 عکسی در گالری پیدا نشد." else "🖼 ${count} عکس آخر:\n${lines.toString().trimEnd()}"
        return ok(msg, { put("count", count); put("photos", arr) })
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }

    // --- PC relay actions --------------------------------------------------------------------

    private fun pcCall(type: String, payload: JSONObject): JSONObject {
        val url = prefs.pcUrl.trim()
        val token = prefs.pcToken.trim()
        if (url.isEmpty() || token.isEmpty()) {
            return err("اتصال لپ‌تاپ تنظیم نشده است. آدرس رله و توکن را در تنظیمات وارد کن.")
        }
        val res = Pc.call(url, token, type, payload)
        if (res.has("error") && res.optString("error").isNotBlank()) {
            return err(res.optString("error"))
        }
        return res
    }

    private fun pcRun(args: JSONObject): JSONObject {
        val cmd = args.optString("command").trim()
        if (cmd.isEmpty()) return err("دستور خالی است.")
        if (!bridge.confirm("اجرای دستور روی لپ‌تاپ", cmd)) return err("اجرای دستور لغو شد.")
        val res = pcCall("run", JSONObject().put("command", cmd))
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok("💻 خروجی دستور:\n$out", { put("out", out) })
    }

    private fun pcScreenshot(): JSONObject {
        val res = pcCall("shot", JSONObject())
        if (res.has("error")) return res
        val img = res.optString("image")
        if (img.isBlank()) {
            val out = res.optString("out", "پاسخی از لپ‌تاپ نرسید.")
            return if (out.contains("وصل نیست")) err(out) else ok(out, { put("out", out) })
        }
        return try {
            val bytes = Base64.decode(img, Base64.DEFAULT)
            bridge.showImage(bytes)
            ok("📸 اسکرین‌شات لپ‌تاپ گرفته شد.")
        } catch (e: Exception) {
            err("تصویر دریافتی نامعتبر بود.")
        }
    }

    private fun pcOpenApp(args: JSONObject): JSONObject {
        val app = args.optString("app").ifBlank { args.optString("name") }.trim()
        if (app.isEmpty()) return err("نام برنامه یا مسیر مشخص نیست.")
        val res = pcCall("open_app", JSONObject().put("app", app))
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { "برنامه روی لپ‌تاپ باز شد." }, { put("out", out) })
    }

    private fun pcOpenTerminal(args: JSONObject): JSONObject {
        val cmd = args.optString("command").trim()
        val res = pcCall("open_terminal", JSONObject().put("command", cmd))
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { "ترمینال روی لپ‌تاپ باز شد." }, { put("out", out) })
    }

    private fun pcSimple(type: String, payload: JSONObject, fallback: String): JSONObject {
        val res = pcCall(type, payload)
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { fallback }, { put("out", out); if (res.has("agents")) put("agents", res.get("agents")) })
    }

    private fun pcStartAgent(args: JSONObject): JSONObject {
        val kind = args.optString("kind").ifBlank { args.optString("name") }.trim().ifEmpty { "opencode" }
        val prompt = args.optString("prompt").trim()
        val command = args.optString("command").trim()
        val cwd = args.optString("cwd").trim()
        val desc = "ایجنت: $kind" + (if (prompt.isNotEmpty()) "\nکار: $prompt" else "") +
            (if (cwd.isNotEmpty()) "\nپوشه: $cwd" else "")
        if (!bridge.confirm("اجرای ایجنت روی لپ‌تاپ", desc)) return err("اجرای ایجنت لغو شد.")
        val res = pcCall(
            "start_agent",
            JSONObject().put("kind", kind).put("prompt", prompt)
                .put("command", command).put("cwd", cwd)
        )
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { "ایجنت شروع شد." }, { put("out", out); if (res.has("agent_id")) put("agent_id", res.optString("agent_id")) })
    }

    private fun pcStopAgent(args: JSONObject): JSONObject {
        val id = args.optString("id").ifBlank { args.optString("agent_id") }.trim()
        if (id.isEmpty()) return err("شناسه ایجنت مشخص نیست.")
        val res = pcCall("stop_agent", JSONObject().put("id", id))
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { "ایجنت متوقف شد." }, { put("out", out) })
    }

    private fun pcAgentLog(args: JSONObject): JSONObject {
        val id = args.optString("id").ifBlank { args.optString("agent_id") }.trim()
        if (id.isEmpty()) return err("شناسه ایجنت مشخص نیست.")
        val res = pcCall("agent_log", JSONObject().put("id", id))
        if (!res.optBoolean("ok", true) || res.has("error")) return res
        val out = res.optString("out")
        return ok(out.ifBlank { "لاگی وجود ندارد." }, { put("out", out) })
    }
}

/** Turns any tool result into a human-friendly Persian reply (used for offline/direct commands). */
object ToolDescriber {
    fun describe(name: String, result: JSONObject): String {
        if (!result.optBoolean("ok", true)) {
            return "❌ " + result.optString("error").ifBlank { result.optString("out", "انجام نشد.") }
        }
        val message = result.optString("message")
        if (message.isNotBlank()) {
            return if (name == "pc_run" || name == "pc_open_app" || name == "pc_open_terminal" ||
                name.startsWith("pc_") && result.optString("out").isNotBlank()
            ) {
                val out = result.optString("out")
                if (out.isNotBlank() && !message.contains(out)) "$message\n\n$out" else message
            } else message
        }
        val out = result.optString("out")
        return out.ifBlank { "✅ انجام شد." }
    }
}
