package com.rootfiles.app.theme

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store
import com.rootfiles.app.databinding.ItemThemeBinding
import com.rootfiles.app.ui.Dialogs
import com.rootfiles.app.ui.PageActivity

/** Pick one of the colour themes, grouped and searchable. */
class ThemeActivity : PageActivity() {
    private var query = ""
    private var group = ALL
    private var shown = emptyList<Card>()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        query = savedInstanceState?.getString("query").orEmpty()
        group = savedInstanceState?.getString("group") ?: ALL
        val (search, edit) = Dialogs.field(this, "Search themes…", query)
        val chips = ChipGroup(this).apply {
            isSingleLine = true
            isSingleSelection = true
            isSelectionRequired = true
            setPadding(dp(20), dp(4), dp(20), dp(4))
        }
        val mine = if (ThemeManager.canCreate) listOf(ThemeManager.MY_THEMES) else emptyList()
        (listOf(ALL) + mine + ThemeCatalog.all.map { it.group }.distinct()).forEach { name ->
            val chip = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = name
                isCheckable = true
                setEnsureMinTouchTargetSize(true)
            }
            chip.chipBackgroundColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(themeColor(com.google.android.material.R.attr.colorPrimary), themeColor(com.google.android.material.R.attr.colorSurface)),
            )
            chip.setTextColor(
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(themeColor(com.google.android.material.R.attr.colorOnPrimary), themeColor(com.google.android.material.R.attr.colorOnSurface)),
                ),
            )
            chip.chipStrokeWidth = themeDimen(com.rootfiles.app.R.attr.rfBorderWidth)
            chip.chipStrokeColor = ColorStateList.valueOf(themeColor(com.rootfiles.app.R.attr.rfBorder))
            chip.isCheckedIconVisible = false
            chips.addView(chip)
            chip.isChecked = name == group
            chip.setOnClickListener {
                group = name
                filter()
            }
        }
        val list = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(context, (resources.displayMetrics.widthPixels / dp(180)).coerceAtLeast(2))
            adapter = this@ThemeActivity.adapter
            clipToPadding = false
            setPadding(dp(12), 0, dp(12), dp(16))
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search)
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setPage(savedInstanceState, "Theme Studio", body)
        edit.doAfterTextChanged {
            query = it.toString().trim()
            filter()
        }
        filter()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", query)
        outState.putString("group", group)
    }

    override fun onResume() {
        super.onResume()
        // a theme may have been made or changed while we were away
        filter()
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun filter() {
        val all = ThemeManager.all()
        page.toolbar.subtitle = "Choose from ${all.size} styles"
        val themes = all.filter {
            (group == ALL || it.group == group) &&
                (query.isEmpty() || it.name.contains(query, true) || it.id.contains(query, true))
        }.map { Card.Theme(it) }
        val start = ArrayList<Card>()
        if (query.isEmpty()) {
            if (group == ALL) start.add(Card.System)
            if (ThemeManager.canCreate && (group == ALL || group == ThemeManager.MY_THEMES)) start.add(Card.Create)
        }
        shown = start + themes
        adapter.notifyDataSetChanged()
    }

    private fun edit(id: String?) =
        startActivity(Intent(this, ThemeEditorActivity::class.java).putExtra(ThemeEditorActivity.EXTRA_ID, id))

    private fun manage(theme: ThemeInfo) {
        Dialogs.choose(
            this, theme.name,
            listOf(
                Dialogs.Choice("Edit", com.rootfiles.app.R.drawable.ic_edit) { edit(theme.id) },
                Dialogs.Choice("Delete", com.rootfiles.app.R.drawable.ic_delete) {
                    Dialogs.confirm(this, "Delete theme", "Delete ${theme.name}?", "Delete") {
                        val inUse = Prefs.theme == theme.id
                        Store.saveThemes(Store.themes().filter { it.id != theme.id })
                        if (inUse) {
                            Prefs.theme = ThemeCatalog.SYSTEM
                            recreate()
                        } else {
                            filter()
                        }
                    }
                },
            ),
        )
    }

    private class Holder(val card: ItemThemeBinding) : RecyclerView.ViewHolder(card.root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemThemeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = shown[position]
            val theme = (item as? Card.Theme)?.info
            val shownAs = theme ?: ThemeManager.current(this@ThemeActivity)
            // a saved theme that no longer exists counts as "Follow the phone", which is what is shown
            val selected = when (item) {
                Card.System -> ThemeManager.byId(Prefs.theme) == null
                Card.Create -> false
                is Card.Theme -> Prefs.theme == item.info.id
            }
            val card = holder.card
            card.card.setCardBackgroundColor(shownAs.surface)
            card.card.strokeColor = if (selected) shownAs.primary else themeColor(com.rootfiles.app.R.attr.rfBorder)
            card.card.strokeWidth = dp(if (selected) 2 else 1)
            card.name.text = when (item) {
                Card.System -> "Follow the phone"
                Card.Create -> "+ Create your own"
                is Card.Theme -> item.info.name
            }
            card.name.setTextColor(shownAs.content)
            card.check.isVisible = selected
            ImageViewCompat.setImageTintList(card.check, ColorStateList.valueOf(shownAs.primary))
            card.swatches.removeAllViews()
            listOf(shownAs.canvas, shownAs.primary, shownAs.secondary, shownAs.accent).forEach { colour ->
                val dot = View(this@ThemeActivity)
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(colour)
                    setStroke(1, 0x33000000)
                }
                card.swatches.addView(dot, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(6) })
            }
            card.card.setOnClickListener {
                if (item == Card.Create) {
                    edit(null)
                } else {
                    Prefs.theme = theme?.id ?: ThemeCatalog.SYSTEM
                    recreate()
                }
            }
            val own = theme?.takeIf { it.group == ThemeManager.MY_THEMES }
            card.card.setOnLongClickListener {
                own?.let { manage(it) }
                own != null
            }
            card.card.contentDescription = own?.let { "${it.name}, hold to edit or delete" }
        }
    }

    private sealed interface Card {
        data object System : Card
        data object Create : Card
        data class Theme(val info: ThemeInfo) : Card
    }

    private companion object {
        const val ALL = "All"
    }
}
