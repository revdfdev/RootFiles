package com.rootfiles.app.viewer

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.rootfiles.app.R
import com.rootfiles.app.fs.Paths
import com.rootfiles.app.ui.Dialogs
import com.rootfiles.app.ui.PageActivity
import com.rootfiles.app.ui.background
import java.io.File

/** The tables of a database. */
class DatabaseActivity : PageActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(PATH) ?: return finish()
        val list = ListView(this)
        val wait = ProgressBar(this)
        val empty = TextView(this).apply { text = "This database has no tables"; textSize = 16f; isVisible = false }
        val body = FrameLayout(this).apply {
            addView(list)
            addView(wait, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            addView(empty, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
        }
        setPage(savedInstanceState, Paths.name(path), body)
        page.toolbar.subtitle = "Database"
        background({ Database.copy(path).let { it to Database.tables(it) } }) { result ->
            if (isDestroyed) return@background
            wait.visibility = View.GONE
            result.fold(
                { (file, tables) -> show(list, file, tables); empty.isVisible = tables.isEmpty() },
                {
                    Dialogs.builder(this).setTitle("Error").setMessage(it.message)
                        .setPositiveButton("OK") { _, _ -> finish() }.setCancelable(false).show()
                },
            )
        }
    }

    private fun show(list: ListView, file: File, tables: List<Database.Table>) {
        list.adapter = object : ArrayAdapter<Database.Table>(this, R.layout.item_choice, tables) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView ?: layoutInflater.inflate(R.layout.item_choice, parent, false)) as TextView
                val table = tables[position]
                row.text = if (table.view) "${table.name}  (view)" else table.name
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ft_database, 0, 0, 0)
                return row
            }
        }
        list.setOnItemClickListener { _, _, position, _ ->
            startActivity(
                Intent(this, TableActivity::class.java)
                    .putExtra(TableActivity.FILE, file.path)
                    .putExtra(TableActivity.TABLE, tables[position].name),
            )
        }
    }

    companion object {
        const val PATH = "path"
    }
}
