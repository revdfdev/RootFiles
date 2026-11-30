package com.rootfiles.app.fs

import android.os.StatFs
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.quote
import java.io.File
import java.io.IOException

data class Mount(val device: String, val point: String, val type: String, val options: String) {
    val readOnly get() = !options.startsWith("rw")
}

object Mounts {
    fun parse(lines: List<String>): List<Mount> = lines.mapNotNull {
        val f = it.split(' ')
        if (f.size < 4) null else Mount(unescape(f[0]), unescape(f[1]), f[2], f[3])
    }

    private fun unescape(s: String) = s.replace("\\040", " ").replace("\\011", "\t").replace("\\134", "\\")

    fun read(): List<Mount> {
        val lines = try {
            if (Root.granted) Root.run("cat /proc/mounts").out else File("/proc/mounts").readLines()
        } catch (_: IOException) {
            emptyList()
        }
        return parse(lines)
    }

    /** The file system holding a path: the longest mount point that contains it. */
    fun find(path: String, mounts: List<Mount>): Mount? =
        mounts.filter { it.point == "/" || Paths.isWithin(path, it.point) }
            .reduceOrNull { best, next -> if (next.point.length >= best.point.length) next else best }

    /** Offered where it can do something: a read-only mount, or one this app opened earlier. */
    fun offersRemount(mount: Mount, opened: Set<String>) = mount.readOnly || mount.point in opened

    /** Kernel file systems that hold no files of the person's own. */
    private val kernelTypes = setOf(
        "proc", "sysfs", "devtmpfs", "devpts", "debugfs", "tracefs", "cgroup", "cgroup2", "configfs",
        "securityfs", "selinuxfs", "bpf", "pstore", "functionfs",
    )

    fun kernelPoints(mounts: List<Mount>): List<String> = mounts.filter { it.type in kernelTypes }.map { it.point }

    fun remountCommand(mount: Mount, readWrite: Boolean) =
        "mount -o ${if (readWrite) "rw" else "ro"},remount ${quote(mount.point)}"

    /** Used and free bytes, or null when the system won't say. */
    fun space(path: String): Pair<Long, Long>? = try {
        val s = StatFs(path)
        val used = s.totalBytes - s.freeBytes
        if (s.totalBytes <= 0) null else used to s.availableBytes
    } catch (_: IllegalArgumentException) {
        null
    }
}
