package com.rootfiles.app.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Paths
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/** Installs split APK bundles (`.apks`, `.xapk`, `.apkm`) using Android's PackageInstaller. */
object ApkInstaller {
    private const val ACTION_STATUS = "com.rootfiles.app.INSTALL_STATUS"
    private const val MAX_APKS = 64
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024

    val extensions = setOf("apks", "xapk", "apkm")

    fun isSplitBundle(entry: FileEntry): Boolean = !entry.isDir && entry.extension in extensions

    fun install(activity: MainActivity, entry: FileEntry) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Dialogs.confirm(
                activity,
                "Allow installing apps",
                "Root Files needs permission to install unknown apps to install ${entry.name}.",
                "Open settings",
            ) {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                )
            }
            return
        }
        activity.busy("Preparing installer…", { commitSession(activity.applicationContext, entry) }) {
            activity.toast("Installer opened for ${entry.name}")
        }
    }

    private val activeSessions = ConcurrentHashMap.newKeySet<Int>()

    private fun commitSession(context: Context, entry: FileEntry) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                var apkCount = 0
                var totalBytes = 0L
                val buf = ByteArray(64 * 1024)
                Fs.of(entry.path).read(entry.path).buffered().use { raw ->
                    ZipInputStream(raw).use { zip ->
                        while (true) {
                            val ze = zip.nextEntry ?: break
                            val baseName = ze.name.substringAfterLast('/')
                            if (ze.isDirectory || !baseName.lowercase().endsWith(".apk") || !Paths.isSafeEntryName(baseName)) {
                                zip.closeEntry()
                                continue
                            }
                            if (++apkCount > MAX_APKS) throw IOException("Too many APK parts in bundle (max $MAX_APKS)")
                            val safeName = "split_${apkCount}_$baseName"
                            session.openWrite(safeName, 0, -1).use { out ->
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    totalBytes += n
                                    if (totalBytes > MAX_TOTAL_BYTES) throw IOException("APK bundle exceeds size limit")
                                    out.write(buf, 0, n)
                                }
                                session.fsync(out)
                            }
                            zip.closeEntry()
                        }
                    }
                }
                if (apkCount == 0) throw IOException("No .apk files found inside ${entry.name}")

                activeSessions.add(sessionId)
                registerReceiverOnce(context)
                val statusIntent = Intent(ACTION_STATUS).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                val pi = PendingIntent.getBroadcast(context, sessionId, statusIntent, flags)
                session.commit(pi.intentSender)
                committed = true
            }
        } finally {
            if (!committed) {
                activeSessions.remove(sessionId)
                runCatching { installer.abandonSession(sessionId) }
            }
        }
    }

    @Volatile
    private var receiverRegistered = false

    private fun registerReceiverOnce(context: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val sid = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                    if (sid !in activeSessions) return
                    val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                    if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { ctx.startActivity(it) }
                    } else {
                        activeSessions.remove(sid)
                        if (status != PackageInstaller.STATUS_SUCCESS) {
                            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install failed"
                            android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            val filter = IntentFilter(ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        }
    }
}
