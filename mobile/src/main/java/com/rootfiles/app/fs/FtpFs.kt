package com.rootfiles.app.fs

import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.Store
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** FTP and FTPS (explicit/implicit TLS) file system backed by Apache Commons Net. */
object FtpFs : FileSystem {
    private const val TIMEOUT_MS = 25_000

    private class Location(val client: FTPClient, val remotePath: String, val lock: Any)

    private val sessions = ConcurrentHashMap<String, FTPClient>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val generations = ConcurrentHashMap<String, AtomicInteger>()

    private fun lockFor(serverId: String): Any = locks.computeIfAbsent(serverId) { Any() }
    private fun genFor(serverId: String): AtomicInteger = generations.computeIfAbsent(serverId) { AtomicInteger(0) }

    // Commons Net's default FTPS trust manager only checks certificate validity dates,
    // not the CA trust chain. Use the platform default X509TrustManager so untrusted
    // and self-signed certificates are rejected.
    private val systemTrustManager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun open(path: String): Location {
        val rest = path.removePrefix(Paths.FTP).trimStart('/')
        val id = rest.substringBefore('/')
        if (id.isEmpty()) throw IOException("The FTP path is missing a server id")
        val rawInner = if ('/' in rest) rest.substringAfter('/').trim('/') else ""
        val remotePath = if (rawInner.isEmpty()) "/" else "/$rawInner"
        val lock = lockFor(id)
        val gen = genFor(id)

        synchronized(lock) {
            val startGen = gen.get()
            sessions[id]?.let {
                if (it.isConnected) {
                    try {
                        if (it.sendNoOp()) return Location(it, remotePath, lock)
                    } catch (_: IOException) {
                        // reconnect below
                    }
                }
                closeQuietly(it)
                sessions.remove(id)
            }

            val server = Store.servers().firstOrNull { it.id == id }
                ?: throw IOException("That server is no longer saved")

            val client = when (server.protocol) {
                ServerProtocol.FTPS -> FTPSClient("TLS", false).apply {
                    trustManager = systemTrustManager
                    setEndpointCheckingEnabled(true)
                }
                ServerProtocol.FTPS_IMPLICIT -> FTPSClient("TLS", true).apply {
                    trustManager = systemTrustManager
                    setEndpointCheckingEnabled(true)
                }
                else -> FTPClient()
            }
            client.connectTimeout = TIMEOUT_MS
            client.defaultTimeout = TIMEOUT_MS
            client.setDataTimeout(Duration.ofMillis(TIMEOUT_MS.toLong()))
            client.controlEncoding = "UTF-8"

            try {
                client.connect(server.host, server.port)
                if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                    throw IOException("Server refused connection: ${client.replyString.trim()}")
                }
                val user = server.user.ifEmpty { "anonymous" }
                val pass = if (server.user.isEmpty()) {
                    "rootfiles@local"
                } else {
                    server.password ?: throw IOException("Enter the password for ${server.name} again (Edit the server)")
                }
                if (!client.login(user, pass)) {
                    throw IOException("Sign-in failed: ${client.replyString.trim()}")
                }
                if (client is FTPSClient) {
                    client.execPBSZ(0)
                    if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                        throw IOException("Server rejected FTPS PBSZ command (${client.replyCode})")
                    }
                    client.execPROT("P")
                    if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                        throw IOException("Server refused encrypted data channel (PROT P failed: ${client.replyCode})")
                    }
                }
                client.setFileType(FTP.BINARY_FILE_TYPE)
                client.enterLocalPassiveMode()
                if (gen.get() != startGen) {
                    closeQuietly(client)
                    throw IOException("Connection was cancelled")
                }
                sessions[id] = client
                return Location(client, remotePath, lock)
            } catch (e: IOException) {
                closeQuietly(client)
                throw e
            } catch (e: RuntimeException) {
                closeQuietly(client)
                throw IOException(e.message ?: "FTP error", e)
            }
        }
    }

    fun forget() {
        val all = sessions.keys.toList()
        all.forEach { forget(it) }
    }

    fun forget(serverId: String) {
        genFor(serverId).incrementAndGet()
        sessions.remove(serverId)?.let { closeQuietly(it) }
    }

    fun isConnected(serverId: String): Boolean = sessions[serverId]?.isConnected == true

    private fun closeQuietly(client: FTPClient) {
        try {
            if (client.isConnected) {
                client.logout()
                client.disconnect()
            }
        } catch (_: IOException) {
            // already closed
        }
    }

    override fun list(dir: String): List<FileEntry> {
        val at = open(dir)
        val files = synchronized(at.lock) {
            at.client.listFiles(at.remotePath)
        } ?: throw IOException("Could not list ${at.remotePath}")
        return files.filter { Paths.isSafeEntryName(it.name) }.map { it.toEntry(Paths.child(dir.trimEnd('/'), it.name)) }
    }

    override fun stat(path: String): FileEntry? {
        val at = open(path)
        if (at.remotePath == "/") return FileEntry(Paths.name(path), path, true)
        val file = synchronized(at.lock) { at.client.mlistFile(at.remotePath) }
        if (file != null) return file.toEntry(path)
        val parent = Paths.parent(path) ?: return null
        return list(parent).firstOrNull { it.path == path }
    }

    override fun read(path: String): InputStream {
        val at = open(path)
        val stream = synchronized(at.lock) {
            at.client.retrieveFileStream(at.remotePath)
                ?: throw IOException("Could not read ${Paths.name(path)}: ${at.client.replyString.trim()}")
        }
        return object : FilterInputStream(stream) {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                try {
                    super.close()
                } finally {
                    synchronized(at.lock) { at.client.completePendingCommand() }
                }
            }
        }
    }

    override fun write(path: String): OutputStream {
        val at = open(path)
        val stream = synchronized(at.lock) {
            at.client.storeFileStream(at.remotePath)
                ?: throw IOException("Could not write ${Paths.name(path)}: ${at.client.replyString.trim()}")
        }
        return object : FilterOutputStream(stream) {
            private var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                if (closed) return
                closed = true
                super.close()
                val ok = synchronized(at.lock) { at.client.completePendingCommand() }
                if (!ok) {
                    throw IOException("Upload failed: ${at.client.replyString.trim()}")
                }
            }
        }
    }

    override fun mkdir(path: String) {
        val at = open(path)
        synchronized(at.lock) {
            if (!at.client.makeDirectory(at.remotePath)) {
                throw IOException("Could not create ${Paths.name(path)}: ${at.client.replyString.trim()}")
            }
        }
    }

    override fun delete(path: String) {
        val at = open(path)
        if (at.remotePath == "/") throw IOException("Refusing to delete the server root")
        synchronized(at.lock) {
            deleteRecursive(at.client, at.remotePath)
        }
    }

    private fun deleteRecursive(client: FTPClient, remotePath: String) {
        val baseName = Paths.name(remotePath)
        val parentPath = Paths.parent(remotePath) ?: "/"
        val meta = client.mlistFile(remotePath)
            ?: client.listFiles(parentPath)?.firstOrNull { it.name.substringAfterLast('/') == baseName }
        if (meta != null && meta.isSymbolicLink) {
            if (!client.deleteFile(remotePath)) throw IOException("Could not delete link $baseName: ${client.replyString.trim()}")
            return
        }
        if (meta != null && meta.isDirectory) {
            val children = client.listFiles(remotePath) ?: throw IOException("Could not list $remotePath")
            for (child in children) {
                val childName = child.name.substringAfterLast('/')
                if (!Paths.isSafeEntryName(childName)) continue
                val childPath = Paths.child(remotePath, childName)
                if (child.isSymbolicLink) {
                    if (!client.deleteFile(childPath)) throw IOException("Could not delete link $childName")
                } else if (child.isDirectory) {
                    deleteRecursive(client, childPath)
                } else if (!client.deleteFile(childPath)) {
                    throw IOException("Could not delete $childName")
                }
            }
            if (!client.removeDirectory(remotePath)) throw IOException("Could not remove $remotePath")
        } else if (!client.deleteFile(remotePath)) {
            throw IOException("Could not delete $remotePath: ${client.replyString.trim()}")
        }
    }

    override fun rename(from: String, to: String) {
        val source = open(from)
        val target = open(to)
        if (source.client !== target.client) throw IOException("Can't rename across servers")
        synchronized(source.lock) {
            if (!source.client.rename(source.remotePath, target.remotePath)) {
                throw IOException("Could not rename ${Paths.name(from)}: ${source.client.replyString.trim()}")
            }
        }
    }

    private fun FTPFile.toEntry(fullPath: String) = FileEntry(
        name = name,
        path = fullPath,
        isDir = isDirectory,
        size = if (isDirectory) -1 else size,
        modified = timestamp?.timeInMillis ?: 0L,
        linkTarget = if (isSymbolicLink) link.orEmpty() else null,
    )
}
