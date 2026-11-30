package com.rootfiles.app.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.rootfiles.app.R
import com.rootfiles.app.data.Bookmark
import com.rootfiles.app.data.Store
import com.rootfiles.app.databinding.ItemBookmarkBinding
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.theme.dp

class BookmarksActivity : PageActivity() {
    private var items = emptyList<Bookmark>()
    private lateinit var empty: TextView
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@BookmarksActivity.adapter
        }
        empty = TextView(this).apply {
            text = "Nothing saved yet.\nSelect a file or folder, then choose \"Save this place\"."
            gravity = Gravity.CENTER
            textSize = 16f
            setPadding(dp(24), dp(72), dp(24), 0)
        }
        val body = FrameLayout(this).apply {
            addView(list)
            addView(empty)
        }
        setPage(savedInstanceState, "Saved places", body)
        refresh()
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun refresh() {
        items = Store.bookmarks()
        empty.isVisible = items.isEmpty()
        adapter.notifyDataSetChanged()
    }

    private class Holder(val row: ItemBookmarkBinding) : RecyclerView.ViewHolder(row.root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemBookmarkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val row = holder.row
            row.name.text = item.name
            row.path.text = item.path
            if (item.isDir) {
                row.icon.setImageResource(R.drawable.ft_folder)
                ImageViewCompat.setImageTintList(row.icon, ColorStateList.valueOf(Icons.folderColour(row.icon.context)))
            } else {
                ImageViewCompat.setImageTintList(row.icon, null)
                row.icon.setImageResource(FileType.of(FileEntry(item.name, item.path, false)).icon)
            }
            row.root.setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra(MainActivity.EXTRA_PATH, item.path))
                finish()
            }
            row.remove.setOnClickListener {
                Dialogs.confirm(this@BookmarksActivity, "Remove this place", "Remove \"${item.name}\" from your saved places?") {
                    Store.saveBookmarks(Store.bookmarks().filter { it.path != item.path })
                    toast("Place removed")
                    refresh()
                }
            }
        }
    }
}
