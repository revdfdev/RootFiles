package com.rootfiles.app.theme

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store
import com.rootfiles.app.ui.Dialogs
import com.rootfiles.app.ui.PageActivity
import java.util.UUID

/** Make a theme, or change one: a name, a theme to start from and five colours. */
class ThemeEditorActivity : PageActivity() {
    private val labels = listOf("Background", "Panels and bars", "Main colour", "Second colour", "Text")
    private val colours = IntArray(labels.size)
    private var base = ""
    private var editing: String? = null

    private val swatches = ArrayList<View>()
    private val codes = ArrayList<TextView>()
    private lateinit var startFrom: MaterialButton
    private lateinit var preview: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editing = intent.getStringExtra(EXTRA_ID)
        val saved = Store.themes().firstOrNull { it.id == editing }
        if (saved != null) {
            use(saved.base, intArrayOf(saved.background, saved.surface, saved.primary, saved.secondary, saved.text))
        } else {
            copyOf(ThemeManager.current(this))
        }
        savedInstanceState?.let { state ->
            state.getString("base")?.let { base = it }
            state.getIntArray("colours")?.copyInto(colours)
        }

        val (nameBox, name) = Dialogs.field(this, "Theme name", savedInstanceState?.getString("name") ?: saved?.name.orEmpty())
        name.id = View.generateViewId()
        nameField = name
        startFrom = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            letterSpacing = 0f
            setOnClickListener { chooseStart() }
        }
        preview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(nameBox)
            addView(startFrom, wide())
            addView(preview, wide())
            labels.indices.forEach { addView(colourRow(it)) }
            addView(
                MaterialButton(context).apply {
                    text = "Save and use"
                    setOnClickListener { save() }
                },
                wide(),
            )
        }
        setPage(savedInstanceState, if (saved == null) "Create theme" else "Edit theme", ScrollView(this).apply { addView(body) })
        show()
    }

    private lateinit var nameField: TextView

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("base", base)
        outState.putIntArray("colours", colours)
        outState.putString("name", nameField.text.toString())
    }

    private fun wide() = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(24), dp(12), dp(24), 0) }

    private fun use(from: String, values: IntArray) {
        base = from
        values.copyInto(colours)
    }

    private fun copyOf(theme: ThemeInfo) {
        // an own theme keeps pointing at the built-in one its font and corners came from
        val own = Store.themes().firstOrNull { it.id == theme.id }
        use(own?.base ?: theme.id, intArrayOf(theme.canvas, theme.surface, theme.primary, theme.secondary, theme.content))
    }

    private fun chooseStart() {
        Dialogs.choose(
            this, "Start from",
            ThemeManager.all().map { theme ->
                Dialogs.Choice(theme.name) {
                    copyOf(theme)
                    show()
                }
            },
        )
    }

    private fun colourRow(index: Int): View {
        val swatch = View(this)
        val code = TextView(this).apply { fontFeatureSettings = NO_LIGATURES }
        swatches.add(swatch)
        codes.add(code)
        val outValue = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(24), dp(4), dp(24), dp(4))
            setBackgroundResource(outValue.resourceId)
            addView(swatch, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(16) })
            addView(
                TextView(context).apply {
                    text = labels[index]
                    textSize = 16f
                    setTextColor(context.themeColor(android.R.attr.textColorPrimary))
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            addView(code)
            setOnClickListener {
                pickColour(labels[index], colours[index]) { chosen ->
                    colours[index] = chosen
                    show()
                }
            }
        }
    }

    private fun circle(colour: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(colour)
        setStroke(dp(1), themeColor(com.rootfiles.app.R.attr.rfBorder))
    }

    private fun box(colour: Int, radius: Int) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(radius).toFloat()
    }

    /** Redraws the swatches and the small picture of the theme. */
    private fun show() {
        val (background, surface, primary, secondary, text) = colours.toList()
        startFrom.text = "Start from: ${ThemeManager.byId(base)?.name ?: "a theme"}"
        colours.indices.forEach {
            swatches[it].background = circle(colours[it])
            codes[it].text = Colours.hex(colours[it])
        }
        fun label(words: String, colour: Int, size: Float) = TextView(this).apply {
            this.text = words
            textSize = size
            setTextColor(colour)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        preview.removeAllViews()
        preview.background = box(background, 12).apply { setStroke(dp(1), themeColor(com.rootfiles.app.R.attr.rfBorder)) }
        preview.setPadding(dp(1), dp(1), dp(1), dp(1))
        preview.addView(label("/storage/emulated/0", text, 16f).apply { this.background = box(surface, 11) })
        preview.addView(label("Download", text, 15f))
        preview.addView(label("Selected folder", text, 15f).apply { setBackgroundColor(Colours.alpha(primary, 0x30)) })
        preview.addView(
            LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(12))
                addView(
                    label("Button", Colours.on(primary), 14f).apply { this.background = box(primary, 8) },
                    LinearLayout.LayoutParams(-2, -2),
                )
                addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
                addView(
                    label("+", Colours.on(secondary), 20f).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, 0)
                        this.background = circle(secondary)
                    },
                    LinearLayout.LayoutParams(dp(44), dp(44)),
                )
            },
        )
    }

    private fun pickColour(title: String, start: Int, chosen: (Int) -> Unit) {
        var colour = start
        val hsv = FloatArray(3)
        Color.colorToHSV(start, hsv)
        val sample = View(this)
        val (hexBox, hex) = Dialogs.field(this, "Colour code", Colours.hex(start))
        hex.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        // set while one control updates the others, so they don't answer back
        var syncing = false
        val bars = listOf("Colour" to 360, "Strength" to 100, "Brightness" to 100).map { (name, top) ->
            name to SeekBar(this).apply {
                max = top
                contentDescription = name
            }
        }

        fun position() = bars.forEachIndexed { i, (_, bar) -> bar.progress = (if (i == 0) hsv[0] else hsv[i] * 100).toInt() }
        position()
        sample.background = box(colour, 8)
        bars.forEachIndexed { i, (_, bar) ->
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    hsv[i] = if (i == 0) progress.toFloat() else progress / 100f
                    colour = Color.HSVToColor(hsv)
                    sample.background = box(colour, 8)
                    syncing = true
                    hex.setText(Colours.hex(colour))
                    syncing = false
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            })
        }
        hex.doAfterTextChanged {
            val typed = Colours.parse(it.toString())
            if (!syncing && typed != null) {
                colour = typed
                Color.colorToHSV(typed, hsv)
                position()
                sample.background = box(colour, 8)
            }
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sample, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(24), dp(8), dp(24), 0) })
            bars.forEach { (name, bar) ->
                addView(
                    TextView(context).apply {
                        text = name
                        setPadding(dp(24), dp(12), dp(24), 0)
                    },
                )
                bar.setPadding(dp(36), dp(8), dp(36), dp(8))
                addView(bar, LinearLayout.LayoutParams(-1, -2))
            }
            addView(hexBox)
        }
        Dialogs.builder(this).setTitle(title).setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("OK") { _, _ -> chosen(colour) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun save() {
        val (background, surface, primary, secondary, text) = colours.toList()
        val others = Store.themes().filter { it.id != editing }
        val name = nameField.text.toString().trim().ifEmpty { "My theme ${others.size + 1}" }
        val theme = CustomTheme(
            editing ?: (CustomTheme.ID_PREFIX + UUID.randomUUID().toString().take(8)),
            name, base, background, surface, primary, secondary, text,
        )
        fun keep() {
            val index = Store.themes().indexOfFirst { it.id == theme.id }
            Store.saveThemes(if (index < 0) others + theme else others.toMutableList().apply { add(index, theme) })
            Prefs.theme = theme.id
            finish()
        }
        if (minOf(Colours.contrast(text, background), Colours.contrast(text, surface)) < 3.0) {
            Dialogs.confirm(this, "Hard to read", "The text colour is close to the background. Save it anyway?", "Save") { keep() }
        } else {
            keep()
        }
    }

    companion object {
        const val EXTRA_ID = "id"
    }
}
