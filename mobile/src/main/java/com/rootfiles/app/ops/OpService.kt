package com.rootfiles.app.ops

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
    private val notifiedFinished = HashSet<Long>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val jobId = intent.getLongExtra(EXTRA_JOB_ID, -1L)
            Operations.jobs().firstOrNull { !it.finished && it.id == jobId }?.cancel()
            Operations.changed()
        }
        ServiceCompat.startForeground(this, ID, notification(Operations.jobs()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rootfiles:operations")
                .apply { acquire(WAKE_LIMIT) }
        }
        Operations.addListener(this)
        return START_NOT_STICKY
    }

    override fun onOperations(jobs: List<Job>) {
        jobs.filter { it.finished && notifiedFinished.add(it.id) }.forEach { notifyFinished(it) }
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

    private fun notifyFinished(job: Job) {
        if (Operations.uiVisible || !NotificationManagerCompat.from(this).areNotificationsEnabled()) return
        val errors = synchronized(job.errors) { job.errors.toList() }
        val text = when {
            job.needsPassword != null -> "Password needed — tap to open"
            job.cancelled -> "${job.verb} cancelled"
            errors.isNotEmpty() -> "${job.verb} failed: ${errors.first()}"
            job.skipped > 0 -> "${job.verb} finished, ${job.skipped} skipped"
            else -> "${job.verb} finished"
        }
        val open = PendingIntent.getActivity(
            this,
            (RESULT_ID_BASE + job.id).toInt(),
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val done = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_copy)
            .setContentTitle(job.title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(this).notify((RESULT_ID_BASE + (job.id % 1000)).toInt(), done)
        } catch (_: SecurityException) {
            // notifications were switched off a moment ago
        }
    }

    private fun notification(jobs: List<Job>): Notification {
        val active = jobs.filterNot { it.finished }
        val first = active.firstOrNull()
        val extra = (active.size - 1).coerceAtLeast(0)
        val title = when {
            first == null -> "Working…"
            extra > 0 -> "${first.title} (+$extra more)"
            else -> first.title
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_SHOW_PROGRESS, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_copy)
            .setContentTitle(title)
            .setContentText(if (first?.question != null) "Waiting for your answer" else first?.current.orEmpty())
            .setProgress(1000, ((first?.fraction ?: 0f) * 1000).toInt(), first == null)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (first != null) {
            val cancelIntent = Intent(this, OpService::class.java)
                .setAction(ACTION_CANCEL)
                .setPackage(packageName)
                .putExtra(EXTRA_JOB_ID, first.id)
            val cancelPi = PendingIntent.getService(
                this,
                first.id.toInt(),
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(R.drawable.ic_close, "Cancel", cancelPi)
        }
        return builder.build()
    }

    override fun onDestroy() {
        Operations.removeListener(this)
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "operations"
        private const val ID = 1
        private const val RESULT_ID_BASE = 1000
        private const val WAKE_LIMIT = 6 * 60 * 60 * 1000L
        private const val ACTION_CANCEL = "com.rootfiles.app.CANCEL_OP"
        private const val EXTRA_JOB_ID = "job_id"
        const val EXTRA_SHOW_PROGRESS = "show_progress"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, OpService::class.java))
            } catch (_: IllegalStateException) {
                // started from the background: the operation still runs while the app lives
            }
        }
    }
}
