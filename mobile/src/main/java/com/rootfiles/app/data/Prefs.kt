package com.rootfiles.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.rootfiles.app.fs.SortOrder
import java.security.MessageDigest
import java.util.UUID

/** [cell] is the narrowest a grid cell may be, in dp; the screen width decides the number of columns. */
enum class ViewMode(val key: String, val label: String, val cell: Int) {
    SIMPLE("0", "Compact list", 0),
    DETAILS("1", "List with details", 0),
    SMALL("2", "Grid, small", 76),
    MEDIUM("3", "Grid, medium", 100),
    LARGE("4", "Grid, large", 132);

    val isGrid get() = cell > 0

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: DETAILS
    }
}

/** The settings screen's values. */
object Prefs {
    lateinit var store: SharedPreferences
        private set

    fun init(context: Context) {
        store = PreferenceManager.getDefaultSharedPreferences(context)
    }

    private fun flag(key: String, default: Boolean) = store.getBoolean(key, default)
    private fun text(key: String, default: String) = store.getString(key, default)?.takeIf { it.isNotBlank() } ?: default
    private fun put(key: String, value: String) = store.edit().putString(key, value).apply()

    /** A secret only this app's home-screen shortcuts carry, so another app can't pass a path off as one. */
    val shortcutKey: String
        get() = store.getString("shortcut.key", null) ?: UUID.randomUUID().toString().also { put("shortcut.key", it) }

    fun isShortcutKey(given: String?) = sameKey(given, shortcutKey)

    internal fun sameKey(given: String?, key: String) =
        given != null && MessageDigest.isEqual(given.toByteArray(), key.toByteArray())

    var theme: String
        get() = text("theme", "system")
        set(v) = put("theme", v)
    val tabMode get() = text("tabs.show", "visible")
    val tabSize get() = text("tabs.height", "medium")
    val folderColour get() = text("look.folderColour", "default")
    var foldersFirst: Boolean
        get() = flag("list.foldersFirst", false)
        set(v) = store.edit().putBoolean("list.foldersFirst", v).apply()
    val showHidden get() = flag("list.hidden", true)
    val showThumbnails get() = flag("list.previews", true)
    val friendlySizes get() = flag("list.shortSizes", true)
    val infoMode get() = text("list.infoLine", "0")
    val showAddButton get() = flag("tools.addButton", true)
    val newItemsInMenu get() = flag("tools.addInMenu", false)
    val legacyLongClick get() = flag("tools.holdOpensMenu", false)
    val rememberPaths get() = flag("start.restoreFolders", true)
    val externalSdPath get() = store.getString("storage.cardPath", "").orEmpty().trim()

    var sortOrder: SortOrder
        get() = SortOrder.of(store.getString("list.sort", null))
        set(v) = put("list.sort", v.key)
    var viewMode: ViewMode
        get() = ViewMode.of(store.getString("list.view", null))
        set(v) = put("list.view", v.key)

    /** Mounts this app has opened for changes, so it can offer to close them again. */
    val openedMounts: Set<String> get() = store.getStringSet("storage.openedMounts", emptySet()).orEmpty()
    fun setOpened(point: String, opened: Boolean) =
        store.edit().putStringSet("storage.openedMounts", if (opened) openedMounts + point else openedMounts - point).apply()

    /** Choices made for a single folder. */
    fun folderSort(path: String): SortOrder? = store.getString("sort@$path", null)?.let { SortOrder.of(it) }
    fun setFolderSort(path: String, order: SortOrder?) =
        store.edit().apply { if (order == null) remove("sort@$path") else putString("sort@$path", order.key) }.apply()

    fun folderView(path: String): ViewMode? = store.getString("view@$path", null)?.let { ViewMode.of(it) }
    fun setFolderView(path: String, mode: ViewMode?) =
        store.edit().apply { if (mode == null) remove("view@$path") else putString("view@$path", mode.key) }.apply()
}
