package com.rootfiles.app.ui

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import com.rootfiles.app.R
import com.rootfiles.app.data.Server
import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.SftpAuth
import com.rootfiles.app.data.Store
import com.rootfiles.app.databinding.ActivityServerBinding
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.FtpFs
import com.rootfiles.app.fs.HostKeyUnknown
import com.rootfiles.app.fs.NetworkUri
import com.rootfiles.app.fs.SftpFs
import com.rootfiles.app.fs.SmbFs
import com.rootfiles.app.fs.TlsCertUnknown
import com.rootfiles.app.fs.TlsTrust
import com.rootfiles.app.fs.WebDavFs
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import com.rootfiles.app.theme.themeDimen
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Full-screen Nautilus/Nemo-style form for adding or editing a network server. */
class ServerActivity : PageActivity() {
    private lateinit var views: ActivityServerBinding
    private var editing: Server? = null
    private var selectedProtocol = ServerProtocol.SMB
    private var selectedAuth = SftpAuth.PASSWORD
    private var importedKey: String? = null
    private var keyChanged = false
    private var updatingFromUri = false
    private var trustedFingerprint: String? = null
    private var testedTarget: String? = null
    private var certRevoked = false
    private val pendingAuthLatches = CopyOnWriteArraySet<CountDownLatch>()

