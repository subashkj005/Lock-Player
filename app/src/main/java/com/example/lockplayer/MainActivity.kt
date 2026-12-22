package com.example.lockplayer

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.View
import android.widget.ImageView
import android.widget.TextView

/** Setup screen: permission status and shortcuts to the right settings pages. */
class MainActivity : Activity() {

    private lateinit var notifStatus: TextView
    private lateinit var overlayStatus: TextView
    private lateinit var serviceStatus: TextView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        notifStatus = findViewById(R.id.notif_status)
        overlayStatus = findViewById(R.id.overlay_status)
        serviceStatus = findViewById(R.id.service_status)

        findViewById<View>(R.id.opt_classic).setOnClickListener { chooseStyle(PlayerPrefs.STYLE_CLASSIC) }
        findViewById<View>(R.id.opt_pulse).setOnClickListener { chooseStyle(PlayerPrefs.STYLE_PULSE) }
        findViewById<View>(R.id.opt_glow).setOnClickListener { chooseStyle(PlayerPrefs.STYLE_GLOW) }
        showStyle()

        findViewById<View>(R.id.notif_button).setOnClickListener {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<View>(R.id.overlay_button).setOnClickListener {
            open(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            )
        }
        findViewById<View>(R.id.miui_perms_button).setOnClickListener {
            // MIUI's "Other permissions" page (lock screen, background pop-ups); falls back to app info.
            open(
                Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity",
                    )
                    .putExtra("extra_pkgname", packageName),
                Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", packageName),
                appInfoIntent(),
            )
        }
        findViewById<View>(R.id.app_info_button).setOnClickListener { open(appInfoIntent()) }
        findViewById<View>(R.id.open_player_button).setOnClickListener {
            MediaHub.suppressedUntilScreenOn = false
            startActivity(Intent(this, PlayerActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val access = hasNotificationAccess()
        // MIUI sometimes leaves the listener unbound even though access is on: ask for a rebind.
        if (access && !MediaHub.listenerConnected) {
            NotificationListenerService.requestRebind(
                ComponentName(this, MediaListenerService::class.java)
            )
        }
        refreshStatus()
        handler.postDelayed({ refreshStatus() }, 1500)
    }

    override fun onPause() {
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun chooseStyle(style: Int) {
        PlayerPrefs.setStyle(this, style)
        showStyle()
    }

    private fun showStyle() {
        val chosen = PlayerPrefs.style(this)
        val options = listOf(
            Triple(PlayerPrefs.STYLE_CLASSIC, R.id.opt_classic, R.id.radio_classic),
            Triple(PlayerPrefs.STYLE_PULSE, R.id.opt_pulse, R.id.radio_pulse),
            Triple(PlayerPrefs.STYLE_GLOW, R.id.opt_glow, R.id.radio_glow),
        )
        for ((style, card, radio) in options) {
            val on = style == chosen
            findViewById<View>(card).setBackgroundResource(if (on) R.drawable.bg_option_selected else R.drawable.bg_option)
            findViewById<ImageView>(radio).setImageResource(if (on) R.drawable.radio_on else R.drawable.radio_off)
        }
    }

    private fun refreshStatus() {
        setStatus(notifStatus, hasNotificationAccess(), R.string.granted, R.string.not_granted)
        setStatus(overlayStatus, Settings.canDrawOverlays(this), R.string.granted, R.string.not_granted)
        setStatus(serviceStatus, MediaHub.listenerConnected, R.string.connected, R.string.not_connected)
    }

    private fun setStatus(view: TextView, ok: Boolean, okText: Int, badText: Int) {
        view.setText(if (ok) okText else badText)
        view.setTextColor(getColor(if (ok) R.color.ok else R.color.bad))
        view.setBackgroundResource(if (ok) R.drawable.bg_pill_ok else R.drawable.bg_pill_bad)
    }

    private fun hasNotificationAccess(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?: return false
        return flat.split(':').any {
            ComponentName.unflattenFromString(it)?.packageName == packageName
        }
    }

    private fun appInfoIntent() =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    /** Starts the first intent that resolves. */
    private fun open(vararg intents: Intent) {
        for (i in intents) {
            try {
                startActivity(i)
                return
            } catch (e: Exception) {
            }
        }
    }
}
