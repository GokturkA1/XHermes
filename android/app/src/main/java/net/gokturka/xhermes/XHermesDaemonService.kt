package net.gokturka.xhermes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Foreground Service keeping the XHermes process, WebSocket remote connection,
 * and Shizuku live logcat collector alive while the user switches to target apps.
 */
class XHermesDaemonService : Service() {
    companion object {
        const val CHANNEL_ID = "xhermes_daemon_channel"
        const val NOTIFICATION_ID = 9410
        const val ACTION_STOP = "net.gokturka.xhermes.ACTION_STOP_DAEMON"
        const val ACTION_REPOST = "net.gokturka.xhermes.ACTION_REPOST_DAEMON_NOTIFICATION"
        const val ACTION_REFRESH_LOCALE = "net.gokturka.xhermes.ACTION_REFRESH_DAEMON_LOCALE"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isStarting: Boolean = false
            private set

        fun start(context: Context) {
            isStarting = true
            val intent = Intent(context, XHermesDaemonService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (t: Throwable) {
                isStarting = false
                throw t
            }
        }

        fun refreshLocale(context: Context) {
            if (!isRunning) return
            try {
                val intent = Intent(context, XHermesDaemonService::class.java).apply {
                    action = ACTION_REFRESH_LOCALE
                }
                context.startService(intent)
            } catch (_: Throwable) {}
        }

        fun stop(context: Context) {
            isStarting = false
            val intent = Intent(context, XHermesDaemonService::class.java)
            context.stopService(intent)
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var receiverRegistered = false

    private val notifActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STOP -> {
                    stopSelf()
                }
                ACTION_REPOST -> {
                    if (isRunning) {
                        postForegroundNotification(alsoNotify = true)
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        registerNotifReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isStarting = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_REFRESH_LOCALE) {
            ensureChannel()
            if (isRunning) {
                postForegroundNotification(alsoNotify = true)
                return START_STICKY
            }
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val started = postForegroundNotification(alsoNotify = intent?.action == ACTION_REPOST)
        isStarting = false
        if (!started) {
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        acquireWakeLock()
        return START_STICKY
    }

    // Mandatory on Android 15+ (API 35+) for foregroundServiceType="dataSync" (6h per 24h cap)
    override fun onTimeout(startId: Int, fgsType: Int) {
        isRunning = false
        isStarting = false
        releaseWakeLock()
        stopSelf(startId)
    }

    override fun onDestroy() {
        isRunning = false
        isStarting = false
        unregisterNotifReceiver()
        releaseWakeLock()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerNotifReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_STOP)
            addAction(ACTION_REPOST)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(notifActionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(notifActionReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Throwable) {}
    }

    private fun unregisterNotifReceiver() {
        if (!receiverRegistered) return
        try {
            unregisterReceiver(notifActionReceiver)
        } catch (_: Throwable) {}
        receiverRegistered = false
    }

    private fun postForegroundNotification(alsoNotify: Boolean): Boolean {
        val notif = buildNotification()
        val ok = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
            true
        } catch (_: Throwable) {
            false
        }

        if (ok && alsoNotify) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, notif)
            } catch (_: Throwable) {}
        }
        return ok
    }

    private fun resolveLocalizedContext(): Context {
        val prefs = getSharedPreferences("net.gokturka.xhermes_preferences", Context.MODE_PRIVATE)
        var lang = prefs.getString("app_language", null)?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (lang.isEmpty()) {
            // Fallback to persisted uiPrefs.language inside configs_json metadata
            try {
                val raw = prefs.getString("configs_json", null)
                if (!raw.isNullOrBlank()) {
                    val arr = org.json.JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (obj.optString("targetPackage") == "__xhermes_metadata__") {
                            val meta = org.json.JSONObject(obj.optString("webViewUrl", "{}"))
                            lang = meta.optJSONObject("uiPrefs")?.optString("language", "")?.trim()?.lowercase(Locale.ROOT) ?: ""
                            break
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        if (lang != "en" && lang != "tr") {
            return this
        }
        val config = Configuration(resources.configuration)
        config.setLocale(Locale.forLanguageTag(lang))
        return createConfigurationContext(config)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val localized = resolveLocalizedContext()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                localized.getString(R.string.daemon_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = localized.getString(R.string.daemon_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val localized = resolveLocalizedContext()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(ACTION_STOP).setPackage(packageName)
        val stopPending = PendingIntent.getBroadcast(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val repostIntent = Intent(ACTION_REPOST).setPackage(packageName)
        val repostPending = PendingIntent.getBroadcast(
            this,
            2,
            repostIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(localized.getString(R.string.daemon_notif_title))
            .setContentText(localized.getString(R.string.daemon_notif_text))
            .setSmallIcon(R.drawable.ic_stat_xhermes)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openPending)
            .setDeleteIntent(repostPending)
            .addAction(0, localized.getString(R.string.daemon_notif_stop), stopPending)
            .build()

        notif.flags = notif.flags or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR
        return notif
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XHermes:DaemonWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6 * 60 * 60 * 1000L) // 6h safety cap matching dataSync FGS window
            }
        } catch (_: Throwable) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {}
        wakeLock = null
    }
}
