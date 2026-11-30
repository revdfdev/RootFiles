package com.rootfiles.app.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/** Permissions, owner and links of a device path, read without a shell. */
object StatReader {
    fun stat(path: String): FileEntry? = try {
        val own = Os.lstat(path)
        var target: String? = null
        var seen = own
        if (OsConstants.S_ISLNK(own.st_mode)) {
            target = Os.readlink(path)
            seen = try { Os.stat(path) } catch (_: ErrnoException) { own }
        }
        val isDir = OsConstants.S_ISDIR(seen.st_mode)
        FileEntry(
            name = Paths.name(path),
            path = path,
            isDir = isDir,
            size = if (isDir) -1 else seen.st_size,
            modified = seen.st_mtime * 1000,
            perms = Format.perms(own.st_mode),
            owner = Ids.name(own.st_uid),
            group = Ids.name(own.st_gid),
            linkTarget = target,
        )
    } catch (e: ErrnoException) {
        // Not allowed to look: report it from what File can see, or as missing
        val file = File(path)
        if (e.errno != OsConstants.ENOENT && file.exists()) {
            FileEntry(Paths.name(path), path, file.isDirectory, file.length(), file.lastModified())
        } else {
            null
        }
    }
}
