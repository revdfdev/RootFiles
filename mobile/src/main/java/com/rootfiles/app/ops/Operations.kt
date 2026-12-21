package com.rootfiles.app.ops

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

class Cancelled : IOException("Cancelled")

enum class Answer { REPLACE, MERGE, SKIP, CANCEL }

data class Question(val message: String, val choices: List<Answer>, val reply: CompletableFuture<Pair<Answer, Boolean>>)

/** One background file operation and its progress. */
class Job(val id: Long, val title: String, val verb: String) {
    val startedAt = SystemClock.elapsedRealtime()
    @Volatile var current = ""
    @Volatile var totalBytes = 0L
    @Volatile var doneBytes = 0L
    @Volatile var totalItems = 0
    @Volatile var doneItems = 0
    @Volatile var cancelled = false
        private set
    @Volatile var finished = false
    @Volatile var question: Question? = null
        private set
    val errors = ArrayList<String>()
    var skipped = 0
    /** Shown instead of the plain "successful" message, e.g. to offer "Go to folder". */
    @Volatile var resultFolder: String? = null
    @Volatile var needsPassword: String? = null
    /** Runs the same operation again, after a password was entered. */
    @Volatile var retry: (() -> Unit)? = null

    private val remembered = HashMap<Boolean, Answer>()

    val fraction: Float
        get() = when {
            totalBytes > 0 -> (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            totalItems > 0 -> (doneItems.toFloat() / totalItems).coerceIn(0f, 1f)
            else -> 0f
        }

    fun cancel() {
        cancelled = true
        question?.reply?.complete(Answer.CANCEL to false)
    }

    fun check() {
        if (cancelled) throw Cancelled()
    }

    fun fail(name: String, e: Exception) {
        synchronized(errors) { errors.add("$name: ${e.message ?: e.javaClass.simpleName}") }
    }

    /** Blocks the worker until the person answers. [merge] separates folder questions from file ones. */
    fun ask(message: String, choices: List<Answer>, merge: Boolean): Answer {
        check()
        remembered[merge]?.takeIf { it in choices }?.let { return it }
        val q = Question(message, choices, CompletableFuture())
        question = q
        Operations.changed()
        val (answer, forAll) = try {
            q.reply.get()
        } catch (e: ExecutionException) {
            throw IOException(e)
        } finally {
            question = null
        }
        if (answer == Answer.CANCEL) {
            cancelled = true
            throw Cancelled()
        }
        if (forAll) remembered[merge] = answer
        Operations.changed()
        return answer
    }

    /** Copies a stream, counting bytes and stopping when cancelled. */
    fun pump(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(128 * 1024)
        while (true) {
            check()
            val n = input.read(buffer)
            if (n < 0) break
            output.write(buffer, 0, n)
            doneBytes += n
            Operations.progressed()
        }
    }
}

object Operations {
    fun interface Listener {
        fun onOperations(jobs: List<Job>)
    }

    private val main = Handler(Looper.getMainLooper())
    private val queue = Executors.newSingleThreadExecutor { r -> Thread(r, "op-queue").apply { isDaemon = true } }
    private val running = ArrayList<Job>()
    private val listeners = LinkedHashSet<Listener>()
    private var nextId = 1L
    @Volatile private var lastUpdate = 0L

    /** Set by the app: starts the foreground service while anything runs. */
    var onBusy: (() -> Unit)? = null

    /** True while an Activity's OperationWatcher is attached and showing results directly. */
    @Volatile var uiVisible = false

    fun jobs(): List<Job> = synchronized(running) { running.toList() }

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onOperations(jobs())
    }

    fun removeListener(listener: Listener) = listeners.remove(listener)

    fun changed() {
        main.post {
            val snapshot = jobs()
            listeners.toList().forEach { it.onOperations(snapshot) }
        }
    }

    /** Called once the person has seen a finished job's result. */
    fun consume(job: Job) = synchronized(running) { running.remove(job) }

    /** At most a few screen updates a second. */
    fun progressed() {
        val now = SystemClock.uptimeMillis()
        if (now - lastUpdate > 150) {
            lastUpdate = now
            changed()
        }
    }

    fun start(title: String, verb: String, work: (Job) -> Unit): Job {
        val job = synchronized(running) { Job(nextId++, title, verb).also { running.add(it) } }
        onBusy?.invoke()
        changed()
        queue.execute {
            try {
                job.check()
                work(job)
            } catch (_: Cancelled) {
                // reported below from job.cancelled
            } catch (e: Exception) {
                job.fail(job.current.ifEmpty { title }, e)
            } catch (e: OutOfMemoryError) {
                job.fail(title, IOException("Not enough memory"))
            } finally {
                job.finished = true
                changed()
            }
        }
        return job
    }
}
