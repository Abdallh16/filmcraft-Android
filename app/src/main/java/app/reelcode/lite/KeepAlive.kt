package app.reelcode.lite

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Foreground service that keeps the process alive (and the CPU awake) while the agent or an export runs,
 * so work continues when the app is in the background. One low-importance ongoing notification shows the status;
 * a separate normal notification is posted only on completion or error.
 */
class KeepAliveService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        Notif.ensureChannels(this)
        val text = i?.getStringExtra("text") ?: "Working…"
        try {
            startForeground(Notif.ONGOING_ID, Notif.ongoing(this, text))
        } catch (e: Throwable) { DebugLog.log("startForeground failed: ${e.message}") }
        if (wake == null) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "reelcode:work")
                wake?.setReferenceCounted(false)
                wake?.acquire(45 * 60 * 1000L)   // safety cap, released earlier on stop
            } catch (e: Throwable) { DebugLog.log("wakelock failed: ${e.message}") }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Throwable) {}
        wake = null
        super.onDestroy()
    }
}

object Notif {
    const val CH_ONGOING = "work"
    const val CH_RESULT = "result"
    const val ONGOING_ID = 41
    private var resultId = 100
    @Volatile private var users = 0

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CH_ONGOING) == null) {
            val c = NotificationChannel(CH_ONGOING, "Work in progress", NotificationManager.IMPORTANCE_LOW)
            c.setShowBadge(false); c.enableVibration(false); c.setSound(null, null)
            nm.createNotificationChannel(c)
        }
        if (nm.getNotificationChannel(CH_RESULT) == null) {
            nm.createNotificationChannel(NotificationChannel(CH_RESULT, "Finished or failed", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    private fun builder(ctx: Context, ch: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else @Suppress("DEPRECATION") Notification.Builder(ctx)

    private fun openApp(ctx: Context, uri: Uri?): PendingIntent {
        val i = if (uri != null) Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            else Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val fl = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(ctx, if (uri != null) 2 else 1, i, fl)
    }

    fun ongoing(ctx: Context, text: String): Notification {
        val b = builder(ctx, CH_ONGOING)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("ReelCode")
            .setContentText(text.take(120))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx, null))
        if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") b.setPriority(Notification.PRIORITY_LOW)
        return b.build()
    }

    /** Start (or keep) the foreground service; call from any thread. */
    @Synchronized fun begin(ctx: Context, text: String) {
        users++
        try {
            val i = Intent(ctx, KeepAliveService::class.java).putExtra("text", text)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        } catch (e: Throwable) { DebugLog.log("service start failed: ${e.message}") }
    }

    fun update(ctx: Context, text: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(ONGOING_ID, ongoing(ctx, text))
        } catch (_: Throwable) {}
    }

    @Synchronized fun end(ctx: Context) {
        users = Math.max(0, users - 1)
        if (users == 0) try { ctx.stopService(Intent(ctx, KeepAliveService::class.java)) } catch (_: Throwable) {}
    }

    /** Completion or error notification (normal importance). Tap opens the app, or the saved video. */
    fun result(ctx: Context, title: String, text: String, uri: Uri? = null) {
        try {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = builder(ctx, CH_RESULT)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title).setContentText(text.take(160))
                .setStyle(Notification.BigTextStyle().bigText(text.take(600)))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx, uri))
                .build()
            nm.notify(resultId++, n)
        } catch (_: Throwable) {}
    }
}
