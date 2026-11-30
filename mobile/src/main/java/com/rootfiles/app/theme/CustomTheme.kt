package com.rootfiles.app.theme

import kotlin.math.pow

/** A theme the person made: five colours over a built-in theme, which gives the font and corners. */
data class CustomTheme(
    val id: String,
    val name: String,
    val base: String,
    val background: Int,
    val surface: Int,
    val primary: Int,
    val secondary: Int,
    val text: Int,
) {
    companion object {
        const val ID_PREFIX = "custom-"
    }
}

/** Colour arithmetic, kept free of Android classes so it can be tested on the computer. */
object Colours {
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val INK = 0xFF06141A.toInt()

    /** "#RRGGBB" or "RRGGBB", as an opaque colour. */
    fun parse(text: String): Int? {
        val digits = text.trim().removePrefix("#")
        if (digits.length != 6 || digits.any { Character.digit(it, 16) < 0 }) return null
        return 0xFF000000.toInt() or digits.toInt(16)
    }

    fun hex(colour: Int) = "#%06X".format(colour and 0xFFFFFF)

    fun alpha(colour: Int, alpha: Int) = (colour and 0xFFFFFF) or (alpha shl 24)

    private fun luminance(colour: Int): Double {
        fun channel(shift: Int): Double {
            val value = ((colour shr shift) and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** 1 (the same) to 21 (black on white). */
    fun contrast(a: Int, b: Int): Double {
        val one = luminance(a)
        val two = luminance(b)
        return (maxOf(one, two) + 0.05) / (minOf(one, two) + 0.05)
    }

    fun isDark(colour: Int) = contrast(colour, WHITE) > contrast(colour, INK)

    /** White or near-black, whichever reads better on [colour]. */
    fun on(colour: Int) = if (isDark(colour)) WHITE else INK
}
