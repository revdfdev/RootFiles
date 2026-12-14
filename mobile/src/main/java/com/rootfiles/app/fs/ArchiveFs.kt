package com.rootfiles.app.fs

import android.os.storage.StorageManager
import com.rootfiles.app.App
import com.rootfiles.app.ops.ArchiveKind
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** Thrown when an archive needs a password, or the one given is wrong. */
class PasswordRequired(val archive: String) : IOException("This archive is locked")

/** Read-only browsing inside zip, tar, rar and 7z files. */
object ArchiveFs : FileSystem {
    private const val BLOCK = 64 * 1024
    internal const val MAX_CACHED_INDEXES = 16
    internal const val MAX_CACHED_PASSWORDS = 16
    internal const val MAX_UNPACKED_DIRS = 4

    private class Index(val stamp: String, val file: File, val entries: Map<String, FileEntry>)

    private val cache = lruMap<String, Index>(MAX_CACHED_INDEXES)
    private val passwords = lruMap<String, CharArray>(MAX_CACHED_PASSWORDS) { it.fill('\u0000') }

    internal fun <K, V> lruMap(limit: Int, onEvict: (V) -> Unit = {}): MutableMap<K, V> =
        object : LinkedHashMap<K, V>(limit, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean {
                if (size <= limit) return false
                onEvict(eldest.value)
                return true
            }
        }

    internal fun pruneOldDirs(root: File, keep: File, maxDirs: Int = MAX_UNPACKED_DIRS) {
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return
        if (dirs.size <= maxDirs) return
        val victims = dirs.filter { it.absolutePath != keep.absolutePath }.sortedBy { it.lastModified() }
        for (dir in victims.take(dirs.size - maxDirs)) dir.deleteRecursively()
    }

    fun setPassword(archive: String, password: String) {
        synchronized(passwords) {
            passwords.put(archive, password.toCharArray())?.fill('\u0000')
        }
        synchronized(cache) { cache.remove(archive) }
    }

    /** A copy the libraries can open: the file itself, or a cached copy when only root can read it. */
    fun localCopy(path: String): File {
        val direct = File(path)
        if (Paths.isLocal(path) && direct.canRead()) return direct
        val dir = File(App.instance.cacheDir, "archives").apply { mkdirs() }
        val entry = Fs.of(path).stat(path) ?: throw FileNotFoundException(path)
        val copy = File(dir, "${(path + entry.modified + entry.size).hashCode()}-${Paths.name(path)}")
        if (!copy.exists()) {
            val part = File(dir, copy.name + ".part")
            Fs.of(path).read(path).use { input -> part.outputStream().use { input.copyTo(it) } }
            part.renameTo(copy)
        }
        return copy
    }

