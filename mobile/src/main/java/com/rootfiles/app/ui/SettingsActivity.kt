package com.rootfiles.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.shell.ShizukuAccess
import com.rootfiles.app.theme.ThemeActivity
import com.rootfiles.app.theme.ThemeManager

class SettingsActivity : PageActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(this).apply { id = com.rootfiles.app.R.id.settings_container }
        setPage(savedInstanceState, "Settings", container)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(container.id, SettingsFragment()).commit()
        }
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(com.rootfiles.app.R.xml.preferences, rootKey)
            findPreference<Preference>("theme_chooser")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), ThemeActivity::class.java))
                true
            }
            folder("storage.cardPath", "Type it if your card isn't found. Now:") { Prefs.externalSdPath.ifEmpty { "automatic" } }
            findPreference<Preference>("shizuku")?.setOnPreferenceClickListener {
                connectShizuku()
                true
            }
        }

        private val shizukuChanged: () -> Unit = {
            findPreference<Preference>("shizuku")?.summary = when (ShizukuAccess.state()) {
                ShizukuAccess.State.NOT_INSTALLED -> "Not installed. Tap to find out how to get it."
                ShizukuAccess.State.NOT_RUNNING -> "Installed, but not started. Open Shizuku and start it."
                ShizukuAccess.State.TOO_OLD -> "This Shizuku is too old. Update it."
                ShizukuAccess.State.NOT_ALLOWED -> "Running. Tap to allow Root Files to use it."
                ShizukuAccess.State.CONNECTING -> "Connecting…"
                ShizukuAccess.State.CONNECTED ->
                    if (ShizukuAccess.asRoot) "Connected, with root access" else "Connected, with shell (adb) access"
            }
        }

        private fun connectShizuku() {
            val context = requireContext()
            when (ShizukuAccess.state()) {
                ShizukuAccess.State.NOT_INSTALLED -> Dialogs.confirm(
                    context, "Get Shizuku",
                    "Shizuku is a free app that lets other apps reach more folders without root. Install it, " +
                        "start it (on Android 11 and later with wireless debugging, on this phone alone), " +
                        "then come back here. It has to be started again after each restart.",
                    "Open download page",
                ) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ShizukuAccess.DOWNLOAD_PAGE)))
                    } catch (_: ActivityNotFoundException) {
                        context.toast(ShizukuAccess.DOWNLOAD_PAGE, true)
                    }
                }
                ShizukuAccess.State.NOT_RUNNING ->
                    Dialogs.message(context, "Shizuku isn't running", "Open the Shizuku app, start it, then come back here.")
                else -> if (!ShizukuAccess.request()) {
                    Dialogs.message(context, "Not allowed", "Open the Shizuku app and allow Root Files there.")
                }
            }
            shizukuChanged()
        }

        private fun folder(key: String, caption: String, value: () -> String) {
            val preference = findPreference<EditTextPreference>(key) ?: return
            preference.summaryProvider = Preference.SummaryProvider<EditTextPreference> { "$caption ${value()}" }
            preference.setOnPreferenceChangeListener { _, entered ->
                val path = entered.toString().trim()
                val ok = path.isEmpty() || path.startsWith("/")
                if (!ok) requireContext().toast("Enter a full path starting with /")
                ok
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            listView.clipToPadding = false
        }

        override fun onPause() {
            ShizukuAccess.removeListener(shizukuChanged)
            super.onPause()
        }

        override fun onResume() {
            super.onResume()
            ShizukuAccess.addListener(shizukuChanged)
            shizukuChanged()
            findPreference<Preference>("theme_chooser")?.summary =
                if (Prefs.theme == "system") "Follow the phone (${ThemeManager.current(requireContext()).name})"
                else ThemeManager.current(requireContext()).name
        }
    }
}
