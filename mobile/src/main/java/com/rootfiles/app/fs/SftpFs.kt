package com.rootfiles.app.fs

import com.rootfiles.app.data.SftpAuth
import com.rootfiles.app.data.Store
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.AuthPublickey
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.Response
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/** Thrown when connecting to an SFTP host whose key has not been accepted yet. */
class HostKeyUnknown(
    val serverId: String,
    val host: String,
    val algorithm: String,
    val fingerprint: String,
) : IOException("Unknown SSH host key for $host ($algorithm): $fingerprint")

/** Thrown when an SFTP host presents a different key than the saved fingerprint. */
class HostKeyChanged(
    val host: String,
    val expected: String,
    val actual: String,
) : IOException("SSH host key for $host CHANGED.\nExpected: $expected\nReceived: $actual\nConnection refused.")

/** SFTP file system backed by SSHJ. */
object SftpFs : FileSystem {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 35_000

    /** Optional UI callback for keyboard-interactive (2FA / OTP) prompts. Returns null when cancelled. */
    @Volatile
    var promptHandler: ((serverName: String, instructions: String, prompts: List<Pair<String, Boolean>>) -> List<String>?)? = null

    private class Session(val ssh: SSHClient, val sftp: SFTPClient) {
        val alive: Boolean get() = ssh.isConnected && ssh.isAuthenticated
        fun close() {
            closeQuietly { sftp.close() }
            closeQuietly { ssh.disconnect() }
        }
    }

    private class Location(val sftp: SFTPClient, val remotePath: String)

    private val sessions = ConcurrentHashMap<String, Session>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val generations = ConcurrentHashMap<String, AtomicInteger>()

    init {
        // Android ships a stripped built-in "BC" provider lacking X25519, SHA-256 and
        // PBKDF-OpenSSL (needed to decrypt PEM private keys). Replace it at lowest priority
        // with the bundled BouncyCastleProvider so Conscrypt stays default for Android TLS.
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
        SecurityUtils.setRegisterBouncyCastle(false)
        SecurityUtils.setSecurityProvider(BouncyCastleProvider.PROVIDER_NAME)
    }

    private fun lockFor(serverId: String): Any = locks.computeIfAbsent(serverId) { Any() }
    private fun genFor(serverId: String): AtomicInteger = generations.computeIfAbsent(serverId) { AtomicInteger(0) }

    /** Host-key verification policy: TOFU when unset, strict match when saved. */
    internal fun verifyHostKey(expectedFingerprint: String, actualFingerprint: String): Boolean {
        val expected = expectedFingerprint.trim()
        return expected.isNotEmpty() && expected == actualFingerprint
    }

