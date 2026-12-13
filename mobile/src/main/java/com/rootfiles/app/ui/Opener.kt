package com.rootfiles.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.webkit.MimeTypeMap
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.setPadding
import com.rootfiles.app.App
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.ops.ArchiveKind
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.quote
import com.rootfiles.app.theme.dp
import com.rootfiles.app.viewer.DatabaseActivity
import com.rootfiles.app.viewer.TextEditorActivity
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** What happens when a file is tapped. */
object Opener {
    private const val APK_MIME = "application/vnd.android.package-archive"

    /** Text endings that Android's own table of types doesn't know. */
    private val plainText = "log md conf cfg ini prop properties yml yaml toml gradle kt sql smali sh bash rc".split(' ').toSet()
    /** Types outside "text/" that are still written as text. */
    private val textTypes = setOf("application/json", "application/xml", "application/javascript", "application/x-sh")

    fun mime(entry: FileEntry): String? {
        val ending = entry.extension
        return when {
            ending.isEmpty() -> null
            ending == "apk" -> APK_MIME
            ending in plainText -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ending) ?: "application/octet-stream"
        }
    }

    fun isScript(entry: FileEntry) = !entry.isDir && (entry.extension == "sh" || entry.extension == "bash")

    fun isText(entry: FileEntry): Boolean {
        val type = mime(entry) ?: return false
        return type.startsWith("text/") || type in textTypes
    }

    private val databaseEndings = setOf("db", "sqlite", "sqlite3", "db3")
    /** The first bytes of every SQLite 3 file, as its file format describes them. */
    private val sqliteHeader = "SQLite format 3\u0000".toByteArray()

    /** By its ending, or, for a file the app can read, by how it begins. */
    fun isDatabase(entry: FileEntry): Boolean {
        if (entry.isDir) return false
        if (entry.extension in databaseEndings) return true
        if (!Paths.isLocal(entry.path) || entry.size < sqliteHeader.size) return false
        return try {
            File(entry.path).inputStream().use { input ->
                val start = ByteArray(sqliteHeader.size)
                input.read(start) == start.size && start.contentEquals(sqliteHeader)
            }
        } catch (_: IOException) {
            false
        }
    }

    /** A tap on a file: packages, archives, scripts and databases first, then other apps. */
    fun open(activity: MainActivity, entry: FileEntry) {
        when {
            entry.extension == "apk" -> installer(activity, entry)
            ArchiveKind.of(entry.name) != null -> activity.browseArchive(entry)
            isScript(entry) -> script(activity, entry)
            isDatabase(entry) -> database(activity, entry)
            else -> {
                val type = mime(entry)
                if (type == null) openAs(activity, entry) else handOver(activity, entry, type)
            }
        }
    }

    /** Lets another app open the file; with at most one app able to, shows our own "Open using" list instead. */
    private fun handOver(activity: MainActivity, entry: FileEntry, type: String) {
        val probe = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://${App.instance.packageName}.files/probe"), type)
        // A file the app can only reach through root or Shizuku goes out as a copy, which our own
        // editor couldn't save back; our own list opens it in place
        val protected = Paths.isLocal(entry.path) && !File(entry.path).canRead()
        if (protected || activity.packageManager.queryIntentActivities(probe, 0).size <= 1) {
            openAs(activity, entry)
        } else {
            external(activity, entry, type)
        }
    }

    fun text(context: Context, entry: FileEntry, readOnly: Boolean) {
        context.startActivity(
            Intent(context, TextEditorActivity::class.java)
                .putExtra(TextEditorActivity.PATH, entry.path)
                .putExtra(TextEditorActivity.READ_ONLY, readOnly),
        )
    }

    fun database(context: Context, entry: FileEntry) {
        context.startActivity(Intent(context, DatabaseActivity::class.java).putExtra(DatabaseActivity.PATH, entry.path))
    }

    fun openAs(activity: MainActivity, entry: FileEntry, readOnly: Boolean = false) {
        val choices = mutableListOf(
            Dialogs.Choice("As text", FileType.TEXT.icon) { text(activity, entry, readOnly) },
            Dialogs.Choice("As a picture", FileType.IMAGE.icon) { external(activity, entry, "image/*") },
            Dialogs.Choice("As sound", FileType.MUSIC.icon) { external(activity, entry, "audio/*") },
            Dialogs.Choice("As video", FileType.VIDEO.icon) { external(activity, entry, "video/*") },
            Dialogs.Choice("With another app", FileType.OTHER.icon) { external(activity, entry, "*/*", chooser = true) },
        )
        if (isDatabase(entry) || FileType.of(entry) == FileType.DATABASE) {
            choices.add(0, Dialogs.Choice("As a database", FileType.DATABASE.icon) { database(activity, entry) })
        }
        Dialogs.choose(activity, "Open using", choices)
    }

    /** True when only root or Shizuku can read the file, or the archive it sits in. */
    fun rootOnly(path: String): Boolean = when {
        Paths.isArchive(path) -> rootOnly(Paths.splitArchive(path).first)
        Paths.isLocal(path) -> !File(path).canRead()
        else -> false
    }

    /** True when picking the file for another app should ask first: root-only, or inside Root Files' own data. */
    fun needsConsent(path: String, ownDirs: List<File>): Boolean = when {
        Paths.isArchive(path) -> needsConsent(Paths.splitArchive(path).first, ownDirs)
        Paths.isLocal(path) -> rootOnly(path) || isOwn(File(path), ownDirs)
        else -> false
    }

    /** True when a link to the file itself would be unreadable to others or expose Root Files' own data. */
    fun needsCopy(path: String, ownDirs: List<File>): Boolean =
        !Paths.isLocal(path) || !File(path).canRead() || isOwn(File(path), ownDirs)

    /** Root Files' private folders: app data, device-protected data, and its Android/data and Android/obb folders. */
    fun ownDirs(context: Context): List<File> =
        listOf(context.dataDir, context.createDeviceProtectedStorageContext().dataDir) +
            context.getExternalFilesDirs(null).filterNotNull().mapNotNull { it.parentFile } +
            context.obbDirs.filterNotNull()

    /** Rooted views of shared storage (/data/media/0, /mnt/user/0/emulated/0, …) are bind mounts, not links. */
    private val rawStorage = Regex("""/(?:data/media|mnt/[^/]+/[^/]+/emulated)/(\d+)(/.*)?""")

    /** The /storage/emulated form of a raw shared-storage path; other paths come back unchanged. */
    fun storageForm(path: String): String =
        rawStorage.matchEntire(path)?.let { "/storage/emulated/${it.groupValues[1]}${it.groupValues[2]}" } ?: path

    /** True when the resolved [path] is inside one of [ownDirs]. Shared storage ignores letter case, so its paths do too. */
    fun isOwnPath(path: String, ownDirs: List<File>): Boolean {
        val file = storageForm(path)
        return ownDirs.any { dir ->
            val own = try {
                storageForm(dir.canonicalPath)
            } catch (_: IOException) {
                return@any false
            }
            if (file.startsWith("/storage/") && own.startsWith("/storage/")) {
                Paths.isWithin(file.lowercase(), own.lowercase())
            } else {
                Paths.isWithin(file, own)
            }
        }
    }

    /** A picked file asks first when Root Files couldn't open it itself (null), or when it really is Root Files' own data. */
    fun pickNeedsConsent(realPath: String?, ownDirs: List<File>): Boolean = realPath == null || isOwnPath(realPath, ownDirs)

    /** A cache copy of a file picked for another app, and whether the user has to agree before it goes. */
    class Picked(val file: File, val ask: Boolean)

    /**
     * Copies the picked file to the cache. A local file is opened once, judged by the path that open file really
     * has, and copied from that same open file, so a link swapped after the check can't change what is sent.
     */
    @Throws(IOException::class)
    fun pick(context: Context, entry: FileEntry): Picked {
        val path = entry.path
        val ownDirs = ownDirs(context)
        if (!Paths.isLocal(path)) {
            return Picked(cacheCopy(context, entry, Fs.of(path).read(path)), needsConsent(path, ownDirs))
        }
        val opened = try {
            ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: FileNotFoundException) {
            return Picked(cacheCopy(context, entry, Fs.of(path).read(path)), ask = true)
        }
        val input = ParcelFileDescriptor.AutoCloseInputStream(opened)
        val realPath = try {
            Os.readlink("/proc/self/fd/${opened.fd}")
        } catch (_: ErrnoException) {
            null
        }
        return Picked(cacheCopy(context, entry, input), pickNeedsConsent(realPath, ownDirs))
    }

    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Follows links; a file that can't be resolved counts as own. */
    private fun isOwn(file: File, ownDirs: List<File>): Boolean {
        val path = try {
            file.canonicalPath
        } catch (_: IOException) {
            return true
        }
        return isOwnPath(path, ownDirs)
    }

    /** A link other apps can read. Files only root or the network can reach, and Root Files' own data, are copied to the cache first. */
    @Throws(IOException::class)
    fun contentUri(context: Context, entry: FileEntry, ownDirs: List<File> = ownDirs(context)): Uri {
        val file = if (needsCopy(entry.path, ownDirs)) {
            cacheCopy(context, entry, Fs.of(entry.path).read(entry.path))
        } else {
            File(entry.path)
        }
        return uriFor(context, file)
    }

    /** Copies [input] into the cache under the entry's name and closes it. */
    private fun cacheCopy(context: Context, entry: FileEntry, input: InputStream): File = input.use {
        val folder = File(context.cacheDir, "open/${(entry.path + entry.modified + entry.size).hashCode()}")
        folder.mkdirs()
        val file = File(folder, entry.name)
        val part = File(folder, ".part")
        part.outputStream().use { out -> input.copyTo(out) }
        if (!part.renameTo(file)) throw IOException("Could not prepare the file")
        file
    }

    fun external(activity: MainActivity, entry: FileEntry, mime: String, chooser: Boolean = false) {
        activity.busy("One moment…", { contentUri(activity, entry) }) { uri ->
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                activity.startActivity(if (chooser) Intent.createChooser(view, "Open using") else view)
            } catch (_: ActivityNotFoundException) {
                activity.toast("No app was found that can open this type of file", true)
            } catch (_: SecurityException) {
                activity.toast("The app could not open this file", true)
            }
        }
    }

    fun send(activity: MainActivity, entries: List<FileEntry>) {
        val files = entries.filter { !it.isDir }
        if (files.isEmpty()) return
        val work = {
            val own = ownDirs(activity)
            ArrayList(files.map { contentUri(activity, it, own) })
        }
        activity.busy("One moment…", work) { uris ->
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).setType(mime(files[0]) ?: "*/*").putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            val clip = android.content.ClipData.newRawUri("", uris[0])
            uris.drop(1).forEach { clip.addItem(android.content.ClipData.Item(it)) }
            intent.clipData = clip
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                activity.startActivity(Intent.createChooser(intent, "Share"))
            } catch (_: ActivityNotFoundException) {
                activity.toast("No app can send these files")
            }
        }
    }

    private fun installer(activity: MainActivity, entry: FileEntry) {
        Dialogs.builder(activity).setTitle("App package")
            .setMessage("Install this app, or look inside it?")
            .setPositiveButton("Install") { _, _ -> external(activity, entry, APK_MIME) }
            .setNeutralButton("Look inside") { _, _ -> activity.browseArchive(entry) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun script(activity: MainActivity, entry: FileEntry) {
        Dialogs.builder(activity).setTitle("Shell script")
            .setMessage("Read this script, or run it?")
            .setPositiveButton("Read") { _, _ -> text(activity, entry, readOnly = false) }
            .setNeutralButton("Run") { _, _ ->
                if (!Paths.isLocal(entry.path)) {
                    activity.toast("Copy the script to this device before running it", true)
                } else {
                    Dialogs.confirm(
                        activity, "Run ${entry.name}?",
                        when {
                            Root.isRoot -> "The script will run with root access and can change anything on the device."
                            Root.granted -> "The script will run through Shizuku, with more access than a normal app."
                            else -> "The script will run without root access."
                        },
                        "Run",
                    ) { run(activity, entry) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun run(activity: MainActivity, entry: FileEntry) {
        activity.busy("Running the script…", {
            val folder = Paths.parent(entry.path) ?: "/"
            val command = "cd ${quote(folder)} && sh ${quote(entry.path)} 2>&1"
            val process = if (Root.granted) {
                Root.stream(command)
            } else {
                ProcessBuilder("sh", "-c", command).start()
            }
            process.outputStream.close()
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().forEachLine {
                        synchronized(output) { if (output.length < 200_000) output.appendLine(it) }
                    }
                } catch (_: IOException) {
                    // the script was stopped
                }
            }
            reader.start()
            val ended = process.waitFor(600, TimeUnit.SECONDS)
            if (!ended) process.destroy()
            reader.join(2000)
            synchronized(output) {
                output.toString() + if (ended) "\n[exit code ${process.exitValue()}]" else "\n[stopped: took too long]"
            }
        }) { output ->
            val text = TextView(activity).apply {
                this.text = output
                textSize = 13f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(activity.dp(24))
            }
            Dialogs.builder(activity).setTitle("What the script printed")
                .setView(ScrollView(activity).apply { addView(text) })
                .setPositiveButton("OK", null)
                .show()
            activity.reload()
        }
    }
}
