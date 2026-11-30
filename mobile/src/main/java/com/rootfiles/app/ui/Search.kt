package com.rootfiles.app.ui

import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Mounts
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.ops.Cancelled
import java.io.IOException

/** Finds files and folders by name, below a starting folder. */
object Search {
    private const val MAX_DEPTH = 40

    /** True inside one of [kernel], the mount points that hold no real files. */
    fun skipped(path: String, kernel: List<String>) = kernel.any { path == it || Paths.isWithin(path, it) }

    /** With "*" or "?" the whole name must match; otherwise any name containing the text does. */
    fun matcher(query: String): (String) -> Boolean {
        val wanted = query.lowercase()
        if ('*' !in wanted && '?' !in wanted) return { it.lowercase().contains(wanted) }
        val pattern = wanted.map {
            when (it) {
                '*' -> ".*"
                '?' -> "."
                else -> Regex.escape(it.toString())
            }
        }.joinToString("")
        val regex = Regex(pattern)
        return { regex.matches(it.lowercase()) }
    }

    /** Where a link points, as a plain path, so a folder is searched only once. */
    fun resolved(entry: FileEntry): String {
        val target = entry.linkTarget
        if (target.isNullOrEmpty()) return entry.path
        val full = if (target.startsWith("/")) target else Paths.child(Paths.parent(entry.path) ?: "/", target)
        val parts = ArrayList<String>()
        for (part in full.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> parts.removeLastOrNull()
                else -> parts.add(part)
            }
        }
        return "/" + parts.joinToString("/")
    }

    fun run(start: String, query: String, stop: () -> Boolean): List<FileEntry> {
        val matches = matcher(query)
        val found = ArrayList<FileEntry>()
        val seen = HashSet<String>()
        val kernel = Mounts.kernelPoints(Mounts.read())
        fun walk(dir: String, depth: Int) {
            if (stop()) throw Cancelled()
            val children = try {
                Fs.of(dir).list(dir)
            } catch (e: IOException) {
                // the starting folder must be readable; deeper ones that aren't are passed over
                if (depth == 0) throw e
                return
            }
            // this folder's matches come first, then the folders inside it
            children.filterTo(found) { matches(it.name) }
            if (depth >= MAX_DEPTH) return
            for (child in children) {
                if (!child.isDir || skipped(child.path, kernel)) continue
                val real = if (Paths.isLocal(child.path)) resolved(child) else child.path
                if (!skipped(real, kernel) && seen.add(real)) walk(child.path, depth + 1)
            }
        }
        walk(start, 0)
        return found
    }
}
