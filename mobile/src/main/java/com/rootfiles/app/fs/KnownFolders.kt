package com.rootfiles.app.fs

import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import com.rootfiles.app.App
import com.rootfiles.app.shell.Root
import java.io.File

/**
 * Android hides some folders, such as "/" and "/storage", from apps. What can still be shown comes
 * from the system itself: its public folder names, the mount table and the list of storage volumes.
 */
object KnownFolders {
    /** The first folder of each path: where something is mounted, or a folder Android names. */
    fun topNames(paths: List<String>): List<String> =
        paths.mapNotNull { it.trim('/').substringBefore('/').ifEmpty { null } }.distinct().sorted()

    private fun names(dir: String): List<String> = when (dir.trimEnd('/')) {
        "" -> {
            val named = listOfNotNull(
                Environment.getRootDirectory(),
                Environment.getDataDirectory(),
                Environment.getDownloadCacheDirectory(),
                Environment.getExternalStorageDirectory(),
                if (Build.VERSION.SDK_INT >= 30) Environment.getStorageDirectory() else null,
            ).map { it.absolutePath }
            topNames(named + Mounts.read().map { it.point } + "/sdcard")
        }
        "/storage" -> {
            val manager = App.instance.getSystemService(StorageManager::class.java)
            listOf("emulated") + manager.storageVolumes.filter { it.isRemovable }.mapNotNull { it.uuid }
        }
        // each Android user has a numbered folder; an app can only reach its own
        "/storage/emulated" -> listOf((Process.myUid() / 100_000).toString())
        // the way to "/data/local/tmp", which Shizuku's shell can use though it can't list its parents
        "/data" -> if (Root.shellOnly) listOf("local") else emptyList()
        "/data/local" -> if (Root.shellOnly) listOf("tmp") else emptyList()
        else -> emptyList()
    }

    fun list(dir: String): List<FileEntry> = names(dir).mapNotNull { name ->
        val path = Paths.child(dir, name)
        // the real permissions can't be read, so none are shown
        StatReader.stat(path) ?: File(path).takeIf { it.exists() }?.let {
            FileEntry(name, path, it.isDirectory, if (it.isDirectory) -1 else it.length(), it.lastModified())
        }
    }
}
