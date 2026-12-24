package ir.sitophil.jafar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity(), ToolBridge, ChatEngine.Listener {

    private lateinit var cfg: Prefs
    private lateinit var engine: ChatEngine
    private lateinit var executor: java.util.concurrent.ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var log: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var micButton: TextView
    private lateinit var headerStatus: TextView
    private var typingBubble: TextView? = null

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    @Volatile
    private var ttsSpeaking = false

    @Volatile
    private var busy = false
    @Volatile
    private var listening = false
    private var voskSession: VoskCommandSession? = null
    private var pendingAutoListen = false

    private var permLatch: CountDownLatch? = null
    private var permResults: ConcurrentHashMap<String, Boolean>? = null

    private val wakeRunnable = Runnable { ensureWake() }

    // Palette
    private val bg = 0xFFE7EEF5.toInt()
    private val card = 0xFFF8FAFD.toInt()
    private val primary = 0xFF5135C9.toInt()
    private val deep = 0xFF3921A8.toInt()
    private val light = 0xFF7160E8.toInt()
    private val cyan = 0xFF19C5E8.toInt()
    private val textPrimary = 0xFF17213D.toInt()
    private val secondary = 0xFF8994AA.toInt()
    private val border = 0xFFE5EAF2.toInt()
    private val danger = 0xFFE5484D.toInt()

    private val vazirRegular: Typeface by lazy { resources.getFont(R.font.vazirmatn_regular) }
    private val vazirMedium: Typeface by lazy { resources.getFont(R.font.vazirmatn_medium) }
    private val vazirSemi: Typeface by lazy { resources.getFont(R.font.vazirmatn_semibold) }
    private val vazirBold: Typeface by lazy { resources.getFont(R.font.vazirmatn_bold) }

    // ---- lifecycle --------------------------------------------------------------------------

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.decorView.setBackgroundColor(bg)
        cfg = Prefs(this)
        engine = ChatEngine(this, cfg, ToolExecutor(this, cfg, this), this)
        executor = Executors.newSingleThreadExecutor()
        initTts()
        buildUi()
        showWelcome()
        handleLaunchIntent(intent)
        mainHandler.postDelayed({ ensureWake() }, 900)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent == null) return
        val wake = intent.getBooleanExtra(EXTRA_WAKE, false)
        val assist = intent.action == Intent.ACTION_ASSIST || intent.action == Intent.ACTION_VOICE_COMMAND
        if (wake || assist) {
            intent.removeExtra(EXTRA_WAKE)
            mainHandler.postDelayed({
                if (!busy) startListening()
            }, 350)
        }
    }

    override fun onResume() {
        super.onResume()
        updateHeaderStatus()
        mainHandler.postDelayed({ ensureWake() }, 600)
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onStop() {
        if (listening) stopVoskListening()
        ensureWake()
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            voskSession?.stop(false)
        } catch (_: Exception) {
        }
        stopSpeakingInternal()
        tts?.shutdown()
        tts = null
        executor.shutdownNow()
        super.onDestroy()
    }

    // ---- UI helpers -------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun typeface(weight: Int): Typeface = when (weight) {
        500 -> vazirMedium
        600 -> vazirSemi
        700 -> vazirBold
        else -> vazirRegular
    }

    private fun pill(
        label: String,
        bgRes: Int,
        color: Int,
        weight: Int = 600,
        action: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        setTextColor(color)
        typeface = typeface(weight)
        gravity = Gravity.CENTER
        background = getDrawable(bgRes, theme)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        elevation = dp(2).toFloat()
        setOnClickListener { action() }
    }

    private fun circleButton(label: String, sizeDp: Int, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 17f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = getDrawable(R.drawable.bg_circle_translucent, theme)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        setOnClickListener { action() }
    }

    private fun fadeInUp(view: View, delay: Long = 0L) {
        view.alpha = 0f
        view.translationY = dp(10).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delay)
            .setDuration(320)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun toPersianDigits(s: String): String = buildString {
        for (c in s) append(if (c in '0'..'9') '۰' + (c - '0') else c)
    }

    // ---- UI construction --------------------------------------------------------------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
            setBackgroundColor(bg)
            setPadding(dp(16), dp(8), dp(16), dp(10))
        }

        // ================= Dashboard gradient card =================
        val dashboard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_dashboard, theme)
            elevation = dp(6).toFloat()
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(TextView(this).apply {
            text = "سلام 👋"
            textSize = 12.5f
            setTextColor(0xD9FFFFFF.toInt())
            typeface = vazirMedium
        })
        titleBox.addView(TextView(this).apply {
            text = "من ${cfg.assistantName} هستم"
            textSize = 21f
            setTextColor(Color.WHITE)
            typeface = vazirBold
            setPadding(0, dp(1), 0, dp(2))
        })
        headerStatus = TextView(this).apply {
            text = "آماده"
            textSize = 11.5f
            setTextColor(0xD9FFFFFF.toInt())
            typeface = vazirRegular
            maxLines = 1
        }
        titleBox.addView(headerStatus)
        topRow.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(circleButton("؟") { showGuide() })
        topRow.addView(circleButton("⚙") {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        dashboard.addView(topRow)

        // Weekly calendar strip: white circular selectors, purple ring for today
        addWeekStrip(dashboard)

        // Quick action pills inside dashboard
        val dashActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        dashActions.addView(
            pill("🎤 شروع گفتگو", R.drawable.bg_pill_cyan, textPrimary, 700) { startListening() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        dashActions.addView(
            pill("گفتگوی تازه", R.drawable.bg_pill_translucent, Color.WHITE, 600) { newChat() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        )
        dashboard.addView(dashActions)

        root.addView(dashboard)
        fadeInUp(dashboard)

        // ================= Quick task cards (purple surfaces) =================
        val sectionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14); bottomMargin = dp(8) }
        }
        sectionRow.addView(TextView(this).apply {
            text = "دسترسی سریع"
            textSize = 14.5f
            setTextColor(textPrimary)
            typeface = vazirSemi
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sectionRow.addView(TextView(this).apply {
            text = "برای اجرا لمس کن"
            textSize = 11f
            setTextColor(secondary)
            typeface = vazirRegular
        })
        root.addView(sectionRow)

        val taskScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val taskRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tasks = listOf(
            Quad("⏰", "آلارم صبح", "۷:۳۰ بیدارم کن", "آلارم ۷ و نیم صبح بذار"),
            Quad("💻", "اسکرین‌شات", "از لپ‌تاپ", "اسکرینشات لپتاپ"),
            Quad("🖼", "گالری عکس", "آخرین عکس‌ها", "عکس‌های اخیر"),
            Quad("📂", "مدیریت فایل", "پوشه دانلود", "فایل‌های دانلود"),
            Quad("🕐", "ساعت و تاریخ", "الان چنده؟", "ساعت چنده؟")
        )
        tasks.forEachIndexed { i, t ->
            val cardView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.bg_purple_card, theme)
                elevation = dp(3).toFloat()
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(dp(146), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) marginEnd = dp(10)
                }
                setOnClickListener { sendText(t.prompt) }
            }
            cardView.addView(TextView(this).apply {
                text = t.icon
                textSize = 21f
            })
            cardView.addView(TextView(this).apply {
                text = t.title
                textSize = 13.5f
                setTextColor(Color.WHITE)
                typeface = vazirSemi
                setPadding(0, dp(6), 0, dp(1))
            })
            cardView.addView(TextView(this).apply {
                text = t.subtitle
                textSize = 11f
                setTextColor(0xCFFFFFFF.toInt())
                typeface = vazirRegular
            })
            taskRow.addView(cardView)
            fadeInUp(cardView, delay = 60L * (i + 1))
        }
        taskScroll.addView(taskRow)
        root.addView(taskScroll)

        // ================= Chat log =================
        log = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(2), dp(4), dp(2), dp(10))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(log)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(6); bottomMargin = dp(8) })

        // ================= Composer =================
        val composer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_composer, theme)
            elevation = dp(4).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        micButton = TextView(this).apply {
            text = "🎤"
            textSize = 19f
            setTextColor(textPrimary)
            typeface = vazirBold
            gravity = Gravity.CENTER
            background = getDrawable(R.drawable.bg_circle_cyan, theme)
            elevation = dp(2).toFloat()
            contentDescription = "ضبط صدا"
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { toggleListening() }
        }
        composer.addView(micButton)

        input = EditText(this).apply {
            hint = "پیامت را بنویس یا بگو…"
            textSize = 14.5f
            setTextColor(textPrimary)
            setHintTextColor(secondary)
            typeface = vazirRegular
            background = null
            setPadding(dp(12), dp(10), dp(12), dp(10))
            maxLines = 4
            minHeight = dp(44)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendText(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        composer.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })

        val sendBtn = pill("ارسال", R.drawable.bg_pill_primary, Color.WHITE, 700) {
            sendText(input.text.toString())
        }
        sendBtn.setPadding(dp(16), dp(11), dp(16), dp(11))
        composer.addView(sendBtn)
        root.addView(composer)

        setContentView(root)
        updateMicUi()
    }

    private data class Quad(val icon: String, val title: String, val subtitle: String, val prompt: String)

    private fun addWeekStrip(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        }
        val cal = Calendar.getInstance()
        val offset = cal.get(Calendar.DAY_OF_WEEK) % 7 // Saturday = 0 ... Friday = 6
        val labels = arrayOf("ش", "ی", "د", "س", "چ", "پ", "ج")
        for (i in 0..6) {
            val c = cal.clone() as Calendar
            c.add(Calendar.DAY_OF_YEAR, i - offset)
            val isToday = i == offset
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            cell.addView(TextView(this).apply {
                text = labels[i]
                textSize = 9.5f
                setTextColor(0xCCFFFFFF.toInt())
                typeface = vazirMedium
                gravity = Gravity.CENTER
            })
            cell.addView(TextView(this).apply {
                text = toPersianDigits(c.get(Calendar.DAY_OF_MONTH).toString())
                textSize = 12.5f
                setTextColor(if (isToday) primary else secondary)
                typeface = if (isToday) vazirBold else vazirMedium
                gravity = Gravity.CENTER
                background = getDrawable(
                    if (isToday) R.drawable.bg_circle_active else R.drawable.bg_circle_white,
                    theme
                )
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { topMargin = dp(4) }
            })
            row.addView(cell)
        }
        parent.addView(row)
    }

    private fun makeBubble(content: CharSequence, mine: Boolean): TextView = TextView(this).apply {
        text = content
        textSize = 14.8f
        setTextColor(if (mine) Color.WHITE else textPrimary)
        typeface = if (mine) vazirMedium else vazirRegular
        setTextIsSelectable(true)
        setLineSpacing(0f, 1.28f)
        gravity = Gravity.START
        textDirection = View.TEXT_DIRECTION_RTL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = getDrawable(
            if (mine) R.drawable.bg_bubble_user else R.drawable.bg_bubble_assistant,
            theme
        )
        setPadding(dp(14), dp(11), dp(14), dp(11))
        maxWidth = (resources.displayMetrics.widthPixels * 0.86).toInt()
        elevation = dp(1).toFloat()
    }

    private fun bubble(content: CharSequence, mine: Boolean) {
        val v = makeBubble(content, mine)
        log.addView(v, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (mine) Gravity.START else Gravity.END
            topMargin = dp(8)
        })
        v.alpha = 0f
        v.scaleX = 0.96f
        v.scaleY = 0.96f
        v.translationY = dp(8).toFloat()
        v.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(230)
            .setInterpolator(DecelerateInterpolator())
            .start()
        scrollToBottom()
    }

    private fun scrollToBottom() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setTyping(text: String?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setTyping(text) }
            return
        }
        if (text == null) {
            typingBubble?.let {
                log.removeView(it)
                typingBubble = null
            }
            return
        }
        val existing = typingBubble
        if (existing != null) {
            existing.text = text
        } else {
            val v = makeBubble(text, false).apply {
                setTextIsSelectable(false)
                setTextColor(secondary)
                textSize = 13.5f
                typeface = vazirMedium
            }
            log.addView(v, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
                topMargin = dp(8)
            })
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(200).start()
            typingBubble = v
        }
        scrollToBottom()
    }

    private fun updateHeaderStatus() {
        val provider = when (cfg.provider) {
            "local" -> "مدل لوکال"
            "openai" -> "سرویس OpenAI"
            else -> if (cfg.geminiBase.contains("googleapis.com")) "Gemini" else "Gemini از طریق تونل"
        }
        val voice = if (cfg.offlineStt && cfg.hasVoskModel()) "گفتار آفلاین" else "گفتار آنلاین"
        val wake = if (cfg.wakeEnabled && cfg.hasVoskModel()) " • بیداری فعال 🎧" else ""
        headerStatus.text = "$provider • $voice$wake"
    }

    private fun updateMicUi() {
        if (!::micButton.isInitialized) return
        val (label, bgRes, color) = when {
            listening -> Triple("⏹", R.drawable.bg_circle_danger, Color.WHITE)
            busy -> Triple("…", R.drawable.bg_circle_soft, secondary)
            else -> Triple("🎤", R.drawable.bg_circle_cyan, textPrimary)
        }
        micButton.text = label
        micButton.setTextColor(color)
        micButton.background = getDrawable(bgRes, theme)
    }

    private fun showGuide() {
        val msg = buildString {
            appendLine("۱) آنلاین: در تنظیمات کلید رایگان Google AI Studio را وارد کن (مدل gemini-2.5-flash).")
            appendLine("۲) ایران/تونل: Worker را با اسکریپت pc/worker/setup.sh یا setup.bat دیپلوی کن و آدرس /gemini و توکن را در تنظیمات بگذار.")
            appendLine("۳) آفلاین: مدل گفتار فارسی Vosk را از تنظیمات دانلود کن و برای پاسخ‌های هوشمند آفلاین یک فایل Gemma .task انتخاب کن.")
            appendLine("۴) بیداری: «بیداری با صدا» را روشن کن و مجوز میکروفون، اعلان و «نمایش روی سایر برنامه‌ها» را بده.")
            appendLine("۵) لپ‌تاپ: یکی از اسکریپت‌های pc/run-agent-linux-macos.sh یا pc/run-agent-windows.bat را اجرا کن و آدرس رله/توکن را در تنظیمات وارد کن.")
            appendLine("۶) تلگرام: اختیاری با pc/telegram_bot.py یا اسکریپت‌های run-telegram اجرا می‌شود.")
            appendLine()
            append("راهنمای کامل در فایل‌های README.md و پوشه docs در مخزن گیت‌هاب موجود است.")
        }
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("راهنمای سریع جعفر")
            .setMessage(msg)
            .setPositiveButton("متوجه شدم", null)
            .show()
    }

    // ---- TTS --------------------------------------------------------------------------------

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val fa = Locale("fa", "IR")
                val r = tts?.setLanguage(fa)
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.getDefault())
                }
                tts?.setSpeechRate(cfg.ttsRate.coerceIn(0.5f, 1.8f))
                ttsReady = true
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        ttsSpeaking = true
                    }

                    override fun onDone(utteranceId: String?) {
                        ttsSpeaking = false
                        mainHandler.postDelayed({ ensureWake() }, 700)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        ttsSpeaking = false
                        mainHandler.postDelayed({ ensureWake() }, 700)
                    }
                })
            }
        }
    }

    private fun speak(text: String) {
        if (!cfg.ttsEnabled) {
            mainHandler.postDelayed({ ensureWake() }, 500)
            return
        }
        val t = Markdown.plain(text).take(4000)
        if (t.isBlank() || tts == null) {
            mainHandler.postDelayed({ ensureWake() }, 500)
            return
        }
        tts?.setSpeechRate(cfg.ttsRate.coerceIn(0.5f, 1.8f))
        ttsSpeaking = true
        val res = tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "jafar_${System.nanoTime()}")
        if (res != TextToSpeech.SUCCESS) {
            ttsSpeaking = false
            mainHandler.postDelayed({ ensureWake() }, 500)
        }
    }

    private fun stopSpeakingInternal() {
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        ttsSpeaking = false
    }

    // ---- chat actions -----------------------------------------------------------------------

    private fun newChat() {
        if (listening) stopVoskListening()
        stopSpeakingInternal()
        mainHandler.removeCallbacks(wakeRunnable)
        log.removeAllViews()
        typingBubble = null
        engine.reset()
        busy = false
        updateMicUi()
        showWelcome()
        ensureWake()
    }

    private fun showWelcome() {
        bubble(
            "سلام! من «${cfg.assistantName}» هستم؛ دستیار شخصی تو روی گوشی و لپ‌تاپ. 🎙\n\n" +
                "می‌تونی بنویسی یا با دکمه میکروفون حرف بزنی. مثلاً:\n" +
                "• «آلارم ۷ و نیم صبح بذار»\n" +
                "• «به علی پیامک بده که رسیدم»\n" +
                "• «فایل‌های پوشه دانلود رو لیست کن»\n" +
                "• «از لپ‌تاپم اسکرین‌شات بگیر»\n" +
                "• «درباره غده تیروئید توضیح بده»\n\n" +
                "برای فعال‌سازی کامل، از ⚙️ تنظیمات کلید Gemini رایگان یا مدل لوکال را ست کن.",
            false
        )
        val needsSetup = when (cfg.provider) {
            "local" -> !cfg.hasLocalModel()
            "openai" -> cfg.openaiKey.isBlank()
            else -> cfg.geminiKey.isBlank() && cfg.geminiBase.contains("googleapis.com") && cfg.tunnelToken.isBlank()
        }
        if (needsSetup) {
            bubble("ℹ️ هنوز مدل هوش مصنوعی تنظیم نشده؛ دستورات ساده آفلاین (آلارم، تایمر، صدا، پیامک، فایل‌ها) همین حالا کار می‌کنند.", false)
        }
    }

    private fun sendText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t == "/settings") {
            input.setText("")
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        if (t == "/new") {
            input.setText("")
            newChat()
            return
        }
        if (busy) {
            Toast.makeText(this, "صبر کن، هنوز در حال پردازش درخواست قبلی هستم…", Toast.LENGTH_SHORT).show()
            return
        }
        stopSpeakingInternal()
        stopWakeForInteraction()
        if (listening) stopVoskListening()
        input.setText("")
        hideKeyboard()
        bubble(t, true)
        busy = true
        updateMicUi()
        executor.execute { engine.handle(t) }
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(InputMethodManager::class.java)
            imm.hideSoftInputFromWindow(input.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    // ---- ChatEngine.Listener ----------------------------------------------------------------

    override fun onAssistantMessage(text: String) {
        runOnUiThread {
            setTyping(null)
            bubble(Markdown.render(text), false)
            busy = false
            updateMicUi()
            speak(text)
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            setTyping(null)
            bubble("❌ $message", false)
            busy = false
            updateMicUi()
            if (cfg.ttsEnabled) speak(message)
            else mainHandler.postDelayed({ ensureWake() }, 500)
        }
    }

    override fun onStatus(text: String?) {
        runOnUiThread { setTyping(text) }
    }

    // ---- voice input ------------------------------------------------------------------------

    private fun toggleListening() {
        if (listening) {
            if (voskSession != null) stopVoskListening()
            return
        }
        startListening()
    }

    private fun startListening() {
        if (busy || listening) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingAutoListen = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM)
            return
        }
        stopSpeakingInternal()
        stopWakeForInteraction()
        listening = true
        input.setText("")
        updateMicUi()

        if (cfg.offlineStt && cfg.hasVoskModel()) {
            setTyping("🎧 گوش می‌دهم…")
            val session = VoskCommandSession(
                this, cfg,
                onPartial = { partial ->
                    mainHandler.post {
                        if (listening) {
                            input.setText(partial)
                            input.setSelection(input.text.length)
                        }
                    }
                },
                onFinal = { text -> mainHandler.post { onVoskFinal(text) } }
            )
            voskSession = session
            session.start()
            return
        }

        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, cfg.offlineStt)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "بگو…")
        try {
            startActivityForResult(i, REQ_SPEECH)
        } catch (e: Exception) {
            listening = false
            updateMicUi()
            bubble("سرویس تشخیص گفتار روی گوشی پیدا نشد. مدل آفلاین Vosk را از تنظیمات نصب کن.", false)
            ensureWake(500)
        }
    }

    private fun stopVoskListening() {
        try {
            voskSession?.stop(false)
        } catch (_: Exception) {
        }
        voskSession = null
        if (listening) {
            listening = false
            setTyping(null)
            updateMicUi()
            ensureWake(500)
        }
    }

    private fun onVoskFinal(text: String?) {
        voskSession = null
        listening = false
        setTyping(null)
        updateMicUi()
        if (text.isNullOrBlank()) {
            Toast.makeText(this, "صدایی نشنیدم؛ دوباره امتحان کن.", Toast.LENGTH_SHORT).show()
            ensureWake(500)
        } else {
            input.setText(text)
            sendText(text)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SPEECH) {
            listening = false
            updateMicUi()
            val text = if (resultCode == RESULT_OK) {
                data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            } else {
                null
            }
            if (text.isNullOrBlank()) {
                ensureWake(500)
            } else {
                input.setText(text)
                sendText(text)
            }
        }
    }

    // ---- ToolBridge (called from worker threads) --------------------------------------------

    override fun confirm(title: String, message: String): Boolean {
        if (isFinishing || isDestroyed) return false
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)
        runOnUiThread {
            try {
                AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle(title)
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton("تأیید") { _, _ ->
                        result.set(true)
                        latch.countDown()
                    }
                    .setNegativeButton("لغو") { _, _ -> latch.countDown() }
                    .show()
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        return try {
            latch.await(180, TimeUnit.SECONDS)
            result.get()
        } catch (_: InterruptedException) {
            false
        }
    }

    override fun hasPermission(permission: String): Boolean =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun requestRuntimePermissions(permissions: Array<String>): Boolean {
        val missing = permissions.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return true
        if (isFinishing || isDestroyed) return false
        val latch = CountDownLatch(1)
        val results = ConcurrentHashMap<String, Boolean>()
        permLatch = latch
        permResults = results
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                latch.countDown()
            } else {
                requestPermissions(missing.toTypedArray(), REQ_PERMS)
            }
        }
        try {
            latch.await(180, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            return false
        } finally {
            permLatch = null
            permResults = null
        }
        return permissions.all {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED || results[it] == true
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_PERMS -> {
                val results = permResults
                permissions.forEachIndexed { i, p ->
                    if (i < grantResults.size) {
                        results?.put(p, grantResults[i] == PackageManager.PERMISSION_GRANTED)
                    }
                }
                permLatch?.countDown()
            }
            REQ_AUDIO_PERM -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted && pendingAutoListen) {
                    pendingAutoListen = false
                    mainHandler.postDelayed({ startListening() }, 150)
                } else if (!granted) {
                    pendingAutoListen = false
                    Toast.makeText(this, "برای استفاده از میکروفون اجازه دسترسی لازم است.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun requestAllFilesAccess() {
        runOnUiThread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val uri = Uri.parse("package:$packageName")
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri)
                    )
                } else {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (_: Exception) {
                    Toast.makeText(this, "صفحه دسترسی فایل باز نشد.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun showImage(bytes: ByteArray) {
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
        runOnUiThread {
            if (bmp == null) {
                bubble("❌ تصویر دریافتی قابل نمایش نبود.", false)
                return@runOnUiThread
            }
            val iv = ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = getDrawable(R.drawable.bg_card, theme)
                elevation = dp(2).toFloat()
                setPadding(dp(6), dp(6), dp(6), dp(6))
                maxWidth = (resources.displayMetrics.widthPixels * 0.88).toInt()
                maxHeight = dp(520)
            }
            log.addView(iv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
                topMargin = dp(8)
            })
            iv.alpha = 0f
            iv.animate().alpha(1f).setDuration(260).start()
            scrollToBottom()
        }
    }

    // ---- wake word service ------------------------------------------------------------------

    private fun ensureWake(delayMs: Long = 0) {
        if (delayMs > 0) {
            mainHandler.removeCallbacks(wakeRunnable)
            mainHandler.postDelayed(wakeRunnable, delayMs)
            return
        }
        val shouldRun = cfg.wakeEnabled &&
            cfg.hasVoskModel() &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !busy && !listening && !ttsSpeaking
        if (shouldRun) {
            if (!WakeService.active) {
                try {
                    WakeService.start(this)
                } catch (_: Exception) {
                }
            }
        } else {
            if (WakeService.active) WakeService.stop(this)
        }
    }

    private fun stopWakeForInteraction() {
        mainHandler.removeCallbacks(wakeRunnable)
        if (WakeService.active) WakeService.stop(this)
    }

    companion object {
        const val EXTRA_WAKE = "jafar_wake"
        private const val REQ_SPEECH = 1001
        private const val REQ_PERMS = 1002
        private const val REQ_AUDIO_PERM = 1003
    }
}
