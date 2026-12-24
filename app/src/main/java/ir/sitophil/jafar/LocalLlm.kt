package ir.sitophil.jafar

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.File

/** On-device LLM powered by MediaPipe GenAI (Gemma .task models). */
object LocalLlm {
    private var inference: LlmInference? = null
    private var loadedKey: String = ""

    @Synchronized
    private fun get(context: Context, modelFile: File, maxTokens: Int): LlmInference {
        val key = "${modelFile.absolutePath}:${modelFile.length()}:${modelFile.lastModified()}:$maxTokens"
        inference?.let { if (loadedKey == key) return it }
        try {
            inference?.close()
        } catch (_: Exception) {
        }
        inference = null
        loadedKey = ""
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelFile.absolutePath)
            .setMaxTokens(maxTokens)
            .setMaxTopK(40)
            .build()
        val inf = LlmInference.createFromOptions(context.applicationContext, options)
        inference = inf
        loadedKey = key
        return inf
    }

    /** Blocking generation; call from a worker thread only. */
    fun generate(context: Context, modelFile: File, prompt: String, maxTokens: Int): String {
        if (!modelFile.isFile) throw LlmException("فایل مدل لوکال پیدا نشد.")
        return try {
            val inf = get(context, modelFile, maxTokens)
            inf.generateResponse(prompt).trim()
        } catch (e: LlmException) {
            throw e
        } catch (e: Throwable) {
            throw LlmException("اجرای مدل لوکال ناموفق بود: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun close() {
        try {
            inference?.close()
        } catch (_: Exception) {
        }
        inference = null
        loadedKey = ""
    }
}
