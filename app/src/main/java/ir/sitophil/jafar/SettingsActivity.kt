package ir.sitophil.jafar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.animation.DecelerateInterpolator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

class SettingsActivity : Activity() {

    private lateinit var cfg: Prefs
    private var built = false

    private lateinit var providerGroup: RadioGroup
    private lateinit var geminiKey: EditText
    private lateinit var geminiModel: EditText
    private lateinit var geminiBase: EditText
    private lateinit var tunnelToken: EditText
    private lateinit var openaiBase: EditText
    private lateinit var openaiKey: EditText
    private lateinit var openaiModel: EditText
    private lateinit var customPrompt: EditText
    private lateinit var localMaxTokens: EditText
    private lateinit var wakeName: EditText
    private lateinit var pcUrl: EditText
    private lateinit var pcToken: EditText

    private lateinit var localStatus: TextView
    private lateinit var voskStatus: TextView
    private lateinit var voskProgressText: TextView
    private lateinit var voskBar: ProgressBar
    private lateinit var permContainer: LinearLayout
    private lateinit var offlineSttCheck: CheckBox
    private lateinit var wakeCheck: CheckBox
    private lateinit var ttsCheck: CheckBox
    private lateinit var rateLabel: TextView
    private lateinit var summaryStatus: TextView

    private var downloadingVosk = false
    private var copyingModel = false
    private var pendingWakeEnable = false
    private var testTts: TextToSpeech? = null

    // Palette
    private val bg = 0xFFE7EEF5.toInt()
    private val surface = 0xFFF8FAFD.toInt()
    private val surface2 = 0xFFFFFFFF.toInt()
    private val accent = 0xFF5135C9.toInt()
    private val teal = 0xFF19C5E8.toInt()
    private val deep = 0xFF3921A8.toInt()
    private val textColor = 0xFF17213D.toInt()
    private val muted = 0xFF8994AA.toInt()
    private val border = 0xFFE5EAF2.toInt()
    private val danger = 0xFFE5484D.toInt()
    private val okColor = 0xFF16A34A.toInt()

    private val vazirRegular: Typeface by lazy { resources.getFont(R.font.vazirmatn_regular) }
    private val vazirMedium: Typeface by lazy { resources.getFont(R.font.vazirmatn_medium) }
    private val vazirSemi: Typeface by lazy { resources.getFont(R.font.vazirmatn_semibold) }
    private val vazirBold: Typeface by lazy { resources.getFont(R.font.vazirmatn_bold) }

    private fun typeface(weight: Int): Typeface = when (weight) {
        500 -> vazirMedium
        600 -> vazirSemi
        700 -> vazirBold
        else -> vazirRegular
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        cfg = Prefs(this)
        window.decorView.setBackgroundColor(bg)
        buildUi()
        built = true
        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        if (built) refreshAll()
    }

    override fun onPause() {
        if (built) saveFields()
        super.onPause()
    }

