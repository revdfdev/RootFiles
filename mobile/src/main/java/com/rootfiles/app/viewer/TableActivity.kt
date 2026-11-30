package com.rootfiles.app.viewer

import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.rootfiles.app.R
import com.rootfiles.app.theme.NO_LIGATURES
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import com.rootfiles.app.ui.Dialogs
import com.rootfiles.app.ui.PageActivity
import com.rootfiles.app.ui.background
import com.rootfiles.app.ui.copyText
import com.rootfiles.app.ui.toast
import java.io.File

/** The records of one table as a grid: tap a heading to sort, use Filter to narrow down. */
class TableActivity : PageActivity() {
    private lateinit var file: File
    private lateinit var table: String
    private var data = Database.Rows(emptyList(), emptyList(), false)
    private var sort: String? = null
    private var descending = false
    private var column: String? = null
    private var value = ""
    private lateinit var header: LinearLayout
    private lateinit var grid: LinearLayout
    private val adapter = Adapter()
    private var widths = emptyList<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        file = File(intent.getStringExtra(FILE) ?: return finish())
        table = intent.getStringExtra(TABLE) ?: return finish()
        if (!file.exists()) return finish()
        sort = savedInstanceState?.getString("sort")
        descending = savedInstanceState?.getBoolean("descending") ?: false
        column = savedInstanceState?.getString("column")
        value = savedInstanceState?.getString("value").orEmpty()
        header = LinearLayout(this)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@TableActivity.adapter
        }
        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val scroll = HorizontalScrollView(this).apply { addView(grid, ViewGroup.LayoutParams(-2, -1)) }
        setPage(savedInstanceState, table, scroll)
        page.toolbar.menu.add("Filter rows").apply {
            setIcon(R.drawable.ic_filter)
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
            setOnMenuItemClickListener { filter(); true }
        }
        page.toolbar.menu.add("Show every row").setOnMenuItemClickListener {
            value = ""
            column = null
            load()
            true
        }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("sort", sort)
        outState.putBoolean("descending", descending)
        outState.putString("column", column)
        outState.putString("value", value)
    }

    private fun load() {
        page.toolbar.subtitle = "Reading the table…"
        background({ Database.rows(file, table, sort, descending, column, value) }) { result ->
            if (isDestroyed) return@background
            result.fold(
                { show(it) },
                { Dialogs.message(this, "Error", it.message ?: "Could not read the table") },
            )
        }
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun show(rows: Database.Rows) {
        data = rows
        // column widths follow the longest of the first rows
        widths = rows.columns.indices.map { i ->
            val longest = maxOf(rows.columns[i].length + 2, rows.rows.take(100).maxOfOrNull { it[i].length } ?: 0)
            dp((longest.coerceIn(6, 32) * 8) + 16)
        }
        grid.layoutParams = grid.layoutParams.apply { width = widths.sum().coerceAtLeast(resources.displayMetrics.widthPixels) }
        header.removeAllViews()
        rows.columns.forEachIndexed { i, name ->
            val arrow = if (name != sort) "" else if (descending) " ▼" else " ▲"
            val cell = cell(widths[i]).apply {
                text = name + arrow
                setTypeface(typeface, Typeface.BOLD)
                setBackgroundColor(context.themeColor(R.attr.rfSelected))
                setOnClickListener {
                    descending = sort == name && !descending
                    sort = name
                    load()
                }
            }
            header.addView(cell)
        }
        adapter.notifyDataSetChanged()
        val filtered = if (value.isEmpty()) "" else " matching \"$value\""
        page.toolbar.subtitle = "${rows.rows.size} records$filtered"
        if (rows.truncated) toast("Showing the first ${Database.MAX_RECORDS} rows", true)
    }

    private fun cell(width: Int) = TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(width, -2)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        textSize = 13f
        fontFeatureSettings = NO_LIGATURES
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun filter() {
        val fields = listOf("Every column") + data.columns
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, fields)
            setSelection(fields.indexOf(column).coerceAtLeast(0))
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val (field, edit) = Dialogs.field(this, "Show rows containing", value)
        Dialogs.builder(this).setTitle("Filter rows").setView(Dialogs.column(this, spinner, field))
            .setPositiveButton("OK") { _, _ ->
                column = if (spinner.selectedItemPosition == 0) null else fields[spinner.selectedItemPosition]
                value = edit.text.toString()
                load()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = data.rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
            LinearLayout(parent.context).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) },
        )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val record = data.rows[position]
            val row = holder.row
            if (row.childCount != record.size) {
                row.removeAllViews()
                record.indices.forEach { row.addView(cell(widths[it])) }
            }
            record.forEachIndexed { i, text ->
                val view = row.getChildAt(i) as TextView
                view.layoutParams = view.layoutParams.apply { width = widths[i] }
                view.text = text
                view.setOnClickListener { _: View -> copyText(text) }
            }
            row.setBackgroundColor(if (position % 2 == 0) 0 else themeColor(R.attr.rfSelected) and 0x14FFFFFF)
        }
    }

    companion object {
        const val FILE = "file"
        const val TABLE = "table"
    }
}
