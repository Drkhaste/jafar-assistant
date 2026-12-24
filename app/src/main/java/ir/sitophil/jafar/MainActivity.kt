package ir.sitophil.jafar

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.*
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var log: LinearLayout
    private lateinit var input: EditText
    private var tts: TextToSpeech? = null
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }

    private val history = mutableListOf<Pair<String, String>>()
    private lateinit var scroll: ScrollView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun shape(color: Long) = GradientDrawable().apply { setColor(color.toInt()); cornerRadius = dp(20).toFloat() }

    private fun chip(label: String, color: Long, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        background = shape(color); setPadding(dp(16), dp(11), dp(16), dp(11))
        setOnClickListener { action() }
    }

    private fun bubble(content: CharSequence, mine: Boolean) {
        val v = TextView(this).apply {
            text = content; textSize = 16f; setTextColor(Color.WHITE); setTextIsSelectable(true)
            setLineSpacing(0f, 1.2f); textDirection = View.TEXT_DIRECTION_FIRST_STRONG_RTL
            background = shape(if (mine) 0xFF4F46E5 else 0xFF1E2433)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.84).toInt()
        }
        log.addView(v, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (mine) Gravity.START else Gravity.END
            topMargin = dp(8)
        })
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.decorView.setBackgroundColor(0xFF0F1220.toInt())
        tts = TextToSpeech(this) { if (it == TextToSpeech.SUCCESS) tts?.language = Locale("fa", "IR") }
        log = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(log) }
        input = EditText(this).apply {
            hint = "پیامت را بنویس…"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            background = shape(0xFF1E2433); setPadding(dp(16), dp(12), dp(16), dp(12)); maxLines = 4
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true; setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply { text = "✨ جعفر"; textSize = 22f; setTextColor(Color.WHITE) },
            LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(chip("گفتگوی تازه", 0xFF2A3045) { history.clear(); log.removeAllViews(); tts?.stop() })
        top.addView(chip("⚙", 0xFF2A3045) { settings() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        root.addView(top)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(8) })
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(chip("🎤", 0xFF0D9488) { tts?.stop(); listen() })
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8); marginEnd = dp(8) })
        bar.addView(chip("ارسال", 0xFF4F46E5) { send(input.text.toString()) })
        root.addView(bar)
        setContentView(root)
        bubble("سلام! چطور کمکت کنم؟", false)
    }

    private fun settings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        fun field(k: String, label: String, def: String) = EditText(this).apply {
            hint = label; setText(prefs.getString(k, def)); box.addView(this)
        }
        val key = field("key", "کلید Gemini API", "")
        key.inputType = 0x81 // مخفی
        val model = field("model", "مدل", "gemini-3.5-flash-lite")
        val base = field("base", "آدرس API یا Worker", "https://generativelanguage.googleapis.com")
        val pcUrl = field("pcUrl", "آدرس رله‌ی لپ‌تاپ (https)", "")
        val pcToken = field("pcToken", "توکن رله", "")
        pcToken.inputType = 0x81
        AlertDialog.Builder(this).setTitle("تنظیمات").setView(box).setPositiveButton("ذخیره") { _, _ ->
            prefs.edit().putString("key", key.text.toString().trim())
                .putString("model", model.text.toString().trim())
                .putString("base", base.text.toString().trim())
                .putString("pcUrl", pcUrl.text.toString().trim())
                .putString("pcToken", pcToken.text.toString().trim()).apply()
        }.show()
    }

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
        try { startActivityForResult(i, 1) } catch (e: Exception) { say("سرویس تشخیص گفتار روی گوشی پیدا نشد.") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request == 1 && result == RESULT_OK)
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { send(it) }
    }

    private fun say(t: String) {
        val shown = Markdown.render(t)
        bubble(shown, false)
        history.add("model" to t)
        tts?.speak(shown.toString().take(3500), TextToSpeech.QUEUE_FLUSH, null, "r")
    }

    private fun send(text: String) {
        if (text.isBlank()) return
        input.setText("")
        bubble(text, true)
        history.add("user" to text)
        while (history.size > 12 || history.first().first != "user") history.removeAt(0)
        if (text.trim() == "/shot") return pc("shot", "")
        if (text.startsWith("/cmd ")) return confirm(text.removePrefix("/cmd "))
        Local.parse(text)?.let { return run(it) }
        val key = prefs.getString("key", "")!!
        if (key.isEmpty()) return say("اول کلید API را در تنظیمات بگذار.")
        val base = prefs.getString("base", "https://generativelanguage.googleapis.com")!!
        if (!base.startsWith("https://")) return say("آدرس باید با https شروع شود.")
        val model = prefs.getString("model", "gemini-3.5-flash-lite")!!
        val snapshot = history.toList()
        thread {
            val r = try { Gemini.ask(base, key, model, snapshot) } catch (e: Exception) { Reply("خطا در اتصال: ${e.message}") }
            runOnUiThread { if (!isDestroyed) run(r) }
        }
    }

    private fun run(r: Reply) {
        try {
            when (r.tool) {
                null -> say(r.text)
                "set_alarm" -> {
                    val h = r.args.getInt("hour")
                    val m = r.args.getInt("minute")
                    startActivity(Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m))
                    say("آلارم ساعت %d:%02d".format(h, m))
                }
                "send_sms" -> {
                    // فقط پیش‌نویس؛ دکمه‌ی ارسال را خود کاربر می‌زند
                    startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(r.args.getString("number"))))
                        .putExtra("sms_body", r.args.getString("message")))
                    say("پیام آماده‌ی ارسال است.")
                }
                "dial" -> {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(r.args.optString("number")))))
                    say("شماره‌گیر باز شد.")
                }
                "pc_run" -> confirm(r.args.getString("command"))
                "pc_screenshot" -> pc("shot", "")
                "open_app" -> open(r.args.getString("name"))
                else -> say("این کار را هنوز بلد نیستم.")
            }
        } catch (e: Exception) { say("نشد: ${e.message}") }
    }

    private fun confirm(cmd: String) {
        AlertDialog.Builder(this).setTitle("روی لپ‌تاپ اجرا شود؟").setMessage(cmd)
            .setPositiveButton("اجرا") { _, _ -> pc("run", cmd) }
            .setNegativeButton("لغو", null).show()
    }

    private fun pc(type: String, cmd: String) {
        val url = prefs.getString("pcUrl", "")!!
        val token = prefs.getString("pcToken", "")!!
        if (!url.startsWith("https://") || token.isEmpty()) return say("اول آدرس و توکن رله را در تنظیمات بگذار.")
        bubble("⏳ در حال ارسال به لپ‌تاپ…", false)
        thread {
            val r = try { Pc.call(url, token, type, cmd) } catch (e: Exception) { JSONObject().put("out", "خطا: ${e.message}") }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val img = r.optString("image")
                if (img.isEmpty()) bubble(r.optString("out"), false) else {
                    val bytes = Base64.decode(img, Base64.DEFAULT)
                    log.addView(ImageView(this).apply {
                        adjustViewBounds = true
                        setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun open(name: String) {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val app = packageManager.queryIntentActivities(main, 0)
            .firstOrNull { it.loadLabel(packageManager).toString().contains(name.trim(), ignoreCase = true) }
            ?: return say("برنامه‌ی «$name» پیدا نشد.")
        startActivity(packageManager.getLaunchIntentForPackage(app.activityInfo.packageName))
        say("باز شد.")
    }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }
}
