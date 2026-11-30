package com.rootfiles.app.shell

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

data class ShellResult(val out: List<String>, val err: List<String>, val code: Int) {
    val ok get() = code == 0
    val message get() = err.joinToString("\n").ifBlank { out.joinToString("\n") }.ifBlank { "Exit code $code" }
}

/** Wraps a value so the shell reads it as one literal word, whatever characters it holds. */
fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/**
 * One long-running shell (usually "su"). Each command is followed by a marker on both output
 * streams, so we know where its output and errors end and what its exit code was.
 */
class ShellSession(
    private val timeoutMillis: Long = COMMAND_TIMEOUT,
    private val spawn: () -> Process,
) {
    constructor(command: List<String>, timeoutMillis: Long = COMMAND_TIMEOUT) :
        this(timeoutMillis, { ProcessBuilder(command).start() })

    private var process: Process? = null
    private var out = LinkedBlockingQueue<String>()
    private var err = LinkedBlockingQueue<String>()
    private var counter = 0

    private fun start(): Process {
        process?.let { if (it.isAlive) return it }
        val p = spawn()
        process = p
        out = LinkedBlockingQueue()
        err = LinkedBlockingQueue()
        pump(p.inputStream, out)
        pump(p.errorStream, err)
        return p
    }

    private fun pump(stream: InputStream, into: LinkedBlockingQueue<String>) {
        Thread {
            try {
                stream.bufferedReader().use { reader: BufferedReader ->
                    while (true) into.put(reader.readLine() ?: break)
                }
            } catch (_: IOException) {
                // the shell went away; the sentinel below reports it
            }
            into.put(EOF)
        }.apply { isDaemon = true }.start()
    }

    @Synchronized
    @Throws(IOException::class)
    fun run(script: String): ShellResult {
        val p = start()
        val marker = "__RF_END_${++counter}_${System.nanoTime()}__"
        // stdin is closed to the command so it can never swallow the lines that follow it
        val text = "{ $script\n} </dev/null\n" +
            "__rf=\$?; printf '\\n%s %s\\n' '$marker' \"\$__rf\"; printf '\\n%s\\n' '$marker' >&2\n"
        p.outputStream.write(text.toByteArray())
        p.outputStream.flush()
        val (outLines, tail) = collect(out, marker)
        val (errLines, _) = collect(err, marker)
        return ShellResult(outLines, errLines, tail.trim().toIntOrNull() ?: -1)
    }

    private fun collect(queue: LinkedBlockingQueue<String>, marker: String): Pair<List<String>, String> {
        val lines = ArrayList<String>()
        while (true) {
            // the limit restarts with every line, so long jobs that keep talking aren't cut off
            val line = queue.poll(timeoutMillis, TimeUnit.MILLISECONDS)
            if (line == null) {
                close()
                throw IOException("The command stopped responding and was ended")
            }
            if (line === EOF) {
                close()
                throw IOException(lines.joinToString("\n").ifBlank { "The shell closed" })
            }
            if (line.startsWith(marker)) {
                // the marker is printed after a newline of its own; drop that blank line
                if (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
                return lines to line.substring(marker.length)
            }
            lines.add(line)
        }
    }

    fun close() {
        process?.destroy()
        process = null
    }

    companion object {
        const val COMMAND_TIMEOUT = 5 * 60_000L
        private val EOF = String(charArrayOf('\u0000', 'E', 'O', 'F'))
    }
}
