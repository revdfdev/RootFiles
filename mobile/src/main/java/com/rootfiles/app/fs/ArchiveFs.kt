package com.rootfiles.app.fs

import android.os.storage.StorageManager
import com.rootfiles.app.App
import com.rootfiles.app.ops.ArchiveKind
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import org.apache.commons.compress.archivers.arj.ArjArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset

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
    private val charsets = lruMap<String, String>(MAX_CACHED_INDEXES)
    private val archiveLocks = HashMap<String, Any>()

    private inline fun <T> withArchiveLock(archive: String, block: () -> T): T {
        val lock = synchronized(archiveLocks) { archiveLocks.getOrPut(archive) { Any() } }
        return synchronized(lock) { block() }
    }

    private val devNull = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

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

    fun setCharset(archive: String, charsetName: String) {
        synchronized(charsets) { charsets[archive] = charsetName }
        synchronized(cache) { cache.remove(archive) }
    }

    fun test(archive: String): String? {
        val file = localCopy(archive)
        var currentEntry = Paths.name(archive)
        return try {
            when (ArchiveKind.of(archive)) {
                ArchiveKind.ZIP -> zip(archive, file).use { zip ->
                    val buf = ByteArray(BLOCK)
                    for (h in zip.fileHeaders) {
                        currentEntry = h.fileName
                        if (h.isDirectory) continue
                        zip.getInputStream(h).use { input ->
                            while (input.read(buf) >= 0) { /* verify CRC / decrypt */ }
                        }
                    }
                }
                ArchiveKind.TAR -> ArchiveKind.openTar(archive, file.inputStream(), maxOf(MAX_TAR_LIST_BYTES, allocatableBytes())).use { tar ->
                    val buf = ByteArray(BLOCK)
                    while (true) {
                        val e = tar.nextEntry ?: break
                        currentEntry = e.name
                        if (!e.isDirectory) while (tar.read(buf) >= 0) { /* verify */ }
                    }
                }
                ArchiveKind.SEVEN_Z -> try {
                    sevenZ(archive, file).use { seven ->
                        val buf = ByteArray(BLOCK)
                        while (true) {
                            val e = seven.nextEntry ?: break
                            currentEntry = e.name
                            if (!e.isDirectory) while (seven.read(buf) >= 0) { /* verify */ }
                        }
                    }
                } catch (_: org.apache.commons.compress.PasswordRequiredException) {
                    throw PasswordRequired(archive)
                }
                ArchiveKind.ARJ -> openArj(file).use { arj ->
                    val buf = ByteArray(BLOCK)
                    while (true) {
                        val e = arj.nextEntry ?: break
                        currentEntry = e.name
                        if (!e.isDirectory) while (arj.read(buf) >= 0) { /* verify */ }
                    }
                }
                ArchiveKind.SINGLE -> {
                    val singleName = Paths.name(archive)
                    currentEntry = ArchiveKind.baseName(singleName)
                    bounded(ArchiveKind.openSingle(singleName, file.inputStream()), allocatableBytes()).use { input ->
                        val buf = ByteArray(BLOCK)
                        while (input.read(buf) >= 0) { /* verify */ }
                    }
                }
                ArchiveKind.RAR, ArchiveKind.LIBARCHIVE -> libarchive(archive, file) { name, isDir, _, _, copy ->
                    currentEntry = name
                    if (!isDir) copy(devNull)
                }
                null -> throw IOException("This type of archive is not supported")
            }
            null
        } catch (e: PasswordRequired) {
            throw e
        } catch (e: ZipException) {
            if (e.type == ZipException.Type.WRONG_PASSWORD || e.message?.contains("password", ignoreCase = true) == true) {
                throw PasswordRequired(archive)
            }
            currentEntry
        } catch (_: Exception) {
            currentEntry
        }
    }

    internal fun splitParts(file: File): List<File> {
        val parent = file.parentFile ?: return listOf(file)
        val name = file.name
        val numMatch = Regex("^(.+\\.(?:7z|zip))\\.001$", RegexOption.IGNORE_CASE).matchEntire(name)
        if (numMatch != null) {
            val base = numMatch.groupValues[1]
            val parts = mutableListOf<File>()
            var n = 1
            while (true) {
                val next = File(parent, "$base.${n.toString().padStart(3, '0')}")
                if (!next.isFile) break
                parts.add(next)
                n++
            }
            return if (parts.isEmpty()) listOf(file) else parts
        }
        val rarMatch = Regex("^(.+\\.part)(0*1)(\\.rar)$", RegexOption.IGNORE_CASE).matchEntire(name)
        if (rarMatch != null) {
            val prefix = rarMatch.groupValues[1]
            val width = rarMatch.groupValues[2].length
            val suffix = rarMatch.groupValues[3]
            val parts = mutableListOf<File>()
            var n = 1
            while (true) {
                val next = File(parent, "$prefix${n.toString().padStart(width, '0')}$suffix")
                if (!next.isFile) break
                parts.add(next)
                n++
            }
            return if (parts.isEmpty()) listOf(file) else parts
        }
        return listOf(file)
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
        val prefix = "${(Paths.parent(path).orEmpty() + entry.modified + entry.size).hashCode()}-"
        val copy = copyRemoteFile(path, File(dir, prefix + Paths.name(path)))
        copySplitSiblings(path, dir, prefix)
        pruneArchiveFiles(dir, copy)
        return copy
    }

    private fun copyRemoteFile(remotePath: String, dest: File): File {
        if (!dest.exists()) {
            val part = File(dest.parentFile, dest.name + ".part")
            try {
                Fs.of(remotePath).read(remotePath).use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(dest)) throw IOException("Could not cache ${Paths.name(remotePath)}")
            } finally {
                part.delete()
            }
        }
        return dest
    }

    private fun copySplitSiblings(firstPath: String, dir: File, prefix: String) {
        val parent = Paths.parent(firstPath) ?: return
        val name = Paths.name(firstPath)
        val fs = Fs.of(firstPath)
        val numMatch = Regex("^(.+\\.(?:7z|zip))\\.001$", RegexOption.IGNORE_CASE).matchEntire(name)
        if (numMatch != null) {
            val base = numMatch.groupValues[1]
            var n = 2
            while (true) {
                val sibName = "$base.${n.toString().padStart(3, '0')}"
                val sibPath = Paths.child(parent, sibName)
                if (fs.stat(sibPath) == null) break
                copyRemoteFile(sibPath, File(dir, prefix + sibName))
                n++
            }
            return
        }
        val rarMatch = Regex("^(.+\\.part)(0*1)(\\.rar)$", RegexOption.IGNORE_CASE).matchEntire(name)
        if (rarMatch != null) {
            val pfx = rarMatch.groupValues[1]
            val width = rarMatch.groupValues[2].length
            val sfx = rarMatch.groupValues[3]
            var n = 2
            while (true) {
                val sibName = "$pfx${n.toString().padStart(width, '0')}$sfx"
                val sibPath = Paths.child(parent, sibName)
                if (fs.stat(sibPath) == null) break
                copyRemoteFile(sibPath, File(dir, prefix + sibName))
                n++
            }
        }
    }

    private fun pruneArchiveFiles(dir: File, keep: File) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") } ?: return
        if (files.size <= MAX_CACHED_INDEXES) return
        files.filter { it.absolutePath != keep.absolutePath }
            .sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_INDEXES)
            .forEach { it.delete() }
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
                ArchiveKind.TAR -> ArchiveKind.openTar(archive, file.inputStream(), maxOf(MAX_TAR_LIST_BYTES, allocatableBytes())).use { tar ->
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
                ArchiveKind.RAR, ArchiveKind.LIBARCHIVE -> libarchive(archive, file) { name, isDir, size, modified, _ ->
                    add(name, isDir, size, modified)
                }
                ArchiveKind.ARJ -> openArj(file).use { arj ->
                    while (true) {
                        val e = arj.nextEntry ?: break
                        add(e.name, e.isDirectory, e.size, e.lastModifiedDate.time)
                    }
                }
                ArchiveKind.SINGLE -> add(ArchiveKind.baseName(Paths.name(archive)), false, -1L, file.lastModified())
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

    private fun openArj(file: File): ArjArchiveInputStream {
        val raw = file.inputStream().buffered()
        return try {
            ArjArchiveInputStream(raw)
        } catch (t: Throwable) {
            try { raw.close() } catch (_: Throwable) {}
            throw t
        }
    }

    private fun zip(archive: String, file: File): ZipFile {
        val parts = splitParts(file)
        val openFile = if (parts.size > 1) {
            val dir = File(App.instance.cacheDir, "archives").apply { mkdirs() }
            val stamp = parts.joinToString(":") { "${it.length()}:${it.lastModified()}" }
            val merged = File(dir, "split-${(archive + stamp).hashCode()}.zip")
            withArchiveLock(merged.path) {
                if (!merged.exists()) {
                    val budget = SpaceBudget(allocatableBytes())
                    val part = File(dir, merged.name + ".part")
                    try {
                        budget.wrap(part.outputStream().buffered()).use { out ->
                            parts.forEach { p -> p.inputStream().use { it.copyTo(out) } }
                        }
                        if (!part.renameTo(merged)) throw IOException("Could not prepare split archive")
                    } finally {
                        part.delete()
                    }
                    pruneArchiveFiles(dir, merged)
                }
            }
            merged
        } else {
            file
        }
        return ZipFile(openFile).apply {
            synchronized(charsets) { charsets[archive] }?.let { charset = Charset.forName(it) }
            passwordFor(archive)?.let { setPassword(it) }
        }
    }

    private fun sevenZ(archive: String, file: File): SevenZFile = try {
        val parts = splitParts(file)
        SevenZFile.builder()
            .apply {
                if (parts.size > 1) {
                    setSeekableByteChannel(MultiReadOnlySeekableByteChannel.forFiles(*parts.toTypedArray()))
                } else {
                    setFile(file)
                }
            }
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
                    try {
                        val header = zip.fileHeaders.firstOrNull { safeName(it.fileName) == inner } ?: missing()
                        val pass = passwordFor(archive)
                        val hasPass = pass != null
                        pass?.fill('\u0000')
                        if (header.isEncrypted && !hasPass) throw PasswordRequired(archive)
                        closing(bounded(zip.getInputStream(header), allocatableBytes())) { zip.close() }
                    } catch (t: Throwable) {
                        try { zip.close() } catch (_: Throwable) {}
                        throw t
                    }
                }
                ArchiveKind.TAR, ArchiveKind.SEVEN_Z, ArchiveKind.RAR, ArchiveKind.LIBARCHIVE, ArchiveKind.ARJ ->
                    (unpacked(archive)[inner] ?: missing()).inputStream()
                ArchiveKind.SINGLE -> bounded(ArchiveKind.openSingle(Paths.name(archive), file.inputStream()), allocatableBytes())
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
            val kind = ArchiveKind.of(archive)
            if (kind == ArchiveKind.RAR || kind == ArchiveKind.LIBARCHIVE) {
                libarchive(archive, index.file) { name, isDir, _, _, copy ->
                    if (!isDir) target(name)?.let { if (!complete) sink(it).use(copy) }
                }
            } else if (kind == ArchiveKind.ARJ) {
                openArj(index.file).use { arj ->
                    while (true) {
                        val entry = arj.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val file = target(entry.name) ?: continue
                        if (!complete) sink(file).use { arj.copyTo(it) }
                    }
                }
            } else if (kind == ArchiveKind.SINGLE) {
                val file = target(ArchiveKind.baseName(Paths.name(archive)))
                if (file != null && !complete) {
                    ArchiveKind.openSingle(Paths.name(archive), index.file.inputStream()).use { input ->
                        sink(file).use { input.copyTo(it) }
                    }
                }
            } else if (kind == ArchiveKind.TAR) {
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
    private fun libarchive(
        archive: String,
        file: File,
        each: (String, Boolean, Long, Long, (OutputStream) -> Unit) -> Unit,
    ) {
        val reader = Archive.readNew()
        val pass = passwordFor(archive)
        try {
            Archive.setCharset(reader, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(reader)
            Archive.readSupportFormatAll(reader)
            var passBytes: ByteArray? = null
            if (pass != null) {
                val encoded = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(pass))
                passBytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
                Archive.readAddPassphrase(reader, passBytes)
            }
            val parts = splitParts(file)
            if (parts.size > 1) {
                Archive.readOpenFileNames(reader, parts.map { it.path.toByteArray() }.toTypedArray(), BLOCK.toLong())
            } else {
                Archive.readOpenFileName(reader, file.path.toByteArray(), BLOCK.toLong())
            }
            val buffer = ByteBuffer.allocateDirect(BLOCK)
            val bytes = ByteArray(BLOCK)
            while (true) {
                val entry = try {
                    Archive.readNextHeader(reader)
                } catch (e: ArchiveException) {
                    if (isPasswordError(e)) throw PasswordRequired(archive)
                    throw e
                }
                if (entry == 0L) break
                val encrypted = ArchiveEntry.isEncrypted(entry)
                if (encrypted && pass == null) throw PasswordRequired(archive)
                val name = ArchiveEntry.pathnameUtf8(entry)
                    ?: ArchiveEntry.pathname(entry)?.toString(Charsets.UTF_8) ?: continue
                val size = if (ArchiveEntry.sizeIsSet(entry)) ArchiveEntry.size(entry) else 0
                each(name, ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFDIR, size, ArchiveEntry.mtime(entry) * 1000) { out ->
                    try {
                        while (true) {
                            buffer.clear()
                            Archive.readData(reader, buffer)
                            buffer.flip()
                            val count = buffer.remaining()
                            if (count == 0) break
                            buffer.get(bytes, 0, count)
                            out.write(bytes, 0, count)
                        }
                    } catch (e: ArchiveException) {
                        if (encrypted || isPasswordError(e)) throw PasswordRequired(archive)
                        throw e
                    }
                }
            }
            passBytes?.fill(0)
        } finally {
            pass?.fill('\u0000')
            Archive.readFree(reader)
        }
    }

    private fun isPasswordError(e: ArchiveException): Boolean {
        val msg = e.message?.lowercase().orEmpty()
        return "passphrase" in msg || "password" in msg || "encrypted" in msg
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

    private fun allocatableBytes(): Long = try {
        val storage = App.instance.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(App.instance.cacheDir))
    } catch (_: UninitializedPropertyAccessException) {
        Long.MAX_VALUE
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

    fun isEditableZip(archive: String): Boolean =
        Paths.isLocal(archive) && archive.lowercase().endsWith(".zip") && File(archive).canWrite()

    private fun editableZip(path: String): Triple<String, ZipFile, String> {
        val (archive, rawInner) = Paths.splitArchive(path)
        if (!isEditableZip(archive)) readOnly()
        val inner = safeName(rawInner) ?: throw IOException("Invalid entry name")
        val zf = zip(archive, File(archive))
        if (zf.isSplitArchive) {
            zf.close()
            throw IOException("Split ZIP archives are read-only")
        }
        val pass = passwordFor(archive)
        val hasPass = pass != null && pass.isNotEmpty()
        pass?.fill('\u0000')
        if (zf.fileHeaders.any { it.isEncrypted } && !hasPass) {
            zf.close()
            throw PasswordRequired(archive)
        }
        return Triple(archive, zf, inner)
    }

    private fun readOnly(): Nothing = throw IOException("Archives are read-only")
    override val writable get() = false

    override fun write(path: String): OutputStream {
        val (archive, zipFile, inner) = editableZip(path)
        val temp: File
        val raw: OutputStream
        try {
            temp = java.nio.file.Files.createTempFile("rfzip", ".part").toFile()
            raw = temp.outputStream()
        } catch (t: Throwable) {
            try { zipFile.close() } catch (_: Throwable) {}
            throw t
        }
        return object : FilterOutputStream(raw) {
            private var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                try {
                    super.close()
                    withArchiveLock(archive) {
                        try {
                            zipFile.use { zf ->
                                val pass = passwordFor(archive)
                                val encrypted = pass != null && pass.isNotEmpty()
                                val params = ZipParameters().apply {
                                    fileNameInZip = inner
                                    if (encrypted) {
                                        isEncryptFiles = true
                                        encryptionMethod = EncryptionMethod.AES
                                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                                    }
                                }
                                pass?.fill('\u0000')
                                temp.inputStream().use { input -> zf.addStream(input, params) }
                            }
                            synchronized(cache) { cache.remove(archive) }
                        } catch (e: ZipException) {
                            throw zipError(archive, e)
                        }
                    }
                } finally {
                    temp.delete()
                }
            }
        }
    }

    override fun mkdir(path: String) {
        val (archive, zipFile, inner) = editableZip(path)
        withArchiveLock(archive) {
            try {
                zipFile.use { zf ->
                    if (zf.fileHeaders.none { safeName(it.fileName) == inner }) {
                        zf.addStream(ByteArray(0).inputStream(), ZipParameters().apply { fileNameInZip = "$inner/" })
                    }
                }
                synchronized(cache) { cache.remove(archive) }
            } catch (e: ZipException) {
                throw zipError(archive, e)
            }
        }
    }

    override fun delete(path: String) {
        val (archive, zipFile, inner) = editableZip(path)
        withArchiveLock(archive) {
            try {
                zipFile.use { zf ->
                    val targets = zf.fileHeaders
                        .filter { val s = safeName(it.fileName); s == inner || s?.startsWith("$inner/") == true }
                        .map { it.fileName }
                    if (targets.isNotEmpty()) zf.removeFiles(targets)
                }
                synchronized(cache) { cache.remove(archive) }
            } catch (e: ZipException) {
                throw zipError(archive, e)
            }
        }
    }

    override fun rename(from: String, to: String) {
        val (archive, zipFile, oldInner) = editableZip(from)
        val (toArchive, rawTo) = Paths.splitArchive(to)
        if (toArchive != archive) {
            zipFile.close()
            throw IOException("Cannot rename across archives")
        }
        val newInner = safeName(rawTo) ?: run {
            zipFile.close()
            throw IOException("Invalid entry name")
        }
        if (newInner == oldInner) {
            zipFile.close()
            return
        }
        if (newInner.startsWith("$oldInner/")) {
            zipFile.close()
            throw IOException("A folder can't be moved inside itself")
        }
        withArchiveLock(archive) {
            try {
                zipFile.use { zf ->
                    if (zf.fileHeaders.any { val s = safeName(it.fileName); s == newInner || s?.startsWith("$newInner/") == true }) {
                        throw IOException("${Paths.name(newInner)} already exists")
                    }
                    val mapping = LinkedHashMap<String, String>()
                    for (h in zf.fileHeaders) {
                        val s = safeName(h.fileName) ?: continue
                        when {
                            s == oldInner -> mapping[h.fileName] = if (h.isDirectory) "$newInner/" else newInner
                            s.startsWith("$oldInner/") -> {
                                val suffix = s.removePrefix(oldInner)
                                mapping[h.fileName] = if (h.isDirectory) "$newInner$suffix/" else "$newInner$suffix"
                            }
                        }
                    }
                    if (mapping.isEmpty()) throw FileNotFoundException("$oldInner is not in the archive")
                    zf.renameFiles(mapping)
                }
                synchronized(cache) { cache.remove(archive) }
            } catch (e: ZipException) {
                throw zipError(archive, e)
            }
        }
    }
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
