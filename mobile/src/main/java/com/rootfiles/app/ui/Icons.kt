package com.rootfiles.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.widget.ImageViewCompat
import com.rootfiles.app.R
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.DeviceFs
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.shell.Root
import com.rootfiles.app.theme.themeColor
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

enum class FileType(val icon: Int, private val endings: String) {
    TEXT(R.drawable.ft_text, "txt log md prop conf cfg ini csv rc"),
    CODE(R.drawable.ft_code, "xml html htm json js ts css sh java kt c cpp h py rb php yml yaml toml sql smali gradle"),
    IMAGE(R.drawable.ft_image, "png jpg jpeg gif bmp webp heic heif svg"),
    MUSIC(R.drawable.ft_music, "mp3 wav ogg flac m4a aac mid amr opus"),
    VIDEO(R.drawable.ft_video, "mp4 mkv avi mov webm 3gp ts m4v wmv"),
    ARCHIVE(R.drawable.ft_archive, "zip tar gz tgz bz2 xz rar 7z jar"),
    APK(R.drawable.ft_apk, "apk"),
    PDF(R.drawable.ft_pdf, "pdf"),
    DATABASE(R.drawable.ft_database, "db sqlite sqlite3 db3"),
    DOCUMENT(R.drawable.ft_doc, "doc docx odt rtf"),
    SHEET(R.drawable.ft_sheet, "xls xlsx ods"),
    SLIDES(R.drawable.ft_slides, "ppt pptx odp"),
    OTHER(R.drawable.ft_file, "");

    companion object {
        private val byEnding: Map<String, FileType> =
            entries.flatMap { type -> type.endings.split(' ').filter { it.isNotEmpty() }.map { it to type } }
                .reversed().toMap()

        fun of(entry: FileEntry) = byEnding[entry.extension] ?: OTHER
    }
}

/** File icons, with pictures, video frames and app icons loaded in the background. */
object Icons {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val failed = LruCache<String, Boolean>(512)
    private val loaders = Executors.newFixedThreadPool(2)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun folderColour(context: Context): Int = when (Prefs.folderColour) {
        "grey" -> Color.parseColor("#9E9E9E")
        "charcoal" -> Color.parseColor("#616161")
        "silver" -> Color.parseColor("#BDBDBD")
        "yellow" -> Color.parseColor("#F2B93B")
        "blue" -> Color.parseColor("#2D9CDB")
        "red" -> Color.parseColor("#D9483B")
        "white" -> Color.parseColor("#ECEFF1")
        "theme_second" -> context.themeColor(com.google.android.material.R.attr.colorSecondary)
        "theme_highlight" -> context.themeColor(R.attr.rfAccent)
        else -> context.themeColor(com.google.android.material.R.attr.colorPrimary)
    }

    fun bind(view: ImageView, entry: FileEntry, size: Int) {
        val key = "${entry.path}:${entry.modified}:$size"
        view.tag = key
        if (entry.isDir) {
            view.setImageResource(R.drawable.ft_folder)
            ImageViewCompat.setImageTintList(view, ColorStateList.valueOf(folderColour(view.context)))
            view.alpha = if (entry.isLink) 0.65f else 1f
            return
        }
        view.alpha = 1f
        ImageViewCompat.setImageTintList(view, null)
        val type = FileType.of(entry)
        val wants = Prefs.showThumbnails && Paths.isLocal(entry.path) &&
            (type == FileType.IMAGE || type == FileType.VIDEO || type == FileType.APK)
        val ready = if (wants) cache.get(key) else null
        if (ready != null) {
            view.setImageBitmap(ready)
            return
        }
        view.setImageResource(type.icon)
        if (!wants || failed.get(key) != null) return
        val app = view.context.applicationContext
        loaders.execute {
            if (view.tag != key) return@execute
            val bitmap = load(app, entry, type, size)
            if (bitmap == null) {
                failed.put(key, true)
                return@execute
            }
            cache.put(key, bitmap)
            main.post { if (view.tag == key) view.setImageBitmap(bitmap) }
        }
    }

    private const val MAX_THUMB_SOURCE_BYTES = 64L * 1024 * 1024

    internal fun shouldLoadRemoteThumb(size: Long): Boolean = size in 0..MAX_THUMB_SOURCE_BYTES

    internal fun withTempFile(dir: File, suffix: String, block: (File) -> Bitmap?): Bitmap? {
        dir.mkdirs()
        val temp = File.createTempFile("thumb", suffix, dir)
        return try {
            block(temp)
        } finally {
            temp.delete()
        }
    }

    private fun load(context: Context, entry: FileEntry, type: FileType, size: Int): Bitmap? = try {
        val path = entry.path
        val file = File(path)
        if (file.canRead()) {
            decodeFile(context, file, type, size)
        } else if (Root.granted && DeviceFs.usesShell(path) && shouldLoadRemoteThumb(entry.size)) {
            val dot = path.lastIndexOf('.')
            val suffix = if (dot > path.lastIndexOf('/')) path.substring(dot) else ".tmp"
            withTempFile(File(context.cacheDir, "thumbs"), suffix) { temp ->
                ArchiveFs.bounded(DeviceFs.read(path), MAX_THUMB_SOURCE_BYTES).use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                }
                decodeFile(context, temp, type, size)
            }
        } else {
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // a damaged file; keep the type icon
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun decodeFile(context: Context, file: File, type: FileType, size: Int): Bitmap? = when {
        type == FileType.APK -> context.packageManager.getPackageArchiveInfo(file.path, 0)?.applicationInfo?.let {
            it.sourceDir = file.path
            it.publicSourceDir = file.path
            it.loadIcon(context.packageManager).toBitmap(size, size)
        }
        type == FileType.VIDEO ->
            ThumbnailUtils.createVideoThumbnail(file, Size(size, size), null)
        else -> {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= size && bounds.outHeight / (sample * 2) >= size) sample *= 2
            if (bounds.outWidth <= 0) null
            else BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?.let { ThumbnailUtils.extractThumbnail(it, size, size) }
        }
    }
}
