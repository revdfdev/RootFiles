package com.rootfiles.app.fs

import android.text.format.Formatter
import com.rootfiles.app.App
import java.text.Collator
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Text shown in the list, written the way Android's own apps write it. */
object Format {
    fun size(bytes: Long, friendly: Boolean = true): String =
        if (friendly) Formatter.formatShortFileSize(App.instance, bytes) else exact(bytes)

    fun exact(bytes: Long): String = String.format(Locale.getDefault(), "%,d B", bytes)

    fun listDate(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

    fun fullDate(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM).format(Date(millis))

    /** Nine permission characters from a Unix mode, including set-uid, set-gid and sticky. */
    fun perms(mode: Int): String {
        val out = CharArray(9)
        for (i in 0..8) out[i] = if (mode and (1 shl (8 - i)) != 0) "rwx"[i % 3] else '-'
        if (mode and 0x800 != 0) out[2] = if (out[2] == 'x') 's' else 'S'
        if (mode and 0x400 != 0) out[5] = if (out[5] == 'x') 's' else 'S'
        if (mode and 0x200 != 0) out[8] = if (out[8] == 'x') 't' else 'T'
        return String(out)
    }

    /** The Unix mode for a nine-character permission string. */
    fun mode(perms: String): Int {
        var mode = 0
        for (i in 0..8) {
            val c = perms.getOrElse(i) { '-' }
            if (c != '-' && c != 'S' && c != 'T') mode = mode or (1 shl (8 - i))
        }
        if (perms.getOrNull(2)?.lowercaseChar() == 's') mode = mode or 0x800
        if (perms.getOrNull(5)?.lowercaseChar() == 's') mode = mode or 0x400
        if (perms.getOrNull(8)?.lowercaseChar() == 't') mode = mode or 0x200
        return mode
    }

    fun octal(mode: Int): String = Integer.toOctalString(mode).padStart(if (mode > 511) 4 else 3, '0')
}

/** Android user and group names for numeric ids. */
object Ids {
    val system: Map<Int, String> = linkedMapOf(
        0 to "root", 1000 to "system", 1001 to "radio", 1002 to "bluetooth", 1003 to "graphics",
        1004 to "input", 1005 to "audio", 1006 to "camera", 1007 to "log", 1008 to "compass",
        1009 to "mount", 1010 to "wifi", 1011 to "adb", 1012 to "install", 1013 to "media",
        1014 to "dhcp", 1015 to "sdcard_rw", 1016 to "vpn", 1017 to "keystore", 1018 to "usb",
        1019 to "drm", 1020 to "mdnsr", 1021 to "gps", 1023 to "media_rw", 1024 to "mtp",
        1028 to "sdcard_r", 2000 to "shell", 2001 to "cache", 2002 to "diag",
        3001 to "net_bt_admin", 3002 to "net_bt", 3003 to "inet", 3004 to "net_raw",
        3005 to "net_admin", 3006 to "net_bw_stats", 3007 to "net_bw_acct", 3008 to "net_bt_stack",
        9998 to "misc", 9999 to "nobody",
    )

    /** The number behind a name such as "system" or "u0_a123", or null. */
    fun number(name: String): Int? {
        system.entries.firstOrNull { it.value == name }?.let { return it.key }
        Regex("""u(\d+)_a(\d+)""").matchEntire(name)?.destructured?.let { (user, app) ->
            return user.toInt() * 100_000 + 10_000 + app.toInt()
        }
        Regex("""u(\d+)_i(\d+)""").matchEntire(name)?.destructured?.let { (user, app) ->
            return user.toInt() * 100_000 + 99_000 + app.toInt()
        }
        Regex("""all_a(\d+)""").matchEntire(name)?.destructured?.let { (app) -> return 50_000 + app.toInt() }
        return name.toIntOrNull()
    }

    fun name(id: Int): String {
        val app = id % 100_000
        val user = id / 100_000
        if (app < 10_000) {
            val known = system[app] ?: return id.toString()
            return if (user != 0) "u${user}_$known" else known
        }
        return when {
            app >= 99_000 -> "u${user}_i${app - 99_000}"
            user == 0 && app >= 50_000 -> "all_a${app - 50_000}"
            else -> "u${user}_a${app - 10_000}"
        }
    }
}

enum class SortOrder(val key: String, val label: String) {
    NAME_ASC("name.up", "Name A to Z"),
    DATE_ASC("date.up", "Oldest first"),
    SIZE_ASC("size.up", "Smallest first"),
    TYPE_ASC("type.up", "File type"),
    NAME_DESC("name.down", "Name Z to A"),
    DATE_DESC("date.down", "Newest first"),
    SIZE_DESC("size.down", "Largest first");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: NAME_ASC
    }
}

/** The ".." row stays on top; equal items are ordered by name, in the chosen direction. */
class EntryComparator(order: SortOrder, foldersFirst: Boolean) : Comparator<FileEntry> {
    private val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    private val byName = Comparator<FileEntry> { a, b -> collator.compare(a.name, b.name) }

    private val chosen: Comparator<FileEntry> = when (order) {
        SortOrder.NAME_ASC, SortOrder.NAME_DESC -> byName
        SortOrder.DATE_ASC, SortOrder.DATE_DESC -> compareBy<FileEntry> { it.modified }.then(byName)
        // a folder's size isn't known, so folders count as empty
        SortOrder.SIZE_ASC, SortOrder.SIZE_DESC ->
            compareBy<FileEntry> { if (it.isDir) -1L else it.size }.then(byName)
        SortOrder.TYPE_ASC -> compareBy<FileEntry> { if (it.isDir) "" else "." + it.extension }.then(byName)
    }.let {
        val descending = order == SortOrder.NAME_DESC || order == SortOrder.DATE_DESC || order == SortOrder.SIZE_DESC
        if (descending) it.reversed() else it
    }

    private val all: Comparator<FileEntry> =
        compareBy<FileEntry> { !it.isParent }.then(if (foldersFirst) compareBy<FileEntry> { !it.isDir }.then(chosen) else chosen)

    override fun compare(a: FileEntry, b: FileEntry): Int = all.compare(a, b)
}
