package com.rootfiles.app.ui

import android.content.Intent
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.rootfiles.app.R
import com.rootfiles.app.data.Bookmark
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store
import com.rootfiles.app.data.TabKind
import com.rootfiles.app.fs.ArchiveFs
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Mounts
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.fs.createFile
import com.rootfiles.app.ops.ArchiveKind
import com.rootfiles.app.ops.Transfer
import com.rootfiles.app.shell.Root
import com.rootfiles.app.theme.dp
import java.io.IOException

/** Everything that can be done to selected files, under the names the menus use. */
enum class Act(val label: String, val icon: Int = 0) {
    /** Items picked inside an archive. */
    EXTRACT("Extract…", R.drawable.ic_extract),
    COPY("Copy", R.drawable.ic_copy),
    MOVE("Move", R.drawable.ic_cut),
    DELETE("Delete", R.drawable.ic_delete),
    SELECT_ALL("Select all", R.drawable.ic_select_all),
    EDIT("Edit", R.drawable.ic_edit),
    OPEN_TAB("Open in a new tab"),
    OPEN_WITH("Open using…"),
    TEXT_EDITOR("Edit as text"),
    VIEW_TEXT("Read as text"),
    RENAME("Rename"),
    SEND("Share"),
    /** A whole archive. */
    UNPACK("Extract…"),
    TEST_ARCHIVE("Test archive"),
    ZIP("Compress to ZIP"),
    TAR("Compress to 7z / TAR…"),
    ZIP_THIS("Compress to ZIP"),
    TAR_THIS("Compress to 7z / TAR…"),
    BOOKMARK("Pin to sidebar"),
    SHORTCUT("Add to home screen"),
    COPY_PATH("Copy location"),
    PARENT("Show in its folder"),
    SET_HOME("Make this the start folder"),
    PROPERTIES("Details"),
    PERMISSIONS("Access rights"),
    OWNER("Owner and group"),
    CONTEXT("SELinux label"),
    LINK("Make a link"),
}

class FileActions(private val activity: MainActivity) {

    fun available(tab: Tab, entries: List<FileEntry>): List<Act> {
        if (entries.isEmpty()) return listOf(Act.SELECT_ALL)
        val one = entries.singleOrNull()
        if (Paths.isArchive(tab.path)) {
            val editable = ArchiveFs.isEditableZip(Paths.splitArchive(tab.path).first)
            val list = mutableListOf(Act.EXTRACT, Act.COPY, Act.SELECT_ALL)
            if (editable) list.add(Act.DELETE)
            if (one != null) {
                if (editable) list.add(Act.RENAME)
                list.add(Act.PROPERTIES)
                if (!one.isDir) list.addAll(listOf(Act.OPEN_WITH, Act.SEND, Act.VIEW_TEXT))
            }
            return list
        }
        val local = entries.all { Paths.isLocal(it.path) }
        val files = entries.none { it.isDir }
        val list = arrayListOf(Act.COPY, Act.MOVE, Act.DELETE, Act.SELECT_ALL)
        if (one != null) {
            if (!one.isDir && Opener.isText(one)) list.add(Act.EDIT)
            list.add(if (one.isDir) Act.OPEN_TAB else Act.OPEN_WITH)
            if (!one.isDir) list.addAll(listOf(Act.TEXT_EDITOR, Act.VIEW_TEXT))
            list.add(Act.RENAME)
            if (!one.isDir) list.add(Act.SEND)
            if (!one.isDir && ArchiveKind.of(one.name) != null) {
                list.add(Act.UNPACK)
                list.add(Act.TEST_ARCHIVE)
            }
            list.addAll(listOf(Act.ZIP_THIS, Act.TAR_THIS, Act.BOOKMARK, Act.SHORTCUT, Act.COPY_PATH))
            if (tab.kind == TabKind.SEARCH) list.add(Act.PARENT)
            if (one.isDir && tab.kind != TabKind.SEARCH) list.add(Act.SET_HOME)
            list.add(Act.PROPERTIES)
        } else {
            if (files) list.add(Act.SEND)
            list.addAll(listOf(Act.ZIP, Act.TAR))
        }
        if (local) list.add(Act.PERMISSIONS)
        if (local && Root.isRoot) list.addAll(listOf(Act.OWNER, Act.CONTEXT))
        if (one != null && local && Root.granted) list.add(Act.LINK)
        return list
    }

