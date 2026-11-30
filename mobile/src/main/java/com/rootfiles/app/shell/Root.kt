package com.rootfiles.app.shell

import android.os.Build
import java.io.IOException

/**
 * The shell with more rights than the app. Root ("su") is asked for once and wins; without it,
 * Shizuku's shell is used when the person has connected it.
 */
object Root {
    enum class State { UNKNOWN, CHECKING, GRANTED, MISSING, DENIED }

    @Volatile var state = State.UNKNOWN
        private set
    @Volatile var failure: String? = null
        private set

    private val suGranted get() = state == State.GRANTED
    /** Commands can run with more rights than the app has. */
    val granted get() = suGranted || ShizukuAccess.connected
    /** Full root, needed to change owners, security contexts and mounts. */
    val isRoot get() = suGranted || ShizukuAccess.asRoot
    /** Shizuku's shell without root. */
    val shellOnly get() = granted && !isRoot

    private var session: ShellSession? = null
    private var shizukuSession: ShellSession? = null
    private var suCommand = listOf("su")

    /** Blocking; call from a background thread. Shows the superuser prompt the first time. */
    @Synchronized
    fun request(): Boolean {
        if (suGranted) return true
        state = State.CHECKING
        failure = null
        // from Android 11, ask for the shared view of storage first; not every "su" knows the option
        val ways = listOfNotNull(
            listOf("su", "--mount-master").takeIf { Build.VERSION.SDK_INT >= 30 },
            listOf("su"),
        )
        for (command in ways) {
            val shell = ShellSession(command)
            try {
                val who = shell.run("id -u")
                if (who.out.firstOrNull()?.trim() == "0") {
                    session = shell
                    suCommand = command
                    state = State.GRANTED
                    return true
                }
                failure = who.err.lastOrNull { it.isNotBlank() }
            } catch (e: IOException) {
                // "error=2" is the system saying there is no such program
                if (e.message?.contains("error=2") == true) {
                    shell.close()
                    state = State.MISSING
                    return false
                }
                failure = e.message
            }
            shell.close()
        }
        state = State.DENIED
        return false
    }

    @Throws(IOException::class)
    fun run(script: String): ShellResult {
        val shell = session ?: shizukuShell() ?: throw IOException("Root access is not available")
        return shell.run(script)
    }

    @Synchronized
    private fun shizukuShell(): ShellSession? {
        if (!ShizukuAccess.connected) return null
        return shizukuSession ?: ShellSession { ShizukuAccess.start(listOf("sh")) }.also { shizukuSession = it }
    }

    // not synchronized: it must not wait for a long request() on the main thread
    fun shizukuLost() {
        shizukuSession?.close()
        shizukuSession = null
    }

    /** Runs a command and fails with its error text when it doesn't succeed. */
    @Throws(IOException::class)
    fun check(script: String): ShellResult {
        val result = run(script)
        if (!result.ok) throw IOException(result.message)
        return result
    }

    /** A separate elevated process, for streaming a file in or out. */
    @Throws(IOException::class)
    fun stream(script: String): Process {
        if (suGranted) return ProcessBuilder(suCommand + listOf("-c", script)).start()
        if (ShizukuAccess.connected) return ShizukuAccess.start(listOf("sh", "-c", script))
        throw IOException("Root access is not available")
    }
}