    private fun index(archive: String): Index {
        val file = localCopy(archive)
        val stamp = "${file.lastModified()}:${file.length()}"
        synchronized(cache) {
            cache[archive]?.takeIf { it.stamp == stamp }?.let { return it }
        }
        val entries = LinkedHashMap<String, FileEntry>()
        fun add(rawName: String, isDir: Boolean, size: Long, modified: Long) {
            if (entries.size >= MAX_ENTRIES) throw IOException("This archive has too many entries")
            val name = safeName(rawName) ?: return
            // folders that are only implied by the files inside them
            var slash = name.indexOf('/')
            while (slash > 0) {
                val folder = name.substring(0, slash)
                entries.getOrPut(folder) {
                    FileEntry(folder.substringAfterLast('/'), Paths.archiveRoot(archive) + folder, true, -1, modified)
                }
                slash = name.indexOf('/', slash + 1)
            }
            entries[name] = FileEntry(
                name.substringAfterLast('/'), Paths.archiveRoot(archive) + name, isDir, if (isDir) -1 else size, modified,
            )
        }
        try {
            when (ArchiveKind.of(archive)) {
                ArchiveKind.ZIP -> zip(archive, file).use { zip ->
                    zip.fileHeaders.forEach { add(it.fileName, it.isDirectory, it.uncompressedSize, it.lastModifiedTimeEpoch) }
                }
                ArchiveKind.TAR -> ArchiveKind.openTar(archive, file.inputStream(), MAX_TAR_LIST_BYTES).use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        add(e.name, e.isDirectory, e.size, e.lastModifiedDate.time)
                    }
                }
                ArchiveKind.SEVEN_Z -> sevenZ(archive, file).use { seven ->
                    seven.entries.forEach {
                        add(it.name, it.isDirectory, it.size, if (it.hasLastModifiedDate) it.lastModifiedDate.time else 0)
                    }
                }
                ArchiveKind.RAR -> rar(file) { name, isDir, size, modified, _ -> add(name, isDir, size, modified) }
                null -> throw IOException("This type of archive is not supported")
            }
        } catch (e: ZipException) {
            throw zipError(archive, e)
        }
        return Index(stamp, file, entries).also { synchronized(cache) { cache[archive] = it } }
    }

    /** Entry names that could climb out of the destination folder are dropped. */
    fun safeName(raw: String): String? {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." || '\u0000' in it }) return null
        return parts.joinToString("/")
    }

    private fun passwordFor(archive: String): CharArray? = synchronized(passwords) { passwords[archive]?.copyOf() }

    private fun zip(archive: String, file: File) = ZipFile(file).apply { passwordFor(archive)?.let { setPassword(it) } }

    private fun sevenZ(archive: String, file: File): SevenZFile = try {
        SevenZFile.builder()
            .setFile(file)
            .setMaxMemoryLimitKb(ArchiveKind.MAX_MEMORY_LIMIT_KB)
            .apply { passwordFor(archive)?.let { setPassword(it) } }
            .get()
    } catch (e: org.apache.commons.compress.PasswordRequiredException) {
        throw PasswordRequired(archive)
    }

    private fun zipError(archive: String, e: ZipException): IOException =
        if (e.type == ZipException.Type.WRONG_PASSWORD || e.message?.contains("password", ignoreCase = true) == true) {
            PasswordRequired(archive)
        } else {
            IOException(e.message ?: "Could not read the archive")
        }

    override fun list(dir: String): List<FileEntry> {
        val (archive, inner) = Paths.splitArchive(dir)
        val prefix = if (inner.isEmpty()) "" else "$inner/"
        return index(archive).entries.filterKeys { it.startsWith(prefix) && '/' !in it.removePrefix(prefix) }.values.toList()
    }

    override fun stat(path: String): FileEntry? {
        val (archive, inner) = Paths.splitArchive(path)
        return if (inner.isEmpty()) FileEntry(Paths.name(archive), path, true) else index(archive).entries[inner]
    }

    override fun read(path: String): InputStream {
        val (archive, inner) = Paths.splitArchive(path)
        val file = index(archive).file
        fun missing(): Nothing = throw FileNotFoundException("$inner is not in the archive")
        return try {
            when (ArchiveKind.of(archive)) {
                ArchiveKind.ZIP -> {
                    val zip = zip(archive, file)
                    val header = zip.fileHeaders.firstOrNull { safeName(it.fileName) == inner } ?: missing()
                    if (header.isEncrypted && passwordFor(archive) == null) throw PasswordRequired(archive)
                    closing(bounded(zip.getInputStream(header), allocatableBytes())) { zip.close() }
                }
                ArchiveKind.TAR, ArchiveKind.SEVEN_Z, ArchiveKind.RAR -> (unpacked(archive)[inner] ?: missing()).inputStream()
                null -> missing()
            }
        } catch (e: ZipException) {
            throw zipError(archive, e)
        }
    }

    /**
     * Tar, 7z and rar files are read from start to end, so the first file asked for
     * unpacks them all into the app's cache and later ones come from there.
     */
    @Synchronized
    private fun unpacked(archive: String): Map<String, File> {
        val index = index(archive)
        val dir = File(App.instance.cacheDir, "unpacked/${(archive + index.stamp).hashCode()}")
        val done = File(dir, "done")
        val files = HashMap<String, File>()
        var number = 0
        fun target(raw: String): File? {
            val name = safeName(raw) ?: return null
            // files are stored under numbers, so entry names never become paths on disk
            return File(dir, (number++).toString()).also { files[name] = it }
        }
        val complete = done.exists()
        if (!complete) {
            dir.deleteRecursively()
            dir.mkdirs()
        }
        // a small archive can unpack to more than the phone holds, so stop before storage runs low
        val budget = SpaceBudget(allocatableBytes())
        fun sink(file: File) = budget.wrap(file.outputStream())
        try {
            if (ArchiveKind.of(archive) == ArchiveKind.RAR) {
                rar(index.file) { name, isDir, _, _, copy ->
                    if (!isDir) target(name)?.let { if (!complete) sink(it).use(copy) }
                }
            } else if (ArchiveKind.of(archive) == ArchiveKind.TAR) {
                ArchiveKind.openTar(archive, index.file.inputStream()).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val file = target(entry.name) ?: continue
                        if (!complete) sink(file).use { tar.copyTo(it) }
                    }
                }
            } else {
                try {
                    sevenZ(archive, index.file).use { seven ->
                        while (true) {
                            val entry = seven.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val file = target(entry.name) ?: continue
                            if (!complete) {
                                sink(file).use { out ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        val n = seven.read(buffer)
                                        if (n < 0) break
                                        out.write(buffer, 0, n)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: org.apache.commons.compress.PasswordRequiredException) {
                    throw PasswordRequired(archive)
                }
            }
        } catch (e: Throwable) {
            // a half-unpacked archive would only hold on to the space it took
            if (!complete) dir.deleteRecursively()
            throw e
        }
        done.createNewFile()
        pruneOldDirs(File(App.instance.cacheDir, "unpacked"), dir)
        return files
    }

    /**
     * Reads a rar from start to end with libarchive. [each] gets every entry and may call the
     * last argument, before returning, to write out the entry's contents.
     */
    private fun rar(file: File, each: (String, Boolean, Long, Long, (OutputStream) -> Unit) -> Unit) {
        val reader = Archive.readNew()
        try {
            Archive.setCharset(reader, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(reader)
            Archive.readSupportFormatRar(reader)
            Archive.readSupportFormatRar5(reader)
            Archive.readOpenFileName(reader, file.path.toByteArray(), BLOCK.toLong())
            val buffer = ByteBuffer.allocateDirect(BLOCK)
            val bytes = ByteArray(BLOCK)
            while (true) {
                val entry = Archive.readNextHeader(reader)
                if (entry == 0L) break
                if (ArchiveEntry.isEncrypted(entry)) throw IOException("Password-protected RAR files can't be opened")
                val name = ArchiveEntry.pathnameUtf8(entry)
                    ?: ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8) ?: continue
                val size = if (ArchiveEntry.sizeIsSet(entry)) ArchiveEntry.size(entry) else 0
                each(name, ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFDIR, size, ArchiveEntry.mtime(entry) * 1000) { out ->
                    while (true) {
                        buffer.clear()
                        Archive.readData(reader, buffer)
                        buffer.flip()
                        val count = buffer.remaining()
                        if (count == 0) break
                        buffer.get(bytes, 0, count)
                        out.write(bytes, 0, count)
                    }
                }
            }
        } finally {
            Archive.readFree(reader)
        }
    }

    private fun closing(input: InputStream, then: () -> Unit): InputStream = object : FilterInputStream(input) {
        override fun close() {
            try {
                super.close()
            } finally {
                then()
            }
        }
    }

    private const val MAX_ENTRIES = 100_000
    private const val MAX_TAR_LIST_BYTES = 512L * 1024 * 1024

    private fun allocatableBytes(): Long {
        val storage = App.instance.getSystemService(StorageManager::class.java)
        return storage.getAllocatableBytes(storage.getUuidForPath(App.instance.cacheDir))
    }

    internal fun bounded(input: InputStream, limit: Long): InputStream = object : java.io.FilterInputStream(input) {
        private var readBytes = 0L
        private fun count(n: Long) {
            if (n <= 0) return
            if (readBytes + n > limit) {
                throw IOException("There isn't enough free space to open this archive. It unpacks to more than the space left on this phone.")
            }
            readBytes += n
        }
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { count(it.toLong()) }
        override fun skip(n: Long): Long = super.skip(n).also { count(it) }
    }

    private fun readOnly(): Nothing = throw IOException("Archives are read-only")
    override val writable get() = false
    override fun write(path: String): OutputStream = readOnly()
    override fun mkdir(path: String) = readOnly()
    override fun delete(path: String) = readOnly()
    override fun rename(from: String, to: String) = readOnly()
}

/** Counts the bytes of one unpack across all its files, and fails before more than [limit] are written. */
internal class SpaceBudget(private val limit: Long) {
    private var used = 0L

    fun wrap(out: OutputStream): OutputStream = object : FilterOutputStream(out) {
        override fun write(b: Int) {
            take(1)
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            take(len)
            out.write(b, off, len)
        }
    }

    private fun take(bytes: Int) {
        if (used + bytes > limit) {
            throw IOException("There isn't enough free space to open this archive. It unpacks to more than the space left on this phone.")
        }
        used += bytes
    }
}