    fun perform(act: Act, tab: Tab, entries: List<FileEntry>) {
        if (act == Act.SELECT_ALL) {
            activity.selectAll(tab)
            return
        }
        val first = entries.firstOrNull() ?: return
        activity.clearSelection()
        val reload = { activity.reload() }
        when (act) {
            Act.EXTRACT -> askDestination(Paths.splitArchive(tab.path).first) { Transfer.makeAndCopy(entries, it) }
            Act.UNPACK -> unpack(first.path)
            Act.TEST_ARCHIVE -> testArchive(first.path)
            Act.EDIT, Act.TEXT_EDITOR -> Opener.text(activity, first, readOnly = false)
            Act.COPY -> activity.hold(Clipboard.Action.COPY, entries)
            Act.MOVE -> activity.hold(Clipboard.Action.MOVE, entries)
            Act.LINK -> activity.hold(Clipboard.Action.LINK, entries)
            Act.DELETE -> delete(entries)
            Act.OPEN_TAB -> activity.openTab(TabKind.FOLDER, first.name, first.path)
            Act.OPEN_WITH -> Opener.openAs(activity, first)
            Act.ZIP, Act.ZIP_THIS -> compress(tab, entries, Transfer.Pack.ZIP)
            Act.TAR, Act.TAR_THIS -> compress(tab, entries, Transfer.Pack.SEVEN_Z)
            Act.RENAME -> rename(first)
            Act.PERMISSIONS -> ensureWritable(first.path) { PropertiesDialogs.permissions(activity, entries, reload) }
            Act.PROPERTIES -> PropertiesDialogs.properties(activity, first)
            Act.BOOKMARK -> {
                val alreadySaved = Store.bookmarks().any { it.path == first.path }
                if (alreadySaved) {
                    Store.saveBookmarks(Store.bookmarks().filter { it.path != first.path })
                    activity.toast("Removed from sidebar")
                } else {
                    Store.addBookmark(Bookmark(first.name, first.path, first.isDir))
                    activity.toast("Pinned to sidebar")
                }
            }
            Act.SEND -> Opener.send(activity, entries)
            Act.VIEW_TEXT -> Opener.text(activity, first, readOnly = true)
            Act.SET_HOME -> {
                tab.home = first.path
                activity.toast("The start folder is now ${first.path}", true)
            }
            Act.OWNER -> ensureWritable(first.path) { PropertiesDialogs.owner(activity, entries, reload) }
            Act.CONTEXT -> ensureWritable(first.path) { PropertiesDialogs.seContext(activity, entries, reload) }
            Act.SHORTCUT -> shortcut(first)
            Act.COPY_PATH -> activity.copyText(first.path)
            Act.PARENT -> Paths.parent(first.path)?.let { activity.openTab(TabKind.FOLDER, Paths.name(it), it) }
            Act.SELECT_ALL -> Unit
        }
    }

    /** Offers to remount a read-only system partition before changing something on it. */
    fun ensureWritable(path: String, then: () -> Unit) {
        if (!Paths.isLocal(path)) {
            then()
            return
        }
        background({ Mounts.find(path, Mounts.read()) }) { result ->
            val mount = result.getOrNull()
            when {
                mount == null || !mount.readOnly -> then()
                !Root.isRoot -> Dialogs.message(
                    activity, "Read-only",
                    "Nothing here can be changed without root access.",
                )
                else -> Dialogs.confirm(
                    activity, "This area is locked",
                    "Unlock ${mount.point} for changes and carry on?",
                ) { remount(mount, readWrite = true, then) }
            }
        }
    }

