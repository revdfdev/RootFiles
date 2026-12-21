package com.rootfiles.app.fs

import com.rootfiles.app.App
import com.rootfiles.app.shell.LsParser
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.ShellResult
import com.rootfiles.app.shell.quote
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Everything the app does to files goes through this. All calls block. */
interface FileSystem {
    @Throws(IOException::class) fun list(dir: String): List<FileEntry>
    /** Null when nothing is there. */
    @Throws(IOException::class) fun stat(path: String): FileEntry?
    @Throws(IOException::class) fun read(path: String): InputStream
    /** Creates the file, or replaces the contents of an existing one. */
    @Throws(IOException::class) fun write(path: String): OutputStream
    /** Makes [data] the contents of [path]; the shell-backed version swaps it in whole, never half-written. */
    @Throws(IOException::class) fun replace(path: String, data: ByteArray) = write(path).use { it.write(data) }
    @Throws(IOException::class) fun mkdir(path: String)
    /** Removes a file, link, or folder with everything in it. Links are never followed. */
    @Throws(IOException::class) fun delete(path: String)
    @Throws(IOException::class) fun rename(from: String, to: String)
    fun setModified(path: String, millis: Long) {}
    val writable: Boolean get() = true
}

fun FileSystem.createFile(path: String) {
    if (stat(path) != null) throw IOException("${Paths.name(path)} already exists")
    write(path).close()
}

/** Uses the app's own access: shared storage once "all files access" is allowed. */
object LocalFs : FileSystem {
    override fun list(dir: String): List<FileEntry> {
        val names = File(dir).list() ?: throw IOException(
            if (File(dir).exists()) "Permission denied" else "Folder not found",
        )
        return names.mapNotNull { stat(Paths.child(dir, it)) ?: unreadable(dir, it) }
    }

    private fun unreadable(dir: String, name: String) =
        FileEntry(name, Paths.child(dir, name), isDir = File(Paths.child(dir, name)).isDirectory)

    override fun stat(path: String): FileEntry? = StatReader.stat(path)

    override fun read(path: String): InputStream = File(path).inputStream()

    override fun write(path: String): OutputStream = File(path).outputStream()

    override fun mkdir(path: String) {
        if (!File(path).mkdir() && !File(path).isDirectory) throw IOException("Could not create ${Paths.name(path)}")
    }

    override fun delete(path: String) {
        val p = File(path).toPath()
        val attrs = try {
            java.nio.file.Files.readAttributes(
                p,
                java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: java.nio.file.NoSuchFileException) {
            return
        }
        if (attrs.isDirectory && !attrs.isSymbolicLink) {
            if (java.nio.file.Files.isSymbolicLink(p)) throw IOException("Refusing to delete through a link: $path")
            val children = File(path).list() ?: throw IOException("Permission denied: $path")
            children.forEach { delete(Paths.child(path, it)) }
        }
        if (!File(path).delete()) throw IOException("Could not delete ${Paths.name(path)}")
    }

    override fun rename(from: String, to: String) {
        if (!File(from).renameTo(File(to))) throw IOException("Could not rename ${Paths.name(from)}")
    }

    override fun setModified(path: String, millis: Long) {
        if (millis > 0) File(path).setLastModified(millis)
    }
}

/** Runs shell commands as root. */
object RootFs : FileSystem {
    override fun list(dir: String): List<FileEntry> = resolveLinks(dir, LsParser.list(dir, Root::run))

    /** Marks links that lead to folders, so they open like folders. */
    private fun resolveLinks(dir: String, entries: List<FileEntry>): List<FileEntry> {
        val links = entries.filter { it.isLink }
        if (links.isEmpty()) return entries
        val words = links.joinToString(" ") { quote(it.path) }
        // numbers, not names: a name with a line break would print as two
        val folders = Root.run("i=0; for f in $words; do [ -d \"\$f\" ] && echo \$i; i=\$((i+1)); done; true")
            .out.mapNotNull { it.toIntOrNull() }.mapNotNull { links.getOrNull(it)?.path }.toHashSet()
        return entries.map { if (it.path in folders) it.copy(isDir = true) else it }
    }

