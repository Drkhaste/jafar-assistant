package ir.sitophil.jafar

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Recognizer
import java.util.Locale

/**
 * Foreground service that listens for the custom wake phrase (default: «هی جعفر») fully
 * offline using Vosk. When triggered it launches MainActivity (or shows a notification if
 * background activity starts are blocked by the OS).
 */
class WakeService : Service() {

    private val prefs by lazy { Prefs(this) }
    @Volatile
    private var running = false
    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.wakeEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (!prefs.wakeEnabled || !prefs.hasVoskModel() ||
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification("در حال گوش دادن برای «هی ${prefs.wakeName}»…")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            markActive()
            worker = Thread({ listenLoop() }, "WakeService").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.wake_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.wake_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            this, 1, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = Intent(this, WakeService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 2, stop,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("جعفر")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .addAction(0, "خاموش کردن", stopPi)
            .build()
    }

    private fun listenLoop() {
        var recognizer: Recognizer? = null
        var audio: AudioRecord? = null
        try {
            val wake = LocalCommands.normalize(prefs.wakeName).trim().ifEmpty { "جعفر" }
            val wakeCompact = compact(wake)
            val phrases = JSONArray()
                .put(wake)
                .put("هی $wake")
                .put("سلام $wake")
                .put("های $wake")
                .put("هی $wake جان")
            recognizer = VoskEngine.newRecognizer(prefs.voskDir, phrases.toString())
            val minBuf = AudioRecord.getMinBufferSize(
                VoskEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            audio = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                VoskEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 16_000)
            )
            if (audio.state != AudioRecord.STATE_INITIALIZED) {
                stopSelf()
                return
            }
            audio.startRecording()
            val buf = ShortArray(1600)
            while (running) {
                val n = audio.read(buf, 0, buf.size)
                if (n <= 0) continue
                recognizer.acceptWaveForm(buf, n)
                val partial = extract("partial", recognizer.partialResult)
                val result = extract("text", recognizer.result)
                val text = if (result.isNotBlank()) result else partial
                if (text.isNotBlank() && matchesWake(text, wakeCompact, wake)) {
                    trigger()
                    return
                }
            }
        } catch (_: Exception) {
            stopSelf()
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

    private fun extract(key: String, json: String): String = try {
        JSONObject(json).optString(key).trim()
    } catch (_: Exception) {
        ""
    }

    private fun compact(s: String): String =
        s.lowercase(Locale.ROOT).replace(Regex("[\\s\\u200c\\p{Punct}،؛؟!]+"), "")

    private fun matchesWake(text: String, wakeCompact: String, wakeRaw: String): Boolean {
        if (wakeCompact.isEmpty()) return false
        val t = compact(text)
        if (t.contains(wakeCompact)) return true
        val raw = compact(wakeRaw)
        return raw.isNotEmpty() && t.contains(raw)
    }

    private fun trigger() {
        running = false
        val open = Intent(this, MainActivity::class.java)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            .putExtra(MainActivity.EXTRA_WAKE, true)
        try {
            startActivity(open)
        } catch (_: Exception) {
        }
        // Update the notification so that even if the OS blocked background activity start
        // (no "display over other apps" permission), a single tap opens the assistant.
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(
                NOTIF_ID,
                buildNotification("بیدار شدم! برای صحبت روی اعلان بزن.")
            )
        } catch (_: Exception) {
        }
        try {
            val v = getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(80)
            }
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        active = false
        worker?.interrupt()
        try {
            worker?.join(800)
        } catch (_: InterruptedException) {
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "ir.sitophil.jafar.STOP_WAKE"
        private const val CHANNEL_ID = "jafar_wake"
        private const val NOTIF_ID = 1001

        @Volatile
        var active: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, WakeService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeService::class.java))
        }

        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        internal fun markActive() {
            active = true
        }
    }
}
