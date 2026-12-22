package com.example.lockplayer

import android.content.Context

/** Player settings, stored only on this phone. */
object PlayerPrefs {
    const val STYLE_CLASSIC = 1
    const val STYLE_PULSE = 2
    const val STYLE_GLOW = 3

    private const val FILE = "player"
    private const val KEY_STYLE = "style"
    private const val KEY_NOTIFS = "notifs_on"
    private const val KEY_NOTIF_APPS = "notif_apps"

    /** Calls, chats, SMS and payments; only the ones installed matter. */
    val DEFAULT_NOTIF_APPS = setOf(
        "com.google.android.dialer", "com.android.incallui", "com.android.server.telecom",
        "com.whatsapp", "com.whatsapp.w4b", "com.Slack",
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm",
        "com.google.android.apps.messaging", "com.android.mms",
    )

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun style(context: Context): Int = sp(context).getInt(KEY_STYLE, STYLE_CLASSIC)

    fun setStyle(context: Context, style: Int) {
        sp(context).edit().putInt(KEY_STYLE, style).apply()
    }

    fun notifsOn(context: Context): Boolean = sp(context).getBoolean(KEY_NOTIFS, true)

    fun setNotifsOn(context: Context, on: Boolean) {
        sp(context).edit().putBoolean(KEY_NOTIFS, on).apply()
    }

    fun notifApps(context: Context): Set<String> =
        sp(context).getStringSet(KEY_NOTIF_APPS, null)?.toSet() ?: DEFAULT_NOTIF_APPS

    fun setNotifApps(context: Context, apps: Set<String>) {
        sp(context).edit().putStringSet(KEY_NOTIF_APPS, HashSet(apps)).apply()
    }
}