    override fun stat(path: String): FileEntry? {
        if (path == "/") return FileEntry("/", "/", isDir = true)
        val result = Root.run("toybox ls -ldb ${quote(path)}")
        val parent = Paths.parent(path) ?: "/"
        val entry = result.out.firstOrNull()?.let { LsParser.parseLine(it, parent) } ?: return null
        // more lines only come from a link target with a line break, so the target is cut short
        val target = if (entry.isLink && result.out.size > 1) "" else entry.linkTarget
        val named = entry.copy(name = Paths.name(path), path = path, linkTarget = target)
        return if (named.isLink && Root.run("[ -d ${quote(path)} ]").ok) named.copy(isDir = true) else named
    }

    override fun read(path: String): InputStream {
        val process = Root.stream("cat ${quote(path)}")
        return object : FilterInputStream(process.inputStream) {
            override fun read(): Int = super.read().also { if (it < 0) finish() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it < 0) finish() }
            private fun finish() {
                if (process.waitFor() != 0) {
                    val message = process.errorStream.bufferedReader().readText().trim()
                    throw FileNotFoundException(message.ifEmpty { "Could not read $path" })
                }
            }
            override fun close() {
                super.close()
                process.destroy()
            }
        }
    }

    internal fun writeScript(path: String) =
        "if [ -L ${quote(path)} ]; then echo 'Refusing to write through a link' >&2; exit 1; fi; cat > ${quote(path)}"

    // "cat >" keeps the owner and permissions of a file that is already there
    override fun write(path: String): OutputStream = streamTo(writeScript(path), path)

    /** Feeds what is written to [script]'s input; closing fails with its error text when it doesn't succeed. */
    private fun streamTo(script: String, path: String): OutputStream {
        val process = Root.stream(script)
        return object : FilterOutputStream(process.outputStream) {
            private var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                finishStreamWrite(process, path) { super.close() }
            }
        }
    }

    internal fun finishStreamWrite(process: Process, path: String, closeStream: () -> Unit) {
        try {
            var closeError: IOException? = null
            try {
                closeStream()
            } catch (e: IOException) {
                closeError = e
            }
            if (process.waitFor() != 0) {
                val stderr = process.errorStream.bufferedReader().readText().trim()
                if (stderr.isNotEmpty()) throw IOException(stderr)
                closeError?.let { throw it }
                throw IOException("Could not write $path")
            }
            closeError?.let { throw it }
        } finally {
            process.destroy()
        }
    }

    override fun mkdir(path: String) {
        Root.check("mkdir -p ${quote(path)}")
    }

    override fun delete(path: String) {
        if (path.trimEnd('/').isEmpty()) throw IOException("Refusing to delete the root folder")
        Root.check("rm -rf ${quote(path)}")
    }

    override fun rename(from: String, to: String) {
        Root.check("mv ${quote(from)} ${quote(to)}")
    }

    override fun setModified(path: String, millis: Long) {
        if (millis > 0) Root.run("touch -m -d @${millis / 1000} ${quote(path)}")
    }

    override fun replace(path: String, data: ByteArray) = streamTo(saveScript(path), path).use { it.write(data) }

    /**
     * Saves its input to [path] in one run; through a link, to the file it points to.
     *
     * As [root], in a folder only [root] can change, the new version is written next to the file
     * under a name that can't be guessed, given the file's owner, permissions and SELinux label, and
     * moved over it in one step, so a save that is cut off leaves the old file whole. Anywhere else
     * it is written in place: in a folder another app can change, that app could swap the new
     * version for a link before its owner is set, and without root the owner can't be set at all.
     * A file mounted over (by a Magisk module) can't be replaced either, so it is written into.
     * It runs in a subshell, so its "exit" never ends a long-running shell.
     */
    internal fun saveScript(path: String, root: String = "0") = """
        (
        f=${'$'}(readlink -f ${quote(path)}) && [ -n "${'$'}f" ] || f=${quote(path)}
        d=${'$'}{f%/*}
        set -- ${'$'}(stat -c '%u %A' "${'$'}{d:-/}" 2>/dev/null)
        swap=
        case "${'$'}(id -u) ${'$'}1 ${'$'}2" in
          "$root $root "?????w*|"$root $root "????????w*) ;;
          "$root $root "*) swap=1 ;;
        esac
        if [ -z "${'$'}swap" ]; then cat > "${'$'}f"; exit; fi
        t=
        fail() { [ -z "${'$'}t" ] || rm -f "${'$'}t"; echo "${'$'}1" >&2; exit 1; }
        t=${'$'}(mktemp "${'$'}f.rf-new.XXXXXX") || fail "Could not create the new version"
        cat > "${'$'}t" || fail "The new version was not written"
        if [ -e "${'$'}f" ]; then
          owner=${'$'}(stat -c %u:%g "${'$'}f") && chown "${'$'}owner" "${'$'}t" || fail "Could not give the new version the file's owner"
          mode=${'$'}(stat -c %a "${'$'}f") && chmod "${'$'}mode" "${'$'}t" || fail "Could not give the new version the file's permissions"
          # chcon only when the labels differ: it may not be allowed even as root
          label=${'$'}(stat -c %C "${'$'}f" 2>/dev/null) || label=
          case "${'$'}label" in
            ""|"?"|"${'$'}(stat -c %C "${'$'}t" 2>/dev/null)") ;;
            *) chcon "${'$'}label" "${'$'}t" || fail "Could not give the new version the file's SELinux label (${'$'}label)" ;;
          esac
        fi
        mv -f "${'$'}t" "${'$'}f" 2>/dev/null || { cat "${'$'}t" > "${'$'}f" && rm -f "${'$'}t"; } || fail "Could not save ${'$'}f"
        )
    """.trimIndent()
}

