package com.rootfiles.app.fs

import com.rootfiles.app.data.Server
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Thrown when connecting to an FTPS or HTTPS server whose untrusted certificate is not yet pinned. */
class TlsCertUnknown(
    val serverId: String,
    val host: String,
    val subject: String,
    val issuer: String,
    val validFrom: String,
    val validTo: String,
    val fingerprint: String,
    val hostnameMismatch: Boolean,
) : IOException("Untrusted server certificate for $host: $fingerprint")

/** Thrown when a server with a pinned TLS certificate presents a different certificate. */
class TlsCertChanged(
    val host: String,
    val expected: String,
    val actual: String,
) : IOException("Server certificate for $host CHANGED.\nExpected: $expected\nReceived: $actual\nConnection refused.")

/**
 * Per-server TLS trust policy for FTPS and WebDAV HTTPS.
 *
 * Uses the platform CA trust store and hostname verification by default. When a server presents an
 * untrusted (e.g. self-signed) certificate and no pin is stored, throws [TlsCertUnknown] with
 * certificate details so the user can inspect and pin its SHA-256 fingerprint.
 */
object TlsTrust {
    private val systemTrustManager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    fun trustManager(server: Server, delegate: X509TrustManager = systemTrustManager): X509TrustManager {
        val pinned = server.hostFingerprint.trim()
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) throw CertificateException("Empty certificate chain")
                val leaf = chain[0]
                val actual = fingerprint(leaf)
                if (pinned.isNotEmpty()) {
                    if (MessageDigest.isEqual(pinned.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))) {
                        return
                    }
                    throw CertificateException(TlsCertChanged(server.host, pinned, actual))
                }
                try {
                    delegate.checkServerTrusted(chain, authType)
                } catch (error: CertificateException) {
                    throw CertificateException(
                        TlsCertUnknown(
                            serverId = server.id,
                            host = server.host,
                            subject = leaf.subjectX500Principal.name,
                            issuer = leaf.issuerX500Principal.name,
                            validFrom = formatDate(leaf.notBefore),
                            validTo = formatDate(leaf.notAfter),
                            fingerprint = actual,
                            hostnameMismatch = !matchesHost(server.host, leaf),
                        ),
                    )
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
        }
    }

    fun sslSocketFactory(server: Server, delegate: X509TrustManager = systemTrustManager): SSLSocketFactory {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trustManager(server, delegate)), SecureRandom())
        return context.socketFactory
    }

    fun hostnameVerifier(server: Server): HostnameVerifier {
        val pinned = server.hostFingerprint.trim()
        if (pinned.isEmpty()) return HttpsURLConnection.getDefaultHostnameVerifier()
        return HostnameVerifier { _, session: SSLSession ->
            val certificates = runCatching { session.peerCertificates }.getOrNull() ?: return@HostnameVerifier false
            val leaf = certificates.firstOrNull() as? X509Certificate ?: return@HostnameVerifier false
            val actual = fingerprint(leaf)
            MessageDigest.isEqual(pinned.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))
        }
    }

    /** Returns [TlsCertUnknown] or [TlsCertChanged] if wrapped in an SSL handshake exception. */
    fun unwrap(error: Throwable): IOException {
        val cause = generateSequence(error) { it.cause }
            .take(8)
            .firstNotNullOfOrNull { it as? TlsCertUnknown ?: it as? TlsCertChanged }
        if (cause != null) return cause
        return error as? IOException ?: IOException(error.message ?: "TLS connection failed", error)
    }

    fun fingerprint(certificate: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return "SHA-256:" + digest.joinToString(":") { "%02X".format(it) }
    }

    fun describe(error: TlsCertUnknown): String {
        val mismatchNote = if (error.hostnameMismatch) "\nNote: certificate name does not match ${error.host}." else ""
        return "Subject: ${error.subject}\nIssuer: ${error.issuer}\nValid: ${error.validFrom} to ${error.validTo}\nFingerprint:\n${error.fingerprint}$mismatchNote"
    }

    internal fun matchesHost(host: String, certificate: X509Certificate): Boolean {
        val target = host.trim().trim('[', ']').lowercase(Locale.US)
        if (target.isEmpty()) return false
        val sans = runCatching { certificate.subjectAlternativeNames }.getOrNull()
        if (sans != null) {
            for (entry in sans) {
                val type = (entry.getOrNull(0) as? Number)?.toInt() ?: continue
                val value = (entry.getOrNull(1) as? String)?.trim() ?: continue
                if (type == 2 && matchesDns(target, value.lowercase(Locale.US))) return true
                if (type == 7 && matchesIp(target, value)) return true
            }
            return false
        }
        val cn = certificate.subjectX500Principal.name
            .split(',')
            .map { it.trim() }
            .firstOrNull { it.startsWith("CN=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim()
            ?.lowercase(Locale.US)
            ?: return false
        return matchesDns(target, cn)
    }

    private fun matchesDns(host: String, pattern: String): Boolean {
        if (host == pattern) return true
        if (!pattern.startsWith("*.")) return false
        val suffix = pattern.removePrefix("*")
        if (!host.endsWith(suffix)) return false
        val prefix = host.removeSuffix(suffix)
        return prefix.isNotEmpty() && '.' !in prefix
    }

    private fun matchesIp(host: String, sanIp: String): Boolean = runCatching {
        InetAddress.getByName(host) == InetAddress.getByName(sanIp)
    }.getOrDefault(false)

    private fun formatDate(date: Date): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(date)
    }
}
