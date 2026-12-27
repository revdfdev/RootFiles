package com.rootfiles.app.fs

import android.util.Base64
import android.util.Xml
import com.rootfiles.app.data.Server
import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.Store
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** WebDAV (http/https) file system built on Android's stdlib sockets & HttpURLConnection with no extra libraries. */
object WebDavFs : FileSystem {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 35_000
    internal const val MAX_PROPFIND_BYTES = 16 * 1024 * 1024
    internal const val MAX_PROPFIND_ENTRIES = 50_000
    private const val MAX_HEADERS = 128
    private const val MAX_HEADER_LINE_BYTES = 8192

    private val active = ConcurrentHashMap.newKeySet<String>()

    private class Target(val server: Server, val remotePath: String, val url: URL, val https: Boolean)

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
        val https = server.protocol == ServerProtocol.WEBDAVS
        val scheme = if (https) "https" else "http"
        val portPart = if (server.port != server.protocol.defaultPort) ":${server.port}" else ""
        val encoded = rawInner.split('/').filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val remotePath = if (encoded.isEmpty()) "/" else "/$encoded"
        val url = URL("$scheme://${formatHost(server.host)}$portPart$remotePath")
        return Target(server, remotePath, url, https)
    }

    private fun authHeader(server: Server): String? {
        val token = server.token
        if (!token.isNullOrEmpty()) {
            if (!isSafeToken(token)) throw IOException("Invalid bearer token for ${server.name} (Edit the server)")
            return "Bearer $token"
        }
        if (server.user.isNotEmpty()) {
            val password = server.password ?: throw IOException("Enter the password for ${server.name} again (Edit the server)")
            val creds = Base64.encodeToString("${server.user}:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            return "Basic $creds"
        }
        return null
    }

    private fun connect(target: Target, method: String): HttpURLConnection {
        val conn = (target.url.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            // Never auto-follow redirects so Authorization headers cannot leak to another host or downgrade to HTTP
            instanceFollowRedirects = false
            requestMethod = method
            if (this is HttpsURLConnection) {
                sslSocketFactory = TlsTrust.sslSocketFactory(target.server)
                hostnameVerifier = TlsTrust.hostnameVerifier(target.server)
            }
            authHeader(target.server)?.let { setRequestProperty("Authorization", it) }
        }
        active.add(target.server.id)
        return conn
    }

    /**
     * Android's HttpURLConnection rejects WebDAV verbs (PROPFIND, MKCOL, MOVE), so send those
     * directly over HTTP/1.1 sockets with strict TLS hostname verification for HTTPS.
     */
    private fun <T> rawRequest(
        target: Target,
        method: String,
        headers: Map<String, String> = emptyMap(),
        handle: (statusCode: Int, statusMessage: String, body: InputStream) -> T,
    ): T {
        val raw = Socket()
        var sslSocket: SSLSocket? = null
        val socket: Socket = try {
            raw.connect(InetSocketAddress(target.server.host, target.server.port), CONNECT_TIMEOUT_MS)
            raw.soTimeout = READ_TIMEOUT_MS
            if (target.https) {
                val ssl = TlsTrust.sslSocketFactory(target.server)
                    .createSocket(raw, target.server.host, target.server.port, true) as SSLSocket
                sslSocket = ssl
                ssl.startHandshake()
                if (!TlsTrust.hostnameVerifier(target.server).verify(target.server.host, ssl.session)) {
                    throw SSLPeerUnverifiedException("Hostname ${target.server.host} not verified")
                }
                ssl
            } else {
                raw
            }
        } catch (e: IOException) {
            runCatching { sslSocket?.close() }
            runCatching { raw.close() }
            throw TlsTrust.unwrap(e)
        } catch (e: RuntimeException) {
            runCatching { sslSocket?.close() }
            runCatching { raw.close() }
            throw e
        }
        socket.use { s ->
            val portPart = if (target.server.port != target.server.protocol.defaultPort) ":${target.server.port}" else ""
            val req = StringBuilder()
                .append("$method ${target.remotePath} HTTP/1.1\r\n")
                .append("Host: ${formatHost(target.server.host)}$portPart\r\n")
                .append("Connection: close\r\n")
            authHeader(target.server)?.let { req.append("Authorization: $it\r\n") }
            headers.forEach { (k, v) -> req.append("$k: $v\r\n") }
            req.append("\r\n")
            val out = s.getOutputStream()
            out.write(req.toString().toByteArray(Charsets.UTF_8))
            out.flush()

            val input = BufferedInputStream(s.getInputStream())
            val statusLine = readLineAscii(input) ?: throw IOException("Empty response from server")
            val parts = statusLine.split(' ', limit = 3)
            val code = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("Malformed HTTP status: $statusLine")
            val message = parts.getOrNull(2).orEmpty()

            var chunked = false
            var contentLength = -1L
            var headerCount = 0
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                if (++headerCount > MAX_HEADERS) throw IOException("Too many HTTP response headers")
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                if (name == "transfer-encoding" && value.contains("chunked", ignoreCase = true)) {
                    chunked = true
                } else if (name == "content-length") {
                    contentLength = value.toLongOrNull() ?: -1L
                }
            }

            active.add(target.server.id)
            val body: InputStream = when {
                chunked -> readChunked(input, MAX_PROPFIND_BYTES).inputStream()
                contentLength in 0..MAX_PROPFIND_BYTES.toLong() -> exactLengthStream(input, contentLength.toInt())
                contentLength > MAX_PROPFIND_BYTES.toLong() -> throw IOException("WebDAV response exceeded size limit")
                else -> boundedStream(input, MAX_PROPFIND_BYTES)
            }
            return handle(code, message, body)
        }
    }

    internal fun readLineAscii(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("US-ASCII").trimEnd('\r')
            if (b == '\n'.code) return buf.toString("US-ASCII").trimEnd('\r')
            if (buf.size() >= MAX_HEADER_LINE_BYTES) throw IOException("HTTP header line too long")
            buf.write(b)
        }
    }

    internal fun readChunked(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val sizeLine = readLineAscii(input)?.substringBefore(';')?.trim() ?: break
            val size = sizeLine.toIntOrNull(16) ?: throw IOException("Invalid chunk size")
            if (size == 0) break
            if (size < 0 || size > limit - out.size()) throw IOException("WebDAV response exceeded size limit")
            var remaining = size
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(remaining, buf.size))
                if (n < 0) throw IOException("Unexpected EOF in chunked response")
                out.write(buf, 0, n)
                remaining -= n
            }
            readLineAscii(input)
        }
        return out.toByteArray()
    }

    private fun checkCode(code: Int, message: String, allowed: IntRange = 200..299) {
        if (code in 300..399) {
            throw IOException("Server redirected ($code). Update the server path directly.")
        }
        if (code !in allowed) {
            throw IOException("WebDAV error $code${if (message.isNotEmpty()) ": $message" else ""}")
        }
    }

    private fun checkStatus(conn: HttpURLConnection, allowed: IntRange = 200..299) =
        checkCode(conn.responseCode, conn.responseMessage?.trim().orEmpty(), allowed)

    fun forget() {
        active.clear()
    }

    fun forget(serverId: String) {
        active.remove(serverId)
    }

    fun isConnected(serverId: String): Boolean = serverId in active

    override fun list(dir: String): List<FileEntry> {
        val target = resolve(dir)
        val baseHref = target.remotePath.trimEnd('/')
        return rawRequest(target, "PROPFIND", mapOf("Depth" to "1")) { code, msg, body ->
            checkCode(code, msg)
            parsePropFind(body, baseHref, dir.trimEnd('/'), includeSelf = false)
        }
    }

    override fun stat(path: String): FileEntry? {
        val target = resolve(path)
        if (target.remotePath == "/") return FileEntry(Paths.name(path), path, true)
        return rawRequest(target, "PROPFIND", mapOf("Depth" to "0")) { code, msg, body ->
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return@rawRequest null
            checkCode(code, msg)
            parsePropFind(body, target.remotePath.trimEnd('/'), Paths.parent(path).orEmpty(), includeSelf = true)
                .firstOrNull()
                ?.copy(name = Paths.name(path), path = path)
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
            throw TlsTrust.unwrap(e)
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
            throw TlsTrust.unwrap(e)
        }
    }

    override fun mkdir(path: String) {
        val target = resolve(path)
        rawRequest(target, "MKCOL") { code, msg, _ -> checkCode(code, msg) }
    }

    override fun delete(path: String) {
        val target = resolve(path)
        if (target.remotePath == "/") throw IOException("Refusing to delete the server root")
        val conn = connect(target, "DELETE")
        try {
            checkStatus(conn)
        } catch (e: IOException) {
            throw TlsTrust.unwrap(e)
        } finally {
            conn.disconnect()
        }
    }

    override fun rename(from: String, to: String) {
        val source = resolve(from)
        val target = resolve(to)
        if (source.server.id != target.server.id) throw IOException("Can't rename across servers")
        rawRequest(source, "MOVE", mapOf("Destination" to target.url.toString(), "Overwrite" to "F")) { code, msg, _ ->
            checkCode(code, msg)
        }
    }

    private fun exactLengthStream(input: InputStream, length: Int): InputStream = object : FilterInputStream(input) {
        private var remaining = length
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = super.read()
            if (b >= 0) remaining--
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0) return -1
            val n = super.read(b, off, minOf(len, remaining))
            if (n > 0) remaining -= n
            return n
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
