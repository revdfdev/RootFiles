package com.rootfiles.app.viewer

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.core.widget.doAfterTextChanged
import com.rootfiles.app.R
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Mounts
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.shell.Root
import com.rootfiles.app.ui.Dialogs
import com.rootfiles.app.ui.PageActivity
import com.rootfiles.app.ui.background
import com.rootfiles.app.ui.toast
import com.rootfiles.app.theme.NO_LIGATURES
import com.rootfiles.app.theme.dp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** View and edit a text file. Saving keeps the old version as "name.bak". */
class TextEditorActivity : PageActivity() {
    private lateinit var editor: EditText
    private lateinit var path: String
    private var bytes = ByteArray(0)
    private var encoding: Charset = Charsets.UTF_8
    private var loaded = false
    private var changed = false
    private var readOnly = false
    private var truncated = false
    private var lossy = false
    private var crlf = false
    private var saving = false

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            Dialogs.builder(this@TextEditorActivity).setTitle("Save")
                .setMessage("Keep your changes to this file?")
                .setPositiveButton("Save and close") { _, _ -> save { finish() } }
                .setNegativeButton("Don't save") { _, _ -> finish() }
                .setNeutralButton("Cancel", null)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        path = intent.getStringExtra(PATH) ?: return finish()
        editor = EditText(this).apply {
            background = null
            fontFeatureSettings = NO_LIGATURES
            gravity = Gravity.TOP or Gravity.START
            textSize = Prefs.store.getFloat("editor_size", 14f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isVerticalScrollBarEnabled = true
            isEnabled = false
            // the text is too large for the saved screen state; it is read again instead
            isSaveEnabled = false
        }
        applyLook()
        setPage(savedInstanceState, Paths.name(path), editor)
        readOnly = intent.getBooleanExtra(READ_ONLY, false) || Paths.isArchive(path)
        onBackPressedDispatcher.addCallback(this, back)
        editor.doAfterTextChanged {
            if (loaded && !changed) {
                changed = true
                back.isEnabled = true
            }
        }
        @Suppress("DEPRECATION")
        val kept = lastCustomNonConfigurationInstance as? Kept
        if (kept != null) {
            bytes = kept.bytes
            truncated = kept.truncated
            encoding = kept.encoding
            show(kept.text)
            changed = kept.changed
            back.isEnabled = changed
        } else {
            load()
        }
    }

    private class Kept(val bytes: ByteArray, val text: String, val truncated: Boolean, val encoding: Charset, val changed: Boolean)

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any? =
        if (loaded) Kept(bytes, editor.text.toString(), truncated, encoding, changed) else null

