package com.rootfiles.app.ui

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.setPadding
import androidx.core.widget.doAfterTextChanged
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Format
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Ids
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.quote
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

object PropertiesDialogs {

    private class Total(var bytes: Long = 0, var files: Int = 0, var folders: Int = 0, var denied: Boolean = false)

    fun properties(context: Context, entry: FileEntry) {
        val rows = mutableListOf(
            "Name" to entry.name,
            "Location" to (Paths.parent(entry.path) ?: entry.path),
        )
        entry.linkTarget?.let { rows.add("Points to" to it) }
        rows.add("Access rights" to (entry.perms ?: "N/A"))
        rows.add("Changed" to if (entry.modified > 0) Format.fullDate(entry.modified) else "N/A")
        rows.add("Size" to "calculating…")
        if (entry.isDir) rows.add("Inside" to "calculating…")
        entry.owner?.let { rows.add("Owner" to it) }
        entry.group?.let { rows.add("Group" to it) }
        val local = Paths.isLocal(entry.path)
        if (local) rows.add("SELinux label" to "…")
        if (!entry.isDir) {
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(entry.extension)
            rows.add("Type" to (mime ?: "unknown"))
            checksums.forEach { rows.add(it to "Touch to work out") }
        }
        val (view, values) = Dialogs.table(context, rows)
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        Dialogs.builder(context).setTitle("Details")
            .setView(ScrollView(context).apply { addView(view) })
            .setPositiveButton("OK", null)
            .apply {
                if (!entry.isDir) {
                    setNeutralButton("Verify hash") { _, _ -> verifyHash(context, entry) }
                }
            }
            .setOnDismissListener { open.set(false) }
            .show()

        background({ measure(entry) { open.get() } }) { result ->
            val total = result.getOrNull() ?: Total(denied = true)
            values["Size"]?.text = if (total.denied) "not allowed to measure" else exact(total.bytes)
            values["Inside"]?.text = "${total.files} files, ${total.folders} folders"
        }
        if (local) {
            background({ contextOf(entry.path) }) { values["SELinux label"]?.text = it.getOrNull() ?: "N/A" }
        }
        for (algorithm in checksums) {
            val cell = values[algorithm] ?: continue
            val length = MessageDigest.getInstance(algorithm).digestLength * 2
            cell.setOnClickListener {
                if (cell.text.length == length) {
                    context.copyText(cell.text.toString())
                } else {
                    cell.text = "calculating…"
                    background({ Fs.of(entry.path).read(entry.path).use { checksum(it, algorithm) { open.get() } } }) {
                        cell.text = it.getOrElse { e -> e.message ?: "failed" }
                    }
                }
            }
        }
    }

    private fun exact(bytes: Long) =
        if (!Prefs.friendlySizes) Format.exact(bytes) else "${Format.size(bytes)} (${Format.exact(bytes)})"

    private fun measure(entry: FileEntry, open: () -> Boolean): Total {
        val total = Total()
        fun walk(e: FileEntry, depth: Int) {
            if (!open()) return
            if (!e.isDir) {
                total.bytes += e.size.coerceAtLeast(0)
                return
            }
            if (e.isLink || depth > 64) return
            val children = try {
                Fs.of(e.path).list(e.path)
            } catch (_: IOException) {
                total.denied = true
                return
            }
            for (child in children) {
                if (child.isDir) total.folders++ else total.files++
                walk(child, depth + 1)
            }
        }
        walk(entry, 0)
        return total
    }

    /** MD5/SHA-1 for older download pages, SHA-256/SHA-512 for checking a file hasn't been tampered with. */
    private val checksums = listOf("MD5", "SHA-1", "SHA-256", "SHA-512")

    /** Constant-time comparison of an expected hex hash against [actualHex]. */
    internal fun hashesMatch(expected: String, actualHex: String): Boolean {
        val clean = expected.trim().lowercase().replace(" ", "")
        if (clean.isEmpty()) return false
        return MessageDigest.isEqual(clean.toByteArray(Charsets.US_ASCII), actualHex.lowercase().toByteArray(Charsets.US_ASCII))
    }

    private fun verifyHash(context: Context, entry: FileEntry) {
        Dialogs.input(context, "Verify hash", "Paste MD5, SHA-1, SHA-256, or SHA-512") { pasted ->
            val expected = pasted.trim().replace(" ", "").replace(":", "")
            val isHex = expected.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            val algorithm = if (!isHex) null else when (expected.length) {
                32 -> "MD5"
                40 -> "SHA-1"
                64 -> "SHA-256"
                128 -> "SHA-512"
                else -> null
            }
            if (algorithm == null) {
                context.toast("Paste a valid MD5, SHA-1, SHA-256, or SHA-512 hex hash")
                return@input
            }
            background({ Fs.of(entry.path).read(entry.path).use { checksum(it, algorithm) } }) { result ->
                result.fold(
                    { actual ->
                        if (hashesMatch(expected, actual)) {
                            Dialogs.message(context, "$algorithm match", "The file matches the expected $algorithm checksum.")
                        } else {
                            Dialogs.message(context, "$algorithm mismatch", "Expected:\n$expected\n\nActual:\n$actual")
                        }
                    },
                    { err -> Dialogs.message(context, "Couldn't verify hash", err.message ?: "Failed") },
                )
            }
        }
    }

