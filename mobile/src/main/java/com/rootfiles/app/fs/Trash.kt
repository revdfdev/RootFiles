package com.rootfiles.app.fs

import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TrashItem(
    val id: String,
    val name: String,
    val originalPath: String,
    val deletedAt: String,
    val file: File,
    val infoFile: File,
    val isDir: Boolean = false,
)

/**
 * Freedesktop.org Trash specification (v1.0) implementation for shared storage:
 *  - `<root>/files/<id>` holds the trashed file or folder
 *  - `<root>/info/<id>.trashinfo` holds `[Trash Info]`, percent-encoded `Path=`, and `DeletionDate=`
 */
object Trash {
    private const val HEADER = "[Trash Info]"
    private const val TRASH_DIR = ".Trash"
    private const val MAX_TRASHINFO_BYTES = 16L * 1024

    fun rootDir(storage: String = Paths.sharedStorage()): File = File(storage, TRASH_DIR)

    fun canTrash(path: String, storage: String = Paths.sharedStorage()): Boolean {
        if (!Paths.isLocal(path)) return false
        val root = rootDir(storage).absolutePath
        if (!Paths.isWithin(path, storage)) return false
        if (Paths.isWithin(path, root)) return false
        return path.trimEnd('/') != storage.trimEnd('/')
    }

    /** Encodes a filesystem path per freedesktop.org Trash spec (RFC 3986, preserving `/`). */
    internal fun encodePath(path: String): String {
        val sb = StringBuilder(path.length)
        for (b in path.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            val unreserved = c == '/'.code ||
                c in 'A'.code..'Z'.code ||
                c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) sb.append(c.toChar()) else sb.append("%%%02X".format(c))
        }
        return sb.toString()
    }

    internal fun decodePath(encoded: String): String =
        URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")

    internal fun formatTrashInfo(originalPath: String, nowMillis: Long = System.currentTimeMillis()): String {
        val date = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(nowMillis))
        return "$HEADER\nPath=${encodePath(originalPath)}\nDeletionDate=$date\n"
    }

    internal fun parseTrashInfo(text: String): Pair<String, String>? {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return null
        var path: String? = null
        var date = ""
        for (line in lines.drop(1)) {
            when {
                line.startsWith("Path=") -> path = runCatching { decodePath(line.removePrefix("Path=").trim()) }.getOrNull()
                line.startsWith("DeletionDate=") -> date = line.removePrefix("DeletionDate=").trim()
            }
        }
        val orig = path?.takeIf { it.startsWith("/") && '\u0000' !in it } ?: return null
        return orig to date
    }

    fun trash(path: String, trashRoot: File = rootDir()): TrashItem {
        val src = File(path)
        if (!src.exists() && !java.nio.file.Files.isSymbolicLink(src.toPath())) {
            throw IOException("File not found: ${src.name}")
        }
        val filesDir = File(trashRoot, "files").apply { if (!exists() && !mkdirs()) throw IOException("Could not create Trash") }
        val infoDir = File(trashRoot, "info").apply { if (!exists() && !mkdirs()) throw IOException("Could not create Trash info") }

        val id = uniqueId(filesDir, infoDir, src.name)
        val dest = File(filesDir, id)
        val info = File(infoDir, "$id.trashinfo")

        // Per freedesktop.org spec, write .trashinfo before moving the file into files/
        info.writeText(formatTrashInfo(src.absolutePath), Charsets.UTF_8)
        if (!src.renameTo(dest)) {
            info.delete()
            throw IOException("Could not move ${src.name} to Trash")
        }
        val (_, date) = parseTrashInfo(info.readText(Charsets.UTF_8)) ?: (src.absolutePath to "")
        return TrashItem(id, src.name, src.absolutePath, date, dest, info, isDir = dest.isDirectory)
    }

    private fun uniqueId(filesDir: File, infoDir: File, baseName: String): String {
        val safe = baseName.ifBlank { "item" }
        var candidate = safe
        var n = 2
        while (File(filesDir, candidate).exists() || File(infoDir, "$candidate.trashinfo").exists()) {
            candidate = "$safe.$n"
            n++
        }
        return candidate
    }

    fun count(trashRoot: File = rootDir()): Int =
        File(trashRoot, "info").list { _, name -> name.endsWith(".trashinfo") }?.size ?: 0

    fun list(trashRoot: File = rootDir()): List<TrashItem> {
        val filesDir = File(trashRoot, "files")
        val infoDir = File(trashRoot, "info")
        if (!infoDir.isDirectory) return emptyList()
        return infoDir.listFiles { f -> f.isFile && f.name.endsWith(".trashinfo") }
            .orEmpty()
            .mapNotNull { info ->
                if (info.length() > MAX_TRASHINFO_BYTES) return@mapNotNull null
                val id = info.name.removeSuffix(".trashinfo")
                if (!Paths.isSafeEntryName(id)) return@mapNotNull null
                val data = File(filesDir, id)
                if (!data.exists() && !java.nio.file.Files.isSymbolicLink(data.toPath())) return@mapNotNull null
                val parsed = runCatching { parseTrashInfo(info.readText(Charsets.UTF_8)) }.getOrNull() ?: return@mapNotNull null
                val (orig, date) = parsed
                TrashItem(id, Paths.name(orig), orig, date, data, info, isDir = data.isDirectory)
            }
            .sortedByDescending { it.deletedAt }
    }

    fun restore(item: TrashItem, trashRoot: File = rootDir(), allowedRoot: File = trashRoot.parentFile ?: trashRoot) {
        val rootPath = trashRoot.canonicalPath
        val allowedPath = allowedRoot.canonicalPath
        val target = File(item.originalPath)
        val targetCanonical = target.canonicalPath
        if (!Paths.isWithin(targetCanonical, allowedPath) || Paths.isWithin(targetCanonical, rootPath)) {
            throw IOException("Refusing to restore outside storage or into Trash")
        }
        if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) {
            throw IOException("${target.name} already exists at its original location")
        }
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        if (!item.file.renameTo(target)) throw IOException("Could not restore ${item.name}")
        item.infoFile.delete()
    }

    fun deletePermanently(item: TrashItem) {
        if (item.file.exists() || java.nio.file.Files.isSymbolicLink(item.file.toPath())) {
            LocalFs.delete(item.file.absolutePath)
        }
        item.infoFile.delete()
    }

    fun empty(trashRoot: File = rootDir()) {
        list(trashRoot).forEach { deletePermanently(it) }
        File(trashRoot, "files").listFiles()?.forEach { LocalFs.delete(it.absolutePath) }
        File(trashRoot, "info").listFiles()?.forEach { it.delete() }
    }
}
