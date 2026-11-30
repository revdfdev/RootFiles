package com.rootfiles.app.theme

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.RequiresApi
import com.rootfiles.app.R
import com.rootfiles.app.data.Prefs
import com.rootfiles.app.data.Store

object ThemeManager {
    const val MY_THEMES = "My themes"

    /** Own themes swap colour values while the app runs, which needs Android 11. */
    val canCreate get() = Build.VERSION.SDK_INT >= 30

    /** The person's own themes first, then the built-in ones. */
    fun all(): List<ThemeInfo> =
        if (canCreate) Store.themes().map(::info) + ThemeCatalog.all else ThemeCatalog.all

    fun byId(id: String): ThemeInfo? = all().firstOrNull { it.id == id }

    /** The chosen theme; "system" follows the phone's light or dark setting. */
    fun current(context: Context): ThemeInfo {
        byId(Prefs.theme)?.let { return it }
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return default(night == Configuration.UI_MODE_NIGHT_YES)
    }

    private fun default(dark: Boolean) =
        ThemeCatalog.byId(if (dark) ThemeCatalog.DARK_DEFAULT else ThemeCatalog.LIGHT_DEFAULT)!!

    fun info(theme: CustomTheme): ThemeInfo {
        val dark = Colours.isDark(theme.background)
        // a light base under a dark background (or the reverse) would leave menus unreadable
        val base = ThemeCatalog.byId(theme.base)?.takeIf { it.isDark == dark } ?: default(dark)
        return ThemeInfo(
            theme.id, theme.name, MY_THEMES, dark, base.style, theme.surface, theme.background,
            theme.primary, theme.secondary, theme.secondary, theme.text,
        )
    }

    /** Called before the screen is built. */
    fun apply(context: Context, theme: ThemeInfo) {
        context.setTheme(theme.style)
        if (theme.id.startsWith(CustomTheme.ID_PREFIX) && canCreate) applyColours(context, theme)
    }

    @RequiresApi(30)
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun applyColours(context: Context, theme: ThemeInfo) {
        val text = theme.content
        val colours = mapOf(
            R.color.rf_custom_background to theme.canvas,
            R.color.rf_custom_surface to theme.surface,
            R.color.rf_custom_primary to theme.primary,
            R.color.rf_custom_on_primary to Colours.on(theme.primary),
            R.color.rf_custom_secondary to theme.secondary,
            R.color.rf_custom_on_secondary to Colours.on(theme.secondary),
            R.color.rf_custom_text to text,
            R.color.rf_custom_text_second to Colours.alpha(text, 0xB4),
            R.color.rf_custom_text_faint to Colours.alpha(text, 0x80),
            R.color.rf_custom_border to Colours.alpha(text, 0x38),
            R.color.rf_custom_highlight to Colours.alpha(theme.primary, 0x28),
            R.color.rf_custom_selected to Colours.alpha(theme.primary, 0x30),
        )
        // The Material library's public way in also restyles the screen for Material 3, which this
        // app doesn't use, so only its colour-swapping step is called. Pinned to library 1.12.0.
        val loader = Class.forName("com.google.android.material.color.ResourcesLoaderUtils")
            .getDeclaredMethod("addResourcesLoaderToContext", Context::class.java, Map::class.java)
        loader.isAccessible = true
        if (loader.invoke(null, context, colours) == true) {
            context.theme.applyStyle(R.style.ThemeOverlay_RF_Custom, true)
        }
    }
}

fun Context.themeColor(@AttrRes attr: Int): Int {
    val value = TypedValue()
    theme.resolveAttribute(attr, value, true)
    return value.data
}

fun Context.themeDimen(@AttrRes attr: Int): Float {
    val value = TypedValue()
    theme.resolveAttribute(attr, value, true)
    return value.getDimension(resources.displayMetrics)
}

/** Names, paths and file contents are shown character for character: no "--" turned into a dash. */
const val NO_LIGATURES = "'liga' 0, 'clig' 0, 'calt' 0"

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
