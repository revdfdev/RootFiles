package com.rootfiles.app.ui

import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.SavedTab
import com.rootfiles.app.data.Store
import com.rootfiles.app.data.TabKind
import com.rootfiles.app.data.ViewMode
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.fs.SortOrder

enum class LoadProblem { NONE, FAILED, NEEDS_ACCESS, NEEDS_ROOT, NEEDS_SHIZUKU }

class Tab(
    val id: Long,
    val kind: TabKind,
    val homeTitle: String,
    var home: String,
    var path: String,
) {
    var sort: SortOrder? = null
    var view: ViewMode? = null
    var entries: List<FileEntry> = emptyList()
    var loading = false
    /** The path [entries] belong to, or null when they must be read again. */
    var loadedPath: String? = null
    var problem = LoadProblem.NONE
    var message = ""
    val history = ArrayDeque<String>()
    val selected = LinkedHashSet<String>()
    /** List position to return to, by folder. */
    val positions = HashMap<String, Pair<Int, Int>>()
    /** Only for search result tabs. */
    var results: List<FileEntry> = emptyList()
    var generation = 0

    val title: String
        get() = if (path == home || kind == TabKind.SEARCH) homeTitle else Paths.name(path)

    fun sortOrder(): SortOrder = Prefs.folderSort(path) ?: sort ?: Prefs.sortOrder
    fun viewMode(): ViewMode = Prefs.folderView(path) ?: view ?: Prefs.viewMode
    fun selectedEntries(): List<FileEntry> = entries.filter { it.path in selected }
}

data class Clipboard(val action: Action, val entries: List<FileEntry>) {
    enum class Action(val label: String) { COPY("Paste a copy"), MOVE("Move to this folder"), LINK("Link into this folder") }
}

/** Open tabs and the clipboard; they outlive screen rotation and theme changes. */
object Session {
    val tabs = ArrayList<Tab>()
    var current = 0
    var clipboard: Clipboard? = null
    private var nextId = 1L

    val tab: Tab? get() = tabs.getOrNull(current)

    fun storagePath(): String = Paths.sharedStorage()

    fun create(kind: TabKind, title: String, home: String, path: String = home): Tab = Tab(nextId++, kind, title, home, path)

    /** First start: a Root tab and a Storage tab. */
    fun load() {
        if (tabs.isNotEmpty()) return
        val saved = Store.tabs().filter { it.kind != TabKind.SEARCH }
        if (saved.isEmpty()) {
            tabs.add(create(TabKind.ROOT, "Device", "/"))
            tabs.add(create(TabKind.STORAGE, "Phone", storagePath()))
            // start on the phone's own storage when "/" can't be read
            current = if (java.io.File("/").canRead()) 0 else 1
        } else {
            saved.forEach { s ->
                // a tab saved before storage was ready points nowhere
                val home = if (s.home == "/dev/null") storagePath() else s.home
                val path = if (Prefs.rememberPaths && s.path != "/dev/null") s.path else home
                val tab = create(s.kind, s.title, home, path)
                tab.sort = s.sort
                tab.view = s.view
                tabs.add(tab)
            }
            current = Store.currentTab().coerceIn(0, tabs.size - 1)
        }
    }

    fun save() {
        val keep = tabs.filter { it.kind != TabKind.SEARCH }
        val index = keep.indexOf(tab).coerceAtLeast(0)
        Store.saveTabs(keep.map { SavedTab(it.kind, it.homeTitle, it.home, it.path, it.sort, it.view) }, index)
    }

    fun markStale() = tabs.forEach { it.loadedPath = null }
}
