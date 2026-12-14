package com.rootfiles.app.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArraySet

/**
 * The app's side of Shizuku, following its API guide: wait for its binder, ask for permission,
 * then bind a user service that runs commands. Listeners arrive on the main thread.
 */
object ShizukuAccess {
    const val DOWNLOAD_PAGE = "https://shizuku.rikka.app/download/"
    private const val MANAGER = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 1001

    enum class State { NOT_INSTALLED, NOT_RUNNING, TOO_OLD, NOT_ALLOWED, CONNECTING, CONNECTED }

    @Volatile private var service: IShellService? = null
    /** 0 when Shizuku runs as root, 2000 when it was started through adb. */
    @Volatile private var uid = -1
    private lateinit var app: Context
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    val connected get() = service != null
    val asRoot get() = connected && uid == 0

    fun launchIntent(context: Context) = context.packageManager.getLaunchIntentForPackage(MANAGER)

    fun isShizukuPath(path: String): Boolean {
        val lower = path.trimEnd('/').lowercase()
        return lower.endsWith("/android/data") || lower.contains("/android/data/") ||
            lower.endsWith("/android/obb") || lower.contains("/android/obb/")
    }

    fun init(context: Context) {
        app = context.applicationContext
        Shizuku.addBinderReceivedListenerSticky {
            connectIfAllowed()
            changed()
        }
        Shizuku.addBinderDeadListener { drop() }
        Shizuku.addRequestPermissionResultListener { _, _ ->
            connectIfAllowed()
            changed()
        }
    }

    fun addListener(listener: () -> Unit) = listeners.add(listener)

    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    private fun changed() = listeners.forEach { it() }

    fun state(): State = when {
        connected -> State.CONNECTED
        !Shizuku.pingBinder() -> if (installed()) State.NOT_RUNNING else State.NOT_INSTALLED
        Shizuku.isPreV11() -> State.TOO_OLD
        !allowed() -> State.NOT_ALLOWED
        else -> State.CONNECTING
    }

    /**
     * Right after the app starts, the connection arrives a moment later. Waits for it, if it can
     * still come. Not for the main thread.
     */
    fun awaitConnection(millis: Long) {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            val now = state()
            if (now == State.CONNECTED || now == State.NOT_INSTALLED || now == State.NOT_ALLOWED || now == State.TOO_OLD) return
            Thread.sleep(100)
        }
    }

    private fun installed() = try {
        app.packageManager.getPackageInfo(MANAGER, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun allowed() = Shizuku.pingBinder() && !Shizuku.isPreV11() &&
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    /**
     * Connects, asking the person in Shizuku's own prompt first if needed. Returns false when
     * they chose "don't ask again", so only the Shizuku app can allow it now.
     */
    fun request(): Boolean {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return true
        if (allowed()) {
            connectIfAllowed()
        } else if (Shizuku.shouldShowRequestPermissionRationale()) {
            return false
        } else {
            Shizuku.requestPermission(REQUEST_CODE)
        }
        return true
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return
            uid = Shizuku.getUid()
            service = IShellService.Stub.asInterface(binder)
            changed()
        }

        override fun onServiceDisconnected(name: ComponentName) = drop()
    }

    private fun connectIfAllowed() {
        if (connected || !allowed()) return
        val version = app.packageManager.getPackageInfo(app.packageName, 0)
        @Suppress("DEPRECATION")
        val args = Shizuku.UserServiceArgs(ComponentName(app.packageName, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            // a rebuilt app replaces the service left over from the old one
            .version((version.lastUpdateTime / 1000).toInt())
        Shizuku.bindUserService(args, connection)
    }

    private fun drop() {
        service = null
        uid = -1
        Root.shizukuLost()
        changed()
    }

    @Throws(IOException::class)
    fun start(command: List<String>): Process {
        val shell = service ?: throw IOException("Shizuku is not connected")
        return try {
            RemoteProcess(shell.start(command.toTypedArray()))
        } catch (e: RemoteException) {
            throw IOException("Shizuku stopped responding", e)
        }
    }

    /** Makes the service's command look like one of our own. */
    private class RemoteProcess(private val remote: IRemoteProcess) : Process() {
        private val stdin: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(remote.input)
        private val stdout: InputStream = ParcelFileDescriptor.AutoCloseInputStream(remote.output)
        private val stderr: InputStream = ParcelFileDescriptor.AutoCloseInputStream(remote.error)

        override fun getOutputStream() = stdin
        override fun getInputStream() = stdout
        override fun getErrorStream() = stderr

        // a service that has gone away counts as a command that failed
        override fun waitFor(): Int = try {
            remote.waitFor()
        } catch (_: RemoteException) {
            -1
        }

        override fun exitValue(): Int = try {
            if (remote.isAlive) throw IllegalThreadStateException("still running")
            remote.exitValue()
        } catch (_: RemoteException) {
            -1
        }

        override fun destroy() {
            try {
                remote.destroy()
            } catch (_: RemoteException) {
                // already gone
            }
        }
    }
}
