package com.rootfiles.app.fs

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import com.hierynomus.smbj.share.DiskShare
import com.rootfiles.app.data.Store
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Windows and Samba shares (SMB 2 and 3). */
object SmbFs : FileSystem {
    internal val config: SmbConfig = SmbConfig.builder()
        .withTimeout(30, TimeUnit.SECONDS).withSoTimeout(35, TimeUnit.SECONDS)
        // lets SMB 3 servers that ask for encryption get it; without it smbj negotiates no cipher at all
        .withEncryptData(true)
        .build()
    /** For logins with a user name: unsigned replies are refused, so nobody on the network can alter them. */
    internal val signedConfig: SmbConfig = SmbConfig.builder(config).withSigningRequired(true).build()
    private val client by lazy { SMBClient(config) }
    private val signedClient by lazy { SMBClient(signedConfig) }
    private val shares = ConcurrentHashMap<String, DiskShare>()

    private class Location(val share: DiskShare, val inner: String)

    @Synchronized
    private fun open(path: String): Location {
        val parts = path.removePrefix(Paths.SMB).trim('/').split('/', limit = 3)
        if (parts.size < 2) throw IOException("The network path needs a share name")
        val (id, shareName) = parts
        val inner = parts.getOrElse(2) { "" }.replace('/', '\\')
        val key = "$id/$shareName"
        shares[key]?.let {
            if (it.isConnected) return Location(it, inner)
            closeQuietly { it.close() }
            shares.remove(key)
        }
        val server = Store.servers().firstOrNull { it.id == id } ?: throw IOException("That server is no longer saved")
        val guest = server.user.isEmpty()
        val auth = if (guest) {
            AuthenticationContext.guest()
        } else {
            val password = server.password ?: throw IOException("Enter the password for ${server.name} again (Edit the server)")
            AuthenticationContext(server.user, password.toCharArray(), server.domain)
        }
        val share = guard {
            login(server.name, guest) { signed ->
                (if (signed) signedClient else client).connect(server.host).authenticate(auth).connectShare(shareName)
            }
        }
        if (share !is DiskShare) throw IOException("This share type is not supported")
        shares[key] = share
        return Location(share, inner)
    }

    /**
     * Runs [connect], signed unless it is a [guest] login. A server that lets a user in as a guest
     * is refused, not retried unsigned: the guest flag isn't signed, so someone on the network could fake it.
     */
    internal fun <T> login(name: String, guest: Boolean, connect: (signed: Boolean) -> T): T = try {
        connect(!guest)
    } catch (_: SMB2GuestSigningRequiredException) {
        throw IOException("$name let you in as a guest. Leave the user name blank to connect as a guest (Edit the server).")
    }

    fun forget() = closeShares(shares) { it.close() }

    fun forget(serverId: String) {
        val prefix = "$serverId/"
        val keys = shares.keys.filter { it.startsWith(prefix) }
        keys.forEach { key ->
            shares.remove(key)?.let { closeQuietly { it.close() } }
        }
    }

    fun isConnected(serverId: String): Boolean {
        val prefix = "$serverId/"
        return shares.any { (key, share) -> key.startsWith(prefix) && share.isConnected }
    }

    internal fun <T> closeShares(entries: MutableMap<String, T>, close: (T) -> Unit) {
        entries.values.forEach { closeQuietly { close(it) } }
        entries.clear()
    }

    private inline fun closeQuietly(close: () -> Unit) {
        try {
            close()
        } catch (_: IOException) {
            // already disconnected
        }
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        // the library reports network and permission problems this way
        throw IOException(e.message ?: "Network error", e)
    }

    override fun list(dir: String): List<FileEntry> {
        val at = open(dir)
        return guard {
            at.share.list(at.inner).filter { Paths.isSafeEntryName(it.fileName) }.map {
                val isDir = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                FileEntry(
                    it.fileName, Paths.child(dir, it.fileName), isDir,
                    if (isDir) -1 else it.endOfFile, it.lastWriteTime.toEpochMillis(),
                )
            }
        }
    }

    override fun stat(path: String): FileEntry? {
        val at = open(path)
        if (at.inner.isEmpty()) return FileEntry(Paths.name(path), path, true)
        return guard {
            if (!at.share.fileExists(at.inner) && !at.share.folderExists(at.inner)) return@guard null
            val info = at.share.getFileInformation(at.inner)
            val isDir = info.standardInformation.isDirectory
            FileEntry(
                Paths.name(path), path, isDir, if (isDir) -1 else info.standardInformation.endOfFile,
                info.basicInformation.lastWriteTime.toEpochMillis(),
            )
        }
    }

    private fun openFile(at: Location, access: AccessMask, disposition: SMB2CreateDisposition) = at.share.openFile(
        at.inner, EnumSet.of(access), null, SMB2ShareAccess.ALL, disposition, null,
    )

    override fun read(path: String): InputStream {
        val at = open(path)
        return guard {
            val file = openFile(at, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN)
            object : FilterInputStream(file.inputStream) {
                override fun close() {
                    super.close()
                    file.close()
                }
            }
        }
    }

    override fun write(path: String): OutputStream {
        val at = open(path)
        return guard {
            val file = openFile(at, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_OVERWRITE_IF)
            object : FilterOutputStream(file.outputStream) {
                private var closed = false
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() {
                    if (closed) return
                    closed = true
                    super.close()
                    file.close()
                }
            }
        }
    }

    override fun mkdir(path: String) {
        val at = open(path)
        guard { if (!at.share.folderExists(at.inner)) at.share.mkdir(at.inner) }
    }

    override fun delete(path: String) {
        val at = open(path)
        if (at.inner.isEmpty()) throw IOException("Refusing to delete a whole share")
        guard { if (at.share.folderExists(at.inner)) at.share.rmdir(at.inner, true) else at.share.rm(at.inner) }
    }

    override fun rename(from: String, to: String) {
        val source = open(from)
        val target = open(to)
        if (source.share !== target.share) throw IOException("Can't rename across shares")
        guard {
            val entry = source.share.open(
                source.inner, EnumSet.of(AccessMask.GENERIC_ALL), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null,
            )
            entry.use { it.rename(target.inner, false) }
        }
    }

    override fun setModified(path: String, millis: Long) {
        if (millis <= 0) return
        val at = open(path)
        try {
            val same = FileTime(0)
            at.share.setFileInformation(
                at.inner, FileBasicInformation(same, same, FileTime.ofEpochMillis(millis), same, 0),
            )
        } catch (_: RuntimeException) {
            // some servers don't allow setting times
        }
    }
}