/**
 * Device paths. Shared storage uses the app's own access when that works; everything else
 * uses root when it has been granted.
 */
object DeviceFs : FileSystem {
    private fun isShared(path: String) =
        (path.startsWith("/storage/") || path == "/sdcard" || path.startsWith("/sdcard/")) &&
            !path.contains("/Android/data") && !path.contains("/Android/obb")

    /** Without root, system folders are still listed with "ls", which shows more than the Java calls. */
    private fun listWithoutRoot(dir: String): List<FileEntry> {
        if (!isShared(dir)) {
            val entries = shellList(dir)
            if (entries.isNotEmpty()) return entries
        }
        return try {
            LocalFs.list(dir)
        } catch (e: IOException) {
            // Android hides "/" and "/storage" from apps, so show the folders known to be there
            KnownFolders.list(dir).ifEmpty { throw e }
        }
    }

    private fun shellList(dir: String): List<FileEntry> = try {
        LsParser.list(dir) { command ->
            val process = ProcessBuilder("sh", "-c", "$command 2>/dev/null").start()
            val lines = process.inputStream.bufferedReader().use { it.readLines() }
            ShellResult(lines, emptyList(), process.waitFor())
        }.map {
            if (it.isLink && java.io.File(it.path).isDirectory) it.copy(isDir = true) else it
        }
    } catch (_: IOException) {
        emptyList()
    }

    /** The app's own private folders, which Shizuku's shell may not enter. */
    private fun isOwn(path: String): Boolean {
        val name = App.instance.packageName
        return listOf(App.instance.applicationInfo.dataDir, "/data/data/$name", "/data/user/0/$name")
            .any { path == it || path.startsWith("$it/") }
    }

    /** Whether changes to [path] go through the elevated shell. */
    fun usesShell(path: String) = Root.granted && !(Root.shellOnly && isOwn(path))

    private fun <T> choose(path: String, op: (FileSystem) -> T): T {
        if (!usesShell(path)) return op(LocalFs)
        if (!isShared(path)) return op(RootFs)
        return try {
            op(LocalFs)
        } catch (_: IOException) {
            op(RootFs)
        }
    }

    override fun list(dir: String): List<FileEntry> {
        if (!Root.granted) return listWithoutRoot(dir)
        return try {
            choose(dir) { it.list(dir) }
        } catch (e: IOException) {
            // what Shizuku's shell can't open, the app may still show
            if (Root.shellOnly) listWithoutRoot(dir) else throw e
        }
    }
    override fun stat(path: String) = choose(path) { it.stat(path) }
    override fun read(path: String) = choose(path) { it.read(path) }
    override fun write(path: String) = choose(path) { it.write(path) }
    override fun replace(path: String, data: ByteArray) = choose(path) { it.replace(path, data) }
    override fun mkdir(path: String) = choose(path) { it.mkdir(path) }
    override fun delete(path: String) = choose(path) { it.delete(path) }
    override fun rename(from: String, to: String) = choose(to) { it.rename(from, to) }
    override fun setModified(path: String, millis: Long) = choose(path) { it.setModified(path, millis) }
}

object Fs {
    fun of(path: String): FileSystem = when {
        Paths.isSmb(path) -> SmbFs
        Paths.isSftp(path) -> SftpFs
        Paths.isFtp(path) -> FtpFs
        Paths.isWebDav(path) -> WebDavFs
        Paths.isSaf(path) -> SafFs
        Paths.isArchive(path) -> ArchiveFs
        else -> DeviceFs
    }
}
