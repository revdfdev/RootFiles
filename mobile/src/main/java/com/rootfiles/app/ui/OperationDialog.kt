package com.rootfiles.app.ui

import android.os.SystemClock
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.Format
import com.rootfiles.app.ops.Answer
import com.rootfiles.app.ops.Job
import com.rootfiles.app.ops.Operations
import com.rootfiles.app.ops.Question
import com.rootfiles.app.theme.dp

/** Shows progress, questions and results of the running file operations on one screen. */
class OperationWatcher(
    private val activity: AppCompatActivity,
    private val onFinished: (Job) -> Unit,
) : Operations.Listener {
    private val hidden = HashSet<Long>()
    private var progress: AlertDialog? = null
    private var progressJob = 0L
    private var bar: LinearProgressIndicator? = null
    private var current: TextView? = null
    private var details: TextView? = null
    private var asking: Question? = null
    private var question: AlertDialog? = null

    fun start() {
        Operations.uiVisible = true
        Operations.addListener(this)
    }

    fun showAll() {
        hidden.clear()
        Operations.changed()
    }

    fun stop() {
        Operations.uiVisible = false
        Operations.removeListener(this)
        closeProgress()
        question?.setOnDismissListener(null)
        question?.dismiss()
        question = null
        asking = null
    }

    override fun onOperations(jobs: List<Job>) {
        jobs.filter { it.finished }.forEach { finished(it) }
        val active = jobs.filterNot { it.finished }
        val waiting = active.firstOrNull { it.question != null }
        if (waiting != null) {
            closeProgress()
            ask(waiting.question ?: return)
            return
        }
        val job = active.firstOrNull { it.id !in hidden }
        if (job == null) {
            closeProgress()
            return
        }
        if (progressJob != job.id) closeProgress()
        // very quick jobs finish without flashing a window
        if (progress == null) {
            if (SystemClock.elapsedRealtime() - job.startedAt < 350) {
                activity.window.decorView.postDelayed({ if (!job.finished) Operations.changed() }, 400)
                return
            }
            open(job)
        }
        update(job)
    }

    private fun open(job: Job) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24))
        }
        current = TextView(activity).apply { textSize = 15f; maxLines = 2 }
        bar = LinearProgressIndicator(activity).apply { max = 1000 }
        details = TextView(activity).apply { textSize = 13f; setPadding(0, activity.dp(12), 0, 0) }
        box.addView(current)
        box.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(12) })
        box.addView(details)
        progressJob = job.id
        progress = Dialogs.builder(activity).setTitle(job.title).setView(box).setCancelable(false)
            .setPositiveButton("Hide") { _, _ ->
                hidden.add(job.id)
                progress = null
            }
            .setNegativeButton("Cancel") { _, _ ->
                job.cancel()
                hidden.add(job.id)
                progress = null
                activity.toast("Stopping…")
            }
            .show()
    }

    private fun update(job: Job) {
        current?.text = job.current
        bar?.setProgressCompat((job.fraction * 1000).toInt(), false)
        val elapsed = SystemClock.elapsedRealtime() - job.startedAt
        val lines = ArrayList<String>()
        if (job.totalBytes > 0) {
            lines.add("${Format.size(job.doneBytes)} of ${Format.size(job.totalBytes)}")
        } else if (job.totalItems > 0) {
            lines.add("${job.doneItems} of ${job.totalItems} items")
        }
        lines.add("Running for ${clock(elapsed)}")
        if (job.fraction > 0.02f && elapsed > 1500) {
            lines.add("About ${clock((elapsed / job.fraction - elapsed).toLong())} left")
        }
        details?.text = lines.joinToString("\n")
    }

    private fun clock(millis: Long): String {
        val s = millis / 1000
        return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    private fun closeProgress() {
        progress?.dismiss()
        progress = null
        progressJob = 0
    }

    private fun ask(q: Question) {
        if (asking === q) return
        asking = q
        val forAll = CheckBox(activity).apply { text = "Same choice for every clash" }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), 0)
        }
        box.addView(TextView(activity).apply { text = q.message; textSize = 15f })
        box.addView(forAll)
        val builder = Dialogs.builder(activity).setTitle("Already there").setView(box).setCancelable(false)
        var dialog: AlertDialog? = null
        for (choice in q.choices) {
            val button = com.google.android.material.button.MaterialButton(
                activity, null, com.google.android.material.R.attr.borderlessButtonStyle,
            )
            button.text = when (choice) {
                Answer.REPLACE -> "Replace"
                Answer.MERGE -> "Merge"
                Answer.SKIP -> "Skip"
                Answer.CANCEL -> "Cancel"
            }
            button.isAllCaps = false
            button.setOnClickListener {
                q.reply.complete(choice to forAll.isChecked)
                asking = null
                dialog?.dismiss()
                question = null
            }
            box.addView(button)
        }
        dialog = builder.show()
        question = dialog
    }

    private fun finished(job: Job) {
        Operations.consume(job)
        if (progressJob == job.id) closeProgress()
        hidden.remove(job.id)
        val password = job.needsPassword
        val errors = synchronized(job.errors) { job.errors.toList() }
        when {
            password != null -> Dialogs.input(
                activity, "Locked archive", "Password for the archive", ok = "OK", password = true,
            ) { entered ->
                ArchiveFs.setPassword(password, entered)
                job.retry?.invoke()
            }
            job.cancelled -> activity.toast("${job.verb} cancelled")
            errors.isNotEmpty() -> Dialogs.message(activity, "${job.verb} failed", errors.take(12).joinToString("\n\n"))
            job.skipped > 0 -> activity.toast("${job.verb} finished, ${job.skipped} skipped")
            else -> activity.toast("${job.verb} successful")
        }
        onFinished(job)
    }
}
