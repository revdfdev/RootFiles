package com.rootfiles.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.rootfiles.app.R
import com.rootfiles.app.fs.Fs
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.theme.NO_LIGATURES
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import java.io.IOException

/** Asks for a folder: walk to it, or make a new one, then choose it. */
object FolderPicker {
    private const val UP = ".."

    fun show(activity: MainActivity, title: String, start: String, choose: String, chosen: (String) -> Unit) {
        var folder = start
        val names = ArrayList<String>()
        val path = TextView(activity).apply {
            fontFeatureSettings = NO_LIGATURES
            textSize = 13f
            setTextColor(activity.themeColor(com.google.android.material.R.attr.colorPrimary))
            setPadding(activity.dp(24), activity.dp(4), activity.dp(24), activity.dp(8))
        }
        val adapter = object : ArrayAdapter<String>(activity, R.layout.item_choice, names) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_choice, parent, false)) as TextView
                val name = names[position]
                row.text = if (name == UP) "Up one level" else name
                val icon = ContextCompat.getDrawable(activity, if (name == UP) R.drawable.ic_up else R.drawable.ft_folder)?.mutate()
                icon?.setTint(activity.themeColor(com.google.android.material.R.attr.colorPrimary))
                icon?.setBounds(0, 0, activity.dp(26), activity.dp(26))
                row.setCompoundDrawablesRelative(icon, null, null, null)
                return row
            }
        }
        val list = ListView(activity).apply {
            divider = null
            this.adapter = adapter
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(path)
            addView(list, LinearLayout.LayoutParams(-1, activity.dp(320)))
        }
        val dialog = Dialogs.builder(activity).setTitle(title).setView(box)
            .setPositiveButton(choose) { _, _ -> chosen(folder) }
            .setNeutralButton("New folder", null)
            .setNegativeButton("Cancel", null)
            .create()

        fun open(next: String) {
            background({ Fs.of(next).list(next).filter { it.isDir }.map { it.name }.sortedBy { it.lowercase() } }) { result ->
                if (!dialog.isShowing) return@background
                val found = result.getOrElse {
                    activity.toast("That folder can't be opened")
                    if (next != folder) return@background
                    emptyList()
                }
                folder = next
                path.text = next
                names.clear()
                if (Paths.parent(next) != null) names.add(UP)
                names.addAll(found)
                adapter.notifyDataSetChanged()
                list.setSelection(0)
            }
        }

        list.setOnItemClickListener { _, _, position, _ ->
            val name = names[position]
            open(if (name == UP) Paths.parent(folder) ?: folder else Paths.child(folder, name))
        }
        dialog.show()
        // stays open: the new folder is shown inside the chooser
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            Dialogs.input(activity, "New folder", "Name") { name ->
                if (!Paths.isValidName(name)) {
                    activity.toast("That name isn't allowed")
                    return@input
                }
                val target = Paths.child(folder, name)
                background({
                    val fs = Fs.of(target)
                    if (fs.stat(target) != null) throw IOException("$name already exists")
                    fs.mkdir(target)
                }) { result ->
                    result.fold({ open(target) }, { activity.toast(it.message ?: "Couldn't add the folder", true) })
                }
            }
        }
        open(start)
    }
}
