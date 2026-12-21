package com.rootfiles.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.isVisible
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.rootfiles.app.BuildInfo
import com.rootfiles.app.R
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.SafPlace
import com.rootfiles.app.data.Server
import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.SftpAuth
import com.rootfiles.app.data.Store
import com.rootfiles.app.data.TabKind
import com.rootfiles.app.data.ViewMode
import com.rootfiles.app.databinding.ActivityMainBinding
import com.rootfiles.app.databinding.PageBrowserBinding
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.EntryComparator
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Format
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.FtpFs
import com.rootfiles.app.fs.HostKeyChanged
import com.rootfiles.app.fs.HostKeyUnknown
import com.rootfiles.app.fs.Mount
import com.rootfiles.app.fs.Mounts
import com.rootfiles.app.fs.NetworkUri
import com.rootfiles.app.fs.PasswordRequired
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.fs.SafFs
import com.rootfiles.app.fs.SftpFs
import com.rootfiles.app.fs.SmbFs
import com.rootfiles.app.fs.SortOrder
import com.rootfiles.app.fs.WebDavFs
import com.rootfiles.app.ops.ArchiveKind
import com.rootfiles.app.ops.Cancelled
import com.rootfiles.app.ops.Transfer
import com.rootfiles.app.shell.Root
import com.rootfiles.app.shell.RootManager
import com.rootfiles.app.shell.ShizukuAccess
import com.rootfiles.app.theme.ThemeActivity
import com.rootfiles.app.theme.dp
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MainActivity : BaseActivity(), FileAdapter.Events {
    private lateinit var views: ActivityMainBinding
    private lateinit var actions: FileActions
    private lateinit var watcher: OperationWatcher
    private val pages = Pages()
    private val holders = HashMap<Long, PageHolder>()
    private var mediator: TabLayoutMediator? = null
    private var looks = ""
    private val hideTabs = Runnable { views.tabs.visibility = View.GONE }

    /** True when another app asked us to pick a file for it. */
    private val picking get() = intent?.action == Intent.ACTION_GET_CONTENT

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = goBack()
    }

    private val bookmarks = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(EXTRA_PATH)?.let { openPath(it) }
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val pickSafTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addSafTree(uri)
    }

    private var onKeyPicked: ((String, String) -> Unit)? = null
    private val pendingAuthLatches = CopyOnWriteArraySet<CountDownLatch>()
    private val pickKeyFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val content = contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(64 * 1024 + 1)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read < 0) break
                    total += read
                }
                if (total > 64 * 1024) throw IOException("Key file is too large (max 64 KB)")
                String(buf, 0, total, Charsets.UTF_8)
            } ?: throw IOException("Could not read key file")
            val label = queryDisplayName(uri) ?: "Key file loaded"
            onKeyPicked?.invoke(content, label)
        } catch (e: Exception) {
            toast(e.message ?: "Could not load key file", true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        fitSystemBars(views.drawer, views.appBar, views.content, panel = views.drawerPanel)
        actions = FileActions(this)
        watcher = OperationWatcher(this) { job ->
            val folder = job.resultFolder
            reload()
            if (!job.cancelled && job.errors.isEmpty() && folder != null && (job.verb == "Archive" || job.verb == "Extract")) {
                offerFolder(folder, job.verb == "Archive")
            }
        }
        Session.load()
        buildDrawer()
        setupToolbar()
        setupPager()
        setupButtons()
        onBackPressedDispatcher.addCallback(this, back)
        SftpFs.promptHandler = ::askSftpInteractive
        looks = looks()
        if (savedInstanceState == null) {
            handle(intent)
        }
        if (Root.state == Root.State.UNKNOWN) startRoot(automatic = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    /** Shizuku connected or went away: folders can now be read differently. */
    private val accessChanged: () -> Unit = {
        looks = ""
        Session.markStale()
        reload()
    }

    override fun onStart() {
        super.onStart()
        watcher.start()
        ShizukuAccess.addListener(accessChanged)
    }

    override fun onResume() {
        super.onResume()
        if (looks() != looks) {
            looks = looks()
            Session.markStale()
            setupPager()
            setupButtons()
        } else {
            // files may have changed while we were away
            Session.tab?.let { if (it.kind != TabKind.SEARCH) load(it, quiet = true) }
        }
        updateChrome()
    }

    override fun onStop() {
        ShizukuAccess.removeListener(accessChanged)
        watcher.stop()
        Session.save()
        super.onStop()
    }

    /** Settings that change how the list is drawn. */
    private fun looks() = with(Prefs) {
        listOf(
            tabMode, tabSize, folderColour, foldersFirst, showHidden, showThumbnails, friendlySizes, infoMode,
            showAddButton, newItemsInMenu, sortOrder, viewMode, Root.granted,
        ).joinToString()
    }

    // --- Access ----------------------------------------------------------------------

    private fun hasStorageAccess(): Boolean = Environment.isExternalStorageManager()

    private fun grantStorageAccess() {
        val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
        try {
            startActivity(own)
        } catch (_: android.content.ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: android.content.ActivityNotFoundException) {
                toast("Android couldn't show the permission screen", true)
            }
        }
    }

    /** [automatic] is the check at app start, which explains a missing allowance only once per run. */
    private fun startRoot(automatic: Boolean = false) {
        background({ Root.request() }) { result ->
            Session.markStale()
            reload()
            if (!isFinishing) explainRoot(automatic)
            result.exceptionOrNull()?.let { toast(it.message ?: "Root check failed") }
        }
    }

    /**
     * Magisk 31.1+, KernelSU and APatch don't ask: until Root Files is turned on in them, "su" refuses
     * it or isn't there at all. Say where to turn it on rather than leaving protected folders shut.
     */
    private fun explainRoot(automatic: Boolean) {
        val state = Root.state
        if (state != Root.State.DENIED && state != Root.State.MISSING) return
        if (automatic && rootExplained) return
        val reason = Root.failure?.let { "\n\nsu said: $it" }.orEmpty()
        val found = RootManager.find { isInstalled(it) }
        when {
            found != null -> {
                rootExplained = true
                val (manager, pkg) = found
                val dialog = Dialogs.builder(this).setTitle("Allow root for Root Files")
                    .setMessage(
                        "To open protected folders, Root Files needs root. ${manager.steps} Then tap Try again." +
                            "$reason\n\nEverything else keeps working.",
                    )
                    .setPositiveButton("Try again") { _, _ -> startRoot() }
                    .setNegativeButton("Not now", null)
                packageManager.getLaunchIntentForPackage(pkg)?.let { open ->
                    dialog.setNeutralButton("Open ${manager.label}") { _, _ -> startActivity(open) }
                }
                dialog.show()
            }
            state == Root.State.DENIED -> {
                rootExplained = true
                Dialogs.message(
                    this, "Root not allowed",
                    "To open protected folders, allow Root Files in your root manager." +
                        "$reason\n\nEverything else keeps working.",
                )
            }
            // no "su" and no root manager: this phone isn't rooted, nothing to explain
        }
    }

    private fun isInstalled(pkg: String) = try {
        packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    // --- Incoming requests -----------------------------------------------------------

    private fun handle(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(com.rootfiles.app.ops.OpService.EXTRA_SHOW_PROGRESS, false)) {
            intent.removeExtra(com.rootfiles.app.ops.OpService.EXTRA_SHOW_PROGRESS)
            watcher.showAll()
        }
        val shortcut = intent.getStringExtra(EXTRA_PATH)
        val data = intent.data
        if (intent.action != Intent.ACTION_VIEW) return
        // consumed, so a rotation doesn't open it again
        intent.action = Intent.ACTION_MAIN
        val ownLink = data?.scheme == "content" && data.authority == "$packageName.files" &&
            data.path.orEmpty().startsWith("/device/")
        // any app can send these, and they open with root, so only our own shortcuts may edit
        when {
            shortcut != null && Prefs.isShortcutKey(intent.getStringExtra(EXTRA_KEY)) -> openIncoming(shortcut, readOnly = false)
            shortcut != null -> toast("This shortcut no longer works. Add the file to the home screen again.", true)
            data == null -> Unit
            data.scheme == "file" -> data.path?.let { openIncoming(it, readOnly = true) }
            // one of our own links: show the file itself, not a copy
            ownLink -> openIncoming("/" + data.path.orEmpty().removePrefix("/device/"), readOnly = true)
            data.scheme == "content" -> busy("One moment…", { importContent(data) }) { openIncoming(it, readOnly = true) }
        }
    }

    /**
     * A file or folder asked for from outside the list. It is shown in our own viewers, so it never
     * bounces back to the app chooser, and a script is never offered to run.
     */
    private fun openIncoming(path: String, readOnly: Boolean) {
        background({
            val fs = Fs.of(path)
            runCatching { fs.stat(path) }.getOrNull() ?: run {
                // a folder only Shizuku can reach, asked for before Shizuku has connected
                ShizukuAccess.awaitConnection(3000)
                fs.stat(path) ?: throw IOException("Not found: $path")
            }
        }) { result ->
            result.fold(
                { entry ->
                    when {
                        entry.isDir -> openPath(path)
                        ArchiveKind.of(entry.name) != null && entry.extension != "apk" -> browseArchive(entry)
                        Opener.isDatabase(entry) || FileType.of(entry) == FileType.DATABASE -> Opener.database(this, entry)
                        Opener.isText(entry) || Opener.mime(entry)?.startsWith("text/") == true ->
                            Opener.text(this, entry, readOnly)
                        else -> Opener.openAs(this, entry, readOnly)
                    }
                },
                { toast(it.message ?: "Not found", true) },
            )
        }
    }

    /** Copies a file another app handed us into the cache, so it can be viewed. */
    private fun importContent(uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) name = it.getString(0)
        }
        name = name.replace('/', '_').replace('\u0000', '_').takeIf { Paths.isValidName(it) } ?: "file"
        val folder = File(cacheDir, "open/${uri.hashCode()}").apply { mkdirs() }
        val file = File(folder, name)
        val input = contentResolver.openInputStream(uri) ?: throw IOException("Could not read the file")
        input.use { from -> file.outputStream().use { from.copyTo(it) } }
        return file.absolutePath
    }

    /** Shows a folder in the current tab, or opens a file. */
    fun openPath(path: String) {
        background({ Fs.of(path).stat(path) ?: throw IOException("Not found: $path") }) { result ->
            result.fold(
                { entry ->
                    if (entry.isDir) {
                        val tab = Session.tab
                        if (tab == null || tab.kind == TabKind.SEARCH || Paths.networkScheme(path) != Paths.networkScheme(tab.path) || Paths.networkServerId(path) != Paths.networkServerId(tab.path) || Paths.isSaf(path) != Paths.isSaf(tab.path)) {
                            openTab(if (Paths.isSaf(path)) TabKind.SAF else TabKind.FOLDER, Paths.name(path), path)
                        } else {
                            navigate(tab, path)
                        }
                    } else {
                        Opener.open(this, entry)
                    }
                },
                { toast(it.message ?: "Not found", true) },
            )
        }
    }

    // --- Toolbar and drawer ----------------------------------------------------------

    /** Filled each time it opens, so storage, drives and saved places are current. */
    private fun buildDrawer() {
        val menu = DrawerMenu(views.drawerItems) { views.drawer.closeDrawer(GravityCompat.START) }
        menu.clear()
        val access = when {
            Root.isRoot -> "Root access"
            ShizukuAccess.connected -> "Shizuku connected"
            else -> "Standard access"
        }
        val storage = Session.storagePath()
        val (used, free) = Mounts.space(storage) ?: (0L to 0L)
        menu.header(
            access, { startActivity(Intent(this, SettingsActivity::class.java)) },
            used, used + free, "${Format.size(free)} free of ${Format.size(used + free)}",
        )
        menu.tiles(
            listOf(
                DrawerMenu.Item("Find files", R.drawable.ic_search) { search() },
                DrawerMenu.Item("Add", R.drawable.ic_add) { showNew() },
                DrawerMenu.Item("Start folder", R.drawable.ic_home) { goHome() },
            ),
        )
        val places = mutableListOf(
            DrawerMenu.Item("Phone storage", R.drawable.ic_storage, storage) { showTab(TabKind.STORAGE, "Phone", storage) },
            DrawerMenu.Item("Whole device", R.drawable.ic_root, "From the top folder, /") { showTab(TabKind.ROOT, "Device", "/") },
        )
        if (Prefs.externalSdPath.isNotEmpty() || volumes(usb = false).isNotEmpty()) {
            places.add(DrawerMenu.Item("Memory card", R.drawable.ic_sd) { openVolume(usb = false) })
        }
        if (volumes(usb = true).isNotEmpty()) {
            places.add(DrawerMenu.Item("USB storage", R.drawable.ic_usb) { openVolume(usb = true) })
        }
        val safCount = Store.safPlaces().size
        val safLabel = when (safCount) {
            0 -> "Add a storage provider"
            1 -> "1 folder saved"
            else -> "$safCount folders saved"
        }
        places.add(DrawerMenu.Item("Other storage", R.drawable.ic_storage, safLabel) { safPlaces() })
        val trashCount = com.rootfiles.app.fs.Trash.count()
        val trashLabel = when (trashCount) {
            0 -> "Empty"
            1 -> "1 item"
            else -> "$trashCount items"
        }
        places.add(DrawerMenu.Item("Trash", R.drawable.ic_delete, trashLabel) { showTrash() })
        menu.section("Places", places)
        val runningOps = com.rootfiles.app.ops.Operations.jobs().count { !it.finished }
        if (runningOps > 0) {
            val detail = if (runningOps == 1) "1 running" else "$runningOps running"
            menu.section(
                "Operations",
                listOf(DrawerMenu.Item("Show progress", R.drawable.ic_copy, detail) { watcher.showAll() }),
            )
        }
        val networkItems = Store.savedServers().map { server ->
            val connected = isServerConnected(server)
            DrawerMenu.Item(
                name = server.name,
                icon = R.drawable.ic_server,
                detail = if (connected) "Connected · ${server.subtitle}" else server.subtitle,
                actionIcon = if (connected) R.drawable.ic_eject else null,
                actionLabel = if (connected) "Disconnect ${server.name}" else null,
                onAction = if (connected) {
                    {
                        background({ disconnectServer(server) }) {
                            toast("Disconnected ${server.name}")
                            buildDrawer()
                        }
                    }
                } else null,
                onLongClick = { serverMenu(server) },
            ) {
                openServer(server)
            }
        } + DrawerMenu.Item("Connect to server", R.drawable.ic_add, "SMB, SFTP, FTP/FTPS, WebDAV") {
            newServer()
        }
        menu.section("Network", networkItems)
        val saved = Store.bookmarks()
        val shortlist = saved.take(4).map { mark ->
            val icon = if (mark.isDir) R.drawable.ic_bookmark else R.drawable.ic_file
            DrawerMenu.Item(mark.name, icon, mark.path) { openPath(mark.path) }
        }
        val all = if (saved.isEmpty()) "None yet" else "${saved.size} saved"
        menu.section(
            "Saved places",
            shortlist + DrawerMenu.Item("Manage saved places", R.drawable.ic_edit, all) {
                bookmarks.launch(Intent(this, BookmarksActivity::class.java))
            },
        )
        menu.footer(
            listOf(
                DrawerMenu.Item("Themes", R.drawable.ic_palette) { startActivity(Intent(this, ThemeActivity::class.java)) },
                DrawerMenu.Item("Settings", R.drawable.ic_settings) { startActivity(Intent(this, SettingsActivity::class.java)) },
                DrawerMenu.Item("About", R.drawable.ic_info) { about() },
                DrawerMenu.Item("Close", R.drawable.ic_exit) { finishAndRemoveTask() },
            ),
        )
    }

    /** Goes to the start of the tab of this kind, opening one if there is none. */
    private fun showTab(kind: TabKind, title: String, path: String) {
        val index = Session.tabs.indexOfFirst { it.kind == kind }
        if (index < 0) {
            openTab(kind, title, path)
            return
        }
        views.pager.setCurrentItem(index, false)
        Session.current = index
        val tab = Session.tabs[index]
        if (tab.path != tab.home) navigate(tab, tab.home) else load(tab, quiet = true)
        updateChrome()
    }

    private fun about() {
        Dialogs.builder(this)
            .setTitle(getString(R.string.app_name))
            .setMessage(
                "Version ${BuildInfo.version(this)}\n\nA simple file explorer with root and Shizuku access.\n\n" +
                    "Free software under the GNU General Public License, version 3 or later. It comes with no warranty.\n\n" +
                    "Source code: https://github.com/revdfdev/RootFiles",
            )
            .setPositiveButton("OK", null)
            .setNeutralButton("Licences") { _, _ -> licences() }
            .show()
    }

    private fun licences() {
        val text = assets.open("licences.txt").bufferedReader().use { it.readText() }
        Dialogs.message(this, "Licences", text)
    }

    private fun setupToolbar() {
        views.toolbar.setNavigationOnClickListener {
            val tab = Session.tab
            if (tab != null && tab.selected.isNotEmpty()) {
                clearSelection()
            } else {
                buildDrawer()
                views.drawer.openDrawer(GravityCompat.START)
            }
        }
        views.drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerStateChanged(newState: Int) {
                // opened by swiping from the edge
                if (newState == DrawerLayout.STATE_DRAGGING && !views.drawer.isDrawerOpen(GravityCompat.START)) buildDrawer()
            }
        })
        views.path.movementMethod = LinkMovementMethod.getInstance()
        views.path.highlightColor = 0
    }

    /** The path, with every folder in it tappable. */
    private fun breadcrumbs(tab: Tab): CharSequence {
        if (tab.kind == TabKind.SEARCH) return tab.homeTitle
        val text = SpannableStringBuilder()
        fun part(label: String, target: String) {
            val start = text.length
            text.append(label)
            text.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        if (target != tab.path) navigate(tab, target)
                    }
                    override fun updateDrawState(ds: TextPaint) {}
                },
                start, text.length, 0,
            )
        }
        val path = tab.path
        when {
            Paths.isSmb(path) -> {
                val pieces = path.removePrefix(Paths.SMB).split('/')
                val server = Store.servers().firstOrNull { it.id == pieces[0] }
                var at = Paths.SMB + pieces.take(2).joinToString("/")
                part("//${server?.name ?: "server"}/${pieces.getOrElse(1) { "" }}", at)
                pieces.drop(2).forEach { at = "$at/$it"; text.append('/'); part(it, at) }
            }
            Paths.isNetwork(path) -> {
                val scheme = Paths.networkScheme(path).orEmpty()
                val pieces = path.removePrefix(scheme).trimEnd('/').split('/')
                val server = Store.servers().firstOrNull { it.id == pieces[0] }
                var at = scheme + pieces[0]
                part(server?.name ?: "server", at)
                pieces.drop(1).filter { it.isNotEmpty() }.forEach { at = "$at/$it"; text.append('/'); part(it, at) }
            }
            Paths.isSaf(path) -> {
                val (id, rel) = Paths.splitSaf(path)
                val place = Store.safPlaces().firstOrNull { it.id == id }
                var at = Paths.safRoot(id)
                part(place?.name ?: "Other storage", at)
                if (rel.isNotEmpty()) {
                    rel.split('/').forEach { at = "$at/$it"; text.append('/'); part(it, at) }
                }
            }
            else -> {
                val archive = if (Paths.isArchive(path)) Paths.splitArchive(path) else null
                val real = archive?.first ?: path
                var at = ""
                part("/", "/")
                val pieces = real.trim('/').split('/').filter { it.isNotEmpty() }
                pieces.forEachIndexed { i, piece ->
                    at = "$at/$piece"
                    if (i > 0) text.append('/')
                    part(piece, if (archive != null && i == pieces.lastIndex) Paths.archiveRoot(real) else at)
                }
                if (archive != null && archive.second.isNotEmpty()) {
                    var inside = Paths.archiveRoot(real)
                    text.append('!')
                    archive.second.split('/').forEach { piece ->
                        inside = if (inside.endsWith("/")) inside + piece else "$inside/$piece"
                        text.append('/')
                        part(piece, inside)
                    }
                }
            }
        }
        return text
    }

    private fun updateChrome() {
        val tab = Session.tab
        val toolbar = views.toolbar
        val selecting = tab != null && tab.selected.isNotEmpty()
        toolbar.menu.clear()
        views.pathScroll.isVisible = !selecting
        if (tab != null && selecting) {
            toolbar.setNavigationIcon(R.drawable.ic_back)
            toolbar.navigationContentDescription = "Stop selecting"
            toolbar.title = tab.selected.size.toString()
            selectionMenu(toolbar.menu, tab)
        } else {
            toolbar.setNavigationIcon(R.drawable.ic_menu)
            toolbar.navigationContentDescription = "Open menu"
            toolbar.title = null
            val path = tab?.let { breadcrumbs(it) } ?: ""
            if (views.path.text.toString() != path.toString() || views.path.tag != tab?.id) {
                views.path.text = path
                views.path.tag = tab?.id
                views.pathScroll.post { views.pathScroll.fullScroll(View.FOCUS_RIGHT) }
            }
            if (tab != null) browseMenu(toolbar.menu, tab)
        }
        val editableArchive = tab != null && Paths.isArchive(tab.path) && ArchiveFs.isEditableZip(Paths.splitArchive(tab.path).first)
        val browsing = tab != null && tab.kind != TabKind.SEARCH && (!Paths.isArchive(tab.path) || editableArchive)
        val clipboard = Session.clipboard
        views.pasteGroup.isVisible = clipboard != null && !selecting && !picking
        views.pasteLabel.text = clipboard?.action?.label
        views.fabAdd.isVisible = Prefs.showAddButton && browsing && clipboard == null && !selecting && !picking
        for (i in 0 until views.tabs.tabCount) {
            views.tabs.getTabAt(i)?.let { item ->
                val title = Session.tabs.getOrNull(i)?.title
                if (item.text != title) item.text = title
            }
        }
        refreshInfo()
    }

    private fun selectionMenu(menu: Menu, tab: Tab) {
        val entries = tab.selectedEntries()
        actions.available(tab, entries).forEachIndexed { order, act ->
            val item = menu.add(Menu.NONE, Menu.NONE, order, act.label)
            if (act.icon != 0) {
                item.setIcon(act.icon)
                // the everyday actions stay on the bar even on narrow screens
                item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            item.setOnMenuItemClickListener {
                actions.perform(act, tab, entries)
                true
            }
        }
    }

    private fun browseMenu(menu: Menu, tab: Tab) {
        fun item(label: String, run: () -> Unit) = menu.add(label).setOnMenuItemClickListener {
            run()
            true
        }
        item("Reload") {
            Paths.networkServerId(tab.path)?.let { forgetNetwork(it) }
            if (Paths.isSaf(tab.path)) SafFs.forget()
            load(tab)
        }
        fun SubMenu.toggle(label: String, on: Boolean, run: () -> Unit) =
            add(label).setCheckable(true).setChecked(on).setOnMenuItemClickListener {
                run()
                true
            }
        if (tab.kind != TabKind.SEARCH &&
            Paths.isArchive(tab.path) &&
            ArchiveKind.of(Paths.splitArchive(tab.path).first) == ArchiveKind.ZIP
        ) {
            item("Filename encoding") {
                val archive = Paths.splitArchive(tab.path).first
                val encodings = arrayOf("UTF-8", "CP437", "GBK", "Shift_JIS", "Windows-1251", "ISO-8859-1")
                Dialogs.builder(this)
                    .setTitle("Filename encoding")
                    .setItems(encodings) { _, which ->
                        ArchiveFs.setCharset(archive, encodings[which])
                        load(tab)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        val view = menu.addSubMenu("Show as")
        ViewMode.entries.forEach { mode ->
            view.add(2, Menu.NONE, Menu.NONE, mode.label).setOnMenuItemClickListener {
                applyView(tab, mode)
                true
            }
        }
        view.setGroupCheckable(2, true, true)
        view.getItem(tab.viewMode().ordinal).isChecked = true
        view.toggle("Only in this tab", tab.view != null) {
            tab.view = if (tab.view == null) tab.viewMode() else null
            redraw()
        }
        view.toggle("Only in this folder", Prefs.folderView(tab.path) != null) {
            Prefs.setFolderView(tab.path, if (Prefs.folderView(tab.path) == null) tab.viewMode() else null)
            redraw()
        }
        val sort = menu.addSubMenu("Sort by")
        SortOrder.entries.forEach { order ->
            sort.add(1, Menu.NONE, Menu.NONE, order.label).setOnMenuItemClickListener {
                applySort(tab, order)
                true
            }
        }
        sort.setGroupCheckable(1, true, true)
        sort.getItem(tab.sortOrder().ordinal).isChecked = true
        sort.toggle("Folders on top", Prefs.foldersFirst) {
            Prefs.foldersFirst = !Prefs.foldersFirst
            looks = looks()
            resort()
        }
        sort.toggle("Only in this tab", tab.sort != null) {
            tab.sort = if (tab.sort == null) tab.sortOrder() else null
            resort()
        }
        sort.toggle("Only in this folder", Prefs.folderSort(tab.path) != null) {
            Prefs.setFolderSort(tab.path, if (Prefs.folderSort(tab.path) == null) tab.sortOrder() else null)
            resort()
        }
        item("Find files") { search() }
        if (Paths.isArchive(tab.path)) item("Extract all…") { actions.unpack(Paths.splitArchive(tab.path).first) }
        val editableArchive = Paths.isArchive(tab.path) && ArchiveFs.isEditableZip(Paths.splitArchive(tab.path).first)
        if (Prefs.newItemsInMenu && tab.kind != TabKind.SEARCH && (!Paths.isArchive(tab.path) || editableArchive)) {
            item("New folder") { actions.create(tab.path, folder = true) }
            item("New file") { actions.create(tab.path, folder = false) }
            if (!Paths.isArchive(tab.path)) {
                item("Add a tab") { showNew(tabsOnly = true) }
                item("Add a network share") { newServer() }
            }
        }
        if (Session.tabs.size > 1) item("Close this tab") { confirmClose() }
    }

    private fun applySort(tab: Tab, order: SortOrder) {
        when {
            Prefs.folderSort(tab.path) != null -> Prefs.setFolderSort(tab.path, order)
            tab.sort != null -> tab.sort = order
            else -> Prefs.sortOrder = order
        }
        resort()
    }

    private fun applyView(tab: Tab, mode: ViewMode) {
        when {
            Prefs.folderView(tab.path) != null -> Prefs.setFolderView(tab.path, mode)
            tab.view != null -> tab.view = mode
            else -> Prefs.viewMode = mode
        }
        redraw()
    }

    private fun resort() {
        looks = looks()
        Session.tabs.forEach { tab ->
            tab.entries = tab.entries.sortedWith(EntryComparator(tab.sortOrder(), Prefs.foldersFirst))
        }
        redraw()
    }

    private fun redraw() {
        looks = looks()
        holders.values.forEach { it.show() }
        updateChrome()
    }

    // --- Tabs ------------------------------------------------------------------------

    private fun setupPager() {
        mediator?.detach()
        holders.clear()
        views.pager.adapter = pages
        views.pager.setCurrentItem(Session.current, false)
        views.pager.offscreenPageLimit = 1
        val tabs = views.tabs
        tabs.tabMode = if (Session.tabs.size > 3) TabLayout.MODE_SCROLLABLE else TabLayout.MODE_FIXED
        tabs.layoutParams = tabs.layoutParams.apply {
            height = dp(when (Prefs.tabSize) { "small" -> 36; "large" -> 60; else -> 48 })
        }
        mediator = TabLayoutMediator(tabs, views.pager) { item, position ->
            item.text = Session.tabs[position].title
        }.also { it.attach() }
        views.pager.unregisterOnPageChangeCallback(paging)
        views.pager.registerOnPageChangeCallback(paging)
        tabs.removeCallbacks(hideTabs)
        tabs.isVisible = Prefs.tabMode == "visible"
    }

    private val paging = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            if (position == Session.current) return
            Session.tab?.selected?.clear()
            holders[Session.tab?.id]?.show()
            Session.current = position
            Session.tab?.let { load(it, quiet = true) }
            updateChrome()
        }

        override fun onPageScrollStateChanged(state: Int) {
            if (Prefs.tabMode != "auto") return
            views.tabs.removeCallbacks(hideTabs)
            if (state == ViewPager2.SCROLL_STATE_IDLE) views.tabs.postDelayed(hideTabs, 1500) else views.tabs.isVisible = true
        }
    }

    fun openTab(kind: TabKind, title: String, path: String, results: List<FileEntry> = emptyList()) {
        val tab = Session.create(kind, title, path)
        tab.results = results
        Session.tab?.selected?.clear()
        Session.tabs.add(tab)
        Session.current = Session.tabs.size - 1
        setupPager()
        load(tab)
        updateChrome()
    }

    private fun confirmClose() {
        Dialogs.confirm(this, "Close this tab", "Close the tab you are looking at?") {
            if (Session.tabs.size > 1) {
                Session.tabs.removeAt(Session.current)
                Session.current = Session.current.coerceAtMost(Session.tabs.size - 1)
                setupPager()
                Session.tab?.let { load(it, quiet = true) }
                updateChrome()
            }
        }
    }

    private fun showNew(tabsOnly: Boolean = false) {
        val tab = Session.tab ?: return
        val choices = ArrayList<Dialogs.Choice>()
        val editableArchive = Paths.isArchive(tab.path) && ArchiveFs.isEditableZip(Paths.splitArchive(tab.path).first)
        if (!tabsOnly && tab.kind != TabKind.SEARCH && (!Paths.isArchive(tab.path) || editableArchive)) {
            choices.add(Dialogs.Choice("New folder", R.drawable.ft_folder) { actions.create(tab.path, folder = true) })
            choices.add(Dialogs.Choice("New file", R.drawable.ic_file) { actions.create(tab.path, folder = false) })
        }
        choices.add(Dialogs.Choice("Tab: phone storage", R.drawable.ic_storage) {
            openTab(TabKind.STORAGE, "Phone", Session.storagePath())
        })
        choices.add(Dialogs.Choice("Tab: memory card", R.drawable.ic_sd) { openVolume(usb = false) })
        choices.add(Dialogs.Choice("Tab: USB drive", R.drawable.ic_usb) { openVolume(usb = true) })
        choices.add(Dialogs.Choice("Tab: network share", R.drawable.ic_server) { servers() })
        choices.add(Dialogs.Choice("Tab: other storage", R.drawable.ic_storage) { safPlaces() })
        choices.add(Dialogs.Choice("Tab: whole device", R.drawable.ic_root) { openTab(TabKind.ROOT, "Device", "/") })
        Dialogs.choose(this, "Add", choices)
    }

    /** Removable cards and drives that are plugged in. */
    private fun volumes(usb: Boolean): List<Pair<String, String>> {
        val manager = getSystemService(Context.STORAGE_SERVICE) as StorageManager
        return manager.storageVolumes.filter { it.isRemovable }.mapNotNull { volume ->
            val label = volume.getDescription(this)
            if (label.contains("usb", ignoreCase = true) != usb) return@mapNotNull null
            volume.directory?.absolutePath?.let { label to it }
        }
    }

    private fun openVolume(usb: Boolean) {
        val custom = Prefs.externalSdPath
        val found = if (!usb && custom.isNotEmpty()) listOf("Memory card" to custom) else volumes(usb)
        val title = if (usb) "USB" else "SD"
        val kind = if (usb) TabKind.USB else TabKind.SD
        when (found.size) {
            0 -> Dialogs.message(
                this, if (usb) "USB storage" else "Memory card",
                if (usb) "Nothing is plugged into USB." else "No memory card found. You can type its folder in Settings.",
            )
            1 -> openTab(kind, title, found[0].second)
            else -> Dialogs.choose(this, "Choose", found.map { (label, path) ->
                Dialogs.Choice(label) { openTab(kind, title, path) }
            })
        }
    }

    // --- Network servers -------------------------------------------------------------

    private fun openServer(server: Server) {
        val kind = if (server.protocol == ServerProtocol.SMB) TabKind.SMB else TabKind.NET
        openTab(kind, server.name, server.path)
    }

    private fun isServerConnected(server: Server): Boolean = when {
        server.protocol == ServerProtocol.SMB -> SmbFs.isConnected(server.id)
        server.protocol == ServerProtocol.SFTP -> SftpFs.isConnected(server.id)
        server.protocol.isFtp -> FtpFs.isConnected(server.id)
        else -> WebDavFs.isConnected(server.id)
    }

    private fun disconnectServer(server: Server) = forgetNetwork(server.id)

    private fun forgetNetwork(serverId: String) {
        SmbFs.forget(serverId)
        SftpFs.forget(serverId)
        FtpFs.forget(serverId)
        WebDavFs.forget(serverId)
    }

    private fun serverMenu(server: Server) {
        val choices = mutableListOf(
            Dialogs.Choice("Open", R.drawable.ic_server) { openServer(server) },
            Dialogs.Choice("Edit", R.drawable.ic_edit) { editServer(server) },
        )
        if (isServerConnected(server)) {
            choices.add(Dialogs.Choice("Disconnect", R.drawable.ic_eject) {
                background({ disconnectServer(server) }) {
                    toast("Disconnected ${server.name}")
                    buildDrawer()
                }
            })
        }
        choices.add(Dialogs.Choice("Forget", R.drawable.ic_delete) {
            Dialogs.confirm(this, "Forget server", "Forget ${server.name}?") {
                Store.saveServers(Store.savedServers().filter { it.id != server.id })
                background({ forgetNetwork(server.id) }) { buildDrawer() }
            }
        })
        Dialogs.choose(this, server.name, choices)
    }

    private fun servers() {
        val saved = Store.savedServers()
        if (saved.isEmpty()) {
            newServer()
            return
        }
        val choices = saved.map { server ->
            Dialogs.Choice("${server.name} (${server.protocol.label})", R.drawable.ic_server) {
                serverMenu(server)
            }
        } + Dialogs.Choice("Connect to server", R.drawable.ic_add) { newServer() }
        Dialogs.choose(this, "Network", choices)
    }

    private fun newServer() = editServer(null)

    // --- SAF storage providers -------------------------------------------------------

    private fun showTrash() {
        background({ com.rootfiles.app.fs.Trash.list() }) { result ->
            if (isFinishing || isDestroyed) return@background
            val items = result.getOrDefault(emptyList())
            if (items.isEmpty()) {
                toast("Trash is empty")
                return@background
            }
            val choices = items.map { item ->
                Dialogs.Choice("${item.name} — ${item.originalPath}", R.drawable.ic_delete) {
                    Dialogs.builder(this)
                        .setTitle(item.name)
                        .setMessage("Original location:\n${item.originalPath}\n\nDeleted: ${item.deletedAt}")
                        .setPositiveButton("Restore") { _, _ ->
                            background({ com.rootfiles.app.fs.Trash.restore(item) }) { res ->
                                res.fold(
                                    { toast("Restored ${item.name}") },
                                    { err -> Dialogs.message(this, "Couldn't restore", err.message ?: "Failed") },
                                )
                                buildDrawer()
                                reload()
                            }
                        }
                        .setNegativeButton("Delete permanently") { _, _ ->
                            Dialogs.confirm(this, "Delete permanently", "Delete \"${item.name}\" for good?") {
                                background({ com.rootfiles.app.fs.Trash.deletePermanently(item) }) {
                                    toast("Deleted ${item.name}")
                                    buildDrawer()
                                }
                            }
                        }
                        .setNeutralButton("Cancel", null)
                        .show()
                }
            } + Dialogs.Choice("Empty Trash (${items.size})", R.drawable.ic_delete) {
                Dialogs.confirm(this, "Empty Trash", "Permanently delete all ${items.size} items in Trash?") {
                    background({ com.rootfiles.app.fs.Trash.empty() }) {
                        toast("Trash emptied")
                        buildDrawer()
                    }
                }
            }
            Dialogs.choose(this, "Trash", choices)
        }
    }

    private fun safPlaces() {
        val saved = Store.safPlaces()
        if (saved.isEmpty()) {
            pickSafTree.launch(null)
            return
        }
        val choices = saved.map { place ->
            Dialogs.Choice(place.name, R.drawable.ic_storage) {
                Dialogs.builder(this).setTitle(place.name)
                    .setPositiveButton("Open") { _, _ -> openTab(TabKind.SAF, place.name, place.path) }
                    .setNeutralButton("Re-grant") { _, _ -> pickSafTree.launch(Uri.parse(place.uri)) }
                    .setNegativeButton("Forget") { _, _ ->
                        Dialogs.confirm(this, "Forget folder", "Forget ${place.name}?") {
                            try {
                                contentResolver.releasePersistableUriPermission(
                                    Uri.parse(place.uri),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                )
                            } catch (_: SecurityException) {
                            }
                            Store.saveSafPlaces(Store.safPlaces().filter { it.id != place.id })
                            SafFs.forget(place.id)
                            buildDrawer()
                        }
                    }
                    .show()
            }
        } + Dialogs.Choice("Add a folder", R.drawable.ic_add) { pickSafTree.launch(null) }
        Dialogs.choose(this, "Other storage", choices)
    }

    private fun addSafTree(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                toast("Could not keep access to this folder", true)
                return
            }
        }
        val existing = Store.safPlaces().firstOrNull { it.uri == uri.toString() }
        val name = safTreeName(uri)
        val saved = existing?.copy(name = name) ?: SafPlace(Server.newId(), name, uri.toString())
        Store.saveSafPlaces(Store.safPlaces().filter { it.id != saved.id } + saved)
        SafFs.forget(saved.id)
        buildDrawer()
        openTab(TabKind.SAF, saved.name, saved.path)
    }

    private fun safTreeName(uri: Uri): String {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        try {
            contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val value = c.getString(0)?.trim()
                    if (!value.isNullOrEmpty()) return value
                }
            }
        } catch (_: RuntimeException) {
        }
        return uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifEmpty { null } ?: "Folder"
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (_: RuntimeException) {
        null
    }

    private fun askSftpInteractive(
        serverName: String,
        instructions: String,
        prompts: List<Pair<String, Boolean>>,
    ): List<String>? {
        val latch = CountDownLatch(1)
        pendingAuthLatches.add(latch)
        var answers: List<String>? = null
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                latch.countDown()
                return@runOnUiThread
            }
            val viewsList = mutableListOf<View>()
            val inputs = mutableListOf<com.google.android.material.textfield.TextInputEditText>()
            if (instructions.isNotBlank()) {
                viewsList.add(TextView(this).apply { text = instructions })
            }
            prompts.forEach { (prompt, echo) ->
                val (v, input) = Dialogs.field(this, prompt.ifBlank { "Code / response" }, "", password = !echo)
                viewsList.add(v)
                inputs.add(input)
            }
            val box = Dialogs.column(this, *viewsList.toTypedArray())
            Dialogs.builder(this)
                .setTitle("Sign in to $serverName")
                .setView(android.widget.ScrollView(this).apply { addView(box) })
                .setPositiveButton("Continue") { _, _ ->
                    answers = inputs.map { it.text?.toString().orEmpty() }
                    latch.countDown()
                }
                .setNegativeButton("Cancel") { _, _ ->
                    answers = null
                    latch.countDown()
                }
                .setOnCancelListener {
                    answers = null
                    latch.countDown()
                }
                .show()
        }
        try {
            if (!latch.await(120, TimeUnit.SECONDS)) return null
        } finally {
            pendingAuthLatches.remove(latch)
        }
        return answers
    }

    private fun askHostKey(tab: Tab, error: HostKeyUnknown) {
        val msg = "First time connecting to ${error.host}.\n\n" +
            "Algorithm: ${error.algorithm}\nFingerprint:\n${error.fingerprint}\n\n" +
            "Only trust this key if it matches your server."
        Dialogs.builder(this)
            .setTitle("Trust SSH host key?")
            .setMessage(msg)
            .setPositiveButton("Trust & connect") { _, _ ->
                val updated = Store.savedServers().map {
                    if (it.id == error.serverId && it.host == error.host) it.copy(hostFingerprint = error.fingerprint) else it
                }
                Store.saveServers(updated)
                background({ forgetNetwork(error.serverId) }) {
                    if (!isFinishing && !isDestroyed) load(tab)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                tab.problem = LoadProblem.FAILED
                tab.message = "SSH host key was not trusted."
                holders[tab.id]?.show()
            }
            .show()
    }

    override fun onDestroy() {
        SftpFs.promptHandler = null
        onKeyPicked = null
        pendingAuthLatches.forEach { it.countDown() }
        pendingAuthLatches.clear()
        super.onDestroy()
    }

    private fun editServer(server: Server?) {
        val protocols = ServerProtocol.entries
        val authModes = SftpAuth.entries
        var selectedProtocol = server?.protocol ?: ServerProtocol.SMB
        var selectedAuth = server?.auth ?: SftpAuth.PASSWORD
        var importedKey: String? = server?.privateKey
        var keyChanged = false

        val (vUri, uriInput) = Dialogs.field(this, "Server URI (optional, e.g. sftp://user@host/path)", "")
        val protocolLabel = TextView(this).apply { text = "Protocol"; textSize = 12f }
        val protocolSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, protocols.map { it.label })
            setSelection(protocols.indexOf(selectedProtocol))
        }
        val (vHost, host) = Dialogs.field(this, "Server (name or IP address)", server?.host.orEmpty())
        val (vPort, port) = Dialogs.field(this, "Port", (server?.port ?: selectedProtocol.defaultPort).toString())
        val (vShare, share) = Dialogs.field(this, "Share or starting path", server?.share.orEmpty())
        val (vName, name) = Dialogs.field(this, "Display name (optional)", server?.name.orEmpty())
        val (vUser, user) = Dialogs.field(this, "User (blank for guest/anonymous)", server?.user.orEmpty())
        val (vDomain, domain) = Dialogs.field(this, "Domain (optional)", server?.domain.orEmpty())

        val authLabel = TextView(this).apply { text = "SSH sign-in method"; textSize = 12f }
        val authSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, authModes.map { it.label })
            setSelection(authModes.indexOf(selectedAuth))
        }
        val keyStatus = TextView(this).apply {
            text = if (!server?.privateKey.isNullOrEmpty()) "Private key saved" else "No private key selected"
            textSize = 12f
        }
        val pickKeyButton = Button(this).apply {
            text = "Choose private key file"
            setOnClickListener {
                onKeyPicked = { content, label ->
                    importedKey = content
                    keyChanged = true
                    keyStatus.text = "Loaded: $label"
                }
                pickKeyFile.launch(arrayOf("*/*"))
            }
        }
        val (vKeyPass, keyPass) = Dialogs.field(this, "Key passphrase (optional)", server?.keyPassphrase.orEmpty(), password = true)
        val (vPassword, password) = Dialogs.field(this, "Password", server?.password.orEmpty(), password = true)
        val (vToken, token) = Dialogs.field(this, "Bearer token (optional, WebDAV)", server?.token.orEmpty(), password = true)
        val plainWarning = TextView(this).apply {
            text = "Unencrypted connection: passwords and files are sent as plain text. Prefer SFTP, FTPS, or HTTPS."
            textSize = 12f
        }

        fun updateVisibility() {
            val isSmb = selectedProtocol == ServerProtocol.SMB
            val isSftp = selectedProtocol == ServerProtocol.SFTP
            val isDav = selectedProtocol.isWebDav
            vDomain.isVisible = isSmb
            authLabel.isVisible = isSftp
            authSpinner.isVisible = isSftp
            val needsKey = isSftp && (selectedAuth == SftpAuth.KEY || selectedAuth == SftpAuth.KEY_AND_PASSWORD)
            keyStatus.isVisible = needsKey
            pickKeyButton.isVisible = needsKey
            vKeyPass.isVisible = needsKey
            val needsPass = !isSftp || selectedAuth == SftpAuth.PASSWORD || selectedAuth == SftpAuth.KEY_AND_PASSWORD
            vPassword.isVisible = needsPass
            vToken.isVisible = isDav
            plainWarning.isVisible = selectedProtocol == ServerProtocol.FTP || selectedProtocol == ServerProtocol.WEBDAV
        }

        var updatingPortFromProtocol = false
        var updatingFromUri = false
        protocolSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingFromUri) return
                val next = protocols[position]
                if (next != selectedProtocol) {
                    val currentPort = port.text?.toString()?.toIntOrNull()
                    if (currentPort == null || currentPort == selectedProtocol.defaultPort) {
                        updatingPortFromProtocol = true
                        port.setText(next.defaultPort.toString())
                        updatingPortFromProtocol = false
                    }
                    selectedProtocol = next
                }
                updateVisibility()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        authSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedAuth = authModes[position]
                updateVisibility()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        uriInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updatingPortFromProtocol) return
                val parsed = NetworkUri.parse(s?.toString().orEmpty()) ?: return
                updatingFromUri = true
                try {
                    selectedProtocol = parsed.protocol
                    protocolSpinner.setSelection(protocols.indexOf(parsed.protocol))
                    host.setText(parsed.host)
                    port.setText(parsed.port.toString())
                    share.setText(parsed.share)
                    if (parsed.user.isNotEmpty()) user.setText(parsed.user)
                    if (parsed.domain.isNotEmpty()) domain.setText(parsed.domain)
                    updateVisibility()
                } finally {
                    uriInput.post { updatingFromUri = false }
                }
            }
        })
        updateVisibility()

        val box = Dialogs.column(
            this,
            vUri, protocolLabel, protocolSpinner, vHost, vPort, vShare, vName, vUser, vDomain,
            authLabel, authSpinner, keyStatus, pickKeyButton, vKeyPass, vPassword, vToken, plainWarning,
        )
        val dialog = Dialogs.builder(this).setTitle(if (server == null) "Connect to server" else "Edit server")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("OK", null)
            .setNeutralButton("Test", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener { onKeyPicked = null }
        dialog.show()

        fun buildServerFromForm(id: String): Server? {
            val address = host.text?.toString()?.trim().orEmpty()
            val portNumber = port.text?.toString()?.trim()?.toIntOrNull()
            val shareName = share.text?.toString()?.trim()?.trim('/', '\\').orEmpty()
            if (address.isEmpty() || !NetworkUri.isValidHost(address)) {
                toast("Enter a valid server host name or IP address")
                return null
            }
            if (portNumber == null || portNumber !in 1..65535) {
                toast("Port must be between 1 and 65535")
                return null
            }
            if (selectedProtocol == ServerProtocol.SMB && (shareName.isEmpty() || '/' in shareName)) {
                toast("SMB needs a share name")
                return null
            }
            val userText = user.text?.toString()?.trim().orEmpty()
            if (selectedProtocol == ServerProtocol.SFTP && userText.isEmpty()) {
                toast("SFTP needs a user name")
                return null
            }
            val needsKey = selectedProtocol == ServerProtocol.SFTP &&
                (selectedAuth == SftpAuth.KEY || selectedAuth == SftpAuth.KEY_AND_PASSWORD)
            if (needsKey && importedKey.isNullOrBlank()) {
                toast("Choose a private key file")
                return null
            }
            val defaultLabel = shareName.ifEmpty { address }
            val hostChanged = server != null && (server.host != address || server.port != portNumber || server.protocol != selectedProtocol)
            val passwordValue = if (!vPassword.isVisible) server?.password else password.text?.toString().orEmpty()
            val keyPassValue = if (!vKeyPass.isVisible) server?.keyPassphrase else keyPass.text?.toString().orEmpty()
            val tokenValue = if (!vToken.isVisible) server?.token else token.text?.toString().orEmpty()
            return Server(
                id = id,
                name = name.text?.toString()?.trim()?.ifEmpty { defaultLabel } ?: defaultLabel,
                host = address,
                share = shareName,
                domain = domain.text?.toString()?.trim().orEmpty(),
                user = userText,
                password = passwordValue,
                protocol = selectedProtocol,
                port = portNumber,
                auth = selectedAuth,
                privateKey = if (keyChanged) importedKey else server?.privateKey,
                keyPassphrase = keyPassValue,
                hostFingerprint = if (hostChanged) "" else server?.hostFingerprint.orEmpty(),
                token = tokenValue,
            )
        }

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val candidate = buildServerFromForm("test-${Server.newId()}") ?: return@setOnClickListener
            toast("Testing connection…")
            background({
                try {
                    Store.withTestServer(candidate) { Fs.of(candidate.path).list(candidate.path).size }
                } finally {
                    forgetNetwork(candidate.id)
                }
            }) { result ->
                if (!isFinishing && !isDestroyed) {
                    result.fold(
                        { count -> toast("Connected ($count items)") },
                        { err -> toast(err.message ?: "Connection failed", true) },
                    )
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val saved = buildServerFromForm(server?.id ?: Server.newId()) ?: return@setOnClickListener
            Store.saveServers(Store.savedServers().filter { it.id != saved.id } + saved)
            background({ forgetNetwork(saved.id) }) {
                if (!isFinishing && !isDestroyed) {
                    buildDrawer()
                    dialog.dismiss()
                    openServer(saved)
                }
            }
        }
    }

    // --- Browsing --------------------------------------------------------------------

    fun navigate(tab: Tab, path: String, remember: Boolean = true) {
        holders[tab.id]?.savePosition()
        if (remember) tab.history.addLast(tab.path)
        tab.path = path
        tab.selected.clear()
        tab.entries = emptyList()
        load(tab)
        updateChrome()
    }

    fun browseArchive(entry: FileEntry) {
        val tab = Session.tab ?: return
        navigate(tab, Paths.archiveRoot(entry.path))
    }

    fun reload() {
        Session.markStale()
        Session.tab?.let { load(it, quiet = true) }
        updateChrome()
    }

    private fun load(tab: Tab, quiet: Boolean = false) {
        if (tab.kind == TabKind.SEARCH) {
            // results are fixed, except that deleted or renamed files drop out
            val found = tab.results
            background({ found.mapNotNull { Fs.of(it.path).stat(it.path) } }) { result ->
                tab.entries = arrange(tab, result.getOrDefault(found), parent = false)
                tab.loadedPath = tab.path
                holders[tab.id]?.show()
                updateChrome()
            }
            return
        }
        val path = tab.path
        val generation = ++tab.generation
        tab.loading = !quiet || tab.loadedPath != path
        tab.problem = LoadProblem.NONE
        holders[tab.id]?.show()
        if (Paths.isLocal(path) && isShared(path) && !hasStorageAccess() && !Root.granted) {
            tab.loading = false
            tab.problem = LoadProblem.NEEDS_ACCESS
            tab.message = "Root Files needs the \"All files\" permission to show this folder"
            tab.entries = emptyList()
            tab.loadedPath = null
            holders[tab.id]?.show()
            return
        }
        background({ Fs.of(path).list(path) }) { result ->
            if (generation != tab.generation) return@background
            tab.loading = false
            result.fold(
                { list ->
                    tab.entries = arrange(tab, list, parent = Paths.parent(path) != null)
                    tab.selected.retainAll(tab.entries.map { it.path }.toSet())
                    tab.loadedPath = path
                    holders[tab.id]?.show()
                    holders[tab.id]?.restorePosition()
                },
                { error ->
                    tab.entries = Paths.parent(path)?.let { listOf(FileEntry.parent(it)) } ?: emptyList()
                    tab.loadedPath = null
                    tab.selected.clear()
                    val shizukuState = ShizukuAccess.state()
                    when {
                        error is PasswordRequired -> askPassword(tab, error.archive)
                        error is HostKeyUnknown -> askHostKey(tab, error)
                        error is HostKeyChanged -> {
                            tab.problem = LoadProblem.FAILED
                            tab.message = error.message.orEmpty()
                        }
                        Paths.isLocal(path) && !Root.granted && ShizukuAccess.isShizukuPath(path) &&
                            shizukuState != ShizukuAccess.State.NOT_INSTALLED -> {
                            tab.problem = LoadProblem.NEEDS_SHIZUKU
                            tab.message = when (shizukuState) {
                                ShizukuAccess.State.NOT_ALLOWED ->
                                    "Root Files needs permission in Shizuku. Open Shizuku to allow it, then tap Retry."
                                ShizukuAccess.State.TOO_OLD ->
                                    "This Shizuku is too old. Open Shizuku to update it, then tap Retry."
                                ShizukuAccess.State.CONNECTING ->
                                    "Shizuku is connecting. Tap Retry in a moment."
                                else ->
                                    "Shizuku stopped or isn't running. Open Shizuku to start it, then tap Retry."
                            }
                        }
                        Paths.isLocal(path) && !Root.granted -> {
                            tab.problem = LoadProblem.NEEDS_ROOT
                            tab.message = "Android keeps this folder closed. Root access opens it, and for some folders " +
                                "Shizuku does too (see Settings)."
                        }
                        else -> {
                            tab.problem = LoadProblem.FAILED
                            tab.message = "Could not list the files.\n\n${error.message.orEmpty()}"
                        }
                    }
                    holders[tab.id]?.show()
                },
            )
            updateChrome()
        }
    }

    private fun retryShizuku(tab: Tab) {
        if (ShizukuAccess.state() == ShizukuAccess.State.NOT_ALLOWED && !ShizukuAccess.request()) {
            toast("Open Shizuku and allow Root Files there")
        }
        load(tab)
    }

    private fun isShared(path: String) = path.startsWith("/storage/") || path.startsWith("/sdcard")

    private fun arrange(tab: Tab, list: List<FileEntry>, parent: Boolean): List<FileEntry> {
        val shown = if (Prefs.showHidden) list else list.filterNot { it.name.startsWith(".") }
        val sorted = shown.sortedWith(EntryComparator(tab.sortOrder(), Prefs.foldersFirst))
        val up = if (parent) Paths.parent(tab.path) else null
        return if (up == null) sorted else listOf(FileEntry.parent(up)) + sorted
    }

    private fun askPassword(tab: Tab, archive: String) {
        Dialogs.input(this, "Locked archive", "Password for the archive", password = true) {
            ArchiveFs.setPassword(archive, it)
            load(tab)
        }
    }

    private fun goUp(tab: Tab) {
        val parent = Paths.parent(tab.path) ?: return
        // going back up returns to where we came from
        if (tab.history.lastOrNull() == parent) {
            tab.history.removeLast()
        }
        navigate(tab, parent, remember = false)
    }

    private fun goHome() {
        val tab = Session.tab ?: return
        if (tab.kind != TabKind.SEARCH && tab.path != tab.home) navigate(tab, tab.home)
    }

    private fun goBack() {
        val tab = Session.tab
        when {
            views.drawer.isDrawerOpen(GravityCompat.START) -> views.drawer.closeDrawer(GravityCompat.START)
            tab != null && tab.selected.isNotEmpty() -> clearSelection()
            tab != null && tab.history.isNotEmpty() -> navigate(tab, tab.history.removeLast(), remember = false)
            tab != null && tab.path != tab.home && tab.kind != TabKind.SEARCH && Paths.parent(tab.path) != null -> goUp(tab)
            tab != null && tab.kind == TabKind.SEARCH && Session.tabs.size > 1 -> {
                Session.tabs.removeAt(Session.current)
                Session.current = Session.current.coerceAtMost(Session.tabs.size - 1)
                setupPager()
                updateChrome()
            }
            else -> finish()
        }
    }

    // --- Items and selection ---------------------------------------------------------

    override fun onOpen(tab: Tab, entry: FileEntry) {
        when {
            tab.selected.isNotEmpty() -> toggle(tab, entry)
            entry.isParent -> goUp(tab)
            entry.isDir -> if (tab.kind == TabKind.SEARCH) openTab(TabKind.FOLDER, entry.name, entry.path)
            else navigate(tab, entry.path)
            picking -> pick(entry)
            else -> Opener.open(this, entry)
        }
    }

    override fun onIcon(tab: Tab, entry: FileEntry) {
        if (entry.isParent || picking) onOpen(tab, entry) else toggle(tab, entry)
    }

    override fun onHold(tab: Tab, entry: FileEntry) {
        if (entry.isParent || picking) return
        if (Prefs.legacyLongClick && tab.selected.isEmpty()) {
            val entries = listOf(entry)
            val choices = actions.available(tab, entries).map { act ->
                Dialogs.Choice(act.label, act.icon) {
                    if (act == Act.SELECT_ALL) selectAll(tab) else actions.perform(act, tab, entries)
                }
            }
            Dialogs.choose(this, "Actions", choices)
        } else {
            toggle(tab, entry)
        }
    }

    private fun toggle(tab: Tab, entry: FileEntry) {
        if (entry.isParent) return
        if (!tab.selected.remove(entry.path)) tab.selected.add(entry.path)
        holders[tab.id]?.refreshRows()
        updateChrome()
    }

    fun selectAll(tab: Tab) {
        val all = tab.entries.filterNot { it.isParent }.map { it.path }
        // a second press clears the selection
        if (tab.selected.size == all.size) tab.selected.clear() else tab.selected.addAll(all)
        holders[tab.id]?.refreshRows()
        updateChrome()
    }

    fun clearSelection() {
        val tab = Session.tab ?: return
        tab.selected.clear()
        holders[tab.id]?.refreshRows()
        updateChrome()
    }

    /** True while a picked file is being checked or prepared, so a second tap doesn't start another. */
    private var preparingPick = false

    private fun pick(entry: FileEntry) {
        if (preparingPick) return
        preparingPick = true
        val check = {
            try {
                Opener.needsConsent(entry.path, Opener.ownDirs(this))
            } finally {
                runOnUiThread { preparingPick = false }
            }
        }
        busy("One moment…", check) { ask ->
            if (!ask) return@busy handOver(entry)
            Dialogs.confirm(
                this, "Give a protected file", "Give ${callerName()} a copy of ${entry.name}? Other apps can't read this file.", "Give",
            ) { handOver(entry) }
        }
    }

    /** The app that asked for a file, by its name when the system knows it. */
    private fun callerName(): String {
        val pkg = callingActivity?.packageName ?: return "an app that didn't identify itself"
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    private fun handOver(entry: FileEntry) {
        preparingPick = true
        val prepare = {
            try {
                Opener.contentUri(this, entry)
            } finally {
                runOnUiThread { preparingPick = false }
            }
        }
        busy("One moment…", prepare) { uri ->
            setResult(RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            finish()
        }
    }

    // --- Buttons and paste -----------------------------------------------------------

    private fun setupButtons() {
        views.fabAdd.setOnClickListener { showNew() }
        views.fabCancel.setOnClickListener {
            Session.clipboard = null
            updateChrome()
        }
        views.fabPaste.setOnClickListener { paste() }
        views.mount.setOnClickListener { toggleMount() }
    }

    fun hold(action: Clipboard.Action, entries: List<FileEntry>) {
        Session.clipboard = Clipboard(action, entries)
        updateChrome()
    }

    private fun paste() {
        val clipboard = Session.clipboard ?: return
        val tab = Session.tab ?: return
        val editableArchive = Paths.isArchive(tab.path) && ArchiveFs.isEditableZip(Paths.splitArchive(tab.path).first)
        when {
            tab.kind == TabKind.SEARCH -> toast("Pick a folder to paste into")
            Paths.isArchive(tab.path) && !editableArchive -> toast("Archives are read-only")
            editableArchive && clipboard.action == Clipboard.Action.LINK -> toast("Archives can't hold links")
            else -> {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                val destination = tab.path
                actions.ensureWritable(destination) {
                    when (clipboard.action) {
                        Clipboard.Action.COPY -> Transfer.copy(clipboard.entries, destination, move = false)
                        Clipboard.Action.MOVE -> Transfer.copy(clipboard.entries, destination, move = true)
                        Clipboard.Action.LINK -> Transfer.link(clipboard.entries, destination)
                    }
                    Session.clipboard = null
                    updateChrome()
                }
            }
        }
    }

    // --- Info bar --------------------------------------------------------------------

    private var shownMount: Mount? = null

    fun refreshInfo() {
        val tab = Session.tab ?: return
        val path = tab.path
        val fixed = when {
            tab.kind == TabKind.SEARCH -> if (tab.entries.size == 1) "1 match" else "${tab.entries.size} matches"
            Paths.isNetwork(path) -> "Network server"
            Paths.isSaf(path) -> "Other storage"
            Paths.isArchive(path) ->
                if (ArchiveFs.isEditableZip(Paths.splitArchive(path).first)) "ZIP archive" else "Archive, read-only"
            else -> null
        }
        if (fixed != null) {
            views.info.text = fixed
            views.mount.isVisible = false
            return
        }
        val mode = Prefs.infoMode
        background({
            val mount = Mounts.find(path, Mounts.read())
            mount to if (mode == "0") Mounts.space(path) else null
        }) { result ->
            if (Session.tab?.path != path) return@background
            val (mount, space) = result.getOrNull() ?: (null to null)
            val state = if (mount?.readOnly == true) "r/o" else "r/w"
            views.info.text = when {
                mode != "0" -> mount?.let { "${it.device}, $state" }.orEmpty()
                space != null -> "${Format.size(space.first)} used, ${Format.size(space.second)} free, $state"
                else -> state
            }
            shownMount = mount
            views.mount.isVisible = Root.isRoot && mount != null && Mounts.offersRemount(mount, Prefs.openedMounts)
            views.mount.text = if (mount?.readOnly == true) "Mount R/W" else "Mount R/O"
        }
    }

    private fun toggleMount() {
        val mount = shownMount ?: return
        if (!mount.readOnly && com.rootfiles.app.ops.Operations.jobs().any { !it.finished }) {
            Dialogs.message(this, "Not yet", "Let the running tasks finish before locking this again.")
            return
        }
        actions.remount(mount, readWrite = mount.readOnly) { reload() }
    }

    // --- Search ----------------------------------------------------------------------

    private fun search() {
        val tab = Session.tab ?: return
        if (tab.kind == TabKind.SEARCH) {
            toast("Switch to a folder tab first")
            return
        }
        val start = tab.path
        Dialogs.input(this, "Find files", "Part of a name (* and ? allowed)", ok = "Find") { text ->
            if (text.isBlank()) return@input
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            var progress: AlertDialog? = null
            progress = Dialogs.builder(this).setTitle("Looking…").setMessage("In $start")
                .setCancelable(false)
                .setNegativeButton("Cancel") { _, _ -> stop.set(true) }
                .show()
            background({ Search.run(start, text.trim()) { stop.get() } }) { result ->
                progress?.dismiss()
                result.fold(
                    { found -> openTab(TabKind.SEARCH, "Found", start, found) },
                    { if (it is Cancelled) toast("Stopped looking") else toast(it.message ?: "Couldn't look there", true) },
                )
            }
        }
    }

    // --- Helpers ---------------------------------------------------------------------

    /** Runs slow work behind a "please wait" window. */
    fun <T> busy(message: String, work: () -> T, done: (T) -> Unit) {
        var dialog: AlertDialog? = null
        var finished = false
        val show = Runnable {
            if (!finished && !isFinishing) {
                dialog = Dialogs.builder(this).setMessage(message).setCancelable(false).show()
            }
        }
        views.root.postDelayed(show, 300)
        background(work) { result ->
            finished = true
            views.root.removeCallbacks(show)
            if (isDestroyed) return@background
            dialog?.dismiss()
            result.fold(done) { error ->
                if (error is PasswordRequired) {
                    Dialogs.input(this, "Locked archive", "Password for the archive", password = true) {
                        ArchiveFs.setPassword(error.archive, it)
                        busy(message, work, done)
                    }
                } else {
                    Dialogs.message(this, "Error", error.message ?: "Something went wrong")
                }
            }
        }
    }

    private fun offerFolder(folder: String, archive: Boolean) {
        if (Session.tab?.path == folder) return
        Dialogs.builder(this)
            .setTitle(if (archive) "Compressed" else "Unpacked")
            .setMessage(if (archive) "Saved in $folder" else "Unpacked into $folder")
            .setPositiveButton("Show me") { _, _ -> openPath(folder) }
            .setNegativeButton("Not now", null)
            .show()
    }

    // --- Pages -----------------------------------------------------------------------

    private inner class PageHolder(val page: PageBrowserBinding) : RecyclerView.ViewHolder(page.root) {
        var tab: Tab? = null
        private var adapter: FileAdapter? = null

        init {
            page.list.itemAnimator = null
            page.refresh.setOnRefreshListener { tab?.let { load(it, quiet = true) } }
            page.action.setOnClickListener {
                val tab = tab ?: return@setOnClickListener
                when (tab.problem) {
                    LoadProblem.NEEDS_ACCESS -> grantStorageAccess()
                    LoadProblem.NEEDS_ROOT -> startRoot()
                    LoadProblem.NEEDS_SHIZUKU -> retryShizuku(tab)
                    else -> load(tab)
                }
            }
            page.secondaryAction.setOnClickListener {
                ShizukuAccess.launchIntent(this@MainActivity)?.let { startActivity(it) }
            }
        }

        fun bind(tab: Tab) {
            this.tab = tab
            adapter = FileAdapter(tab, this@MainActivity)
            page.list.layoutManager = null
            page.list.adapter = adapter
            show()
        }

        private fun applyLayout() {
            val tab = tab ?: return
            val mode = tab.viewMode()
            val columns = if (mode.isGrid) (resources.configuration.screenWidthDp / mode.cell).coerceAtLeast(2) else 1
            val manager = page.list.layoutManager
            val fits = if (mode.isGrid) (manager as? GridLayoutManager)?.spanCount == columns
            else manager != null && manager !is GridLayoutManager
            if (!fits) {
                page.list.layoutManager =
                    if (mode.isGrid) GridLayoutManager(this@MainActivity, columns) else LinearLayoutManager(this@MainActivity)
            }
        }

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun show() {
            val tab = tab ?: return
            adapter?.mode = tab.viewMode()
            applyLayout()
            adapter?.notifyDataSetChanged()
            page.refresh.isRefreshing = false
            page.progress.isVisible = tab.loading && tab.entries.isEmpty()
            val empty = !tab.loading && tab.entries.isEmpty() && tab.kind == TabKind.SEARCH
            page.notice.isVisible = tab.problem != LoadProblem.NONE || empty
            page.message.text = if (empty) "No matches" else tab.message
            page.action.isVisible = !empty
            page.action.text = if (tab.problem == LoadProblem.NEEDS_ACCESS) "Allow access" else "Retry"
            page.secondaryAction.isVisible = !empty && tab.problem == LoadProblem.NEEDS_SHIZUKU &&
                ShizukuAccess.launchIntent(this@MainActivity) != null
            page.secondaryAction.text = "Open Shizuku"
            // keeps the ".." row clear of the message
            page.notice.translationY = if (tab.entries.isEmpty()) 0f else dp(40).toFloat()
        }

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun refreshRows() = adapter?.notifyDataSetChanged()

        fun savePosition() {
            val tab = tab ?: return
            val manager = page.list.layoutManager as? LinearLayoutManager ?: return
            val first = manager.findFirstVisibleItemPosition()
            val offset = manager.findViewByPosition(first)?.top ?: 0
            if (first >= 0) tab.positions[tab.path] = first to offset
        }

        fun restorePosition() {
            val tab = tab ?: return
            val (position, offset) = tab.positions.remove(tab.path) ?: return
            (page.list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, offset)
        }
    }

    private inner class Pages : RecyclerView.Adapter<PageHolder>() {
        init {
            setHasStableIds(true)
        }

        override fun getItemCount() = Session.tabs.size
        override fun getItemId(position: Int) = Session.tabs[position].id

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PageHolder(PageBrowserBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val tab = Session.tabs[position]
            holders.values.remove(holder)
            holders[tab.id] = holder
            holder.bind(tab)
            if (tab.loadedPath != tab.path && !tab.loading && tab.problem == LoadProblem.NONE) {
                holder.itemView.post { load(tab) }
            }
        }

        override fun onViewAttachedToWindow(holder: PageHolder) {
            // the pager keeps pages it already built; draw their latest contents
            holder.tab?.let { holders[it.id] = holder }
            holder.show()
        }
    }

    companion object {
        /** The root help was shown in this run of the app. */
        private var rootExplained = false
        const val EXTRA_PATH = "io.github.revdfdev.rootfiles.PATH"
        const val EXTRA_KEY = "io.github.revdfdev.rootfiles.KEY"
    }
}
