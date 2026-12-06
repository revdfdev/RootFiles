package com.rootfiles.app.shell

import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Paths
import java.io.ByteArrayOutputStream
import java.io.IOException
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

    /**
     * The entries of [dir], read with the shell commands [run] runs. "ls -b" escapes names, so each
     * name is one line and only those names become entries. Link targets aren't escaped: a line
     * break in one adds lines that can repeat a real name with made-up details, so a name with more
     * than one line of details gets them from "stat", which prints no names.
     */
    @Throws(IOException::class)
    fun list(dir: String, run: (String) -> ShellResult): List<FileEntry> {
        val inside = if (dir.endsWith("/")) dir else "$dir/"
        val names = run("toybox ls -1Ab ${quote(inside)}")
        // "ls" reports entries it can't read on stderr but still lists the rest
        if (!names.ok && names.out.isEmpty()) throw IOException(names.message)
        val wanted = names.out.map(::decode)
        // lines for names not in [wanted] are new since, or made up; a name without lines is gone
        val details = run("toybox ls -lAb ${quote(inside)}").out.mapNotNull { parseLine(it, dir) }.groupBy { it.name }
        val doubtful = wanted.filter { (details[it]?.size ?: 0) > 1 }
        if (doubtful.isEmpty()) return wanted.mapNotNull { details[it]?.single() }
        val checked = statEach(inside, dir, doubtful, run)
        // which link's target ran over into the other lines can't be told, so no target is shown;
        // a name "stat" can't check is still there, only its details are unknown
        return wanted.mapNotNull { name ->
            checked[name] ?: details[name]?.singleOrNull()
                ?: FileEntry(name, Paths.child(dir, name), isDir = false).takeIf { name in doubtful }
        }.map { if (it.isLink) it.copy(linkTarget = "") else it }
    }

    private fun statEach(inside: String, dir: String, names: List<String>, run: (String) -> ShellResult): Map<String, FileEntry> {
        val words = names.joinToString(" ") { quote(it) }
        // one line per name, "-" for one that is gone; in a subshell, so the root shell stays where it was
        val lines = run(
            "(cd ${quote(inside)} && for f in $words; do " +
                "toybox stat -c '%A %h %U %G %s %Y' -- \"\$f\" 2>/dev/null || echo -; done)",
        ).out
        if (lines.size != names.size) return emptyMap()
        return names.zip(lines).mapNotNull { (name, line) -> fromStat(name, line, dir)?.let { name to it } }.toMap()
    }

    private val statLine = Regex("""^([-dlcbps?])([-rwxsStT?]{9})\S*\s+\d+\s+(\S+)\s+(\S+)\s+(\d+)\s+(\d+)$""")

    private fun fromStat(name: String, line: String, dir: String): FileEntry? {
        val g = statLine.find(line)?.groupValues ?: return null
        val type = g[1][0]
        return FileEntry(
            name = name,
            path = Paths.child(dir, name),
            isDir = type == 'd',
            size = if (type == 'c' || type == 'b') -1 else g[5].toLong(),
            modified = g[6].toLong() * 1000,
            perms = g[2],
            owner = g[3],
            group = g[4],
            linkTarget = if (type == 'l') "" else null,
        )
    }

    /** Undoes the escapes "ls -b" puts in names: "\\ ", "\\n", "\\001" and the like. */
    fun decode(escaped: String): String {
        if ('\\' !in escaped) return escaped
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < escaped.length) {
            val slash = escaped.indexOf('\\', i).let { if (it < 0) escaped.length else it }
            bytes.write(escaped.substring(i, slash).toByteArray())
            if (slash >= escaped.length - 1) {
                if (slash < escaped.length) bytes.write('\\'.code)
                break
            }
            val next = escaped[slash + 1]
            i = slash + 2
            val control = controls[next]
            when {
                next in '0'..'7' -> {
                    var value = next - '0'
                    repeat(2) {
                        if (i < escaped.length && escaped[i] in '0'..'7') value = value * 8 + (escaped[i++] - '0')
                    }
                    bytes.write(value)
                }
                control != null -> bytes.write(control.code)
                else -> bytes.write(next.toString().toByteArray())
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private val controls = mapOf(
        'a' to '\u0007', 'b' to '\b', 'e' to '\u001b', 'f' to '\u000c', 'n' to '\n', 'r' to '\r', 't' to '\t', 'v' to '\u000b',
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
        name = decode(name)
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
