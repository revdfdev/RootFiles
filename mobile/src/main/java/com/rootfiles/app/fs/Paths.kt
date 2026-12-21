package com.rootfiles.app.fs

/**
 * Path helpers for the three kinds of location:
 *  - device paths: "/system/etc"
 *  - network shares: "smb://<server id>/<share>/folder"
 *  - inside an archive: "arc:///sdcard/a.zip!/folder"
 */
object Paths {
    /** Android answers "/dev/null" while shared storage isn't ready yet. */
    fun sharedStorage(): String = android.os.Environment.getExternalStorageDirectory().absolutePath
        .takeUnless { it == "/dev/null" } ?: "/storage/emulated/0"

    const val SMB = "smb://"
    const val SFTP = "sftp://"
    const val FTP = "ftp://"
    const val WEBDAV = "dav://"
    const val SAF = "saf://"
    const val ARCHIVE = "arc://"
    const val ARCHIVE_SEP = "!/"

    fun isSmb(path: String) = path.startsWith(SMB)
    fun isSftp(path: String) = path.startsWith(SFTP)
    fun isFtp(path: String) = path.startsWith(FTP)
    fun isWebDav(path: String) = path.startsWith(WEBDAV)
    fun isNetwork(path: String) = isSmb(path) || isSftp(path) || isFtp(path) || isWebDav(path)
    fun isSaf(path: String) = path.startsWith(SAF)
    fun isArchive(path: String) = path.startsWith(ARCHIVE)
    fun isLocal(path: String) = path.startsWith("/")

    /** The scheme prefix for a network path, or null when [path] is not a network path. */
    fun networkScheme(path: String): String? = when {
        isSmb(path) -> SMB
        isSftp(path) -> SFTP
        isFtp(path) -> FTP
        isWebDav(path) -> WEBDAV
        else -> null
    }

    /** The saved server id from a network path, or null. */
    fun networkServerId(path: String): String? {
        val scheme = networkScheme(path) ?: return null
        return path.removePrefix(scheme).trim('/').substringBefore('/').ifEmpty { null }
    }

    fun safRoot(id: String) = "$SAF$id"

    /** The saved SAF tree id and the relative path inside it ("" is the top). */
    fun splitSaf(path: String): Pair<String, String> {
        val rest = path.removePrefix(SAF).trim('/')
        val slash = rest.indexOf('/')
        return if (slash < 0) rest to "" else rest.substring(0, slash) to rest.substring(slash + 1)
    }

    fun archiveRoot(file: String) = "$ARCHIVE$file$ARCHIVE_SEP"

    /** The archive file and the folder or entry inside it ("" is the top). */
    fun splitArchive(path: String): Pair<String, String> {
        val rest = path.removePrefix(ARCHIVE)
        val at = rest.lastIndexOf(ARCHIVE_SEP)
        return if (at < 0) rest to "" else rest.substring(0, at) to rest.substring(at + ARCHIVE_SEP.length).trim('/')
    }

    fun child(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

    fun name(path: String): String {
        if (isArchive(path)) {
            val (file, inner) = splitArchive(path)
            return if (inner.isEmpty()) name(file) else inner.substringAfterLast('/')
        }
        val trimmed = path.trimEnd('/')
        return if (trimmed.isEmpty()) "/" else trimmed.substringAfterLast('/')
    }

    /** The containing folder, or null at the top of a location. */
    fun parent(path: String): String? {
        if (isArchive(path)) {
            val (file, inner) = splitArchive(path)
            return when {
                inner.isEmpty() -> parent(file)
                '/' !in inner -> archiveRoot(file)
                else -> archiveRoot(file) + inner.substringBeforeLast('/')
            }
        }
        if (isSmb(path)) {
            val rest = path.removePrefix(SMB).trimEnd('/')
            // server/share is the top of a share
            return if (rest.count { it == '/' } < 2) null else SMB + rest.substringBeforeLast('/')
        }
        val netScheme = networkScheme(path)
        if (netScheme != null) {
            val rest = path.removePrefix(netScheme).trimEnd('/')
            // <id> is the top of an SFTP/FTP/WebDAV server
            return if ('/' !in rest) null else netScheme + rest.substringBeforeLast('/')
        }
        if (isSaf(path)) {
            val (id, inner) = splitSaf(path)
            return when {
                inner.isEmpty() -> null
                '/' !in inner -> safRoot(id)
                else -> "$SAF$id/${inner.substringBeforeLast('/')}"
            }
        }
        val trimmed = path.trimEnd('/')
        if (trimmed.isEmpty()) return null
        return trimmed.substringBeforeLast('/').ifEmpty { "/" }
    }

    /** True when [path] is [dir] or lies inside it. */
    fun isWithin(path: String, dir: String): Boolean {
        val d = dir.trimEnd('/')
        val p = path.trimEnd('/')
        return p == d || p.startsWith("$d/")
    }

    /** A file name a person typed: no separators, not "." or "..". */
    fun isValidName(name: String) = name.isNotBlank() && '/' !in name && '\u0000' !in name && name != "." && name != ".."

    /** A file name from a remote share or document provider: also rejects backslashes. */
    fun isSafeEntryName(name: String) = isValidName(name) && '\\' !in name
}
