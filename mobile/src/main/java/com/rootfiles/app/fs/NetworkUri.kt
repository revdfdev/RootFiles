package com.rootfiles.app.fs

import com.rootfiles.app.data.ServerProtocol
import java.net.URI
import java.net.URISyntaxException

/** Parsed result of a Nautilus/Nemo-style server URI (e.g. `sftp://user@host:22/path`). */
data class ParsedServerUri(
    val protocol: ServerProtocol,
    val host: String,
    val port: Int,
    val share: String,
    val user: String,
    val domain: String = "",
)

object NetworkUri {
    /** True when [host] is safe to use in URLs/connections (no path, query, fragment, userinfo, whitespace or control chars). */
    fun isValidHost(host: String): Boolean {
        val h = host.trim()
        if (h.isEmpty()) return false
        for (c in h) {
            if (c <= ' ' || c == '\u007f' || c == '/' || c == '\\' || c == '?' || c == '#' || c == '@') {
                return false
            }
        }
        return true
    }

    /** Parses a network URI into connection fields, or returns null when it is not a supported URI. */
    fun parse(raw: String): ParsedServerUri? {
        val trimmed = raw.trim()
        if ("://" !in trimmed) return null
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        val protocol = when (scheme) {
            "smb" -> ServerProtocol.SMB
            "sftp", "ssh" -> ServerProtocol.SFTP
            "ftp" -> ServerProtocol.FTP
            "ftps" -> ServerProtocol.FTPS
            "dav", "http" -> ServerProtocol.WEBDAV
            "davs", "https" -> ServerProtocol.WEBDAVS
            else -> return null
        }
        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val port = if (uri.port in 1..65535) uri.port else protocol.defaultPort
        val rawUser = uri.userInfo?.substringBefore(':').orEmpty()
        val (domain, user) = if (protocol == ServerProtocol.SMB && ';' in rawUser) {
            rawUser.substringBefore(';') to rawUser.substringAfter(';')
        } else {
            "" to rawUser
        }
        val share = uri.path.orEmpty().trim('/')
        return ParsedServerUri(protocol, host, port, share, user, domain)
    }
}