    private fun load() {
        background({
            val out = ByteArrayOutputStream()
            var more = false
            Fs.of(path).read(path).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer, 0, minOf(buffer.size, LIMIT + 1 - out.size()))
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > LIMIT) {
                        more = true
                        break
                    }
                }
            }
            out.toByteArray().let { if (more) it.copyOf(LIMIT) to true else it to false }
        }) { result ->
            if (isDestroyed) return@background
            result.fold(
                { (data, more) ->
                    bytes = data
                    truncated = more
                    decode()
                    if (truncated) toast("Only the start of this large file is shown, so it can't be saved", true)
                },
                { error ->
                    Dialogs.builder(this).setTitle("Error")
                        .setMessage("Could not read the file.\n\n${error.message.orEmpty()}")
                        .setPositiveButton("OK") { _, _ -> finish() }
                        .setCancelable(false).show()
                },
            )
        }
    }

    private fun decode() = show(String(bytes, encoding))

    private fun show(text: String) {
        // saving text that didn't decode cleanly would damage the file
        lossy = try {
            encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
            bytes.any { it == 0.toByte() } && encoding == Charsets.UTF_8
        } catch (_: java.nio.charset.CharacterCodingException) {
            true
        }
        if (!loaded) crlf = text.contains("\r\n")
        loaded = false
        editor.setText(if (crlf) text.replace("\r\n", "\n") else text)
        loaded = true
        changed = false
        back.isEnabled = false
        applyEditable()
        invalidateOptions()
    }

    private val editable get() = loaded && !readOnly && !truncated && !lossy

    private fun applyEditable() {
        val canEdit = editable
        val wrap = Prefs.store.getBoolean("editor_wrap", true)
        editor.isEnabled = loaded
        editor.showSoftInputOnFocus = canEdit
        editor.isCursorVisible = canEdit
        // switching modes sets the same text again, which isn't the person changing it
        val watching = loaded
        loaded = false
        editor.keyListener = if (canEdit) android.text.method.TextKeyListener.getInstance() else null
        editor.setTextIsSelectable(!canEdit)
        editor.setHorizontallyScrolling(!wrap)
        loaded = watching
        page.toolbar.subtitle = when {
            truncated -> "truncated, read-only"
            lossy -> "not plain text in this encoding, read-only"
            readOnly -> "read-only"
            else -> null
        }
    }

    private fun applyLook() {
        editor.typeface = when (Prefs.store.getString("editor_font", "mono")) {
            "sans" -> Typeface.SANS_SERIF
            "serif" -> Typeface.SERIF
            else -> Typeface.MONOSPACE
        }
        editor.setHorizontallyScrolling(!Prefs.store.getBoolean("editor_wrap", true))
    }

    private fun invalidateOptions() {
        val menu: Menu = page.toolbar.menu
        menu.clear()
        fun item(label: String, icon: Int = 0, run: () -> Unit) {
            val item = menu.add(label)
            if (icon != 0) {
                item.setIcon(icon)
                item.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            }
            item.setOnMenuItemClickListener {
                run()
                true
            }
        }
        item("Find", R.drawable.ic_search) { find() }
        if (editable) item("Save", R.drawable.ic_save) { save {} }
        if (readOnly && !truncated && !lossy && !Paths.isArchive(path)) {
            item("Edit", R.drawable.ic_edit) {
                readOnly = false
                applyEditable()
                invalidateOptions()
            }
        }
        item(if (Prefs.store.getBoolean("editor_wrap", true)) "Don't wrap lines" else "Wrap long lines") {
            Prefs.store.edit().putBoolean("editor_wrap", !Prefs.store.getBoolean("editor_wrap", true)).apply()
            applyLook()
            invalidateOptions()
        }
        item("Font") {
            val fonts = listOf("mono" to "Monospace", "sans" to "Sans serif", "serif" to "Serif")
            Dialogs.choose(this, "Font", fonts.map { (key, label) ->
                Dialogs.Choice(label) {
                    Prefs.store.edit().putString("editor_font", key).apply()
                    applyLook()
                }
            })
        }
        item("Text size") {
            Dialogs.choose(this, "Text size", listOf(11f, 13f, 14f, 16f, 18f, 22f).map { size ->
                Dialogs.Choice("${size.toInt()}") {
                    Prefs.store.edit().putFloat("editor_size", size).apply()
                    editor.textSize = size
                }
            })
        }
        item("Character set") {
            if (changed) {
                toast("Save or drop your changes first")
            } else {
                val names = listOf("UTF-8", "UTF-16", "ISO-8859-1", "windows-1252", "US-ASCII")
                Dialogs.choose(this, "Character set", names.map { name ->
                    Dialogs.Choice(name) {
                        encoding = Charset.forName(name)
                        decode()
                    }
                })
            }
        }
        if (editable) item("Don't save") {
            decode()
            toast("Changes dropped")
        }
    }

    private var lastQuery = ""

    private fun find() {
        Dialogs.input(this, "Find", "Text to find", lastQuery) { query ->
            if (query.isEmpty()) return@input
            lastQuery = query
            val text = editor.text.toString()
            // start after the current match, then wrap around
            var at = text.indexOf(query, editor.selectionEnd.coerceAtLeast(0), ignoreCase = true)
            if (at < 0) at = text.indexOf(query, ignoreCase = true)
            if (at < 0) {
                toast("Not found")
            } else {
                editor.requestFocus()
                editor.setSelection(at, at + query.length)
                editor.post { editor.bringPointIntoView(at) }
            }
        }
    }

    private fun save(then: () -> Unit) {
        if (!editable) return
        if (!changed) {
            toast("Nothing to save")
            then()
            return
        }
        if (saving) return
        saving = true
        var text = editor.text.toString()
        if (crlf) text = text.replace("\n", "\r\n")
        val encoder = encoding.newEncoder()
        if (!encoder.canEncode(text)) {
            saving = false
            Dialogs.message(this, "Not saved", "Some characters don't exist in ${encoding.name()}.")
            return
        }
        val data = text.toByteArray(encoding)
        val target = path
        background({
            val mount = if (Paths.isLocal(target)) Mounts.find(target, Mounts.read()) else null
            val remount = mount != null && mount.readOnly && Root.isRoot
            if (remount) Root.check(Mounts.remountCommand(mount!!, true))
            try {
                val fs = Fs.of(target)
                val backup = "$target.bak"
                if (fs.stat(backup)?.isLink == true) throw IOException("Refusing to write backup through a link")
                fs.read(target).use { from -> fs.write(backup).use { from.copyTo(it) } }
                // keeps the file's owner and permissions; through root it is swapped in whole
                try {
                    fs.replace(target, data)
                } catch (e: IOException) {
                    throw IOException("${e.message}\n\nThe old version is in ${Paths.name(backup)}.")
                }
                backup
            } finally {
                if (remount) Root.run(Mounts.remountCommand(mount!!, false))
            }
        }) { result ->
            saving = false
            result.fold(
                { backup ->
                    bytes = data
                    changed = false
                    back.isEnabled = false
                    toast("Saved. The earlier version is ${Paths.name(backup)}", true)
                    then()
                },
                { Dialogs.message(this, "Save failed", it.message ?: "Could not save the file") },
            )
        }
    }

    companion object {
        const val PATH = "path"
        const val READ_ONLY = "read_only"

        /** The most that is loaded into the editor. */
        const val LIMIT = 2 * 1024 * 1024
    }
}