    fun remount(mount: com.rootfiles.app.fs.Mount, readWrite: Boolean, then: () -> Unit) {
        background({
            Root.check(Mounts.remountCommand(mount, readWrite))
            val now = Mounts.find(mount.point, Mounts.read())
            if (now != null && now.readOnly == readWrite) throw IOException("${mount.point} stayed as it was")
            Prefs.setOpened(mount.point, readWrite)
        }) { result ->
            result.fold({ then() }, { Dialogs.message(activity, "Couldn't change the lock", it.message ?: "Unknown error") })
            activity.refreshInfo()
        }
    }

    private fun delete(entries: List<FileEntry>) {
        val one = entries.singleOrNull()
        val canTrashAll = entries.all { com.rootfiles.app.fs.Trash.canTrash(it.path) }
        if (canTrashAll) {
            val question = if (one == null) {
                "Move ${entries.size} items to Trash?"
            } else {
                "Move \"${one.name}\" to Trash?"
            }
            Dialogs.builder(activity)
                .setTitle("Trash")
                .setMessage(question)
                .setPositiveButton("Move to Trash") { _, _ ->
                    background({
                        entries.forEach { com.rootfiles.app.fs.Trash.trash(it.path) }
                    }) { result ->
                        result.fold(
                            { activity.toast(if (one == null) "Moved to Trash" else "Moved \"${one.name}\" to Trash") },
                            { err -> Dialogs.message(activity, "Couldn't move to Trash", err.message ?: "Failed") },
                        )
                        activity.reload()
                    }
                }
                .setNeutralButton("Delete permanently") { _, _ ->
                    Dialogs.confirm(
                        activity,
                        "Delete permanently",
                        if (one == null) "Delete ${entries.size} items for good?" else "Delete \"${one.name}\" for good?",
                    ) { ensureWritable(entries[0].path) { Transfer.delete(entries) } }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val question = when {
            one == null -> "Delete ${entries.size} items for good?"
            one.isDir && !one.isLink -> "Delete the folder \"${one.name}\" and everything inside it?"
            else -> "Delete \"${one.name}\" for good?"
        }
        Dialogs.confirm(activity, if (one == null) "Delete several" else "Delete", question) {
            ensureWritable(entries[0].path) { Transfer.delete(entries) }
        }
    }

    private fun rename(entry: FileEntry) {
        Dialogs.input(activity, "Rename", "New name", entry.name) { name ->
            if (name == entry.name) return@input
            if (!Paths.isValidName(name)) {
                activity.toast("That name isn't allowed")
                return@input
            }
            val parent = Paths.parent(entry.path) ?: return@input
            ensureWritable(entry.path) {
                background({
                    val fs = Fs.of(entry.path)
                    val target = Paths.child(parent, name)
                    val sameName = if (Paths.isArchive(entry.path)) name == entry.name else name.equals(entry.name, ignoreCase = true)
                    if (!sameName && fs.stat(target) != null) {
                        throw IOException("$name already exists")
                    }
                    fs.rename(entry.path, target)
                }) { result ->
                    result.fold(
                        { activity.toast("Renamed") },
                        { Dialogs.message(activity, "Couldn't rename", it.message ?: "The name $name didn't work") },
                    )
                    activity.reload()
                }
            }
        }
    }

    fun create(dir: String, folder: Boolean) {
        val what = if (folder) "Folder" else "File"
        Dialogs.input(activity, "New $what", "Name") { name ->
            if (!Paths.isValidName(name)) {
                activity.toast("That name isn't allowed")
                return@input
            }
            ensureWritable(dir) {
                background({
                    val fs = Fs.of(dir)
                    val target = Paths.child(dir, name)
                    if (fs.stat(target) != null) throw IOException("$name already exists")
                    if (folder) fs.mkdir(target) else fs.createFile(target)
                }) { result ->
                    result.fold(
                        { activity.toast("Added $name") },
                        { Dialogs.message(activity, "Couldn't add the $what", it.message ?: name) },
                    )
                    activity.reload()
                }
            }
        }
    }

    private fun defaultArchiveName(tab: Tab, entries: List<FileEntry>) =
        entries.singleOrNull()?.name ?: if (tab.path == "/") "root" else Paths.name(tab.path)

    /** Asks where to put the files, starting beside the archive they come from. */
    private fun askDestination(archive: String, then: (String) -> Unit) {
        val beside = Paths.parent(archive) ?: Session.storagePath()
        FolderPicker.show(activity, "Extract to", beside, "Extract here") { folder ->
            ensureWritable(folder) { then(folder) }
        }
    }

    fun unpack(archive: String) = askDestination(archive) { Transfer.extract(archive, it) }

    private fun testArchive(archive: String) {
        activity.busy("Testing archive…", { ArchiveFs.test(archive) }) { broken ->
            if (broken == null) {
                Dialogs.message(activity, "Archive OK", "${Paths.name(archive)} has no errors.")
            } else {
                Dialogs.message(activity, "Corrupt archive", "Broken entry: $broken")
            }
        }
    }

    /** New archives go into the folder being looked at (for search results, beside the first item). */
    private fun archiveFolder(tab: Tab, entries: List<FileEntry>) =
        if (tab.kind == TabKind.SEARCH) Paths.parent(entries[0].path) ?: tab.path else tab.path

    private fun compress(tab: Tab, entries: List<FileEntry>, defaultKind: Transfer.Pack) {
        val folder = archiveFolder(tab, entries)
        val allowSingle = entries.size == 1 && !entries[0].isDir && !entries[0].isLink
        val kinds = Transfer.Pack.entries.filter { allowSingle || !it.singleFileOnly }
        val levels = Transfer.Level.entries
        val defaultName = defaultArchiveName(tab, entries)
        val (field, edit) = Dialogs.field(activity, "Goes to $folder", defaultName + defaultKind.ending)

        val pad = activity.dp(24)
        val formatLabel = TextView(activity).apply {
            text = "Format"
            setPadding(pad, activity.dp(12), pad, activity.dp(4))
        }
        val formatSpinner = android.widget.Spinner(activity).apply {
            setPadding(pad, 0, pad, 0)
            adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, kinds.map { it.label })
            setSelection(kinds.indexOf(defaultKind).coerceAtLeast(0))
        }
        val levelLabel = TextView(activity).apply {
            text = "Compression level"
            setPadding(pad, activity.dp(12), pad, activity.dp(4))
        }
        val levelSpinner = android.widget.Spinner(activity).apply {
            setPadding(pad, 0, pad, 0)
            adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, levels.map { it.label })
            setSelection(levels.indexOf(Transfer.Level.NORMAL))
        }
        val (passField, passEdit) = Dialogs.field(activity, "Password (optional, AES-256)", "")
        passEdit.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD

        val splitLabels = listOf("No split", "10 MB", "50 MB", "100 MB", "500 MB", "1 GB")
        val splitSizes = longArrayOf(0L, 10L * 1024 * 1024, 50L * 1024 * 1024, 100L * 1024 * 1024, 500L * 1024 * 1024, 1024L * 1024 * 1024)
        val splitLabel = TextView(activity).apply {
            text = "Split into volumes"
            setPadding(pad, activity.dp(12), pad, activity.dp(4))
        }
        val splitSpinner = android.widget.Spinner(activity).apply {
            setPadding(pad, 0, pad, 0)
            adapter = android.widget.ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, splitLabels)
        }

