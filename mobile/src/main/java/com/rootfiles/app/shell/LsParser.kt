package com.rootfiles.app.shell

import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Paths
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads the long listing printed by Android's "ls -lA" (toybox):
 *   drwxrwx--x  4 system cache     4096 2009-01-01 05:30 cache
 *   lrw-r--r--  1 root   root        11 2009-01-01 05:30 bin -> /system/bin
 *   crw-rw-rw-  1 root   root     1,   3 2024-05-02 10:00 null
 */
object LsParser {
    private val line = Regex(
        """^([-dlcbps?])([-rwxsStT?]{9})[.+@]?\s+(?:\d+\s+)?(\S+)\s+(\S+)\s+""" +
            """(?:(\d+),\s*(\d+)\s+|(\d+)\s+)?""" +
            """(\d{4}-\d{2}-\d{2})\s+(\d{2}:\d{2}(?::\d{2})?)(?:\.\d+)?(?:\s+([+-]\d{4}))?\s(.*)$""",
    )

    fun parse(lines: List<String>, dir: String): List<FileEntry> = lines.mapNotNull { parseLine(it, dir) }

    fun parseLine(text: String, dir: String): FileEntry? {
        val m = line.find(text) ?: return null
        val g = m.groupValues
        val type = g[1][0]
        var name = g[11]
        var target: String? = null
        if (type == 'l') {
            val arrow = name.indexOf(" -> ")
            if (arrow >= 0) {
                target = name.substring(arrow + 4)
                name = name.substring(0, arrow)
            } else {
                target = ""
            }
        }
        if (name.isEmpty() || name == "." || name == "..") return null
        // "ls -ld /some/path" prints the whole path
        val full = if (name.startsWith("/")) name else Paths.child(dir, name)
        return FileEntry(
            name = Paths.name(full),
            path = full,
            isDir = type == 'd',
            size = g[7].toLongOrNull() ?: -1,
            modified = date(g[8], g[9], g[10]),
            perms = g[2],
            owner = g[3],
            group = g[4],
            linkTarget = target,
        )
    }

    private fun date(day: String, time: String, zone: String): Long = try {
        val pattern = "yyyy-MM-dd " + (if (time.length > 5) "HH:mm:ss" else "HH:mm") + (if (zone.isEmpty()) "" else " Z")
        SimpleDateFormat(pattern, Locale.US).parse("$day $time $zone".trim())?.time ?: 0
    } catch (_: ParseException) {
        0
    }
}
