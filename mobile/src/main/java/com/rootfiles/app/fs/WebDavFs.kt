package com.rootfiles.app.fs

import android.util.Base64
import android.util.Xml
import com.rootfiles.app.data.Server
import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.Store
import org.xmlpull.v1.XmlPullParser
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/** WebDAV (http/https) file system built on Android's HttpURLConnection with no extra libraries. */
object WebDavFs : FileSystem {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 35_000
    internal const val MAX_PROPFIND_BYTES = 16 * 1024 * 1024
    internal const val MAX_PROPFIND_ENTRIES = 50_000

    private val active = ConcurrentHashMap.newKeySet<String>()

    private class Target(val server: Server, val remotePath: String, val url: URL)

    internal fun formatHost(host: String): String {
        val trimmed = host.trim()
        return if (':' in trimmed && !trimmed.startsWith('[')) "[$trimmed]" else trimmed
    }

    internal fun isSafeToken(token: String): Boolean =
        token.none { it == '\r' || it == '\n' || it == '\u0000' }

    private fun resolve(path: String): Target {
        val rest = path.removePrefix(Paths.WEBDAV).trimStart('/')
        val id = rest.substringBefore('/')
        if (id.isEmpty()) throw IOException("The WebDAV path is missing a server id")
        val rawInner = if ('/' in rest) rest.substringAfter('/').trim('/') else ""
        val server = Store.servers().firstOrNull { it.id == id }
            ?: throw IOException("That server is no longer saved")
        if (!NetworkUri.isValidHost(server.host)) {
            throw IOException("Invalid host name for ${server.name} (Edit the server)")
        }
        val scheme = if (server.protocol == ServerProtocol.WEBDAVS) "https" else "http"
        val portPart = if (server.port != server.protocol.defaultPort) ":${server.port}" else ""
        val encoded = rawInner.split('/').filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val remotePath = if (encoded.isEmpty()) "/" else "/$encoded"
        val url = URL("$scheme://${formatHost(server.host)}$portPart$remotePath")
        return Target(server, remotePath, url)
    }

    private fun connect(target: Target, method: String, depth: String? = null): HttpURLConnection {
        val conn = (target.url.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            // Never auto-follow redirects so Authorization headers cannot leak to another host or downgrade to HTTP
            instanceFollowRedirects = false
            requestMethod = method
            if (depth != null) setRequestProperty("Depth", depth)
            applyAuth(this, target.server)
        }
        synchronized(active) { active.add(target.server.id) }
        return conn
    }

    private fun applyAuth(conn: HttpURLConnection, server: Server) {
        val token = server.token
        if (!token.isNullOrEmpty()) {
            if (!isSafeToken(token)) throw IOException("Invalid bearer token for ${server.name} (Edit the server)")
            conn.setRequestProperty("Authorization", "Bearer $token")
            return
        }
        if (server.user.isNotEmpty()) {
            val password = server.password ?: throw IOException("Enter the password for ${server.name} again (Edit the server)")
            val creds = Base64.encodeToString("${server.user}:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            conn.setRequestProperty("Authorization", "Basic $creds")
        }
    }

    private fun checkStatus(conn: HttpURLConnection, allowed: IntRange = 200..299) {
        val code = conn.responseCode
        if (code in 300..399) {
            throw IOException("Server redirected ($code). Update the server path directly.")
        }
        if (code !in allowed) {
            val msg = conn.responseMessage?.trim().orEmpty()
            throw IOException("WebDAV error $code${if (msg.isNotEmpty()) ": $msg" else ""}")
        }
    }

    fun forget() {
        active.clear()
    }

    fun forget(serverId: String) {
        active.remove(serverId)
    }

    fun isConnected(serverId: String): Boolean = serverId in active

    override fun list(dir: String): List<FileEntry> {
        val target = resolve(dir)
        val conn = connect(target, "PROPFIND", depth = "1")
        try {
            conn.doOutput = false
            checkStatus(conn)
            val baseHref = target.remotePath.trimEnd('/')
            return conn.inputStream.use { parsePropFind(it, baseHref, dir.trimEnd('/'), includeSelf = false) }
        } finally {
            conn.disconnect()
        }
    }

    override fun stat(path: String): FileEntry? {
        val target = resolve(path)
        if (target.remotePath == "/") return FileEntry(Paths.name(path), path, true)
        val conn = connect(target, "PROPFIND", depth = "0")
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            checkStatus(conn)
            return conn.inputStream.use {
                parsePropFind(it, target.remotePath.trimEnd('/'), Paths.parent(path).orEmpty(), includeSelf = true)
                    .firstOrNull()
                    ?.copy(name = Paths.name(path), path = path)
            }
        } finally {
            conn.disconnect()
        }
    }

