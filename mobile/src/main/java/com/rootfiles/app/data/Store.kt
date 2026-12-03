package com.rootfiles.app.data

import android.content.Context
import android.content.SharedPreferences
import com.rootfiles.app.fs.SortOrder
import com.rootfiles.app.theme.CustomTheme
import org.json.JSONArray
import org.json.JSONObject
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

enum class TabKind { ROOT, STORAGE, SD, USB, SMB, FOLDER, SEARCH }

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
        // earlier versions kept server passwords as plain text
        if (read("servers") { it.has("password") }.any { it }) saveServers(servers())
    }

    private fun <T> read(key: String, map: (JSONObject) -> T): List<T> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return (0 until array.length()).mapNotNull { runCatching { map(array.getJSONObject(it)) }.getOrNull() }
    }

    private fun <T> write(key: String, items: List<T>, map: (T) -> JSONObject) {
        prefs.edit().putString(key, JSONArray(items.map(map)).toString()).apply()
    }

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

    private fun password(server: JSONObject): String? = when {
        server.has("password") -> server.getString("password")
        server.has("secret") -> Secrets.open(server.getString("secret"))
        else -> ""
    }

    fun saveServers(list: List<Server>) {
        // a password that can no longer be read keeps its sealed form until it is entered again
        val sealed = read("servers") { it.getString("id") to it.optString("secret") }.toMap()
        write("servers", list) {
            val secret = when {
                it.password == null -> sealed[it.id]?.takeIf { s -> s.isNotEmpty() }
                it.password.isEmpty() -> null
                else -> Secrets.seal(it.password)
            }
            JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("share", it.share)
                .put("domain", it.domain).put("user", it.user).put("secret", secret)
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
}
