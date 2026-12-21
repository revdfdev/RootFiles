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

enum class ServerProtocol(val scheme: String, val label: String, val defaultPort: Int) {
    SMB("smb", "SMB", 445),
    SFTP("sftp", "SFTP", 22),
    FTP("ftp", "FTP", 21),
    FTPS("ftps", "FTPS", 21),
    FTPS_IMPLICIT("ftps", "FTPS (implicit)", 990),
    WEBDAV("dav", "WebDAV", 80),
    WEBDAVS("davs", "WebDAV (HTTPS)", 443);

    val isFtp get() = this == FTP || this == FTPS || this == FTPS_IMPLICIT
    val isWebDav get() = this == WEBDAV || this == WEBDAVS

    companion object {
        fun of(name: String?): ServerProtocol = entries.firstOrNull { it.name == name } ?: SMB
    }
}

enum class SftpAuth(val label: String) {
    PASSWORD("Password"),
    KEY("Private key"),
    KEY_AND_PASSWORD("Key + Password"),
    KEYBOARD_INTERACTIVE("2FA / Prompt");

    companion object {
        fun of(name: String?): SftpAuth = entries.firstOrNull { it.name == name } ?: PASSWORD
    }
}

data class Server(
    val id: String,
    val name: String,
    val host: String,
    val share: String,
    val domain: String,
    val user: String,
    /** Null when the saved password can no longer be read and has to be entered again. */
    val password: String?,
    val protocol: ServerProtocol = ServerProtocol.SMB,
    val port: Int = protocol.defaultPort,
    val auth: SftpAuth = SftpAuth.PASSWORD,
    /** Private key content (OpenSSH/PEM), sealed in Keystore on disk. Null when unreadable. */
    val privateKey: String? = "",
    /** Passphrase for [privateKey], sealed in Keystore on disk. Null when unreadable. */
    val keyPassphrase: String? = "",
    /** Accepted SSH host key fingerprint (`SHA-256:...`) for TOFU verification. */
    val hostFingerprint: String = "",
    /** Optional Bearer token for WebDAV, sealed in Keystore on disk. Null when unreadable. */
    val token: String? = "",
) {
    val path: String
        get() {
            val cleanPath = share.trim('/').let { if (it.isEmpty()) "" else "/$it" }
            return when {
                protocol == ServerProtocol.SMB -> "smb://$id/$share"
                protocol == ServerProtocol.SFTP -> "sftp://$id$cleanPath"
                protocol.isFtp -> "ftp://$id$cleanPath"
                else -> "dav://$id$cleanPath"
            }
        }

    val subtitle: String
        get() {
            val userPart = if (user.isNotEmpty()) "$user@" else ""
            val portPart = if (port != protocol.defaultPort) ":$port" else ""
            val pathPart = share.trim('/').let { if (it.isEmpty()) "" else "/$it" }
            return when (protocol) {
                ServerProtocol.SMB -> "SMB · //$host/$share"
                else -> "${protocol.label} · $userPart$host$portPart$pathPart"
            }
        }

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

enum class TabKind { ROOT, STORAGE, SD, USB, SMB, NET, SAF, FOLDER, SEARCH }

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

    fun servers(): List<Server> = savedServers() + ephemeralServers.values

    private val ephemeralServers = java.util.concurrent.ConcurrentHashMap<String, Server>()

    /** Temporarily exposes [server] to network filesystems for "Test connection" without persisting it. */
    fun <T> withTestServer(server: Server, block: () -> T): T {
        ephemeralServers[server.id] = server
        return try {
            block()
        } finally {
            ephemeralServers.remove(server.id)
        }
    }

    internal fun savedServers(): List<Server> = read("servers") {
        val protocol = ServerProtocol.of(it.optString("protocol").ifEmpty { null })
        val port = it.optInt("port", protocol.defaultPort).takeIf { p -> p in 1..65535 } ?: protocol.defaultPort
        Server(
            it.getString("id"), it.getString("name"), it.getString("host"), it.getString("share"),
            it.optString("domain"), it.optString("user"), password(it),
            protocol = protocol,
            port = port,
            auth = SftpAuth.of(it.optString("auth").ifEmpty { null }),
            privateKey = sealedField(it, KEY_SECRET_FIELD),
            keyPassphrase = sealedField(it, KEY_PASS_SECRET_FIELD),
            hostFingerprint = it.optString("hostFingerprint"),
            token = sealedField(it, TOKEN_SECRET_FIELD),
        )
    }

    private const val KEY_SECRET_FIELD = "keySecret256"
    private const val KEY_PASS_SECRET_FIELD = "keyPassSecret256"
    private const val TOKEN_SECRET_FIELD = "tokenSecret256"

    private fun sealedField(server: JSONObject, field: String): String? =
        if (server.has(field)) Secrets.open(server.getString(field)) else ""

    private fun form(server: JSONObject) = PasswordForm.of(server.keys().asSequence().toSet())

    private fun password(server: JSONObject): String? = when (val form = form(server)) {
        PasswordForm.CURRENT -> Secrets.open(server.getString(form.field))
        PasswordForm.OLD -> Secrets.openOld(server.getString(form.field))
        PasswordForm.PLAIN -> server.getString(form.field)
        null -> ""
    }

    fun saveServers(list: List<Server>) = serversEdit(list).apply()

    private fun serversEdit(list: List<Server>): SharedPreferences.Editor {
        val raw = read("servers") { o -> o.getString("id") to o }.toMap()
        return edit("servers", list) {
            val prev = raw[it.id]
            val storedPass = prev?.let { o -> form(o)?.let { f -> StoredPassword(f, o.getString(f.field), password(o)) } }
            val secret = keptPassword(it.password, storedPass, Secrets::seal)
            JSONObject().put("id", it.id).put("name", it.name).put("host", it.host).put("share", it.share)
                .put("domain", it.domain).put("user", it.user)
                .put("protocol", it.protocol.name)
                .put("port", it.port)
                .put("auth", it.auth.name)
                .put("hostFingerprint", it.hostFingerprint)
                .apply {
                    secret?.let { (field, text) -> put(field, text) }
                    keptSealed(it.privateKey, prev, KEY_SECRET_FIELD)?.let { text -> put(KEY_SECRET_FIELD, text) }
                    keptSealed(it.keyPassphrase, prev, KEY_PASS_SECRET_FIELD)?.let { text -> put(KEY_PASS_SECRET_FIELD, text) }
                    keptSealed(it.token, prev, TOKEN_SECRET_FIELD)?.let { text -> put(TOKEN_SECRET_FIELD, text) }
                }
        }
    }

    private fun keptSealed(value: String?, prev: JSONObject?, field: String): String? {
        val existingCipher = prev?.takeIf { it.has(field) }?.getString(field)
        val existingPlain = existingCipher?.let { Secrets.open(it) }
        val stored = existingCipher?.let { StoredPassword(PasswordForm.CURRENT, it, existingPlain) }
        return keptPassword(value, stored, Secrets::seal)?.second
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
