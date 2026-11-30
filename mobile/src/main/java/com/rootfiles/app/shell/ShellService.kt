package com.rootfiles.app.shell

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.system.exitProcess

/**
 * Runs in its own process, started by Shizuku with the shell's identity (or root's). It is not a
 * normal Android component: Shizuku creates it from the class name.
 */
class ShellService() : IShellService.Stub() {
    /** Used by Shizuku 13 and later. */
    @Keep
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    override fun destroy() {
        exitProcess(0)
    }

    override fun start(command: Array<String>): IRemoteProcess = Running(ProcessBuilder(*command).start())

    /** Joins the command's three streams to pipes that are handed to the app. */
    private class Running(private val process: Process) : IRemoteProcess.Stub() {
        private val stdin = ParcelFileDescriptor.createPipe()
        private val stdout = ParcelFileDescriptor.createPipe()
        private val stderr = ParcelFileDescriptor.createPipe()

        init {
            copy(ParcelFileDescriptor.AutoCloseInputStream(stdin[0]), process.outputStream)
            copy(process.inputStream, ParcelFileDescriptor.AutoCloseOutputStream(stdout[1]))
            copy(process.errorStream, ParcelFileDescriptor.AutoCloseOutputStream(stderr[1]))
        }

        private fun copy(from: InputStream, to: OutputStream) {
            Thread {
                try {
                    from.use { input ->
                        to.use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                output.flush()
                            }
                        }
                    }
                } catch (_: IOException) {
                    // the other end was closed
                }
            }.apply { isDaemon = true }.start()
        }

        override fun getInput(): ParcelFileDescriptor = stdin[1]
        override fun getOutput(): ParcelFileDescriptor = stdout[0]
        override fun getError(): ParcelFileDescriptor = stderr[0]
        override fun waitFor(): Int = process.waitFor()
        override fun isAlive(): Boolean = process.isAlive
        override fun exitValue(): Int = process.exitValue()
        override fun destroy() {
            process.destroy()
        }
    }
}