    /** Hex digest of [input]; stops early once [open] turns false. */
    internal fun checksum(input: InputStream, algorithm: String, open: () -> Boolean = { true }): String {
        val digest = MessageDigest.getInstance(algorithm)
        val buffer = ByteArray(128 * 1024)
        while (open()) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The SELinux label, from "ls -Zd". */
    fun contextOf(path: String): String {
        val command = "ls -Zd ${quote(path)}"
        val line = if (Root.granted) {
            Root.check(command).out.firstOrNull()
        } else {
            val p = ProcessBuilder("sh", "-c", command).start()
            p.inputStream.bufferedReader().use { it.readLine() }
        }
        return line?.split(' ')?.firstOrNull { it.count { c -> c == ':' } >= 3 } ?: throw IOException("N/A")
    }

    // --- Permissions -----------------------------------------------------------------

    fun permissions(context: Context, entries: List<FileEntry>, done: () -> Unit) {
        val start = entries.singleOrNull()?.perms ?: "rw-rw-rw-"
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16))
        }
        fun cell(text: String) = TextView(context).apply {
            this.text = text
            textSize = 13f
            gravity = android.view.Gravity.CENTER
        }
        fun row(label: String, cells: List<View>) {
            val line = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            line.addView(
                TextView(context).apply { text = label; textSize = 15f },
                LinearLayout.LayoutParams(context.dp(72), ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            cells.forEach { view ->
                val holder = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER }
                holder.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                line.addView(holder, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            box.addView(line)
        }
        row("", listOf(cell("Read"), cell("Write"), cell("Run"), cell("Special")))
        val bits = IntArray(12) { if (it < 9) 1 shl (8 - it) else 0 }
        val checks = ArrayList<Pair<CheckBox, Int>>()
        val special = listOf("Set user ID" to 0x800, "Set group ID" to 0x400, "Sticky" to 0x200)
        listOf("Owner", "Group", "Everyone").forEachIndexed { i, who ->
            val cells = (0..2).map { j -> CheckBox(context).also { checks.add(it to bits[i * 3 + j]) } }
            val extra = CheckBox(context).apply { contentDescription = special[i].first }
            checks.add(extra to special[i].second)
            row(who, cells + extra)
        }
        box.addView(cell("Extra column: set user ID, set group ID, sticky"))
        val octal = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            textSize = 18f
        }
        row("Octal", listOf(octal))
        var syncing = false
        fun current() = checks.fold(0) { acc, (b, bit) -> if (b.isChecked) acc or bit else acc }
        fun show(mode: Int, writeOctal: Boolean) {
            syncing = true
            checks.forEach { (b, bit) -> b.isChecked = mode and bit != 0 }
            if (writeOctal) octal.setText(Format.octal(mode))
            syncing = false
        }
        show(Format.mode(start), true)
        checks.forEach { (b, _) -> b.setOnCheckedChangeListener { _, _ -> if (!syncing) { syncing = true; octal.setText(Format.octal(current())); syncing = false } } }
        octal.doAfterTextChanged {
            val text = it.toString()
            if (!syncing && text.length >= 3) text.toIntOrNull(8)?.let { mode -> show(mode, false) }
        }
        val anyFolder = entries.any { it.isDir }
        val recursive = CheckBox(context).apply { text = "Apply to everything inside too" }
        val noExecute = CheckBox(context).apply { text = "Keep the files inside non-runnable"; isEnabled = false }
        recursive.setOnCheckedChangeListener { _, on -> noExecute.isEnabled = on }
        if (anyFolder) {
            box.addView(recursive)
            box.addView(noExecute)
        }
        Dialogs.builder(context).setTitle(entries.singleOrNull()?.name ?: "Access rights")
            .setView(ScrollView(context).apply { addView(box) })
            .setPositiveButton("OK") { _, _ ->
                val mode = current()
                val all = anyFolder && recursive.isChecked
                val spare = noExecute.isChecked
                background({ entries.forEach { chmod(it, mode, all && it.isDir, spare) } }) { result ->
                    result.fold(
                        { context.toast("Access rights updated") },
                        {
                            Dialogs.message(
                                context, "Couldn't change access rights",
                                "${it.message}\n\nPhone storage and memory cards usually refuse this kind of change.",
                            )
                        },
                    )
                    done()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun chmodScript(path: String, mode: Int, recursive: Boolean, noChildExecute: Boolean): String {
        val folder = Format.octal(mode)
        val word = quote(path)
        return when {
            !recursive -> "chmod $folder $word"
            !noChildExecute -> "chmod -R $folder $word"
            else -> {
                // child files get the same permissions with every "x" taken away
                val file = Format.octal(Format.mode(Format.perms(mode).replace('x', '-')))
                "find $word -type d -exec chmod $folder {} + && find $word -type f -exec chmod $file {} +"
            }
        }
    }

    private fun chmod(entry: FileEntry, mode: Int, recursive: Boolean, noChildExecute: Boolean) {
        if (!Paths.isLocal(entry.path)) throw IOException("Permissions can only be changed on this device")
        if (Root.granted) {
            Root.check(chmodScript(entry.path, mode, recursive, noChildExecute))
            return
        }
        if (recursive) throw IOException("Changing a whole folder needs root access")
        try {
            Os.chmod(entry.path, mode)
        } catch (e: ErrnoException) {
            throw IOException("${entry.name}: ${e.message}")
        }
        if (Os.stat(entry.path).st_mode and 0xfff != mode) throw IOException("${entry.name} kept its old access rights")
    }

    // --- Owner and SELinux context ---------------------------------------------------

    fun owner(context: Context, entries: List<FileEntry>, done: () -> Unit) {
        background({
            val apps = context.packageManager.getInstalledApplications(0)
                .map { Ids.name(it.uid) to context.packageManager.getApplicationLabel(it).toString() }
                .filter { it.first.contains("_a") }
            val system = Ids.system.values.map { it to it }
            system + apps.distinctBy { it.first }.sortedBy { it.second.lowercase() }.map { it.first to "${it.first} (${it.second})" }
        }) { result ->
            val known = result.getOrDefault(Ids.system.values.map { it to it }).toMutableList()
            val first = entries.singleOrNull()
            fun spinner(current: String?): Spinner {
                val list = if (current != null && known.none { it.first == current }) listOf(current to current) + known else known
                return Spinner(context).apply {
                    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, list.map { it.second })
                    tag = list
                    setSelection(list.indexOfFirst { it.first == current }.coerceAtLeast(0))
                }
            }
            fun label(text: String) = TextView(context).apply { this.text = text; textSize = 14f }
            val owner = spinner(first?.owner)
            val group = spinner(first?.group)
            val recursive = CheckBox(context).apply { text = "Apply to everything inside too" }
            val box = Dialogs.column(context, label("Owner"), owner, label("Group"), group)
            if (entries.any { it.isDir }) box.addView(recursive)
            box.setPadding(context.dp(24))
            @Suppress("UNCHECKED_CAST")
            fun picked(s: Spinner) = (s.tag as List<Pair<String, String>>)[s.selectedItemPosition].first
            Dialogs.builder(context).setTitle("Owner and group").setView(box)
                .setPositiveButton("OK") { _, _ ->
                    val o = picked(owner)
                    val g = picked(group)
                    val all = recursive.isChecked
                    runRoot(context, "Owner and group updated", done) {
                        entries.forEach { chown(it.path, o, g, all && it.isDir) }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    fun chownScript(path: String, owner: String, group: String, recursive: Boolean) =
        "chown ${if (recursive) "-R " else ""}${quote("$owner:$group")} ${quote(path)}"

    /** Tries the names first, then their numbers when the system doesn't know a name. */
    private fun chown(path: String, owner: String, group: String, recursive: Boolean) {
        val first = Root.run(chownScript(path, owner, group, recursive))
        if (first.ok) return
        val o = Ids.number(owner)
        val g = Ids.number(group)
        val unknown = first.err.any { it.contains("unknown", ignoreCase = true) || it.contains("bad ", ignoreCase = true) }
        if (!unknown || o == null || g == null) throw IOException(first.message)
        Root.check(chownScript(path, o.toString(), g.toString(), recursive))
    }

    fun seContext(context: Context, entries: List<FileEntry>, done: () -> Unit) {
        Dialogs.confirm(
            context, "Take care",
            "A wrong label on a system file can stop the phone from starting. Change labels anyway?",
            "Change anyway",
        ) {
            background({ contextOf(entries.first().path) }) { current ->
                val (view, edit) = Dialogs.field(context, "SELinux label", current.getOrDefault(""))
                val recursive = CheckBox(context).apply { text = "Apply to everything inside too" }
                recursive.setPadding(context.dp(8), 0, 0, 0)
                val box = Dialogs.column(context, view)
                if (entries.any { it.isDir }) {
                    box.addView(recursive, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(20) })
                }
                fun flag(e: FileEntry) = if (recursive.isChecked && e.isDir) "-R " else ""
                Dialogs.builder(context).setTitle("SELinux label").setView(box)
                    .setPositiveButton("OK") { _, _ ->
                        val value = edit.text.toString().trim()
                        if (value.isEmpty()) {
                            context.toast("Type a label first")
                        } else {
                            runRoot(context, "SELinux label updated", done) {
                                entries.forEach { Root.check("chcon ${flag(it)}${quote(value)} ${quote(it.path)}") }
                            }
                        }
                    }
                    .setNeutralButton("Restore default") { _, _ ->
                        runRoot(context, "SELinux label updated", done) {
                            entries.forEach { Root.check("restorecon ${flag(it)}${quote(it.path)}") }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun runRoot(context: Context, success: String, done: () -> Unit, work: () -> Unit) {
        background(work) { result ->
            result.fold(
                { context.toast(success) },
                { Dialogs.message(context, "Error", it.message ?: "The change failed") },
            )
            done()
        }
    }

    fun textColour(context: Context) = context.themeColor(android.R.attr.textColorPrimary)
}
