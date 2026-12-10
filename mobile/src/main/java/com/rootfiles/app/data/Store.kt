package com.rootfiles.app.data

import android.content.Context
import android.content.SharedPreferences
import com.rootfiles.app.fs.SortOrder
import com.rootfiles.app.theme.CustomTheme
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.util.UUID

data class Bookmark(val name: String, val path: String, val isDir: Boolean)

data class Server(
    val id: String,
    val name: String,
    val host: String,
    val share: String,
    val domain: String,
    val user: String,
    /** Null when the saved password can no longer be read and has to be entered again. */
    val password: String?,
) {
    val path get() = "smb://$id/$share"

    companion object {
        fun newId() = UUID.randomUUID().toString().take(8)
    }
}

/** Where a saved server keeps its password, newest form first. */
internal enum class PasswordForm(val field: String) {
    CURRENT("secret256"),
    /** Sealed by versions whose key size was left to the device default. */
    OLD("secret"),
    /** Plain text, from the earliest versions. */
    PLAIN("password");

    val outdated get() = this == OLD || this == PLAIN
    val sealed get() = this == CURRENT || this == OLD

    companion object {
        /** Null when the server has no password. */
        fun of(fields: Set<String>) = entries.firstOrNull { it.field in fields }
    }
}

/** A server's password as it is on disk: its form, the text in that form, and what it reads back as. */
internal data class StoredPassword(val form: PasswordForm, val text: String, val password: String?)

data class SafPlace(
    val id: String,
    val name: String,
    val uri: String,
) {
    val path get() = "saf://$id"
}

enum class TabKind { ROOT, STORAGE, SD, USB, SMB, SAF, FOLDER, SEARCH }

data class SavedTab(
    val kind: TabKind,
    val title: String,
    val home: String,
    val path: String,
    val sort: SortOrder? = null,
    val view: ViewMode? = null,
)

/** Bookmarks, network servers, own themes and open tabs, kept in the app's private storage. */
object Store {
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences("store", Context.MODE_PRIVATE)
        // earlier versions kept server passwords as plain text, then sealed them with a smaller key
        // the old key goes only once no saved password needs it any more, and the moved ones are on disk
        // if the keystore refuses, the old key stays behind, sealing nothing
        if (read("servers") { form(it)?.outdated == true }.none { it }) return
        if (serversEdit(servers()).commit() && read("servers") { form(it) == PasswordForm.OLD }.none { it }) {
            try {
                Secrets.forgetOld()
            } catch (_: GeneralSecurityException) {
            } catch (_: IOException) {
            }
        }
    }

    private fun <T> read(key: String, map: (JSONObject) -> T): List<T> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return (0 until array.length()).mapNotNull { runCatching { map(array.getJSONObject(it)) }.getOrNull() }
    }

    private fun <T> edit(key: String, items: List<T>, map: (T) -> JSONObject): SharedPreferences.Editor =
        prefs.edit().putString(key, JSONArray(items.map(map)).toString())

    private fun <T> write(key: String, items: List<T>, map: (T) -> JSONObject) = edit(key, items, map).apply()

    fun bookmarks(): List<Bookmark> = read("bookmarks") { Bookmark(it.getString("name"), it.getString("path"), it.getBoolean("dir")) }

    fun saveBookmarks(list: List<Bookmark>) = write("bookmarks", list) {
        JSONObject().put("name", it.name).put("path", it.path).put("dir", it.isDir)
    }

    fun addBookmark(bookmark: Bookmark) = saveBookmarks(bookmarks().filter { it.path != bookmark.path } + bookmark)

    fun servers(): List<Server> = read("servers") {
        Server(
            it.getString("id"), it.getString("name"), it.getString("host"), it.getString("share"),
            it.optString("domain"), it.optString("user"), password(it),
        )
    }

    private fun form(server: JSONObject) = PasswordForm.of(server.keys().asSequence().toSet())

    private fun password(server: JSONObject): String? = when (val form = form(server)) {
        PasswordForm.CURRENT -> Secrets.open(server.getString(form.field))
        PasswordForm.OLD -> Secrets.openOld(server.getString(form.field))
        PasswordForm.PLAIN -> server.getString(form.field)
        null -> ""
    }

    fun saveServers(list: List<Server>) = serversEdit(list).apply()

    private fun serversEdit(list: List<Server>): SharedPreferences.Editor {
        val stored = read("servers") { o ->
            o.getString("id") to form(o)?.let { StoredPassword(it, o.getString(it.field), password(o)) }
        }.toMap()
        return edit("servers", list) {
            val secret = keptPassword(it.password, stored[it.id], Secrets::seal)
            JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("share", it.share)
                .put("domain", it.domain).put("user", it.user).apply { secret?.let { (field, text) -> put(field, text) } }
        }
    }

    /**
     * The field and text to keep for [password], given what is stored for that server now. A
     * password that can't be read ([password] null, or left empty in the edit form, which shows it
     * empty) keeps its stored form until it is entered again. One that hasn't changed isn't sealed
     * again, and stays in its outdated form when the keystore refuses to seal it.
     */
    internal fun keptPassword(password: String?, stored: StoredPassword?, seal: (String) -> String): Pair<String, String>? {
        val keep = stored?.let { it.form.field to it.text }
        if (password.isNullOrEmpty()) return if (password == null || stored?.password == null) keep else null
        if (stored == null || stored.password != password) return PasswordForm.CURRENT.field to seal(password)
        if (stored.form == PasswordForm.CURRENT) return keep
        return try {
            PasswordForm.CURRENT.field to seal(password)
        } catch (_: GeneralSecurityException) {
            keep
        } catch (_: ProviderException) {
            keep
        } catch (_: IOException) {
            keep
        }
    }

    fun themes(): List<CustomTheme> = read("themes") {
        CustomTheme(
            it.getString("id"), it.getString("name"), it.getString("base"), it.getInt("background"),
            it.getInt("surface"), it.getInt("primary"), it.getInt("secondary"), it.getInt("text"),
        )
    }

    fun saveThemes(list: List<CustomTheme>) = write("themes", list) {
        JSONObject().put("id", it.id).put("name", it.name).put("base", it.base).put("background", it.background)
            .put("surface", it.surface).put("primary", it.primary).put("secondary", it.secondary).put("text", it.text)
    }

    fun tabs(): List<SavedTab> = read("tabs") { o ->
        SavedTab(
            TabKind.valueOf(o.getString("kind")), o.getString("title"), o.getString("home"), o.getString("path"),
            o.optString("sort").takeIf { it.isNotEmpty() }?.let { SortOrder.of(it) },
            o.optString("view").takeIf { it.isNotEmpty() }?.let { ViewMode.of(it) },
        )
    }

    fun saveTabs(list: List<SavedTab>, current: Int) {
        write("tabs", list) {
            JSONObject().put("kind", it.kind.name).put("title", it.title).put("home", it.home).put("path", it.path)
                .put("sort", it.sort?.key.orEmpty()).put("view", it.view?.key.orEmpty())
        }
        prefs.edit().putInt("openTabIndex", current).apply()
    }

    fun currentTab() = prefs.getInt("openTabIndex", 0)

    fun safPlaces(): List<SafPlace> = read("safPlaces") {
        SafPlace(it.getString("id"), it.getString("name"), it.getString("uri"))
    }

    fun saveSafPlaces(list: List<SafPlace>) = write("safPlaces", list) {
        JSONObject().put("id", it.id).put("name", it.name).put("uri", it.uri)
    }
}
