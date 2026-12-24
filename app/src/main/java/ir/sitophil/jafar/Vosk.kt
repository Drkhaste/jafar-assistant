package ir.sitophil.jafar

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/** Shared Vosk model loader and one-shot offline command recognizer. */
object VoskEngine {
    private var model: Model? = null
    private var loadedPath: String? = null

    @Synchronized
    fun model(dir: File): Model {
        val path = dir.absolutePath
        model?.let { if (loadedPath == path) return it }
        try {
            model?.close()
        } catch (_: Exception) {
        }
        val m = Model(path)
        model = m
        loadedPath = path
        return m
    }

    fun newRecognizer(dir: File, grammar: String? = null): Recognizer {
        val m = model(dir)
        if (grammar != null) {
            try {
                return Recognizer(m, SAMPLE_RATE.toFloat(), grammar)
            } catch (_: Exception) {
                // Some Vosk graphs don't support grammar lists; fall back to full vocabulary.
            }
        }
        return Recognizer(m, SAMPLE_RATE.toFloat())
    }

    @Synchronized
    fun close() {
        try {
            model?.close()
        } catch (_: Exception) {
        }
        model = null
        loadedPath = null
    }

    const val SAMPLE_RATE = 16000
}

/**
 * One-shot offline speech recognition for commands. Records from the mic, feeds Vosk and
 * finishes after ~1.4s of silence (or a hard timeout).
 */
class VoskCommandSession(
    private val context: Context,
    private val prefs: Prefs,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String?) -> Unit
) {
    private val finished = AtomicBoolean(false)
    @Volatile
    private var running = false
    private var thread: Thread? = null
    @Volatile
    private var lastPartial = ""

    fun start() {
        if (running) return
        running = true
        thread = Thread({ runSession() }, "VoskCommand").also { it.start() }
    }

    /** Stop early. If [deliver] is true the partial text so far is delivered. */
    fun stop(deliver: Boolean) {
        running = false
        if (!deliver) {
            finished.set(true)
        }
        thread?.interrupt()
    }

    private fun runSession() {
        var recognizer: Recognizer? = null
        var audio: AudioRecord? = null
        try {
            if (!prefs.hasVoskModel()) {
                finish(null)
                return
            }
            recognizer = VoskEngine.newRecognizer(prefs.voskDir)
            val minBuf = AudioRecord.getMinBufferSize(
                VoskEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufBytes = maxOf(minBuf, 16_000)
            audio = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                VoskEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
            if (audio.state != AudioRecord.STATE_INITIALIZED) {
                finish(null)
                return
            }
            audio.startRecording()
            val buf = ShortArray(1600) // 100 ms @ 16 kHz
            val started = System.currentTimeMillis()
            var lastVoice = started
            var heardVoice = false
            var lastPartialAt = 0L
            while (running) {
                val n = audio.read(buf, 0, buf.size)
                if (n <= 0) continue
                recognizer.acceptWaveForm(buf, n)

                var sum = 0.0
                for (i in 0 until n) {
                    val v = buf[i].toDouble()
                    sum += v * v
                }
                val rms = sqrt(sum / n)
                if (rms > 350.0) {
                    lastVoice = System.currentTimeMillis()
                    heardVoice = true
                }
                val partialJson = recognizer.partialResult
                val partial = try {
                    JSONObject(partialJson).optString("partial").trim()
                } catch (_: Exception) {
                    ""
                }
                if (partial.isNotEmpty()) {
                    if (partial != lastPartial) {
                        lastPartial = partial
                        onPartial(partial)
                    }
                    if (rms > 200.0) {
                        lastVoice = System.currentTimeMillis()
                        heardVoice = true
                    }
                    if (System.currentTimeMillis() - lastPartialAt > 300) lastPartialAt = System.currentTimeMillis()
                }
                val now = System.currentTimeMillis()
                if (heardVoice && now - lastVoice > 1400) break
                if (!heardVoice && now - started > 8000) break
                if (now - started > 20_000) break
            }
            val finalJson = recognizer.finalResult
            val finalText = try {
                JSONObject(finalJson).optString("text").trim()
            } catch (_: Exception) {
                ""
            }
            finish(finalText.ifBlank { lastPartial }.ifBlank { null })
        } catch (_: Exception) {
            finish(lastPartial.ifBlank { null })
        } finally {
            try {
                audio?.stop()
            } catch (_: Exception) {
            }
            try {
                audio?.release()
            } catch (_: Exception) {
            }
            try {
                recognizer?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun finish(text: String?) {
        if (finished.compareAndSet(false, true)) {
            onFinal(text)
        }
    }
}
