package com.rootfiles.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.rootfiles.app.R
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.ViewMode
import com.rootfiles.app.fs.FileEntry
import com.rootfiles.app.fs.Format
import com.rootfiles.app.theme.dp

class FileAdapter(private val tab: Tab, private val events: Events) : RecyclerView.Adapter<FileAdapter.Holder>() {
    interface Events {
        fun onOpen(tab: Tab, entry: FileEntry)
        fun onIcon(tab: Tab, entry: FileEntry)
        fun onHold(tab: Tab, entry: FileEntry)
    }

    var mode = ViewMode.DETAILS

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val name: TextView = view.findViewById(R.id.name)
        val date: TextView? = view.findViewById(R.id.date)
        val size: TextView? = view.findViewById(R.id.size)
        val perms: TextView? = view.findViewById(R.id.perms)
    }

    override fun getItemCount() = tab.entries.size

    override fun getItemViewType(position: Int) = mode.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = ViewMode.entries[viewType]
        val layout = when {
            view.isGrid -> R.layout.item_grid
            view == ViewMode.SIMPLE -> R.layout.item_simple
            else -> R.layout.item_details
        }
        val holder = Holder(LayoutInflater.from(parent.context).inflate(layout, parent, false))
        if (view.isGrid) {
            val (icon, text) = when (view) {
                ViewMode.SMALL -> 40 to 12f
                ViewMode.LARGE -> 72 to 14f
                else -> 56 to 13f
            }
            holder.icon.layoutParams = holder.icon.layoutParams.apply {
                width = parent.context.dp(icon)
                height = parent.context.dp(icon)
            }
            holder.name.textSize = text
        }
        holder.itemView.setOnClickListener { at(holder)?.let { events.onOpen(tab, it) } }
        holder.itemView.setOnLongClickListener {
            at(holder)?.let { e -> events.onHold(tab, e) }
            true
        }
        holder.icon.setOnClickListener { at(holder)?.let { events.onIcon(tab, it) } }
        return holder
    }

    private fun at(holder: Holder) = tab.entries.getOrNull(holder.bindingAdapterPosition)

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = tab.entries[position]
        holder.itemView.isActivated = entry.path in tab.selected && !entry.isParent
        holder.name.text = entry.name
        Icons.bind(holder.icon, entry, holder.icon.layoutParams.width)
        val date = holder.date ?: return
        if (entry.isParent) {
            date.text = "Up one level"
            date.visibility = View.VISIBLE
            holder.size?.visibility = View.GONE
            holder.perms?.visibility = View.GONE
            return
        }
        show(date, if (entry.modified > 0) Format.listDate(entry.modified) else "")
        val middle = when {
            entry.isLink -> "-> ${entry.linkTarget}"
            entry.isDir || entry.size < 0 -> ""
            else -> Format.size(entry.size, Prefs.friendlySizes)
        }
        show(holder.size, middle)
        show(holder.perms, entry.perms.orEmpty())
    }

    private fun show(view: TextView?, text: String) {
        view ?: return
        view.text = text
        view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }
}
