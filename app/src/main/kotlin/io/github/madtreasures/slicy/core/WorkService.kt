package io.github.madtreasures.slicy.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.madtreasures.slicy.MainActivity
import io.github.madtreasures.slicy.R

/**
 * Keeps the process alive and the CPU awake while a long task (slicing, uploading to the printer)
 * runs and the app is not on screen. The service does no work itself; it only shows the progress.
 */
class WorkService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastShown = 0L
    private var refreshPending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, getString(R.string.notification_channel_work), NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager?.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val work = latest()
        // A service started as a foreground service has to become one, even if the task is already over.
        val shown = try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(work), type)
            true
        } catch (e: Exception) {
            false
        }
        if (!shown || work == null) {
            finish()
            return START_NOT_STICKY
        }
        instance = this
        // Tasks end on other threads. One that ended since the first look found no service to tell:
        // look again now that there is one, or nothing would ever end this service.
        val now = latest()
        if (now == null) {
            finish()
            return START_NOT_STICKY
        }
        if (now !== work) refresh()
        if (wakeLock == null) {
            try {
                val power = getSystemService(PowerManager::class.java)
                wakeLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slicy:work")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_AWAKE_MS)
                }
            } catch (e: Exception) {
                // the task still runs, it may only be slower with the screen off
            }
        }
        return START_NOT_STICKY
    }

    /** Android limits how long a service of this kind may run per day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        finish()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (e: Exception) {
        }
        wakeLock = null
        super.onDestroy()
    }

    private fun finish() {
        if (instance === this) instance = null
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
        }
        stopSelf()
    }

    /** Shows the current state, at most about once per second: the system drops faster updates. */
    private fun refresh() {
        if (refreshPending) return
        refreshPending = true
        val wait = (lastShown + 900 - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        handler.postDelayed({
            refreshPending = false
            val work = latest()
            if (work == null) {
                finish()
            } else {
                lastShown = SystemClock.elapsedRealtime()
                try {
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(work))
                } catch (e: Exception) {
                }
            }
        }, wait)
    }

    private fun buildNotification(work: Work?): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(work?.title ?: getString(R.string.app_name))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (work != null) {
            if (work.text.isNotEmpty()) builder.setContentText(work.text)
            builder.setProgress(100, work.percent.coerceIn(0, 100), work.percent < 0)
        }
        return builder.build()
    }

    private class Work(val title: String, val text: String, val percent: Int)

    companion object {
        private const val CHANNEL = "work"
        private const val NOTIFICATION_ID = 1
        private const val MAX_AWAKE_MS = 4L * 60 * 60 * 1000

        private val works = LinkedHashMap<Int, Work>()
        private var nextToken = 1

        @Volatile
        private var instance: WorkService? = null

        private fun latest(): Work? = synchronized(works) { works.values.lastOrNull() }

        /**
         * Announces a long task. Returns a token for [update] and [end].
         * Must be called while the app is visible; otherwise the system refuses the service and the
         * task simply runs without it.
         */
        fun begin(context: Context, title: String): Int {
            val token = synchronized(works) {
                val t = nextToken++
                works[t] = Work(title, "", -1)
                t
            }
            try {
                ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
            } catch (e: Exception) {
                // not allowed right now (app in the background)
            }
            return token
        }

        /** May be called from any thread. */
        fun update(token: Int, text: String, percent: Int) {
            synchronized(works) {
                val work = works[token] ?: return
                if (work.text == text && work.percent == percent) return
                works[token] = Work(work.title, text, percent)
            }
            val service = instance ?: return
            service.handler.post { service.refresh() }
        }

        fun end(token: Int) {
            synchronized(works) { works.remove(token) }
            val service = instance ?: return
            service.handler.post { if (latest() == null) service.finish() else service.refresh() }
        }
    }
}
