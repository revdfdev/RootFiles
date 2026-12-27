package com.rootfiles.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.rootfiles.app.data.TabKind
import com.rootfiles.app.databinding.PageBrowserBinding
import com.rootfiles.app.shell.ShizukuAccess
import com.rootfiles.app.theme.dp

/** ViewPager2 adapter and view holders for open browser tabs. */
internal class TabPageAdapter(
    private val context: Context,
    private val events: FileAdapter.Events,
    private val onLoad: (Tab, Boolean) -> Unit,
    private val onGrantAccess: () -> Unit,
    private val onStartRoot: () -> Unit,
    private val onRetryShizuku: (Tab) -> Unit,
    private val onOpenShizuku: () -> Unit,
) : RecyclerView.Adapter<TabPageAdapter.PageHolder>() {

    private val holders = HashMap<Long, PageHolder>()

    init {
        setHasStableIds(true)
    }

    override fun getItemCount() = Session.tabs.size
    override fun getItemId(position: Int) = Session.tabs[position].id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        PageHolder(PageBrowserBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: PageHolder, position: Int) {
        val tab = Session.tabs[position]
        holders.values.remove(holder)
        holders[tab.id] = holder
        holder.bind(tab)
        if (tab.loadedPath != tab.path && !tab.loading && tab.problem == LoadProblem.NONE) {
            holder.itemView.post { onLoad(tab, false) }
        }
    }

    override fun onViewAttachedToWindow(holder: PageHolder) {
        // the pager keeps pages it already built; draw their latest contents
        holder.tab?.let { holders[it.id] = holder }
        holder.show()
    }

    fun show(tabId: Long?) {
        if (tabId != null) holders[tabId]?.show()
    }

    fun showAll() = holders.values.forEach { it.show() }
    fun refreshRows(tabId: Long?) {
        if (tabId != null) holders[tabId]?.refreshRows()
    }

    fun savePosition(tabId: Long?) {
        if (tabId != null) holders[tabId]?.savePosition()
    }

    fun restorePosition(tabId: Long?) {
        if (tabId != null) holders[tabId]?.restorePosition()
    }

    fun clear() = holders.clear()

    internal inner class PageHolder(val page: PageBrowserBinding) : RecyclerView.ViewHolder(page.root) {
        var tab: Tab? = null
        private var adapter: FileAdapter? = null

        init {
            page.list.itemAnimator = null
            page.refresh.setOnRefreshListener { tab?.let { onLoad(it, true) } }
            page.action.setOnClickListener {
                val tab = tab ?: return@setOnClickListener
                when (tab.problem) {
                    LoadProblem.NEEDS_ACCESS -> onGrantAccess()
                    LoadProblem.NEEDS_ROOT -> onStartRoot()
                    LoadProblem.NEEDS_SHIZUKU -> onRetryShizuku(tab)
                    else -> onLoad(tab, false)
                }
            }
            page.secondaryAction.setOnClickListener { onOpenShizuku() }
        }

        fun bind(tab: Tab) {
            this.tab = tab
            adapter = FileAdapter(tab, events)
            page.list.layoutManager = null
            page.list.adapter = adapter
            show()
        }

        private fun applyLayout() {
            val tab = tab ?: return
            val mode = tab.viewMode()
            val columns = if (mode.isGrid) (context.resources.configuration.screenWidthDp / mode.cell).coerceAtLeast(2) else 1
            val manager = page.list.layoutManager
            val fits = if (mode.isGrid) (manager as? GridLayoutManager)?.spanCount == columns
            else manager != null && manager !is GridLayoutManager
            if (!fits) {
                page.list.layoutManager =
                    if (mode.isGrid) GridLayoutManager(context, columns) else LinearLayoutManager(context)
            }
        }

        @SuppressLint("NotifyDataSetChanged")
        fun show() {
            val tab = tab ?: return
            adapter?.mode = tab.viewMode()
            applyLayout()
            adapter?.notifyDataSetChanged()
            page.refresh.isRefreshing = false
            page.progress.isVisible = tab.loading && tab.entries.isEmpty()
            val empty = !tab.loading && tab.entries.isEmpty() && tab.kind == TabKind.SEARCH
            page.notice.isVisible = tab.problem != LoadProblem.NONE || empty
            page.message.text = if (empty) "No matches" else tab.message
            page.action.isVisible = !empty
            page.action.text = if (tab.problem == LoadProblem.NEEDS_ACCESS) "Allow access" else "Retry"
            page.secondaryAction.isVisible = !empty && tab.problem == LoadProblem.NEEDS_SHIZUKU &&
                ShizukuAccess.launchIntent(context) != null
            page.secondaryAction.text = "Open Shizuku"
            // keeps the ".." row clear of the message
            page.notice.translationY = if (tab.entries.isEmpty()) 0f else context.dp(40).toFloat()
        }

        @SuppressLint("NotifyDataSetChanged")
        fun refreshRows() = adapter?.notifyDataSetChanged()

        fun savePosition() {
            val tab = tab ?: return
            val manager = page.list.layoutManager as? LinearLayoutManager ?: return
            val first = manager.findFirstVisibleItemPosition()
            val offset = manager.findViewByPosition(first)?.top ?: 0
            if (first >= 0) tab.positions[tab.path] = first to offset
        }

        fun restorePosition() {
            val tab = tab ?: return
            val (position, offset) = tab.positions.remove(tab.path) ?: return
            (page.list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, offset)
        }
    }
}
