package ir.sitophil.jafar

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** All persisted configuration of the app in one strongly-typed place. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("jafar_cfg", Context.MODE_PRIVATE)
    private val filesDir: File = context.applicationContext.filesDir

    // --- AI provider -------------------------------------------------------------------------
    /** "gemini", "openai" or "local" */
    var provider: String
        get() = sp.getString("provider", "gemini") ?: "gemini"
        set(v) = sp.edit().putString("provider", v).apply()

    var geminiKey: String
        get() = sp.getString("geminiKey", "") ?: ""
        set(v) = sp.edit().putString("geminiKey", v).apply()

    var geminiModel: String
        get() = sp.getString("geminiModel", DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
        set(v) = sp.edit().putString("geminiModel", v).apply()

    /** Direct Google endpoint, or a Cloudflare Worker tunnel such as https://x.workers.dev/gemini */
    var geminiBase: String
        get() = sp.getString("geminiBase", DEFAULT_GEMINI_BASE) ?: DEFAULT_GEMINI_BASE
        set(v) = sp.edit().putString("geminiBase", v).apply()

    /** Optional token for the Cloudflare Worker tunnel (sent as X-Jafar-Token). */
    var tunnelToken: String
        get() = sp.getString("tunnelToken", "") ?: ""
        set(v) = sp.edit().putString("tunnelToken", v).apply()

    var openaiBase: String
        get() = sp.getString("openaiBase", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
        set(v) = sp.edit().putString("openaiBase", v).apply()

    var openaiKey: String
        get() = sp.getString("openaiKey", "") ?: ""
        set(v) = sp.edit().putString("openaiKey", v).apply()

    var openaiModel: String
        get() = sp.getString("openaiModel", "gpt-4o-mini") ?: "gpt-4o-mini"
        set(v) = sp.edit().putString("openaiModel", v).apply()

    // --- Local model -------------------------------------------------------------------------
    var localMaxTokens: Int
        get() = sp.getInt("localMaxTokens", 2048)
        set(v) = sp.edit().putInt("localMaxTokens", v).apply()

    var localTemperature: Float
        get() = sp.getFloat("localTemperature", 0.7f)
        set(v) = sp.edit().putFloat("localTemperature", v).apply()

    val localModelFile: File get() = File(filesDir, "local-model.task")
    fun hasLocalModel(): Boolean = localModelFile.isFile && localModelFile.length() > 5_000_000

    val voskDir: File get() = File(filesDir, "vosk-model")
    fun hasVoskModel(): Boolean = File(voskDir, "am/final.mdl").isFile && File(voskDir, "conf").isDirectory

    // --- Voice / wake ------------------------------------------------------------------------
    var assistantName: String
        get() = sp.getString("assistantName", "جعفر") ?: "جعفر"
        set(v) = sp.edit().putString("assistantName", v).apply()

    var wakeName: String
        get() = sp.getString("wakeName", "جعفر") ?: "جعفر"
        set(v) = sp.edit().putString("wakeName", v).apply()

    var wakeEnabled: Boolean
        get() = sp.getBoolean("wakeEnabled", false)
        set(v) = sp.edit().putBoolean("wakeEnabled", v).apply()

    var offlineStt: Boolean
        get() = sp.getBoolean("offlineStt", true)
        set(v) = sp.edit().putBoolean("offlineStt", v).apply()

    var ttsEnabled: Boolean
        get() = sp.getBoolean("ttsEnabled", true)
        set(v) = sp.edit().putBoolean("ttsEnabled", v).apply()

    var ttsRate: Float
        get() = sp.getFloat("ttsRate", 1.0f)
        set(v) = sp.edit().putFloat("ttsRate", v).apply()

    // --- PC relay ----------------------------------------------------------------------------
    var pcUrl: String
        get() = sp.getString("pcUrl", "") ?: ""
        set(v) = sp.edit().putString("pcUrl", v).apply()

    var pcToken: String
        get() = sp.getString("pcToken", "") ?: ""
        set(v) = sp.edit().putString("pcToken", v).apply()

    // --- Misc --------------------------------------------------------------------------------
    var customSystemPrompt: String
        get() = sp.getString("customSystemPrompt", "") ?: ""
        set(v) = sp.edit().putString("customSystemPrompt", v).apply()

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val DEFAULT_GEMINI_BASE = "https://generativelanguage.googleapis.com"
        const val VOSK_MODEL_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-fa-0.5.zip"
    }
}