        fun supportsPassword(kind: Transfer.Pack) = kind == Transfer.Pack.ZIP || kind == Transfer.Pack.SEVEN_Z

        var currentKind = kinds[formatSpinner.selectedItemPosition]
        passField.visibility = if (supportsPassword(currentKind)) android.view.View.VISIBLE else android.view.View.GONE
        formatSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, pos: Int, id: Long) {
                val next = kinds[pos]
                val base = stripKnownEnding(edit.text.toString().trim())
                if (base.isNotEmpty()) edit.setText(base + next.ending)
                currentKind = next
                passField.visibility = if (supportsPassword(next)) android.view.View.VISIBLE else android.view.View.GONE
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        val body = Dialogs.column(activity, field, formatLabel, formatSpinner, levelLabel, levelSpinner, splitLabel, splitSpinner, passField)
        Dialogs.builder(activity)
            .setTitle("Create archive")
            .setView(android.widget.ScrollView(activity).apply { addView(body) })
            .setPositiveButton("Compress") { _, _ ->
                val kind = kinds[formatSpinner.selectedItemPosition]
                val level = levels[levelSpinner.selectedItemPosition]
                val splitBytes = splitSizes[splitSpinner.selectedItemPosition]
                val pass = passEdit.text?.takeIf { supportsPassword(kind) && it.isNotEmpty() }?.let { editable ->
                    CharArray(editable.length) { i -> editable[i] }.also { editable.clear() }
                }
                pack(entries, folder, edit.text.toString(), kind, level, pass, splitBytes)
            }
            .setNegativeButton("Cancel") { _, _ -> passEdit.text?.clear() }
            .setOnCancelListener { passEdit.text?.clear() }
            .show()
    }

    private fun stripKnownEnding(name: String): String {
        val lower = name.lowercase()
        val endings = Transfer.Pack.entries.map { it.ending } + listOf(".tgz", ".tbz2", ".txz", ".tzst")
        val match = endings.filter { lower.endsWith(it) }.maxByOrNull { it.length }
        return if (match == null) name else name.dropLast(match.length)
    }

    /** A typed ending is dropped, and only the last part of a typed path is used. */
    private fun pack(
        entries: List<FileEntry>,
        folder: String,
        entered: String,
        kind: Transfer.Pack,
        level: Transfer.Level,
        password: CharArray?,
        splitBytes: Long = 0L,
    ) {
        var base = stripKnownEnding(entered.trim())
        if (!base.endsWith("/")) base = base.substringAfterLast('/')
        if (!Paths.isValidName(base)) {
            password?.fill('\u0000')
            activity.toast("Give the archive a name")
            return
        }
        val name = base + kind.ending
        val target = Paths.child(folder, name)
        ensureWritable(folder) {
            background({ Fs.of(target).stat(target) != null }) { result ->
                if (result.getOrDefault(false)) {
                    Dialogs.builder(activity)
                        .setTitle("Name already used")
                        .setMessage("Replace the $name that is already there?")
                        .setPositiveButton("OK") { _, _ ->
                            Transfer.archive(entries, target, kind, overwrite = true, level = level, password = password, splitBytes = splitBytes)
                        }
                        .setNegativeButton("Cancel") { _, _ -> password?.fill('\u0000') }
                        .setOnCancelListener { password?.fill('\u0000') }
                        .show()
                } else {
                    Transfer.archive(entries, target, kind, level = level, password = password, splitBytes = splitBytes)
                }
            }
        }
    }

    private fun shortcut(entry: FileEntry) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(activity)) {
            activity.toast("Your home screen doesn't support shortcuts")
            return
        }
        val intent = Intent(activity, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(MainActivity.EXTRA_PATH, entry.path)
            .putExtra(MainActivity.EXTRA_KEY, Prefs.shortcutKey)
        val info = ShortcutInfoCompat.Builder(activity, "path:${entry.path}")
            .setShortLabel(entry.name)
            .setIcon(IconCompat.createWithResource(activity, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        ShortcutManagerCompat.requestPinShortcut(activity, info, null)
    }
}
