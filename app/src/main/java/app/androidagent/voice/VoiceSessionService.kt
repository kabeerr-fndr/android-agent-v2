package app.androidagent.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.androidagent.MainActivity
import app.androidagent.runtime.AgentRuntime
import app.androidagent.runtime.Notifier

/**
 * Keeps the microphone usable while the agent works in other apps during a voice conversation, so it can hear
 * spoken confirmations and follow-ups. Android only allows background mic use from a foreground service like
 * this one, started while the app is on screen. It shows a notification the whole time.
 */
class VoiceSessionService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val runtime by lazy { AgentRuntime.get(this) }
    private var session: String? = null
    private var voice: Voice? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.identifier
        if (id != null && !runtime.awaitingVoice(id)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = id
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Voice conversation", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (id == null) "Android Agent is in a voice conversation" else "Background mic")
            .setContentText(if (id == null) "It can hear you while it works. Tap to open." else runtime.status)
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (id != null) notification.addAction(Notifier.stopAction(this, id))
        try {
            startForeground(2, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            running = true
            if (id != null) {
                if (nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
                    runtime.endBackgroundVoice(id, "Enable the Voice conversation notification channel.")
                } else {
                    waitForSwitch(id, notification, SystemClock.elapsedRealtime() + 30_000)
                }
            }
        } catch (e: Exception) {
            running = false
            if (id != null) runtime.endBackgroundVoice(id, "Android couldn't start the background microphone.")
            Log.w("VoiceSession", "couldn't start", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Only the explicit one-shot mode owns its own recognizer. No activity reference or background launch. */
    private fun waitForSwitch(id: String, notification: Notification.Builder, deadline: Long) {
        if (!runtime.awaitingVoice(id)) return
        if (SystemClock.elapsedRealtime() >= deadline) {
            runtime.endBackgroundVoice(id, "Background mic timed out.")
        } else if (runtime.uiVisible && runtime.userLooking()) {
            main.postDelayed({ waitForSwitch(id, notification, deadline) }, 150)
        } else {
            Notifier.show(this, 2, notification.setContentText("Listening for one command").build())
            val end = SystemClock.elapsedRealtime() + 45_000
            main.postDelayed({ runtime.endBackgroundVoice(id, "Listening timed out.") }, 45_000)
            voice = Voice(applicationContext).apply {
                useWhisper = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("whisper", false)
            }
            voice?.listen(object : Voice.Listener {
                override fun onPartial(text: String) = Unit
                override fun onListenError(message: String) = runtime.endBackgroundVoice(id, message)
                override fun onFinal(text: String) {
                    if (!runtime.awaitingVoice(id)) return
                    if (SystemClock.elapsedRealtime() >= end || text.isBlank() || !Notifier.canNotify(this@VoiceSessionService, ask = true)) {
                        onListenError("Background command unavailable or expired.")
                        return
                    }
                    runtime.submit(text, fromVoice = true, voiceId = id)
                    stopSelf()
                }
            })
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        voice?.shutdown()
        session?.let { runtime.endBackgroundVoice(it, "Background mic stopped.") }
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "voice_session"
        @Volatile private var running = false

        fun start(context: Context, id: String? = null): Boolean {
            if (running && id == null) return true
            return try {
                context.startForegroundService(Intent(context, VoiceSessionService::class.java).setIdentifier(id)) != null
            } catch (e: Exception) {
                Log.w("VoiceSession", "couldn't start", e)
                false
            }
        }

        fun stop(context: Context) {
            running = false
            context.stopService(Intent(context, VoiceSessionService::class.java))
        }
    }
}