    private fun open(path: String): Location {
        val rest = path.removePrefix(Paths.SFTP).trimStart('/')
        val id = rest.substringBefore('/')
        if (id.isEmpty()) throw IOException("The SFTP path is missing a server id")
        val rawInner = if ('/' in rest) rest.substringAfter('/').trim('/') else ""
        val remotePath = if (rawInner.isEmpty()) "/" else "/$rawInner"
        val lock = lockFor(id)
        val gen = genFor(id)

        synchronized(lock) {
            val startGen = gen.get()
            sessions[id]?.let {
                if (it.alive) return Location(it.sftp, remotePath)
                it.close()
                sessions.remove(id)
            }

            val server = Store.servers().firstOrNull { it.id == id }
                ?: throw IOException("That server is no longer saved")
            if (server.user.isEmpty()) {
                throw IOException("A user name is required for ${server.name} (Edit the server)")
            }

            val config = DefaultConfig().apply {
                val hasX25519 = try {
                    java.security.KeyFactory.getInstance("X25519")
                    true
                } catch (_: java.security.GeneralSecurityException) {
                    false
                }
                keyExchangeFactories = keyExchangeFactories
                    .filter { hasX25519 || !it.name.contains("25519") }
                    .sortedBy {
                        when {
                            it.name.contains("25519") -> 0
                            it.name.contains("ecdh-sha2-nistp") -> 1
                            it.name.contains("group14-sha256") -> 2
                            it.name.contains("group-exchange") -> 4
                            else -> 3
                        }
                    }
            }
            val ssh = SSHClient(config)
            ssh.connectTimeout = CONNECT_TIMEOUT_MS
            ssh.timeout = READ_TIMEOUT_MS
            var unknownKey: HostKeyUnknown? = null
            var changedKey: HostKeyChanged? = null

            ssh.addHostKeyVerifier(object : HostKeyVerifier {
                override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                    val actual = SecurityUtils.getFingerprint(key)
                    val expected = server.hostFingerprint.trim()
                    if (expected.isEmpty()) {
                        unknownKey = HostKeyUnknown(server.id, server.host, key.algorithm, actual)
                        return false
                    }
                    if (verifyHostKey(expected, actual)) return true
                    changedKey = HostKeyChanged(server.host, expected, actual)
                    return false
                }

                override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
            })

            var sftp: SFTPClient? = null
            try {
                ssh.connect(server.host, server.port)
                authenticate(ssh, server.name, server.user, server.auth, server.password, server.privateKey, server.keyPassphrase)
                sftp = ssh.newSFTPClient()
                if (gen.get() != startGen) {
                    closeQuietly { sftp?.close() }
                    closeQuietly { ssh.disconnect() }
                    throw IOException("Connection was cancelled")
                }
                sessions[id] = Session(ssh, sftp)
                return Location(sftp, remotePath)
            } catch (e: IOException) {
                closeQuietly { sftp?.close() }
                closeQuietly { ssh.disconnect() }
                unknownKey?.let { throw it }
                changedKey?.let { throw it }
                throw e
            } catch (e: RuntimeException) {
                closeQuietly { sftp?.close() }
                closeQuietly { ssh.disconnect() }
                unknownKey?.let { throw it }
                changedKey?.let { throw it }
                throw IOException(e.message ?: "SFTP error", e)
            }
        }
    }

    private fun authenticate(
        ssh: SSHClient,
        serverName: String,
        user: String,
        auth: SftpAuth,
        password: String?,
        privateKey: String?,
        keyPassphrase: String?,
    ) {
        when (auth) {
            SftpAuth.PASSWORD -> {
                val pass = password ?: throw IOException("Enter the password for $serverName again (Edit the server)")
                val chars = pass.toCharArray()
                try {
                    ssh.authPassword(user, chars)
                } finally {
                    chars.fill('\u0000')
                }
            }
            SftpAuth.KEY -> {
                val keyText = privateKey?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Select a private key for $serverName (Edit the server)")
                val keyFinder = keyPassphrase?.takeIf { it.isNotEmpty() }?.let { oneShotPassword(it) }
                try {
                    val keyProvider = ssh.loadKeys(keyText, null, keyFinder)
                    ssh.authPublickey(user, keyProvider)
                } finally {
                    keyFinder?.wipe()
                }
            }
            SftpAuth.KEY_AND_PASSWORD -> {
                val keyText = privateKey?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Select a private key for $serverName (Edit the server)")
                val pass = password ?: throw IOException("Enter the password for $serverName again (Edit the server)")
                val keyFinder = keyPassphrase?.takeIf { it.isNotEmpty() }?.let { oneShotPassword(it) }
                val passFinder = oneShotPassword(pass)
                try {
                    val keyProvider = ssh.loadKeys(keyText, null, keyFinder)
                    ssh.auth(user, AuthPublickey(keyProvider), AuthPassword(passFinder))
                } finally {
                    keyFinder?.wipe()
                    passFinder.wipe()
                }
            }
            SftpAuth.KEYBOARD_INTERACTIVE -> {
                val handler = promptHandler
                    ?: throw IOException("This server requires a 2FA/interactive prompt")
                ssh.auth(user, AuthKeyboardInteractive(object : ChallengeResponseProvider {
                    private var instructions = ""
                    override fun getSubmethods(): List<String> = emptyList()
                    override fun init(resource: Resource<*>?, name: String?, instruction: String?) {
                        instructions = instruction.orEmpty()
                    }
                    override fun getResponse(prompt: String?, echo: Boolean): CharArray {
                        val answers = handler(serverName, instructions, listOf(prompt.orEmpty() to echo))
                            ?: throw IOException("Sign-in cancelled")
                        return answers.firstOrNull().orEmpty().toCharArray()
                    }
                    override fun shouldRetry(): Boolean = false
                }))
            }
        }
    }

    private class WipingPasswordFinder(secret: String) : PasswordFinder {
        private var chars: CharArray? = secret.toCharArray()
        private var used = false
        override fun reqPassword(resource: Resource<*>?): CharArray {
            used = true
            return chars?.copyOf() ?: CharArray(0)
        }
        override fun shouldRetry(resource: Resource<*>?): Boolean = !used
        fun wipe() {
            chars?.fill('\u0000')
            chars = null
        }
    }

    private fun oneShotPassword(secret: String) = WipingPasswordFinder(secret)

    fun forget() {
        sessions.keys.toList().forEach { forget(it) }
    }

    fun forget(serverId: String) {
        genFor(serverId).incrementAndGet()
        sessions.remove(serverId)?.close()
    }

    fun isConnected(serverId: String): Boolean = sessions[serverId]?.alive == true

    private inline fun closeQuietly(close: () -> Unit) {
        try {
            close()
        } catch (_: IOException) {
            // already closed
        }
    }

    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException(e.message ?: "SFTP error", e)
    }

    override fun list(dir: String): List<FileEntry> {
        val at = open(dir)
        return guard {
            at.sftp.ls(at.remotePath).filter { Paths.isSafeEntryName(it.name) }.map { item ->
                val isDir = item.isDirectory
                val isLink = item.attributes.type == FileMode.Type.SYMLINK
                FileEntry(
                    item.name,
                    Paths.child(dir.trimEnd('/'), item.name),
                    isDir,
                    if (isDir) -1 else item.attributes.size,
                    item.attributes.mtime * 1000L,
                    linkTarget = if (isLink) "" else null,
                )
            }
        }
    }

    override fun stat(path: String): FileEntry? {
        val at = open(path)
        if (at.remotePath == "/") return FileEntry(Paths.name(path), path, true)
        return guard {
            try {
                val attrs = at.sftp.stat(at.remotePath)
                val isDir = attrs.type == FileMode.Type.DIRECTORY
                FileEntry(
                    Paths.name(path),
                    path,
                    isDir,
                    if (isDir) -1 else attrs.size,
                    attrs.mtime * 1000L,
                    linkTarget = if (attrs.type == FileMode.Type.SYMLINK) "" else null,
                )
            } catch (e: net.schmizz.sshj.sftp.SFTPException) {
                if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) null else throw e
            }
        }
    }

    override fun read(path: String): InputStream {
        val at = open(path)
        return guard {
            val file = at.sftp.open(at.remotePath, EnumSet.of(OpenMode.READ))
            object : FilterInputStream(file.RemoteFileInputStream()) {
                private var closed = false
                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        super.close()
                    } finally {
                        closeQuietly { file.close() }
                    }
                }
            }
        }
    }

    override fun write(path: String): OutputStream {
        val at = open(path)
        return guard {
            val file = at.sftp.open(at.remotePath, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC))
            object : FilterOutputStream(file.RemoteFileOutputStream()) {
                private var closed = false
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        super.close()
                    } finally {
                        closeQuietly { file.close() }
                    }
                }
            }
        }
    }

    override fun mkdir(path: String) {
        val at = open(path)
        guard { at.sftp.mkdirs(at.remotePath) }
    }

    override fun delete(path: String) {
        val at = open(path)
        if (at.remotePath == "/") throw IOException("Refusing to delete the server root")
        guard { deleteRecursive(at.sftp, at.remotePath) }
    }

    private fun deleteRecursive(sftp: SFTPClient, remotePath: String) {
        val attrs = sftp.lstat(remotePath)
        if (attrs.type == FileMode.Type.DIRECTORY) {
            sftp.ls(remotePath).filter { Paths.isSafeEntryName(it.name) }.forEach { child ->
                deleteRecursive(sftp, Paths.child(remotePath, child.name))
            }
            sftp.rmdir(remotePath)
        } else {
            sftp.rm(remotePath)
        }
    }

    override fun rename(from: String, to: String) {
        val source = open(from)
        val target = open(to)
        if (source.sftp !== target.sftp) throw IOException("Can't rename across servers")
        guard { source.sftp.rename(source.remotePath, target.remotePath) }
    }
}
