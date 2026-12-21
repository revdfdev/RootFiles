package com.rootfiles.app.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.rootfiles.app.R
import com.rootfiles.app.databinding.ActivityTrashBinding
import com.rootfiles.app.databinding.ItemTrashBinding
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Trash
import com.rootfiles.app.fs.TrashItem

/** Full-screen freedesktop.org Trash view with restore, delete, and empty actions. */
class TrashActivity : PageActivity() {
    private lateinit var views: ActivityTrashBinding
    private var items = emptyList<TrashItem>()
    private var changed = false
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        views = ActivityTrashBinding.inflate(layoutInflater)
        setPage(savedInstanceState, "Trash", views.root)
        views.list.layoutManager = LinearLayoutManager(this)
        views.list.adapter = adapter
        views.retry.setOnClickListener { load() }
        views.emptyAll.setOnClickListener {
            Dialogs.confirm(
                this,
                "Empty Trash",
                "Permanently delete all ${items.size} items in Trash?",
                yes = "Empty Trash",
            ) {
                background({ Trash.empty() }) { res ->
                    if (isFinishing || isDestroyed) return@background
                    res.fold(
                        {
                            changed = true
                            setResult(RESULT_OK)
                            toast("Trash emptied")
                            load()
                        },
                        { err -> Dialogs.message(this, "Couldn't empty Trash", err.message ?: "Failed") },
                    )
                }
            }
        }
        load()
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun load() {
        views.list.isVisible = false
        views.footer.isVisible = false
        views.stateBox.isVisible = true
        views.stateText.text = "Loading Trash…"
        views.retry.isVisible = false
        background({ Trash.list() }) { result ->
            if (isFinishing || isDestroyed) return@background
            result.fold(
                { loaded ->
                    items = loaded
                    adapter.notifyDataSetChanged()
                    if (items.isEmpty()) {
                        views.list.isVisible = false
                        views.footer.isVisible = false
                        views.stateBox.isVisible = true
                        views.stateText.text = "Trash is empty."
                        views.retry.isVisible = false
                    } else {
                        views.stateBox.isVisible = false
                        views.list.isVisible = true
                        views.footer.isVisible = true
                        views.emptyAll.text = "Empty Trash (${items.size})"
                    }
                },
                { err ->
                    views.list.isVisible = false
                    views.footer.isVisible = false
                    views.stateBox.isVisible = true
                    views.stateText.text = err.message ?: "Could not load Trash"
                    views.retry.isVisible = true
                },
            )
        }
    }

    override fun finish() {
        if (changed) setResult(RESULT_OK)
        super.finish()
    }

    private class Holder(val row: ItemTrashBinding) : RecyclerView.ViewHolder(row.root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTrashBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val row = holder.row
            row.name.text = item.name
            row.path.text = item.originalPath
            row.date.text = item.deletedAt.replace('T', ' ')
            val isDir = item.file.isDirectory
            if (isDir) {
                row.icon.setImageResource(R.drawable.ft_folder)
                ImageViewCompat.setImageTintList(row.icon, ColorStateList.valueOf(Icons.folderColour(row.icon.context)))
            } else {
                ImageViewCompat.setImageTintList(row.icon, null)
                row.icon.setImageResource(FileType.of(FileEntry(item.name, item.file.absolutePath, false)).icon)
            }
            row.restore.setOnClickListener {
                background({ Trash.restore(item) }) { res ->
                    if (isFinishing || isDestroyed) return@background
                    res.fold(
                        {
                            changed = true
                            setResult(RESULT_OK)
                            toast("Restored ${item.name}")
                            load()
                        },
                        { err -> Dialogs.message(this@TrashActivity, "Couldn't restore", err.message ?: "Failed") },
                    )
                }
            }
            row.delete.setOnClickListener {
                Dialogs.confirm(
                    this@TrashActivity,
                    "Delete permanently",
                    "Delete \"${item.name}\" for good?",
                    yes = "Delete",
                ) {
                    background({ Trash.deletePermanently(item) }) { res ->
                        if (isFinishing || isDestroyed) return@background
                        res.fold(
                            {
                                changed = true
                                setResult(RESULT_OK)
                                toast("Deleted ${item.name}")
                                load()
                            },
                            { err -> Dialogs.message(this@TrashActivity, "Couldn't delete", err.message ?: "Failed") },
                        )
                    }
                }
            }
        }
    }
}
