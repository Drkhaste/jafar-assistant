package ir.sitophil.jafar

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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

    private val bg = 0xFF0B1020.toInt()
    private val surface = 0xFF141A2E.toInt()
    private val surface2 = 0xFF1E2433.toInt()
    private val accent = 0xFF4F46E5.toInt()
    private val teal = 0xFF0D9488.toInt()
    private val textColor = 0xFFF8FAFC.toInt()
    private val muted = 0xFF94A3B8.toInt()
    private val danger = 0xFFEF4444.toInt()
    private val okColor = 0xFF22C55E.toInt()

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
        if (mainHandler != null) mainHandler.postDelayed({ ensureWake() }, 600)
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

    // ---- UI construction --------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radiusDp: Float = 18f): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp.toInt()).toFloat()
    }

    private fun chip(label: String, color: Int, textSize: Float = 13f, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            this.textSize = textSize
            setTextColor(textColor)
            gravity = Gravity.CENTER
            background = shape(color, 22f)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { action() }
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            fitsSystemWindows = true
            setBackgroundColor(bg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBox.addView(TextView(this).apply {
            text = "✨ ${cfg.assistantName}"
            textSize = 22f
            setTextColor(textColor)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        headerStatus = TextView(this).apply {
            text = "آماده"
            textSize = 12f
            setTextColor(muted)
            maxLines = 1
        }
        titleBox.addView(headerStatus)
        header.addView(titleBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(chip("گفتگوی تازه", surface2, 12f) { newChat() })
        header.addView(chip("⚙", surface2, 16f) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        root.addView(header)

        // Suggestions
        val suggestions = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val samples = listOf(
            "آلارم ۷ صبح",
            "اسکرین‌شات لپ‌تاپ",
            "عکس‌های اخیر",
            "ساعت چنده؟",
            "تایمر ۵ دقیقه",
            "فایل‌های دانلود"
        )
        samples.forEachIndexed { i, s ->
            chipRow.addView(chip(s, surface) { sendText(s) }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (i > 0) marginEnd = dp(8) })
        }
        suggestions.addView(chipRow)
        root.addView(suggestions)

        // Chat log
        log = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(log)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = dp(4); bottomMargin = dp(6) })

        // Input bar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_VERTICAL
        }
        micButton = TextView(this).apply {
            text = "🎤"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = shape(teal, 26f)
            contentDescription = "ضبط صدا"
            setOnClickListener { toggleListening() }
        }
        bar.addView(micButton, LinearLayout.LayoutParams(dp(52), dp(52)))

        input = EditText(this).apply {
            hint = "پیامت را بنویس یا بگو…"
            textSize = 15f
            setTextColor(textColor)
            setHintTextColor(muted)
            background = shape(surface2, 24f)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            maxLines = 4
            minHeight = dp(48)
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
        bar.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        })

        val sendBtn = chip("ارسال", accent, 14f) { sendText(input.text.toString()) }
        sendBtn.setPadding(dp(16), dp(13), dp(16), dp(13))
        bar.addView(sendBtn)
        root.addView(bar)

        setContentView(root)
        updateMicUi()
    }

    private fun makeBubble(content: CharSequence, mine: Boolean): TextView = TextView(this).apply {
        text = content
        textSize = 15.5f
        setTextColor(textColor)
        setTextIsSelectable(true)
        setLineSpacing(0f, 1.25f)
        gravity = Gravity.START
        textDirection = View.TEXT_DIRECTION_RTL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = shape(if (mine) accent else surface2, 18f).apply {
            if (!mine) setStroke(dp(1), 0xFF2A3350.toInt())
        }
        setPadding(dp(14), dp(10), dp(14), dp(10))
        maxWidth = (resources.displayMetrics.widthPixels * 0.86).toInt()
    }

    private fun bubble(content: CharSequence, mine: Boolean) {
        val v = makeBubble(content, mine)
        log.addView(v, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (mine) Gravity.START else Gravity.END
            topMargin = dp(7)
        })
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
                setTextColor(muted)
                textSize = 14f
            }
            log.addView(v, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
                topMargin = dp(7)
            })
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
        val voice = if (cfg.offlineStt && cfg.hasVoskModel()) "آفلاین" else "آنلاین"
        val wake = if (cfg.wakeEnabled && cfg.hasVoskModel()) " • بیداری فعال 🎧" else ""
        headerStatus.text = "آماده • $provider • گفتار $voice$wake"
    }

    private fun updateMicUi() {
        if (!::micButton.isInitialized) return
        val (label, color) = when {
            listening -> "⏹" to danger
            busy -> "…" to surface2
            else -> "🎤" to teal
        }
        micButton.text = label
        micButton.background = shape(color, 26f)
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
                background = shape(surface2, 14f)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                maxWidth = (resources.displayMetrics.widthPixels * 0.88).toInt()
                maxHeight = dp(520)
            }
            log.addView(iv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.END
                topMargin = dp(8)
            })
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
