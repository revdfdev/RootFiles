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
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val MAX_DEPTH = 64
private const val PART = ".rfpart"

/** Copy, move, delete, link and archive jobs. */
object Transfer {

    fun copy(sources: List<FileEntry>, destDir: String, move: Boolean): Job {
        val verb = if (move) "Move" else "Copy"
        return Operations.start("${if (move) "Moving" else "Copying"} ${describe(sources)}", verb) { job ->
            sources.forEach { source ->
                if (source.isDir && Paths.isWithin(destDir, source.path)) {
                    throw IOException("A folder can't be pasted inside itself")
                }
            }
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
        val valid = if (Paths.isSmb(destDir) || Paths.isSaf(destDir)) Paths.isSafeEntryName(name) else Paths.isValidName(name)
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

    enum class Pack(val ending: String) { ZIP(".zip"), TAR(".tar"), TAR_GZ(".tar.gz") }

    fun archive(sources: List<FileEntry>, target: String, kind: Pack, overwrite: Boolean = false): Job {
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
            val part = target + PART
            if (to.stat(part)?.isLink == true) throw IOException("Refusing to write through a link")
            var done = false
            try {
                to.write(part).use { raw ->
                    val out = raw.buffered()
                    if (kind == Pack.ZIP) {
                        ZipOutputStream(out).use { zip -> sources.forEach { addZip(job, zip, it, it.name, 0) } }
                    } else {
                        val compressed: OutputStream = if (kind == Pack.TAR_GZ) GzipCompressorOutputStream(out) else out
                        TarArchiveOutputStream(compressed, "UTF-8").use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                            sources.forEach { addTar(job, tar, it, it.name, 0) }
                        }
                    }
                }
                // the old archive is only removed once the new one is complete
                if (old != null && !Paths.isLocal(target)) to.delete(target)
                to.rename(part, target)
                done = true
                job.resultFolder = folder
            } finally {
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

    fun makeFolders(dir: String) {
        val fs = Fs.of(dir)
        if (fs.stat(dir) != null) return
        Paths.parent(dir)?.let { makeFolders(it) }
        fs.mkdir(dir)
    }

    private fun addZip(job: Job, zip: ZipOutputStream, entry: FileEntry, name: String, depth: Int) {
        job.check()
        job.current = entry.name
        if (entry.isDir) {
            if (entry.isLink || depth > MAX_DEPTH) return
            zip.putNextEntry(ZipEntry("$name/").apply { if (entry.modified > 0) time = entry.modified })
            zip.closeEntry()
            Fs.of(entry.path).list(entry.path).forEach { addZip(job, zip, it, "$name/${it.name}", depth + 1) }
        } else {
            Fs.of(entry.path).read(entry.path).use { input ->
                zip.putNextEntry(ZipEntry(name).apply { if (entry.modified > 0) time = entry.modified })
                job.pump(input, zip)
                zip.closeEntry()
            }
        }
        job.doneItems++
    }

    private fun addTar(job: Job, tar: TarArchiveOutputStream, entry: FileEntry, name: String, depth: Int) {
        job.check()
        job.current = entry.name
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
            val size = Fs.of(entry.path).stat(entry.path)?.size ?: entry.size
            if (size < 0) throw IOException("${entry.name}: size unknown")
            val header = TarArchiveEntry(name)
            header.size = size
            if (entry.modified > 0) header.setModTime(entry.modified)
            if (mode != null) header.mode = 0x8000 or mode
            Fs.of(entry.path).read(entry.path).use { input ->
                tar.putArchiveEntry(header)
                job.pump(input, tar)
                tar.closeArchiveEntry()
            }
        }
        job.doneItems++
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
