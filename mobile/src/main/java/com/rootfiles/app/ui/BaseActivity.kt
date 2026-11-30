package com.rootfiles.app.ui

import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.rootfiles.app.R
import com.rootfiles.app.theme.ThemeInfo
import com.rootfiles.app.theme.ThemeManager
import com.rootfiles.app.theme.themeColor

/** Applies the chosen theme and keeps content clear of the system bars. */
abstract class BaseActivity : AppCompatActivity() {
    private lateinit var applied: ThemeInfo

    override fun onCreate(savedInstanceState: Bundle?) {
        applied = ThemeManager.current(this)
        ThemeManager.apply(this, applied)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.TRANSPARENT
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight(themeColor(R.attr.rfAppBar))
            isAppearanceLightNavigationBars = isLight(themeColor(com.google.android.material.R.attr.colorSurface))
        }
    }

    private fun isLight(color: Int) = ColorUtils.calculateLuminance(color) > 0.5

    override fun onResume() {
        super.onResume()
        if (ThemeManager.current(this) != applied) recreate()
    }

    /**
     * [top] sits under the status bar; [bottom] stays above the navigation bar and keyboard. A
     * [panel] such as the side menu is kept clear of both bars.
     */
    protected fun fitSystemBars(root: View, top: View, bottom: View, panel: View? = null) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            panel?.updatePadding(top = bars.top, bottom = bars.bottom)
            top.updatePadding(top = bars.top)
            root.updatePadding(left = bars.left, right = bars.right)
            bottom.updatePadding(bottom = maxOf(bars.bottom, keyboard.bottom))
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
    }
}
