package com.rootfiles.app.ops

import com.rootfiles.app.fs.DeviceFs
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.FileSystem
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.PasswordRequired
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.quote
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZCrypto
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.tukaani.xz.LZMA2Options
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val MAX_DEPTH = 64
private const val PART = ".rfpart"

/** Copy, move, delete, link and archive jobs. */
object Transfer {

    internal fun validateCopyTarget(source: FileEntry, destDir: String) {
        if (source.isDir && Paths.isWithin(destDir, source.path)) {
            throw IOException("A folder can't be pasted inside itself")
        }
        if (Paths.isArchive(destDir) && Paths.splitArchive(destDir).first == source.path) {
            throw IOException("An archive can't be pasted inside itself")
        }
    }

    fun copy(sources: List<FileEntry>, destDir: String, move: Boolean): Job {
        val verb = if (move) "Move" else "Copy"
        return Operations.start("${if (move) "Moving" else "Copying"} ${describe(sources)}", verb) { job ->
            sources.forEach { validateCopyTarget(it, destDir) }
            makeFolders(destDir)
            sources.forEach { measure(job, it, 0) }
            for (source in sources) {
                job.check()
                job.current = source.name
                try {
                    one(job, source, destDir, move, 0)
                } catch (e: Cancelled) {
                    throw e
                } catch (e: PasswordRequired) {
                    job.retry = { copy(sources, destDir, move) }
                    job.needsPassword = e.archive
                    throw e
                } catch (e: Exception) {
                    job.fail(source.name, e)
                }
            }
            job.resultFolder = destDir
        }
    }

    /** Extracts selected items from inside an archive. */
    fun makeAndCopy(sources: List<FileEntry>, destDir: String): Job = copy(sources, destDir, move = false)

    private fun describe(list: List<FileEntry>) = if (list.size == 1) list[0].name else "${list.size} items"

    private fun measure(job: Job, entry: FileEntry, depth: Int) {
        job.check()
        job.totalItems++
        if (!entry.isDir) {
            job.totalBytes += entry.size.coerceAtLeast(0)
        } else if (!entry.isLink && depth < MAX_DEPTH) {
            try {
                Fs.of(entry.path).list(entry.path).forEach { measure(job, it, depth + 1) }
            } catch (e: Cancelled) {
                throw e
            } catch (_: IOException) {
                // reported when the folder is copied
            }
        }
    }

