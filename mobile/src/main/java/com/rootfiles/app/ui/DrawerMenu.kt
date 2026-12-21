package com.rootfiles.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.rootfiles.app.R
import com.rootfiles.app.theme.dp
import com.rootfiles.app.theme.themeColor
import com.rootfiles.app.theme.themeDimen

/**
 * The side drawer, from top to bottom: a card about the phone's storage, three quick tools,
 * the places to go, and a row of buttons for the app itself. [close] runs before any action.
 */
class DrawerMenu(private val box: LinearLayout, private val close: () -> Unit) {
    class Item(
        val name: String,
        val icon: Int,
        val detail: String? = null,
        val actionIcon: Int? = null,
        val actionLabel: String? = null,
        val onAction: (() -> Unit)? = null,
        val onLongClick: (() -> Unit)? = null,
        val run: () -> Unit,
    )

    private val context: Context = box.context
    private val primary = context.themeColor(com.google.android.material.R.attr.colorPrimary)
    private val strong = context.themeColor(android.R.attr.textColorPrimary)
    private val soft = context.themeColor(android.R.attr.textColorSecondary)

    fun clear() = box.removeAllViews()

    private fun text(words: String, size: Float, colour: Int, bold: Boolean = false) = TextView(context).apply {
        this.text = words
        textSize = size
        setTextColor(colour)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun picture(icon: Int, tint: Int) = ImageView(context).apply {
        setImageResource(icon)
        ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(tint))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun rounded(colour: Int) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = context.themeDimen(R.attr.rfRadiusBox)
    }

    private fun View.onTap(run: () -> Unit) = setOnClickListener {
        close()
        run()
    }

    private fun wide(top: Int = 0, sides: Int = 12) = LinearLayout.LayoutParams(-1, -2).apply {
        setMargins(context.dp(sides), context.dp(top), context.dp(sides), 0)
    }

    /** The app's name, what it is allowed to do, and how full the storage is. */
    fun header(access: String, onAccess: () -> Unit, used: Long, total: Long, space: String) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(context.themeColor(R.attr.rfSelected))
            setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(16))
        }
        card.addView(text(context.getString(R.string.app_name), 22f, strong, bold = true))
        card.addView(
            text("$access  ›", 13f, primary, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = context.dp(40)
                onTap(onAccess)
            },
            LinearLayout.LayoutParams(-2, -2),
        )
        if (total > 0) {
            card.addView(
                LinearProgressIndicator(context).apply {
                    trackThickness = context.dp(8)
                    trackCornerRadius = context.dp(4)
                    trackColor = context.themeColor(R.attr.rfBorder)
                    setIndicatorColor(primary)
                    max = 1000
                    progress = (used * 1000 / total).toInt()
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(6) },
            )
            card.addView(
                text(space, 12f, soft),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.dp(8) },
            )
        }
        box.addView(card, wide(top = 12))
    }

    /** A symbol over a word, used for the tiles and the bottom row. */
    private fun button(item: Item, tint: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = context.dp(64)
        setPadding(context.dp(2), context.dp(8), context.dp(2), context.dp(8))
        addView(picture(item.icon, tint), LinearLayout.LayoutParams(context.dp(24), context.dp(24)))
        addView(
            text(item.name, 12f, strong).apply {
                gravity = Gravity.CENTER
                maxLines = 1
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(4) },
        )
        onTap(item.run)
    }

    fun tiles(items: List<Item>) {
        val row = LinearLayout(context)
        items.forEach { item ->
            val tile = button(item, primary)
            tile.setBackgroundResource(R.drawable.bg_card)
            tile.foreground = context.getDrawable(R.drawable.bg_row)
            row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(context.dp(4), 0, context.dp(4), 0) })
        }
        box.addView(row, wide(top = 12, sides = 8))
    }

    fun section(title: String, items: List<Item>) {
        box.addView(
            text(title.uppercase(), 11f, soft, bold = true).apply { letterSpacing = 0.08f },
            wide(top = 18, sides = 20),
        )
        items.forEach { item ->
            val row = LayoutInflater.from(context).inflate(R.layout.item_drawer, box, false)
            row.findViewById<ImageView>(R.id.icon).apply {
                setImageResource(item.icon)
                ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(primary))
                background = rounded(context.themeColor(R.attr.rfSelected))
            }
            row.findViewById<TextView>(R.id.name).text = item.name
            row.findViewById<TextView>(R.id.detail).apply {
                text = item.detail
                isVisible = item.detail != null
            }
            row.findViewById<ImageButton>(R.id.action).apply {
                val iconRes = item.actionIcon
                val callback = item.onAction
                if (iconRes != null && callback != null) {
                    isVisible = true
                    setImageResource(iconRes)
                    ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(soft))
                    contentDescription = item.actionLabel ?: item.name
                    setOnClickListener { callback() }
                } else {
                    isVisible = false
                    setOnClickListener(null)
                }
            }
            row.onTap(item.run)
            item.onLongClick?.let { longRun ->
                row.setOnLongClickListener {
                    longRun()
                    true
                }
            }
            box.addView(row)
        }
    }

    /** Stays at the bottom of the drawer when there is room to spare. */
    fun footer(items: List<Item>) {
        box.addView(View(context), LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = context.dp(12) })
        box.addView(
            View(context).apply { setBackgroundColor(context.themeColor(R.attr.rfBorder)) },
            LinearLayout.LayoutParams(-1, context.dp(1)),
        )
        val row = LinearLayout(context)
        items.forEach { item ->
            val button = button(item, soft)
            button.setBackgroundResource(R.drawable.bg_row)
            row.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(row, wide(sides = 4))
    }
}
