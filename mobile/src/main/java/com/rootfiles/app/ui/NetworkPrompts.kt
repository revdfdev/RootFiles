package com.rootfiles.app.ui

import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import com.rootfiles.app.R
import com.rootfiles.app.data.Server
import com.rootfiles.app.data.ServerProtocol
import com.rootfiles.app.data.Store
import com.rootfiles.app.data.TabKind
import com.rootfiles.app.fs.FtpFs
import com.rootfiles.app.fs.HostKeyUnknown
import com.rootfiles.app.fs.SftpFs
import com.rootfiles.app.fs.SmbFs
import com.rootfiles.app.fs.TlsCertUnknown
import com.rootfiles.app.fs.TlsTrust
import com.rootfiles.app.fs.WebDavFs
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Network server actions, connection teardown, and interactive/trust prompts for [MainActivity]. */
internal class NetworkPrompts(
    private val activity: BaseActivity,
    private val onOpenTab: (TabKind, String, String) -> Unit,
    private val onEditServer: (Server?) -> Unit,
    private val onReloadTab: (Tab) -> Unit,
    private val onShowTab: (Long) -> Unit,
    private val onRefreshDrawer: () -> Unit,
    private val onToast: (String) -> Unit,
    private val onRunBackground: (() -> Unit, () -> Unit) -> Unit,
) {
    private val pendingAuthLatches = CopyOnWriteArraySet<CountDownLatch>()

    fun openServer(server: Server) {
        val kind = if (server.protocol == ServerProtocol.SMB) TabKind.SMB else TabKind.NET
        onOpenTab(kind, server.name, server.path)
    }

    fun isConnected(server: Server): Boolean = when {
        server.protocol == ServerProtocol.SMB -> SmbFs.isConnected(server.id)
        server.protocol == ServerProtocol.SFTP -> SftpFs.isConnected(server.id)
        server.protocol.isFtp -> FtpFs.isConnected(server.id)
        else -> WebDavFs.isConnected(server.id)
    }

    fun disconnect(server: Server) = forget(server.id)

    fun forget(serverId: String) {
        SmbFs.forget(serverId)
        SftpFs.forget(serverId)
        FtpFs.forget(serverId)
        WebDavFs.forget(serverId)
    }

    fun serverMenu(server: Server) {
        val choices = mutableListOf(
            Dialogs.Choice("Open", R.drawable.ic_server) { openServer(server) },
            Dialogs.Choice("Edit", R.drawable.ic_edit) { onEditServer(server) },
        )
        if (isConnected(server)) {
            choices.add(
                Dialogs.Choice("Disconnect", R.drawable.ic_eject) {
                    onRunBackground({ disconnect(server) }) {
                        onToast("Disconnected ${server.name}")
                        onRefreshDrawer()
                    }
                },
            )
        }
        choices.add(
            Dialogs.Choice("Forget", R.drawable.ic_delete) {
                Dialogs.confirm(activity, "Forget server", "Forget ${server.name}?") {
                    Store.saveServers(Store.savedServers().filter { it.id != server.id })
                    onRunBackground({ forget(server.id) }) { onRefreshDrawer() }
                }
            },
        )
        Dialogs.choose(activity, server.name, choices)
    }

    fun servers() {
        val saved = Store.savedServers()
        if (saved.isEmpty()) {
            onEditServer(null)
            return
        }
        val choices = saved.map { server ->
            Dialogs.Choice("${server.name} (${server.protocol.label})", R.drawable.ic_server) {
                serverMenu(server)
            }
        } + Dialogs.Choice("Connect to server", R.drawable.ic_add) { onEditServer(null) }
        Dialogs.choose(activity, "Network", choices)
    }

    fun askSftpInteractive(
        serverName: String,
        instructions: String,
        prompts: List<Pair<String, Boolean>>,
    ): List<String>? {
        val latch = CountDownLatch(1)
        pendingAuthLatches.add(latch)
        var answers: List<String>? = null
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) {
                latch.countDown()
                return@runOnUiThread
            }
            val viewsList = mutableListOf<View>()
            val inputs = mutableListOf<TextInputEditText>()
            if (instructions.isNotBlank()) {
                viewsList.add(TextView(activity).apply { text = instructions })
            }
            prompts.forEach { (prompt, echo) ->
                val (fieldView, input) = Dialogs.field(activity, prompt.ifBlank { "Code / response" }, "", password = !echo)
                viewsList.add(fieldView)
                inputs.add(input)
            }
            val box = Dialogs.column(activity, *viewsList.toTypedArray())
            Dialogs.builder(activity)
                .setTitle("Sign in to $serverName")
                .setView(ScrollView(activity).apply { addView(box) })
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

    fun askHostKey(tab: Tab, error: HostKeyUnknown) {
        val message = "First time connecting to ${error.host}.\n\n" +
            "Algorithm: ${error.algorithm}\nFingerprint:\n${error.fingerprint}\n\n" +
            "Only trust this key if it matches your server."
        trustAndReload(
            tab = tab,
            title = "Trust SSH host key?",
            message = message,
            cancelMessage = "SSH host key was not trusted.",
            serverId = error.serverId,
            host = error.host,
            fingerprint = error.fingerprint,
        )
    }

    fun askTlsCert(tab: Tab, error: TlsCertUnknown) {
        val message = "The certificate for ${error.host} is not trusted by Android.\n\n" +
            TlsTrust.describe(error) +
            "\n\nOnly trust this certificate if it matches your server."
        trustAndReload(
            tab = tab,
            title = "Trust server certificate?",
            message = message,
            cancelMessage = "Server certificate was not trusted.",
            serverId = error.serverId,
            host = error.host,
            fingerprint = error.fingerprint,
        )
    }

    fun releaseLatches() {
        pendingAuthLatches.forEach { it.countDown() }
        pendingAuthLatches.clear()
    }

    private fun trustAndReload(
        tab: Tab,
        title: String,
        message: String,
        cancelMessage: String,
        serverId: String,
        host: String,
        fingerprint: String,
    ) {
        Dialogs.builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Trust & connect") { _, _ ->
                val updated = Store.savedServers().map {
                    if (it.id == serverId && it.host == host) it.copy(hostFingerprint = fingerprint) else it
                }
                Store.saveServers(updated)
                onRunBackground({ forget(serverId) }) {
                    if (!activity.isFinishing && !activity.isDestroyed) onReloadTab(tab)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                tab.problem = LoadProblem.FAILED
                tab.message = cancelMessage
                onShowTab(tab.id)
            }
            .show()
    }
}
