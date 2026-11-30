package com.rootfiles.app.ops

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rootfiles.app.R
import com.rootfiles.app.ui.MainActivity

/** Keeps the app alive, with a progress notification, while file operations run. */
class OpService : Service(), Operations.Listener {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, ID, notification(Operations.jobs()), type)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rootfiles:operations")
                .apply { acquire(WAKE_LIMIT) }
        }
        Operations.addListener(this)
        return START_NOT_STICKY
    }

    override fun onOperations(jobs: List<Job>) {
        val active = jobs.filterNot { it.finished }
        if (active.isEmpty()) {
            Operations.removeListener(this)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            try {
                NotificationManagerCompat.from(this).notify(ID, notification(active))
            } catch (_: SecurityException) {
                // notifications were switched off a moment ago
            }
        }
    }

    private fun notification(jobs: List<Job>): Notification {
        val first = jobs.firstOrNull { !it.finished }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_copy)
            .setContentTitle(first?.title ?: "Working…")
            .setContentText(if (first?.question != null) "Waiting for your answer" else first?.current.orEmpty())
            .setProgress(1000, ((first?.fraction ?: 0f) * 1000).toInt(), first == null)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        Operations.removeListener(this)
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "operations"
        private const val ID = 1
        private const val WAKE_LIMIT = 6 * 60 * 60 * 1000L

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, OpService::class.java))
            } catch (_: IllegalStateException) {
                // started from the background: the operation still runs while the app lives
            }
        }
    }
}