    private val pickKeyFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val content = contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(64 * 1024 + 1)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read < 0) break
                    total += read
                }
                if (total > 64 * 1024) throw IOException("Key file is too large (max 64 KB)")
                String(buf, 0, total, Charsets.UTF_8)
            } ?: throw IOException("Could not read key file")
            importedKey = content
            keyChanged = true
            views.keyStatus.text = "Loaded: ${queryDisplayName(uri) ?: "private key"}"
        } catch (e: Exception) {
            showStatus(e.message ?: "Could not load key file", error = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        views = ActivityServerBinding.inflate(layoutInflater)
        val id = intent.getStringExtra(EXTRA_SERVER_ID)
        editing = id?.let { targetId -> Store.savedServers().firstOrNull { it.id == targetId } }
        setPage(savedInstanceState, if (editing == null) "Connect to server" else "Edit server", views.root)
        SftpFs.promptHandler = ::askInteractive

        val server = editing
        selectedProtocol = server?.protocol ?: ServerProtocol.SMB
        selectedAuth = server?.auth ?: SftpAuth.PASSWORD
        importedKey = server?.privateKey
        trustedFingerprint = server?.hostFingerprint

        views.host.setText(server?.host.orEmpty())
        views.port.setText((server?.port ?: selectedProtocol.defaultPort).toString())
        views.share.setText(server?.share.orEmpty())
        views.name.setText(server?.name.orEmpty())
        views.user.setText(server?.user.orEmpty())
        views.domain.setText(server?.domain.orEmpty())
        views.password.setText(server?.password.orEmpty())
        views.keyPass.setText(server?.keyPassphrase.orEmpty())
        views.token.setText(server?.token.orEmpty())
        views.keyStatus.text = if (!server?.privateKey.isNullOrEmpty()) "Private key saved" else "No private key selected"

        setupProtocolTabs()
        setupAuthTabs()
        setupUriWatcher()
        stylePrimaryButton()
        updateVisibility()

        views.pickKey.setOnClickListener { pickKeyFile.launch(arrayOf("*/*")) }
        views.clearCert.setOnClickListener {
            trustedFingerprint = null
            testedTarget = null
            certRevoked = true
            updateVisibility()
        }
        views.test.setOnClickListener { testConnection() }
        views.save.setOnClickListener { saveAndConnect() }
    }

    override fun onDestroy() {
        SftpFs.promptHandler = null
        pendingAuthLatches.forEach { it.countDown() }
        pendingAuthLatches.clear()
        super.onDestroy()
    }

    private fun stylePrimaryButton() {
        val bg = GradientDrawable().apply {
            setColor(themeColor(com.google.android.material.R.attr.colorPrimary))
            cornerRadius = themeDimen(R.attr.rfRadiusSelector)
        }
        views.save.background = bg
        views.save.setTextColor(themeColor(com.google.android.material.R.attr.colorOnPrimary))
    }

    private fun tabDrawable(selected: Boolean) = GradientDrawable().apply {
        setColor(if (selected) themeColor(R.attr.rfSelected) else themeColor(com.google.android.material.R.attr.colorSurface))
        setStroke(
            themeDimen(R.attr.rfBorderWidth).toInt().coerceAtLeast(1),
            if (selected) themeColor(com.google.android.material.R.attr.colorPrimary) else themeColor(R.attr.rfBorder),
        )
        cornerRadius = themeDimen(R.attr.rfRadiusSelector)
    }

    private fun makeTab(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        minHeight = dp(38)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(
            if (selected) themeColor(com.google.android.material.R.attr.colorPrimary)
            else themeColor(android.R.attr.textColorPrimary),
        )
        background = tabDrawable(selected)
        setOnClickListener { onClick() }
    }

    private fun refreshTabGroup(group: LinearLayout, activeTag: Any) {
        val primary = themeColor(com.google.android.material.R.attr.colorPrimary)
        val normal = themeColor(android.R.attr.textColorPrimary)
        for (i in 0 until group.childCount) {
            val tv = group.getChildAt(i) as? TextView ?: continue
            val selected = tv.tag == activeTag
            tv.background = tabDrawable(selected)
            tv.setTextColor(if (selected) primary else normal)
            tv.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun setupProtocolTabs() {
        ServerProtocol.entries.forEach { proto ->
            val tab = makeTab(proto.label, proto == selectedProtocol) {
                if (!updatingFromUri && proto != selectedProtocol) {
                    val currentPort = views.port.text?.toString()?.toIntOrNull()
                    if (currentPort == null || currentPort == selectedProtocol.defaultPort) {
                        views.port.setText(proto.defaultPort.toString())
                    }
                }
                selectedProtocol = proto
                refreshTabGroup(views.protocols, selectedProtocol)
                updateVisibility()
            }.apply { tag = proto }
            views.protocols.addView(
                tab,
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) },
            )
        }
    }

    private fun setupAuthTabs() {
        SftpAuth.entries.forEach { mode ->
            val tab = makeTab(mode.label, mode == selectedAuth) {
                selectedAuth = mode
                refreshTabGroup(views.authMethods, selectedAuth)
                updateVisibility()
            }.apply { tag = mode }
            views.authMethods.addView(
                tab,
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) },
            )
        }
    }

    private fun setupUriWatcher() {
        views.uri.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val parsed = NetworkUri.parse(s?.toString().orEmpty()) ?: return
                updatingFromUri = true
                try {
                    selectedProtocol = parsed.protocol
                    refreshTabGroup(views.protocols, selectedProtocol)
                    views.host.setText(parsed.host)
                    views.port.setText(parsed.port.toString())
                    views.share.setText(parsed.share)
                    if (parsed.user.isNotEmpty()) views.user.setText(parsed.user)
                    if (parsed.domain.isNotEmpty()) views.domain.setText(parsed.domain)
                    updateVisibility()
                } finally {
                    updatingFromUri = false
                }
            }
        })
    }

    private fun updateVisibility() {
        val isSmb = selectedProtocol == ServerProtocol.SMB
        val isSftp = selectedProtocol == ServerProtocol.SFTP
        val isDav = selectedProtocol.isWebDav
        views.domainLayout.isVisible = isSmb
        views.authScroll.isVisible = isSftp
        val needsKey = isSftp && (selectedAuth == SftpAuth.KEY || selectedAuth == SftpAuth.KEY_AND_PASSWORD)
        views.keyRow.isVisible = needsKey
        views.keyPassLayout.isVisible = needsKey
        val needsPass = !isSftp || selectedAuth == SftpAuth.PASSWORD || selectedAuth == SftpAuth.KEY_AND_PASSWORD
        views.passwordLayout.isVisible = needsPass
        views.tokenLayout.isVisible = isDav
        views.plainWarning.isVisible = selectedProtocol == ServerProtocol.FTP || selectedProtocol == ServerProtocol.WEBDAV
        val isTlsProtocol = selectedProtocol == ServerProtocol.FTPS ||
            selectedProtocol == ServerProtocol.FTPS_IMPLICIT ||
            selectedProtocol == ServerProtocol.WEBDAVS
        val pinned = trustedFingerprint?.takeIf { it.isNotEmpty() }
        views.certRow.isVisible = isTlsProtocol && pinned != null
        if (pinned != null) {
            views.certStatus.text = "Pinned certificate: $pinned"
        }
    }

    private fun buildServer(id: String): Server? {
        val address = views.host.text?.toString()?.trim().orEmpty()
        val portNumber = views.port.text?.toString()?.trim()?.toIntOrNull()
        val shareName = views.share.text?.toString()?.trim()?.trim('/', '\\').orEmpty()
        if (address.isEmpty() || !NetworkUri.isValidHost(address)) {
            showStatus("Enter a valid server host name or IP address", error = true)
            return null
        }
        if (portNumber == null || portNumber !in 1..65535) {
            showStatus("Port must be between 1 and 65535", error = true)
            return null
        }
        if (selectedProtocol == ServerProtocol.SMB && (shareName.isEmpty() || '/' in shareName)) {
            showStatus("SMB needs a share name", error = true)
            return null
        }
        val userText = views.user.text?.toString()?.trim().orEmpty()
        if (selectedProtocol == ServerProtocol.SFTP && userText.isEmpty()) {
            showStatus("SFTP needs a user name", error = true)
            return null
        }
        val needsKey = selectedProtocol == ServerProtocol.SFTP &&
            (selectedAuth == SftpAuth.KEY || selectedAuth == SftpAuth.KEY_AND_PASSWORD)
        if (needsKey && importedKey.isNullOrBlank()) {
            showStatus("Choose a private key file", error = true)
            return null
        }
        val defaultLabel = shareName.ifEmpty { address }
        val prev = editing
        val hostChanged = prev != null && (prev.host != address || prev.port != portNumber || prev.protocol != selectedProtocol)
        val targetKey = "${selectedProtocol.name}:$address:$portNumber"
        val fp = when {
            !trustedFingerprint.isNullOrEmpty() && (testedTarget == targetKey || !hostChanged) -> trustedFingerprint.orEmpty()
            hostChanged || certRevoked -> ""
            else -> prev?.hostFingerprint.orEmpty()
        }
        return Server(
            id = id,
            name = views.name.text?.toString()?.trim()?.ifEmpty { defaultLabel } ?: defaultLabel,
            host = address,
            share = shareName,
            domain = views.domain.text?.toString()?.trim().orEmpty(),
            user = userText,
            password = if (!views.passwordLayout.isVisible) prev?.password else views.password.text?.toString().orEmpty(),
            protocol = selectedProtocol,
            port = portNumber,
            auth = selectedAuth,
            privateKey = if (keyChanged) importedKey else prev?.privateKey,
            keyPassphrase = if (!views.keyPassLayout.isVisible) prev?.keyPassphrase else views.keyPass.text?.toString().orEmpty(),
            hostFingerprint = fp,
            token = if (!views.tokenLayout.isVisible) prev?.token else views.token.text?.toString().orEmpty(),
        )
    }

    private fun testConnection() {
        val candidate = buildServer("test-${Server.newId()}") ?: return
        views.test.isEnabled = false
        showStatus("Testing connection to ${candidate.host}:${candidate.port}…", error = false)
        background({
            try {
                Store.withTestServer(candidate) { Fs.of(candidate.path).list(candidate.path).size }
            } finally {
                forgetAll(candidate.id)
            }
        }) { result ->
            if (isFinishing || isDestroyed) return@background
            views.test.isEnabled = true
            result.fold(
                { count -> showStatus("Connected ($count items)", error = false) },
                { err ->
                    when (err) {
                        is HostKeyUnknown -> promptTrust(
                            title = "Trust SSH host key?",
                            message = "Algorithm: ${err.algorithm}\nFingerprint:\n${err.fingerprint}\n\nTrust this key and test again?",
                            cancelStatus = "Host key not trusted",
                            fingerprint = err.fingerprint,
                        )
                        is TlsCertUnknown -> promptTrust(
                            title = "Trust server certificate?",
                            message = "${TlsTrust.describe(err)}\n\nTrust this certificate and test again?",
                            cancelStatus = "Certificate not trusted",
                            fingerprint = err.fingerprint,
                        )
                        else -> showStatus(friendlyError(err), error = true)
                    }
                },
            )
        }
    }

    private fun promptTrust(title: String, message: String, cancelStatus: String, fingerprint: String) {
        Dialogs.builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Trust & test") { _, _ ->
                val address = views.host.text?.toString()?.trim().orEmpty()
                val portNumber = views.port.text?.toString()?.trim()?.toIntOrNull()
                trustedFingerprint = fingerprint
                testedTarget = "${selectedProtocol.name}:$address:$portNumber"
                certRevoked = false
                updateVisibility()
                testConnection()
            }
            .setNegativeButton("Cancel") { _, _ -> showStatus(cancelStatus, error = true) }
            .show()
    }

    private fun saveAndConnect() {
        val saved = buildServer(editing?.id ?: Server.newId()) ?: return
        Store.saveServers(Store.savedServers().filter { it.id != saved.id } + saved)
        background({ forgetAll(saved.id) }) {
            if (isFinishing || isDestroyed) return@background
            setResult(RESULT_OK, Intent().putExtra(EXTRA_SERVER_ID, saved.id))
            finish()
        }
    }

    private fun friendlyError(err: Throwable): String {
        val chain = generateSequence(err) { it.cause }.take(6).toList()
        for (t in chain) {
            when (t) {
                is java.security.cert.CertPathValidatorException ->
                    return "Server certificate is not trusted"
                is javax.net.ssl.SSLPeerUnverifiedException ->
                    return "Server certificate does not match host name"
                is java.net.UnknownHostException ->
                    return "Could not find that server"
                is java.net.ConnectException ->
                    return "Connection refused — check host and port"
                is java.net.SocketTimeoutException ->
                    return "Connection timed out"
                is net.schmizz.sshj.userauth.UserAuthException ->
                    return "Sign-in failed — check user name, password, or key passphrase"
            }
            val msg = t.message.orEmpty()
            if (msg.contains("Trust anchor for certification path not found", ignoreCase = true)) {
                return "Server certificate is not trusted"
            }
            if (msg.contains("Exhausted available authentication methods", ignoreCase = true)) {
                return "Sign-in failed — check user name, password, or key passphrase"
            }
        }
        return err.message?.takeIf { it.isNotBlank() } ?: "Connection failed"
    }

    private fun forgetAll(serverId: String) {
        SmbFs.forget(serverId)
        SftpFs.forget(serverId)
        FtpFs.forget(serverId)
        WebDavFs.forget(serverId)
    }

    private fun showStatus(message: String, error: Boolean) {
        views.status.isVisible = true
        views.status.text = message
        views.status.setTextColor(
            if (error) {
                themeColor(com.google.android.material.R.attr.colorError)
            } else {
                themeColor(R.attr.rfSuccess)
            },
        )
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (_: RuntimeException) {
        null
    }

    private fun askInteractive(
        serverName: String,
        instructions: String,
        prompts: List<Pair<String, Boolean>>,
    ): List<String>? {
        val latch = CountDownLatch(1)
        pendingAuthLatches.add(latch)
        var answers: List<String>? = null
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                latch.countDown()
                return@runOnUiThread
            }
            val viewsList = mutableListOf<View>()
            val inputs = mutableListOf<com.google.android.material.textfield.TextInputEditText>()
            if (instructions.isNotBlank()) {
                viewsList.add(android.widget.TextView(this).apply { text = instructions })
            }
            prompts.forEach { (prompt, echo) ->
                val (v, input) = Dialogs.field(this, prompt.ifBlank { "Code / response" }, "", password = !echo)
                viewsList.add(v)
                inputs.add(input)
            }
            val box = Dialogs.column(this, *viewsList.toTypedArray())
            Dialogs.builder(this)
                .setTitle("Sign in to $serverName")
                .setView(android.widget.ScrollView(this).apply { addView(box) })
                .setPositiveButton("Continue") { _, _ ->
                    answers = inputs.map { it.text?.toString().orEmpty() }
                    latch.countDown()
                }
                .setNegativeButton("Cancel") { _, _ ->
                    answers = null
                    latch.countDown()
                }
                .setOnCancelListener {
                    answers = null
                    latch.countDown()
                }
                .show()
        }
        try {
            if (!latch.await(120, TimeUnit.SECONDS)) return null
        } finally {
            pendingAuthLatches.remove(latch)
        }
        return answers
    }

    companion object {
        const val EXTRA_SERVER_ID = "server_id"
    }
}
