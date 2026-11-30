package com.rootfiles.app.fs

/** One row in a folder listing. */
data class FileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    /** Bytes, or -1 when unknown. */
    val size: Long = -1,
    /** Milliseconds since 1970, or 0 when unknown. */
    val modified: Long = 0,
    /** Nine characters such as "rwxr-x--x", or null when unknown. */
    val perms: String? = null,
    val owner: String? = null,
    val group: String? = null,
    val linkTarget: String? = null,
) {
    val isLink get() = linkTarget != null
    val isParent get() = name == PARENT

    val extension: String
        get() {
            val dot = name.lastIndexOf('.')
            return if (isDir || dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
        }

    companion object {
        const val PARENT = ".."
        fun parent(path: String) = FileEntry(PARENT, path, isDir = true)
    }
}