    override fun read(path: String): InputStream {
        val target = resolve(path)
        val conn = connect(target, "GET")
        try {
            checkStatus(conn)
            return object : FilterInputStream(conn.inputStream) {
                private var closed = false
                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        super.close()
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        } catch (e: IOException) {
            conn.disconnect()
            throw e
        }
    }

    override fun write(path: String): OutputStream {
        val target = resolve(path)
        val conn = connect(target, "PUT").apply {
            doOutput = true
            setChunkedStreamingMode(0)
        }
        try {
            return object : FilterOutputStream(conn.outputStream) {
                private var closed = false
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        super.close()
                        checkStatus(conn)
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        } catch (e: IOException) {
            conn.disconnect()
            throw e
        }
    }

    override fun mkdir(path: String) {
        val target = resolve(path)
        val conn = connect(target, "MKCOL")
        try {
            checkStatus(conn)
        } finally {
            conn.disconnect()
        }
    }

    override fun delete(path: String) {
        val target = resolve(path)
        if (target.remotePath == "/") throw IOException("Refusing to delete the server root")
        val conn = connect(target, "DELETE")
        try {
            checkStatus(conn)
        } finally {
            conn.disconnect()
        }
    }

    override fun rename(from: String, to: String) {
        val source = resolve(from)
        val target = resolve(to)
        if (source.server.id != target.server.id) throw IOException("Can't rename across servers")
        val conn = connect(source, "MOVE").apply {
            setRequestProperty("Destination", target.url.toString())
            setRequestProperty("Overwrite", "F")
        }
        try {
            checkStatus(conn)
        } finally {
            conn.disconnect()
        }
    }

    internal fun boundedStream(input: InputStream, limit: Int): InputStream = object : FilterInputStream(input) {
        private var remaining = limit
        override fun read(): Int {
            if (remaining <= 0) throw IOException("WebDAV response exceeded size limit")
            val b = super.read()
            if (b >= 0) remaining--
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0) throw IOException("WebDAV response exceeded size limit")
            val n = super.read(b, off, minOf(len, remaining))
            if (n > 0) remaining -= n
            return n
        }
    }

    private fun parsePropFind(input: InputStream, baseHref: String, baseDir: String, includeSelf: Boolean): List<FileEntry> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            setInput(boundedStream(input, MAX_PROPFIND_BYTES), null)
        }
        val entries = mutableListOf<FileEntry>()
        var inResponse = false
        var href = ""
        var isDir = false
        var size = -1L
        var modified = 0L
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name?.lowercase().orEmpty()
                    currentTag = name
                    if (name == "response") {
                        inResponse = true
                        href = ""
                        isDir = false
                        size = -1L
                        modified = 0L
                    } else if (inResponse && name == "collection") {
                        isDir = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inResponse) {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            when (currentTag) {
                                "href" -> href += text
                                "getcontentlength" -> size = text.toLongOrNull() ?: -1L
                                "getlastmodified" -> modified = parseHttpDate(text)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name?.lowercase() == "response" && inResponse) {
                        inResponse = false
                        val normalized = try {
                            URI(href).rawPath.trimEnd('/')
                        } catch (_: URISyntaxException) {
                            href.trimEnd('/')
                        } catch (_: IllegalArgumentException) {
                            href.trimEnd('/')
                        }
                        if (includeSelf || normalized != baseHref) {
                            val rawName = normalized.substringAfterLast('/')
                            val decodedName = try {
                                URLDecoder.decode(rawName, "UTF-8")
                            } catch (_: IllegalArgumentException) {
                                rawName
                            }
                            if (includeSelf || Paths.isSafeEntryName(decodedName)) {
                                if (entries.size >= MAX_PROPFIND_ENTRIES) {
                                    throw IOException("WebDAV folder listing exceeded entry limit")
                                }
                                entries.add(
                                    FileEntry(
                                        name = decodedName,
                                        path = Paths.child(baseDir, decodedName),
                                        isDir = isDir,
                                        size = if (isDir) -1 else size,
                                        modified = modified,
                                    ),
                                )
                            }
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return entries
    }

    private fun parseHttpDate(text: String): Long = try {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }.parse(text)?.time ?: 0L
    } catch (_: Exception) {
        0L
    }
}