    /** A name that is free in [dir]: "photo (2).jpg". */
    fun freeName(dir: String, name: String, isDir: Boolean): String {
        val fs = Fs.of(dir)
        val dot = name.lastIndexOf('.')
        val stem = if (!isDir && dot > 0) name.substring(0, dot) else name
        val end = if (!isDir && dot > 0) name.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = "$stem ($n)$end"
            if (fs.stat(Paths.child(dir, candidate)) == null) return candidate
            n++
        }
    }

    /** Returns true when everything under [source] arrived. */
    internal fun targetPath(destDir: String, name: String): String {
        val valid = if (Paths.isNetwork(destDir) || Paths.isSaf(destDir)) Paths.isSafeEntryName(name) else Paths.isValidName(name)
        if (!valid) throw IOException("Invalid file name: $name")
        return Paths.child(destDir, name)
    }

    internal fun prepareDir(to: FileSystem, target: String, merging: Boolean, existingLink: Boolean) {
        if (existingLink) to.delete(target)
        if (!merging) to.mkdir(target)
    }

    private fun one(job: Job, source: FileEntry, destDir: String, move: Boolean, depth: Int): Boolean {
        job.check()
        if (depth > MAX_DEPTH) throw IOException("Folders are nested too deeply")
        val from = Fs.of(source.path)
        val to = Fs.of(destDir)
        var target = targetPath(destDir, source.name)
        if (target == source.path) {
            if (move) return true
            target = Paths.child(destDir, freeName(destDir, source.name, source.isDir))
        }
        val existing = to.stat(target)
        var merging = false
        if (existing != null) {
            val answer = when {
                source.isDir && existing.isDir && !existing.isLink -> job.ask(
                    "${source.name} already exists. What would you like to do?",
                    listOf(Answer.MERGE, Answer.SKIP, Answer.CANCEL), merge = true,
                )
                // replacing a folder with a file (or the reverse) would silently delete a whole tree
                source.isDir != existing.isDir -> job.ask(
                    "${source.name} already exists as a different kind of item, so it can't be replaced.",
                    listOf(Answer.SKIP, Answer.CANCEL), merge = true,
                )
                else -> job.ask(
                    "${source.name} already exists. What would you like to do?",
                    listOf(Answer.REPLACE, Answer.SKIP, Answer.CANCEL), merge = false,
                )
            }
            when (answer) {
                Answer.SKIP -> {
                    job.skipped++
                    return false
                }
                Answer.MERGE -> merging = true
                else -> Unit
            }
        }
        job.current = source.name
        Operations.progressed()

        // A move on the same device is just a rename
        if (move && existing == null && sameDevice(source.path, destDir)) {
            try {
                from.rename(source.path, target)
                job.doneItems++
                job.doneBytes += source.size.coerceAtLeast(0)
                return true
            } catch (_: IOException) {
                // another partition: copy, then delete
            }
        }

        if (source.isLink && Paths.isLocal(source.path) && Paths.isLocal(destDir)) {
            if (Root.granted) {
                if (existing != null) to.delete(target)
                Root.check("ln -s ${quote(source.linkTarget.orEmpty())} ${quote(target)}")
                if (move) from.delete(source.path)
                job.doneItems++
                return true
            }
            // following a folder link could loop forever
            if (source.isDir) throw IOException("Links to folders can only be copied with root access")
        }

        if (source.isDir) {
            prepareDir(to, target, merging, existing?.isLink == true)
            var complete = true
            for (child in from.list(source.path)) {
                try {
                    complete = one(job, child, target, move, depth + 1) && complete
                } catch (e: Cancelled) {
                    throw e
                } catch (e: PasswordRequired) {
                    throw e
                } catch (e: Exception) {
                    job.fail(child.name, e)
                    complete = false
                }
            }
            to.setModified(target, source.modified)
            if (move && complete) from.delete(source.path)
            job.doneItems++
            return complete
        }

        write(job, source, target, existing != null, existing?.isLink == true)
        if (move) from.delete(source.path)
        job.doneItems++
        return true
    }

    private fun sameDevice(a: String, b: String) =
        (Paths.isLocal(a) && Paths.isLocal(b)) ||
            (Paths.isSmb(a) && Paths.isSmb(b) && a.removePrefix(Paths.SMB).split('/').take(2) == b.removePrefix(Paths.SMB).split('/').take(2)) ||
            (Paths.isNetwork(a) && !Paths.isSmb(a) && Paths.networkScheme(a) == Paths.networkScheme(b) && Paths.networkServerId(a) == Paths.networkServerId(b)) ||
            (Paths.isSaf(a) && Paths.isSaf(b) && Paths.splitSaf(a).first == Paths.splitSaf(b).first)

    /**
     * Writes into a temporary file first, so a failed or cancelled copy never damages a file
     * that was already there.
     */
    private fun write(job: Job, source: FileEntry, target: String, replacing: Boolean, existingLink: Boolean = false) {
        val from = Fs.of(source.path)
        val to = Fs.of(target)
        val part = target + PART
        if (to.stat(part)?.isLink == true) throw IOException("Refusing to write through a link")
        try {
            from.read(source.path).use { input -> to.write(part).use { job.pump(input, it) } }
            if (replacing && !existingLink && Paths.isLocal(target) && DeviceFs.usesShell(target)) {
                // keeps the owner and permissions of the file being replaced
                try {
                    Root.check("cat ${quote(part)} > ${quote(target)}")
                    to.delete(part)
                } catch (e: IOException) {
                    throw IOException("Could not replace the file. The new copy is at ${Paths.name(part)}. ${e.message}")
                }
            } else {
                if (replacing && !Paths.isLocal(target)) to.delete(target)
                to.rename(part, target)
            }
            to.setModified(target, source.modified)
        } catch (e: Exception) {
            if (e.message?.startsWith("Could not replace") != true) {
                try {
                    if (to.stat(part) != null && (to.stat(target) != null || !replacing)) to.delete(part)
                } catch (_: IOException) {
                    // nothing more we can do about the leftover
                }
            }
            throw e
        }
    }

    fun delete(entries: List<FileEntry>): Job = Operations.start("Deleting ${describe(entries)}", "Delete") { job ->
        job.totalItems = entries.size
        for (entry in entries) {
            job.check()
            job.current = entry.name
            Operations.progressed()
            try {
                Fs.of(entry.path).delete(entry.path)
            } catch (e: Exception) {
                job.fail(entry.name, e)
            }
            job.doneItems++
        }
    }

    fun link(sources: List<FileEntry>, destDir: String): Job = Operations.start("Linking ${describe(sources)}", "Link") { job ->
        if (!Root.granted) throw IOException("Creating links needs root access")
        job.totalItems = sources.size
        for (source in sources) {
            job.check()
            job.current = source.name
            try {
                val target = Paths.child(destDir, source.name)
                if (Fs.of(target).stat(target) != null) throw IOException("Already exists")
                Root.check("ln -s ${quote(source.path)} ${quote(target)}")
            } catch (e: IOException) {
                job.fail(source.name, e)
            }
            job.doneItems++
        }
    }

    enum class Level(val label: String) {
        STORE("Store"),
        FAST("Fast"),
        NORMAL("Normal"),
        MAXIMUM("Maximum"),
    }

    enum class Pack(val ending: String, val label: String, val singleFileOnly: Boolean = false) {
        ZIP(".zip", "ZIP"),
        SEVEN_Z(".7z", "7z"),
        TAR(".tar", "TAR"),
        TAR_GZ(".tar.gz", "TAR + Gzip"),
        TAR_BZ2(".tar.bz2", "TAR + Bzip2"),
        TAR_XZ(".tar.xz", "TAR + XZ"),
        TAR_ZST(".tar.zst", "TAR + Zstandard"),
        GZ(".gz", "Gzip (single file)", singleFileOnly = true),
        BZ2(".bz2", "Bzip2 (single file)", singleFileOnly = true),
        XZ(".xz", "XZ (single file)", singleFileOnly = true),
    }

    internal fun packToFile(
        sources: List<FileEntry>,
        outFile: File,
        kind: Pack,
        level: Level = Level.NORMAL,
        password: CharArray? = null,
        job: Job? = null,
        splitBytes: Long = 0L,
    ) {
        val encrypted = password != null && password.isNotEmpty()
        if (kind == Pack.SEVEN_Z) {
            SevenZOutputFile(outFile).use { seven ->
                val compression = when (level) {
                    Level.STORE -> SevenZMethodConfiguration(SevenZMethod.COPY)
                    Level.FAST -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(1))
                    Level.NORMAL -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(4))
                    Level.MAXIMUM -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(6))
                }
                val methods = if (encrypted) {
                    listOf(SevenZCrypto.aes256(password), compression)
                } else {
                    listOf(compression)
                }
                seven.setContentMethods(methods)
                sources.forEach { addSevenZ(job, seven, it, it.name, 0) }
            }
        } else {
            outFile.outputStream().buffered().use { packToStream(sources, it, kind, level, password, job) }
        }
        if (splitBytes > 0L && outFile.length() > splitBytes) {
            splitFile(outFile, splitBytes)
        }
    }

    /** Splits [file] into `<file>.001`, `<file>.002`, ... and removes the unsplit file. */
    internal fun splitFile(file: File, partSize: Long): List<File> {
        require(partSize > 0L) { "partSize must be positive" }
        val parts = mutableListOf<File>()
        val buf = ByteArray(64 * 1024)
        var index = 1
        try {
            file.inputStream().buffered().use { input ->
                var remaining = partSize
                var out: OutputStream? = null
                while (true) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n < 0) break
                    if (out == null) {
                        val part = File(file.parentFile, "${file.name}.${index.toString().padStart(3, '0')}")
                        parts.add(part)
                        out = part.outputStream().buffered()
                    }
                    out.write(buf, 0, n)
                    remaining -= n
                    if (remaining == 0L) {
                        out.close()
                        out = null
                        remaining = partSize
                        index++
                    }
                }
                out?.close()
            }
            file.delete()
            return parts
        } catch (e: IOException) {
            parts.forEach { it.delete() }
            throw e
        }
    }

    private fun packToStream(
        sources: List<FileEntry>,
        out: OutputStream,
        kind: Pack,
        level: Level,
        password: CharArray?,
        job: Job?,
    ) {
        if (kind == Pack.ZIP) {
            val encrypted = password != null && password.isNotEmpty()
            val zipOut = if (encrypted) {
                net.lingala.zip4j.io.outputstream.ZipOutputStream(out, password)
            } else {
                net.lingala.zip4j.io.outputstream.ZipOutputStream(out)
            }
            zipOut.use { zip -> sources.forEach { addZip(job, zip, it, it.name, 0, level, encrypted) } }
            return
        }
        if (kind.singleFileOnly) {
            val single = sources.singleOrNull()
            if (single == null || single.isDir || single.isLink) {
                throw IOException("Single-file compression requires one file")
            }
            compressorOut(out, kind, level).use { compressed ->
                Fs.of(single.path).read(single.path).use { pump(job, it, compressed) }
            }
            job?.let { it.doneItems++ }
            return
        }
        val compressed = compressorOut(out, kind, level)
        TarArchiveOutputStream(compressed, "UTF-8").use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            sources.forEach { addTar(job, tar, it, it.name, 0) }
        }
    }

    private fun compressorOut(out: OutputStream, kind: Pack, level: Level): OutputStream = when (kind) {
        Pack.TAR_GZ, Pack.GZ -> GzipCompressorOutputStream(
            out,
            GzipParameters().apply {
                compressionLevel = when (level) {
                    Level.STORE -> 0
                    Level.FAST -> 1
                    Level.NORMAL -> 6
                    Level.MAXIMUM -> 9
                }
            },
        )
        Pack.TAR_BZ2, Pack.BZ2 -> BZip2CompressorOutputStream(
            out,
            when (level) {
                Level.STORE, Level.FAST -> 1
                Level.NORMAL -> 6
                Level.MAXIMUM -> 9
            },
        )
        Pack.TAR_XZ, Pack.XZ -> XZCompressorOutputStream(
            out,
            when (level) {
                Level.STORE -> 0
                Level.FAST -> 1
                Level.NORMAL -> 6
                Level.MAXIMUM -> 9
            },
        )
        Pack.TAR_ZST -> io.airlift.compress.zstd.ZstdOutputStream(out)
        else -> out
    }

    fun archive(
        sources: List<FileEntry>,
        target: String,
        kind: Pack,
        overwrite: Boolean = false,
        level: Level = Level.NORMAL,
        password: CharArray? = null,
        splitBytes: Long = 0L,
    ): Job {
        val name = Paths.name(target)
        return Operations.start("Creating $name", "Archive") { job ->
            val folder = Paths.parent(target) ?: throw IOException("No destination folder")
            val to = Fs.of(folder)
            makeFolders(folder)
            if (sources.any { it.isDir && Paths.isWithin(folder, it.path) }) {
                throw IOException("The archive can't be created inside a folder that is being packed")
            }
            val old = to.stat(target)
            if (old != null && (!overwrite || old.isDir)) throw IOException("$name already exists")
            if (sources.any { it.path == target }) throw IOException("An archive can't be packed into itself")
            sources.forEach { measure(job, it, 0) }
            if (splitBytes > 0L) {
                val dir = File(com.rootfiles.app.App.instance.cacheDir, "archives").apply { mkdirs() }
                val temp = File(dir, "split-${System.nanoTime()}-${name}")
                var parts: List<File> = emptyList()
                val writtenDests = mutableListOf<String>()
                var splitDone = false
                try {
                    packToFile(sources, temp, kind, level, password, job, splitBytes)
                    parts = if (temp.exists()) {
                        listOf(temp)
                    } else {
                        dir.listFiles { f -> f.name.startsWith("${temp.name}.") }?.sortedBy { it.name }.orEmpty()
                    }
                    val outNames = parts.indices.map { idx ->
                        if (temp.exists()) name else "$name.${(idx + 1).toString().padStart(3, '0')}"
                    }
                    if (!overwrite) {
                        outNames.firstOrNull { to.stat(Paths.child(folder, it)) != null }?.let {
                            throw IOException("$it already exists")
                        }
                    }
                    parts.forEachIndexed { idx, partFile ->
                        val dest = Paths.child(folder, outNames[idx])
                        val staging = dest + PART
                        if (to.stat(staging)?.isLink == true) throw IOException("Refusing to write through a link")
                        try {
                            partFile.inputStream().buffered().use { input -> to.write(staging).use { input.copyTo(it) } }
                            if (overwrite && !Paths.isLocal(dest) && to.stat(dest) != null) to.delete(dest)
                            to.rename(staging, dest)
                            writtenDests.add(dest)
                        } catch (e: IOException) {
                            runCatching { if (to.stat(staging) != null) to.delete(staging) }
                            throw e
                        }
                    }
                    splitDone = true
                    job.resultFolder = folder
                } finally {
                    password?.fill('\u0000')
                    temp.delete()
                    parts.forEach { it.delete() }
                    if (!splitDone) {
                        writtenDests.forEach { dest ->
                            runCatching { if (to.stat(dest) != null) to.delete(dest) }
                        }
                    }
                }
                return@start
            }
            val part = target + PART
            if (to.stat(part)?.isLink == true) throw IOException("Refusing to write through a link")
            var done = false
            try {
                if (kind == Pack.SEVEN_Z) {
                    if (Paths.isLocal(part) && !DeviceFs.usesShell(part)) {
                        packToFile(sources, File(part), kind, level, password, job)
                    } else {
                        val dir = File(com.rootfiles.app.App.instance.cacheDir, "archives").apply { mkdirs() }
                        val temp = File.createTempFile("pack", ".7z", dir)
                        try {
                            packToFile(sources, temp, kind, level, password, job)
                            temp.inputStream().use { input -> to.write(part).use { input.copyTo(it) } }
                        } finally {
                            temp.delete()
                        }
                    }
                } else {
                    to.write(part).use { raw -> packToStream(sources, raw.buffered(), kind, level, password, job) }
                }
                // the old archive is only removed once the new one is complete
                if (old != null && !Paths.isLocal(target)) to.delete(target)
                to.rename(part, target)
                done = true
                job.resultFolder = folder
            } finally {
                password?.fill('\u0000')
                if (!done) {
                    try {
                        if (to.stat(part) != null) to.delete(part)
                    } catch (_: IOException) {
                        // leftover temporary file
                    }
                }
            }
        }
    }

    private fun pump(job: Job?, input: InputStream, output: OutputStream) {
        if (job != null) {
            job.pump(input, output)
        } else {
            input.copyTo(output)
        }
    }

    fun makeFolders(dir: String) {
        val fs = Fs.of(dir)
        if (fs.stat(dir) != null) return
        Paths.parent(dir)?.let { makeFolders(it) }
        fs.mkdir(dir)
    }

    private fun addZip(
        job: Job?,
        zip: net.lingala.zip4j.io.outputstream.ZipOutputStream,
        entry: FileEntry,
        name: String,
        depth: Int,
        level: Level,
        encrypted: Boolean,
    ) {
        job?.check()
        job?.let { it.current = entry.name }
        val params = ZipParameters().apply {
            fileNameInZip = if (entry.isDir) "$name/" else name
            if (entry.modified > 0) lastModifiedFileTime = entry.modified
            if (entry.isDir) {
                compressionMethod = CompressionMethod.STORE
                entrySize = 0L
            } else if (level == Level.STORE && entry.size >= 0) {
                compressionMethod = CompressionMethod.STORE
                entrySize = entry.size
            } else {
                compressionMethod = CompressionMethod.DEFLATE
                compressionLevel = when (level) {
                    Level.STORE -> CompressionLevel.NO_COMPRESSION
                    Level.FAST -> CompressionLevel.FASTEST
                    Level.NORMAL -> CompressionLevel.NORMAL
                    Level.MAXIMUM -> CompressionLevel.MAXIMUM
                }
            }
            if (encrypted && !entry.isDir) {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.AES
                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
        }
        if (entry.isDir) {
            if (entry.isLink || depth > MAX_DEPTH) return
            zip.putNextEntry(params)
            zip.closeEntry()
            Fs.of(entry.path).list(entry.path).forEach { addZip(job, zip, it, "$name/${it.name}", depth + 1, level, encrypted) }
        } else {
            Fs.of(entry.path).read(entry.path).use { input ->
                zip.putNextEntry(params)
                pump(job, input, zip)
                zip.closeEntry()
            }
        }
        job?.let { it.doneItems++ }
    }

    private fun addSevenZ(job: Job?, seven: SevenZOutputFile, entry: FileEntry, name: String, depth: Int) {
        job?.check()
        job?.let { it.current = entry.name }
        if (entry.isDir) {
            if (entry.isLink || depth > MAX_DEPTH) return
            val header = SevenZArchiveEntry().apply {
                this.name = "$name/"
                isDirectory = true
                if (entry.modified > 0) setLastModifiedDate(java.util.Date(entry.modified))
            }
            seven.putArchiveEntry(header)
            seven.closeArchiveEntry()
            Fs.of(entry.path).list(entry.path).forEach { addSevenZ(job, seven, it, "$name/${it.name}", depth + 1) }
        } else {
            val header = SevenZArchiveEntry().apply {
                this.name = name
                isDirectory = false
                if (entry.modified > 0) setLastModifiedDate(java.util.Date(entry.modified))
            }
            seven.putArchiveEntry(header)
            Fs.of(entry.path).read(entry.path).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    job?.check()
                    val n = input.read(buf)
                    if (n < 0) break
                    seven.write(buf, 0, n)
                    job?.let {
                        it.doneBytes += n
                        Operations.progressed()
                    }
                }
            }
            seven.closeArchiveEntry()
        }
        job?.let { it.doneItems++ }
    }

    private fun addTar(job: Job?, tar: TarArchiveOutputStream, entry: FileEntry, name: String, depth: Int) {
        job?.check()
        job?.let { it.current = entry.name }
        val mode = entry.perms?.let { com.rootfiles.app.fs.Format.mode(it) }
        if (entry.isDir) {
            if (entry.isLink || depth > MAX_DEPTH) return
            val header = TarArchiveEntry("$name/")
            if (entry.modified > 0) header.setModTime(entry.modified)
            if (mode != null) header.mode = 0x4000 or mode
            tar.putArchiveEntry(header)
            tar.closeArchiveEntry()
            Fs.of(entry.path).list(entry.path).forEach { addTar(job, tar, it, "$name/${it.name}", depth + 1) }
        } else {
            // a tar header states the size before the data, so read the current one
            val size = if (entry.size >= 0) entry.size else Fs.of(entry.path).stat(entry.path)?.size ?: entry.size
            if (size < 0) throw IOException("${entry.name}: size unknown")
            val header = TarArchiveEntry(name)
            header.size = size
            if (entry.modified > 0) header.setModTime(entry.modified)
            if (mode != null) header.mode = 0x8000 or mode
            Fs.of(entry.path).read(entry.path).use { input ->
                tar.putArchiveEntry(header)
                pump(job, input, tar)
                tar.closeArchiveEntry()
            }
        }
        job?.let { it.doneItems++ }
    }

    /** Everything in an archive, into [destDir]. */
    fun extract(archive: String, destDir: String): Job =
        Operations.start("Extracting ${Paths.name(archive)}", "Extract") { job ->
            try {
                val top = ArchiveFs.list(Paths.archiveRoot(archive))
                makeFolders(destDir)
                top.forEach { measure(job, it, 0) }
                for (entry in top) {
                    job.check()
                    try {
                        one(job, entry, destDir, move = false, depth = 0)
                    } catch (e: Cancelled) {
                        throw e
                    } catch (e: PasswordRequired) {
                        throw e
                    } catch (e: Exception) {
                        job.fail(entry.name, e)
                    }
                }
                job.resultFolder = destDir
            } catch (e: PasswordRequired) {
                job.retry = { extract(archive, destDir) }
                job.needsPassword = e.archive
                throw e
            }
        }
}
