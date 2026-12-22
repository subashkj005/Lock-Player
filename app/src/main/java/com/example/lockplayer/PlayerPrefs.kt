package com.example.lockplayer

import android.content.Context

/** The chosen player style, stored only on this phone. */
object PlayerPrefs {
    const val STYLE_CLASSIC = 1
    const val STYLE_PULSE = 2
    const val STYLE_GLOW = 3

    private const val FILE = "player"
    private const val KEY_STYLE = "style"

    fun style(context: Context): Int =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_STYLE, STYLE_CLASSIC)

    fun setStyle(context: Context, style: Int) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_STYLE, style).apply()
    }
}