    override fun onDestroy() {
        try {
            testTts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ---- helpers ----------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(label: String, color: Int, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        typeface = vazirSemi
        gravity = Gravity.CENTER
        if (color == accent) {
            setTextColor(Color.WHITE)
            background = getDrawable(R.drawable.bg_pill_primary, theme)
        } else {
            setTextColor(textColor)
            background = getDrawable(R.drawable.bg_pill_white, theme)
        }
        elevation = dp(2).toFloat()
        setPadding(dp(14), dp(9), dp(14), dp(9))
        setOnClickListener { action() }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = getDrawable(R.drawable.bg_card, theme)
        elevation = dp(2).toFloat()
        setPadding(dp(16), dp(16), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
        alpha = 0f
        translationY = dp(10).toFloat()
        post {
            animate().alpha(1f).translationY(0f)
                .setDuration(320).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun title(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(textColor)
        typeface = vazirBold
        setPadding(0, 0, 0, dp(8))
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(muted)
        typeface = vazirMedium
        setPadding(0, dp(8), 0, dp(4))
    }

    private fun help(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(muted)
        typeface = vazirRegular
        setLineSpacing(0f, 1.3f)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun field(
        hint: String,
        value: String,
        password: Boolean = false,
        multiline: Boolean = false,
        numeric: Boolean = false
    ): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = 14f
        setTextColor(textColor)
        setHintTextColor(muted)
        typeface = vazirRegular
        background = getDrawable(R.drawable.bg_input, theme)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        inputType = when {
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            numeric -> InputType.TYPE_CLASS_NUMBER
            else -> InputType.TYPE_CLASS_TEXT
        }
        if (multiline) {
            maxLines = 4
            minLines = 2
        } else {
            maxLines = 1
        }
        layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun button(text: String, color: Int, action: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 13.5f
        typeface = vazirSemi
        gravity = Gravity.CENTER
        if (color == accent) {
            setTextColor(Color.WHITE)
            background = getDrawable(R.drawable.bg_pill_primary, theme)
        } else if (color == teal) {
            setTextColor(textColor)
            background = getDrawable(R.drawable.bg_pill_cyan, theme)
        } else {
            setTextColor(textColor)
            background = getDrawable(R.drawable.bg_pill_white, theme)
        }
        elevation = dp(2).toFloat()
        setPadding(dp(14), dp(11), dp(14), dp(11))
        setOnClickListener { action() }
    }

    private fun addField(container: LinearLayout, labelText: String, edit: EditText) {
        container.addView(label(labelText))
        container.addView(edit, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    // ---- UI ---------------------------------------------------------------------------------

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
            setPadding(dp(16), dp(10), dp(16), dp(28))
        }
        scroll.addView(root)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        header.addView(TextView(this).apply {
            text = "تنظیمات جعفر"
            textSize = 22f
            setTextColor(textColor)
            typeface = vazirBold
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(chip("ذخیره", accent) { saveFields(); Toast.makeText(this@SettingsActivity, "ذخیره شد", Toast.LENGTH_SHORT).show() })
        header.addView(chip("بستن", surface2) { saveFields(); finish() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
        root.addView(header)

        // Purple summary card
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_dashboard, theme)
            elevation = dp(4).toFloat()
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
            alpha = 0f
            translationY = dp(10).toFloat()
            post {
                animate().alpha(1f).translationY(0f)
                    .setDuration(320).setInterpolator(DecelerateInterpolator()).start()
            }
        }
        summary.addView(TextView(this).apply {
            text = "✨ مرکز کنترل دستیار"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = vazirBold
        })
        summaryStatus = TextView(this).apply {
            text = ""
            textSize = 12.5f
            setTextColor(0xD9FFFFFF.toInt())
            typeface = vazirRegular
            setLineSpacing(0f, 1.35f)
            setPadding(0, dp(6), 0, 0)
        }
        summary.addView(summaryStatus)
        root.addView(summary)

        // ---- Section: AI provider -----------------------------------------------------------
        val aiCard = card()
        aiCard.addView(title("🧠 هوش مصنوعی"))
        aiCard.addView(help("مسیر آنلاین (Gemini رایگان یا هر API سازگار) یا مدل لوکال روی گوشی را انتخاب کن."))

        providerGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(6), 0, dp(4))
        }
        val rbTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accent, muted)
        )
        fun radio(id: Int, label: String): RadioButton = RadioButton(this).apply {
            this.id = id
            text = label
            textSize = 14f
            setTextColor(textColor)
            typeface = vazirMedium
            buttonTintList = rbTint
            setPadding(0, dp(2), 0, dp(2))
        }
        providerGroup.addView(radio(ID_PROVIDER_GEMINI, "Gemini آنلاین (Google AI Studio)"))
        providerGroup.addView(radio(ID_PROVIDER_OPENAI, "API سازگار با OpenAI (OpenRouter، Ollama، ...)"))
        providerGroup.addView(radio(ID_PROVIDER_LOCAL, "مدل لوکال روی گوشی (آفلاین، Gemma .task)"))
        when (cfg.provider) {
            "openai" -> providerGroup.check(ID_PROVIDER_OPENAI)
            "local" -> providerGroup.check(ID_PROVIDER_LOCAL)
            else -> providerGroup.check(ID_PROVIDER_GEMINI)
        }
        aiCard.addView(providerGroup)

        geminiKey = field("کلید Gemini API (از aistudio.google.com)", cfg.geminiKey, password = true)
        addField(aiCard, "کلید Gemini", geminiKey)
        geminiModel = field("gemini-2.5-flash", cfg.geminiModel)
        addField(aiCard, "مدل Gemini", geminiModel)
        geminiBase = field("https://generativelanguage.googleapis.com", cfg.geminiBase)
        addField(aiCard, "آدرس پایه Gemini یا تونل Worker", geminiBase)
        aiCard.addView(help("برای عبور از تحریم/فیلترینگ، آدرس Worker را با انتهای /gemini وارد کن؛ مثلاً https://jafar-relay.xxx.workers.dev/gemini"))
        tunnelToken = field("توکن تونل (X-Jafar-Token)", cfg.tunnelToken, password = true)
        addField(aiCard, "توکن تونل Worker (اختیاری)", tunnelToken)

        openaiBase = field("https://api.openai.com/v1", cfg.openaiBase)
        addField(aiCard, "آدرس پایه OpenAI-compatible", openaiBase)
        openaiKey = field("کلید API", cfg.openaiKey, password = true)
        addField(aiCard, "کلید OpenAI-compatible", openaiKey)
        openaiModel = field("gpt-4o-mini", cfg.openaiModel)
        addField(aiCard, "مدل OpenAI-compatible", openaiModel)
        customPrompt = field("دستور سیستمی سفارشی (اختیاری)", cfg.customSystemPrompt, multiline = true)
        addField(aiCard, "دستور سیستمی اضافه", customPrompt)

        localMaxTokens = field("2048", cfg.localMaxTokens.toString(), numeric = true)
        addField(aiCard, "حداکثر توکن مدل لوکال (۲۵۶ تا ۸۱۹۲)", localMaxTokens)

        val testBtn = button("🔌 تست اتصال مدل", surface2) { testModel() }
        aiCard.addView(testBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        root.addView(aiCard)

        // ---- Section: Local model -----------------------------------------------------------
        val localCard = card()
        localCard.addView(title("📦 مدل لوکال روی گوشی (آفلاین)"))
        localStatus = help("")
        localCard.addView(localStatus)
        val localRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        localRow.addView(button("انتخاب فایل مدل .task", accent) { pickModelFile() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        localRow.addView(button("حذف مدل", surface2) { deleteLocalModel() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        localCard.addView(localRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        localCard.addView(help("فایل مدل MediaPipe GenAI با پسوند .task (مثلاً Gemma 3 1B IT از HuggingFace یا Kaggle) را انتخاب کن. مدل در حافظه داخلی برنامه کپی می‌شود و کاملاً بدون اینترنت اجرا می‌شود."))
        root.addView(localCard)

        // ---- Section: Speech & wake ---------------------------------------------------------
        val voiceCard = card()
        voiceCard.addView(title("🎙 گفتار آفلاین و بیداری صوتی"))
        voskStatus = help("")
        voiceCard.addView(voskStatus)
        voskBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(accent)
        }
        voiceCard.addView(voskBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        voskProgressText = help("")
        voskProgressText.visibility = View.GONE
        voiceCard.addView(voskProgressText)
        val voskRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        voskRow.addView(button("⬇ دانلود مدل فارسی Vosk (~۶۰MB)", teal) { downloadVosk() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        voskRow.addView(button("حذف مدل صوتی", surface2) { deleteVoskModel() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        voiceCard.addView(voskRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        voiceCard.addView(help("مدل کوچک فارسی Vosk برای تشخیص گفتار و عبارت بیداری بدون اینترنت استفاده می‌شود."))

        offlineSttCheck = CheckBox(this).apply {
            text = "تشخیص گفتار آفلاین با Vosk (وقتی مدل نصب است)"
            textSize = 13.5f
            setTextColor(textColor)
            typeface = vazirMedium
            buttonTintList = rbTint
            isChecked = cfg.offlineStt
            setOnClickListener { cfg.offlineStt = isChecked }
        }
        voiceCard.addView(offlineSttCheck, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        wakeName = field("جعفر", cfg.wakeName)
        addField(voiceCard, "نام دستیار / کلمه بیداری (مثلاً جعفر ← «هی جعفر»)", wakeName)

        wakeCheck = CheckBox(this).apply {
            text = "بیداری با صدا در پس‌زمینه (گفتن «هی ${cfg.wakeName}»)"
            textSize = 13.5f
            setTextColor(textColor)
            typeface = vazirMedium
            buttonTintList = rbTint
            isChecked = cfg.wakeEnabled
            setOnClickListener { onWakeToggle() }
        }
        voiceCard.addView(wakeCheck, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        voiceCard.addView(help("برای باز شدن خودکار برنامه در پس‌زمینه، اجازه «نمایش روی سایر برنامه‌ها» هم لازم است. در برخی گوشی‌ها باید اجرای پس‌زمینه/autostart را هم فعال کنی."))

        ttsCheck = CheckBox(this).apply {
            text = "خواندن پاسخ‌ها با صدای بلند (TTS)"
            textSize = 13.5f
            setTextColor(textColor)
            typeface = vazirMedium
            buttonTintList = rbTint
            isChecked = cfg.ttsEnabled
            setOnClickListener { cfg.ttsEnabled = isChecked }
        }
        voiceCard.addView(ttsCheck, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        rateLabel = label("سرعت صدا: %.1fx".format(Locale.US, cfg.ttsRate))
        voiceCard.addView(rateLabel)
        val rateBar = SeekBar(this).apply {
            max = 130
            progress = ((cfg.ttsRate * 100) - 50).toInt().coerceIn(0, 130)
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val rate = (progress + 50) / 100f
                    cfg.ttsRate = rate
                    rateLabel.text = "سرعت صدا: %.1fx".format(Locale.US, rate)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        voiceCard.addView(rateBar)
        voiceCard.addView(button("🔊 تست صدا", surface2) { testVoice() },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        root.addView(voiceCard)

        // ---- Section: PC --------------------------------------------------------------------
        val pcCard = card()
        pcCard.addView(title("💻 اتصال لپ‌تاپ (PC Agent)"))
        pcUrl = field("https://jafar-relay.xxx.workers.dev", cfg.pcUrl)
        addField(pcCard, "آدرس رله Worker", pcUrl)
        pcToken = field("توکن رله", cfg.pcToken, password = true)
        addField(pcCard, "توکن رله (همان TOKEN ورکر)", pcToken)
        pcCard.addView(help("روی لپ‌تاپ pc/agent.py را اجرا کن و در ورکر Cloudflare مقدار TOKEN را ست کن. با این اتصال می‌توانی دستور ترمینال اجرا کنی، اسکرین‌شات بگیری و ایجنت‌ها (OpenCode/Hermes/…) را مدیریت کنی."))
        val pcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pcRow.addView(button("🔌 تست اتصال لپ‌تاپ", surface2) { testPc() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pcRow.addView(button("کپی راهنما", surface2) {
            copyToClipboard("راهنمای کامل در README مخزن GitHub پروژه موجود است: pc/agent.py ، pc/worker/worker.js ، pc/telegram_bot.py")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        pcCard.addView(pcRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        root.addView(pcCard)

        // ---- Section: Permissions -----------------------------------------------------------
        val permCard = card()
        permCard.addView(title("🔐 مجوزها و دسترسی‌ها"))
        permCard.addView(help("برای هر قابلیت روی ردیف آن بزن تا مجوزش را بدهی یا صفحه تنظیمات باز شود."))
        permContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        permCard.addView(permContainer)
        root.addView(permCard)

        // ---- Section: Help & docs ------------------------------------------------------------
        val docsCard = card()
        docsCard.addView(title("📚 راهنما و آموزش‌ها"))
        docsCard.addView(help("راهنمای گام‌به‌گام نصب، دانلود مدل‌ها، اجرای ایجنت روی لینوکس/مک/ویندوز و دیپلوی Cloudflare."))
        fun addDocButton(label: String, action: () -> Unit) {
            val b = button(label, surface2, action)
            b.textSize = 13.5f
            docsCard.addView(b, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        addDocButton("📘 نصب و دانلود مدل‌ها") {
            showGuideDialog(
                "نصب و دانلود مدل‌ها",
                "۱) APK را نصب کن و از ⚙ تنظیمات شروع کن.\n" +
                    "۲) آنلاین: کلید رایگان Gemini را از aistudio.google.com/apikey بگیر و در بخش هوش مصنوعی وارد کن.\n" +
                    "۳) گفتار آفلاین: در همین صفحه دکمه «دانلود مدل فارسی Vosk» را بزن (حدود ۶۰MB).\n" +
                    "۴) مدل زبانی آفلاین: یک فایل .task سازگار با MediaPipe (مثل Gemma 3 1B IT int4) از HuggingFace یا Kaggle تهیه کن و با دکمه «انتخاب فایل مدل .task» اضافه کن.\n" +
                    "۵) برای تست، دکمه «تست اتصال مدل» را بزن.\n\n" +
                    "جزئیات بیشتر در docs/MODELS_FA.md و docs/INSTALL_FA.md در گیت‌هاب."
            )
        }
        addDocButton("💻 اجرای PC Agent و ربات تلگرام (لینوکس / مک / ویندوز)") {
            showGuideDialog(
                "اجرای PC Agent و تلگرام",
                "لینوکس / مک:\n./pc/run-agent-linux-macos.sh\n\nویندوز:\npc\\run-agent-windows.bat\n\n" +
                    "ابتدا مقادیر JAFAR_URL و JAFAR_TOKEN را در فایل pc/.env یا محیط سیستم بگذار. اسکریپت‌ها خودشان venv می‌سازند و وابستگی‌ها را نصب می‌کنند.\n\n" +
                    "برای تلگرام از run-telegram-linux-macos.sh یا run-telegram-windows.bat استفاده کن.\n\n" +
                    "جزئیات: docs/PC_AGENT_FA.md"
            )
        }
        addDocButton("☁️ دیپلوی آسان Cloudflare Worker") {
            showGuideDialog(
                "دیپلوی آسان Cloudflare Worker",
                "لینوکس / مک:\ncd pc/worker && ./setup.sh\n\nویندوز:\ncd pc\\worker && setup.bat\n\n" +
                    "اسکریپت به‌صورت تعاملی لاگین می‌کند، Worker را دیپلوی می‌کند و secretهای TOKEN، PROXY_TOKEN و GEMINI_API_KEY را می‌سازد و آدرس‌ها را نشان می‌دهد.\n\n" +
                    "یا دستی: npx wrangler deploy و سپس npx wrangler secret put TOKEN\n\n" +
                    "راهنمای کامل: docs/CLOUDFLARE_FA.md"
            )
        }
        addDocButton("🌐 مشاهده مستندات کامل در گیت‌هاب") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Drkhaste/jafar-assistant/tree/main/docs")))
            } catch (_: Exception) {
                Toast.makeText(this, "مرورگر پیدا نشد.", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(docsCard)

        val saveBtn = button("💾 ذخیره تنظیمات", accent) {
            saveFields()
            Toast.makeText(this@SettingsActivity, "تنظیمات ذخیره شد", Toast.LENGTH_SHORT).show()
            refreshAll()
        }
        saveBtn.textSize = 15f
        saveBtn.setPadding(dp(14), dp(14), dp(14), dp(14))
        root.addView(saveBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        setContentView(scroll)
    }

    // ---- save / refresh ---------------------------------------------------------------------

    private fun saveFields() {
        if (!::geminiKey.isInitialized) return
        val oldWake = cfg.wakeName
        cfg.provider = when (providerGroup.checkedRadioButtonId) {
            ID_PROVIDER_OPENAI -> "openai"
            ID_PROVIDER_LOCAL -> "local"
            else -> "gemini"
        }
        cfg.geminiKey = geminiKey.text.toString().trim()
        cfg.geminiModel = geminiModel.text.toString().trim().ifEmpty { Prefs.DEFAULT_GEMINI_MODEL }
        cfg.geminiBase = geminiBase.text.toString().trim().ifEmpty { Prefs.DEFAULT_GEMINI_BASE }
        cfg.tunnelToken = tunnelToken.text.toString().trim()
        cfg.openaiBase = openaiBase.text.toString().trim().ifEmpty { "https://api.openai.com/v1" }
        cfg.openaiKey = openaiKey.text.toString().trim()
        cfg.openaiModel = openaiModel.text.toString().trim().ifEmpty { "gpt-4o-mini" }
        cfg.customSystemPrompt = customPrompt.text.toString().trim()
        cfg.localMaxTokens = localMaxTokens.text.toString().trim().toIntOrNull()?.coerceIn(256, 8192) ?: cfg.localMaxTokens
        cfg.pcUrl = pcUrl.text.toString().trim()
        cfg.pcToken = pcToken.text.toString().trim()
        val name = LocalCommands.normalize(wakeName.text.toString()).trim().ifEmpty { "جعفر" }
        if (name != oldWake) {
            cfg.wakeName = name
            cfg.assistantName = name
            if (WakeService.active) WakeService.stop(this)
        }
        cfg.offlineStt = offlineSttCheck.isChecked
        cfg.ttsEnabled = ttsCheck.isChecked
        wakeCheck.text = "بیداری با صدا در پس‌زمینه (گفتن «هی ${cfg.wakeName}»)"
    }

    private fun refreshAll() {
        if (!built) return
        refreshLocalStatus()
        refreshVoskStatus()
        refreshPermissionRows()
        wakeCheck.text = "بیداری با صدا در پس‌زمینه (گفتن «هی ${cfg.wakeName}»)"
        if (!cfg.wakeEnabled) wakeCheck.isChecked = false
        val providerLabel = when (cfg.provider) {
            "local" -> "مدل لوکال روی گوشی"
            "openai" -> "API سازگار با OpenAI"
            else -> if (cfg.geminiBase.contains("googleapis.com")) "Gemini آنلاین" else "Gemini از طریق تونل"
        }
        val voiceLabel = when {
            !cfg.offlineStt -> "تشخیص گفتار سیستم"
            cfg.hasVoskModel() -> "آفلاین (Vosk نصب است)"
            else -> "نیاز به دانلود مدل Vosk"
        }
        val wakeLabel = when {
            !cfg.wakeEnabled -> "غیرفعال"
            !cfg.hasVoskModel() -> "نیاز به مدل Vosk"
            else -> "فعال روی «هی ${cfg.wakeName}»"
        }
        summaryStatus.text = "هوش مصنوعی: $providerLabel\nگفتار: $voiceLabel • بیداری: $wakeLabel"
    }

    private fun showGuideDialog(titleText: String, message: String) {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle(titleText)
            .setMessage(message)
            .setPositiveButton("باشه", null)
            .show()
    }

    private fun refreshLocalStatus() {
        val f = cfg.localModelFile
        localStatus.text = if (cfg.hasLocalModel()) {
            "وضعیت: نصب شده ✅  (%.1f MB)".format(Locale.US, f.length() / 1_000_000.0)
        } else {
            "وضعیت: نصب نشده ❌"
        }
    }

    private fun refreshVoskStatus() {
        voskStatus.text = if (cfg.hasVoskModel()) {
            "وضعیت مدل صوتی Vosk: نصب شده ✅"
        } else {
            "وضعیت مدل صوتی Vosk: نصب نشده ❌ (برای گفتار/بیداری آفلاین لازم است)"
        }
    }

    private fun refreshPermissionRows() {
        if (!::permContainer.isInitialized) return
        permContainer.removeAllViews()
        data class Row(val title: String, val perm: String?, val special: String? = null, val action: () -> Unit)

        val rows = mutableListOf<Row>()
        rows.add(Row("🎙 میکروفون (تشخیص گفتار و بیداری)", Manifest.permission.RECORD_AUDIO) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_SETTINGS_PERMS)
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rows.add(Row("🔔 اعلان‌ها", Manifest.permission.POST_NOTIFICATIONS) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_SETTINGS_PERMS)
            })
            rows.add(Row("🖼 خواندن عکس‌ها", Manifest.permission.READ_MEDIA_IMAGES) {
                requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_IMAGES), REQ_SETTINGS_PERMS)
            })
        } else {
            rows.add(Row("🖼 خواندن عکس‌ها", Manifest.permission.READ_EXTERNAL_STORAGE) {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), REQ_SETTINGS_PERMS)
            })
        }
        rows.add(Row("📩 ارسال پیامک", Manifest.permission.SEND_SMS) {
            requestPermissions(arrayOf(Manifest.permission.SEND_SMS), REQ_SETTINGS_PERMS)
        })
        rows.add(Row("📇 خواندن مخاطبان", Manifest.permission.READ_CONTACTS) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_SETTINGS_PERMS)
        })
        rows.add(Row("📞 تماس تلفنی", Manifest.permission.CALL_PHONE) {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_SETTINGS_PERMS)
        })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val allowed = android.os.Environment.isExternalStorageManager()
            addPermRow(
                "📁 دسترسی کامل به فایل‌ها",
                allowed,
                "برای مدیریت فایل‌های گوشی"
            ) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        }
        val overlay = Settings.canDrawOverlays(this)
        addPermRow(
            "🪟 نمایش روی سایر برنامه‌ها",
            overlay,
            "برای باز شدن خودکار با صدای بیداری وقتی برنامه بسته است"
        ) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
            }
        }
        for (r in rows) {
            val granted = r.perm != null &&
                checkSelfPermission(r.perm) == PackageManager.PERMISSION_GRANTED
            addPermRow(r.title, granted, null) { r.action() }
        }
    }

    private fun addPermRow(titleText: String, granted: Boolean, extra: String?, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = getDrawable(R.drawable.bg_input, theme)
            elevation = dp(1).toFloat()
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        row.addView(TextView(this).apply {
            text = "$title  ${if (granted) "✅" else "❌ (بزن برای تنظیم)"}"
            textSize = 13.5f
            typeface = vazirMedium
            setTextColor(if (granted) accent else textColor)
        })
        if (!extra.isNullOrBlank() && !granted) {
            row.addView(TextView(this).apply {
                text = extra
                textSize = 11.5f
                typeface = vazirRegular
                setTextColor(muted)
                setPadding(0, dp(2), 0, 0)
            })
        }
        permContainer.addView(row)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SETTINGS_PERMS) {
            refreshPermissionRows()
            if (pendingWakeEnable) {
                pendingWakeEnable = false
                val audioOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (audioOk) tryEnableWake() else {
                    wakeCheck.isChecked = false
                    Toast.makeText(this, "بدون مجوز میکروفون بیداری صوتی ممکن نیست.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ---- local model file -------------------------------------------------------------------

    private fun pickModelFile() {
        if (copyingModel) return
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(i, REQ_PICK_MODEL)
        } catch (e: Exception) {
            Toast.makeText(this, "انتخاب‌گر فایل باز نشد.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteLocalModel() {
        if (!cfg.localModelFile.exists()) {
            Toast.makeText(this, "مدل لوکالی نصب نیست.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("حذف مدل لوکال")
            .setMessage("فایل مدل از حافظه برنامه حذف شود؟")
            .setPositiveButton("حذف") { _, _ ->
                LocalLlm.close()
                cfg.localModelFile.delete()
                refreshLocalStatus()
            }
            .setNegativeButton("لغو", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_MODEL && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            importModelFile(uri)
        }
    }

    private fun importModelFile(uri: Uri) {
        if (copyingModel) return
        copyingModel = true
        localStatus.text = "وضعیت: در حال کپی فایل مدل…"
        Thread({
            val tmp = File(filesDir, "local-model.tmp")
            try {
                val total = try {
                    contentResolver.openAssetFileDescriptor(uri, "r")?.length ?: -1L
                } catch (_: Exception) {
                    -1L
                }
                contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024)
                        var copied = 0L
                        var lastPercent = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (total > 0) {
                                val pct = (copied * 100 / total).toInt()
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    runOnUiThread {
                                        if (!isFinishing) localStatus.text =
                                            "وضعیت: در حال کپی مدل… $pct٪ (${"%.1f".format(Locale.US, copied / 1_000_000.0)} MB)"
                                    }
                                }
                            }
                        }
                    }
                } ?: throw IllegalStateException("فایل انتخاب‌شده قابل خواندن نیست")
                if (tmp.length() < 5_000_000) {
                    throw IllegalStateException("فایل مدل خیلی کوچک است (${tmp.length()} بایت). فایل .task معتبر انتخاب کن.")
                }
                LocalLlm.close()
                val dest = cfg.localModelFile
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                runOnUiThread {
                    copyingModel = false
                    refreshLocalStatus()
                    if (!isFinishing) Toast.makeText(this, "مدل لوکال نصب شد ✅", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                tmp.delete()
                runOnUiThread {
                    copyingModel = false
                    refreshLocalStatus()
                    if (!isFinishing) {
                        Toast.makeText(this, "کپی مدل ناموفق بود: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, "ModelImport").start()
    }

    // ---- vosk model download ----------------------------------------------------------------

    private fun deleteVoskModel() {
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("حذف مدل صوتی")
            .setMessage("مدل فارسی Vosk حذف شود؟ بیداری صوتی غیرفعال می‌شود.")
            .setPositiveButton("حذف") { _, _ ->
                Thread({
                    stopWakeAndWait()
                    VoskEngine.close()
                    cfg.voskDir.deleteRecursively()
                    cfg.wakeEnabled = false
                    runOnUiThread {
                        if (!isFinishing) {
                            wakeCheck.isChecked = false
                            refreshVoskStatus()
                            refreshAll()
                        }
                    }
                }).start()
            }
            .setNegativeButton("لغو", null)
            .show()
    }

    private fun stopWakeAndWait() {
        val wasActive = WakeService.active
        if (wasActive) {
            try {
                WakeService.stop(this)
            } catch (_: Exception) {
            }
            try {
                Thread.sleep(1000)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun downloadVosk() {
        if (downloadingVosk) return
        downloadingVosk = true
        voskBar.visibility = View.VISIBLE
        voskBar.progress = 0
        voskProgressText.visibility = View.VISIBLE
        voskProgressText.text = "در حال اتصال…"
        Thread({
            val zipFile = File(cacheDir, "vosk-model.zip")
            val tmpDir = File(filesDir, "vosk-model.tmp")
            try {
                stopWakeAndWait()
                tmpDir.deleteRecursively()
                val conn = (URL(Prefs.VOSK_MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Jafar-Android/1.0")
                }
                conn.connect()
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("خطای دانلود: HTTP ${conn.responseCode}")
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    zipFile.outputStream().use { out ->
                        val buf = ByteArray(128 * 1024)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    progress("در حال دانلود مدل صوتی… $pct٪ (${"%.1f".format(Locale.US, done / 1_000_000.0)} / ${"%.1f".format(Locale.US, total / 1_000_000.0)} MB)", pct)
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                progress("در حال استخراج مدل صوتی…", 100)
                tmpDir.mkdirs()
                extractZip(zipFile, tmpDir)
                zipFile.delete()
                // If the archive had a single top directory, detect and flatten it.
                val inner = if (!File(tmpDir, "am/final.mdl").isFile) {
                    tmpDir.listFiles()?.firstOrNull { it.isDirectory }
                } else {
                    null
                }
                val sourceDir = inner ?: tmpDir
                if (!File(sourceDir, "am/final.mdl").isFile) {
                    throw IllegalStateException("ساختار مدل استخراج‌شده معتبر نیست.")
                }
                VoskEngine.close()
                val dest = cfg.voskDir
                if (dest.exists()) dest.deleteRecursively()
                if (sourceDir != tmpDir) {
                    if (!sourceDir.renameTo(dest)) throw IllegalStateException("انتقال پوشه مدل ناموفق بود.")
                    tmpDir.deleteRecursively()
                } else {
                    if (!tmpDir.renameTo(dest)) throw IllegalStateException("انتقال پوشه مدل ناموفق بود.")
                }
                runOnUiThread {
                    if (!isFinishing) {
                        downloadingVosk = false
                        voskBar.visibility = View.GONE
                        voskProgressText.visibility = View.GONE
                        refreshVoskStatus()
                        refreshAll()
                        Toast.makeText(this, "مدل صوتی فارسی نصب شد ✅", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                try {
                    zipFile.delete()
                } catch (_: Exception) {
                }
                tmpDir.deleteRecursively()
                runOnUiThread {
                    if (!isFinishing) {
                        downloadingVosk = false
                        voskBar.visibility = View.GONE
                        voskProgressText.visibility = View.VISIBLE
                        voskProgressText.text = "دانلود ناموفق: ${e.message}"
                        refreshVoskStatus()
                    }
                }
            }
        }, "VoskDownload").start()
    }

    private fun progress(text: String, pct: Int) {
        runOnUiThread {
            if (!isFinishing) {
                voskProgressText.text = text
                voskBar.progress = pct.coerceIn(0, 100)
            }
        }
    }

    private fun extractZip(zip: File, dest: File) {
        val root = dest.canonicalPath
        ZipInputStream(zip.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            var wrote = 0
            while (entry != null) {
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (name.isNotEmpty() && !name.contains("..")) {
                    val outFile = File(dest, name)
                    if (outFile.canonicalPath.startsWith(root)) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                val buf = ByteArray(128 * 1024)
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    wrote += n
                                }
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    // ---- wake toggle ------------------------------------------------------------------------

    private fun onWakeToggle() {
        if (!wakeCheck.isChecked) {
            cfg.wakeEnabled = false
            WakeService.stop(this)
            return
        }
        val audioOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!audioOk) {
            wakeCheck.isChecked = false
            pendingWakeEnable = true
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermissions(perms.toTypedArray(), REQ_SETTINGS_PERMS)
            return
        }
        tryEnableWake()
    }

    private fun tryEnableWake() {
        if (!cfg.hasVoskModel()) {
            wakeCheck.isChecked = false
            cfg.wakeEnabled = false
            AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("مدل صوتی نصب نیست")
                .setMessage("برای بیداری صوتی آفلاین ابتدا مدل فارسی Vosk (~۶۰MB) دانلود شود؟")
                .setPositiveButton("دانلود") { _, _ -> downloadVosk() }
                .setNegativeButton("لغو", null)
                .show()
            return
        }
        cfg.wakeEnabled = true
        wakeCheck.isChecked = true
        saveFields()
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("اجازه نمایش روی سایر برنامه‌ها")
                .setMessage(
                    "برای اینکه وقتی برنامه بسته است با گفتن «هی ${cfg.wakeName}» خودکار باز شود، " +
                        "اجازه «نمایش روی سایر برنامه‌ها» لازم است. اگر ندادی، اعلان جعفر نمایش داده می‌شود و با یک ضربه باز می‌شود."
                )
                .setPositiveButton("باز کردن تنظیمات") { _, _ ->
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("بعداً", null)
                .show()
        }
        Toast.makeText(this, "بیداری صوتی فعال شد؛ با خروج از برنامه «هی ${cfg.wakeName}» بگو.", Toast.LENGTH_LONG).show()
    }

    // ---- tests ------------------------------------------------------------------------------

    private fun testModel() {
        saveFields()
        Toast.makeText(this, "در حال تست اتصال…", Toast.LENGTH_SHORT).show()
        Thread({
            val result = try {
                val answer = when (cfg.provider) {
                    "local" -> {
                        if (!cfg.hasLocalModel()) throw LlmException("مدل لوکال نصب نیست.")
                        LocalLlm.generate(
                            this, cfg.localModelFile,
                            "فقط بگو: سلام", 64
                        )
                    }
                    "openai" -> OpenAiProvider(cfg)
                        .complete("فقط سلام کن و کوتاه جواب بده.", listOf(Msg.User("سلام")), emptyList()).text
                    else -> GeminiProvider(cfg)
                        .complete("فقط سلام کن و کوتاه جواب بده.", listOf(Msg.User("سلام")), emptyList()).text
                }
                "✅ اتصال موفق:\n${answer.take(400)}"
            } catch (e: Exception) {
                "❌ خطا: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread {
                if (!isFinishing) {
                    AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("تست مدل")
                        .setMessage(result)
                        .setPositiveButton("باشه", null)
                        .show()
                }
            }
        }, "TestModel").start()
    }

    private fun testPc() {
        saveFields()
        val url = cfg.pcUrl
        val token = cfg.pcToken
        if (url.isBlank() || token.isBlank()) {
            Toast.makeText(this, "اول آدرس رله و توکن را وارد کن.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "در حال تست لپ‌تاپ…", Toast.LENGTH_SHORT).show()
        Thread({
            val res = Pc.call(url, token, "sysinfo", org.json.JSONObject())
            val msg = if (res.has("error")) "❌ ${res.optString("error")}"
            else "✅ اتصال برقرار است:\n${res.optString("out").ifBlank { res.toString() }.take(800)}"
            runOnUiThread {
                if (!isFinishing) {
                    AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("تست لپ‌تاپ")
                        .setMessage(msg)
                        .setPositiveButton("باشه", null)
                        .show()
                }
            }
        }, "TestPc").start()
    }

    private fun testVoice() {
        testTts?.shutdown()
        testTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val r = testTts?.setLanguage(Locale("fa", "IR"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    testTts?.setLanguage(Locale.getDefault())
                }
                testTts?.setSpeechRate(cfg.ttsRate.coerceIn(0.5f, 1.8f))
                testTts?.speak(
                    "سلام! من ${cfg.assistantName} هستم، دستیار شخصی تو.",
                    TextToSpeech.QUEUE_FLUSH, null, "settings_test"
                )
            } else {
                runOnUiThread {
                    Toast.makeText(this, "سرویس TTS روی گوشی در دسترس نیست.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("jafar", text))
        Toast.makeText(this, "کپی شد", Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val ID_PROVIDER_GEMINI = 5101
        private const val ID_PROVIDER_OPENAI = 5102
        private const val ID_PROVIDER_LOCAL = 5103
        private const val REQ_SETTINGS_PERMS = 2001
        private const val REQ_PICK_MODEL = 2002
    }
}
