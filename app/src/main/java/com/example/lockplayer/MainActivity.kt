package com.example.lockplayer

import android.app.Activity
import android.app.AlertDialog
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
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

        findViewById<View>(R.id.style_current).setOnClickListener { showPicker(true) }
        val picker = findViewById<View>(R.id.style_picker)
        picker.setOnClickListener { showPicker(false) }
        findViewById<View>(R.id.style_picker_list).setOnClickListener { /* keep taps inside */ }
        findViewById<View>(R.id.style_picker_close).setOnClickListener { showPicker(false) }
        for (o in styleOptions) {
            val row = findViewById<View>(o.row)
            row.findViewById<ImageView>(R.id.s_preview).setImageResource(o.preview)
            row.findViewById<TextView>(R.id.s_name).setText(o.name)
            row.findViewById<TextView>(R.id.s_desc).setText(o.desc)
            row.setOnClickListener { chooseStyle(o.style) }
        }
        showStyle()

        findViewById<View>(R.id.notifs_toggle).setOnClickListener {
            PlayerPrefs.setNotifsOn(this, !PlayerPrefs.notifsOn(this))
            showNotifSettings()
            rebindListener()
        }
        findViewById<View>(R.id.notifs_choose).setOnClickListener { chooseNotifApps() }
        showNotifSettings()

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

    private class StyleOption(val style: Int, val row: Int, val preview: Int, val name: Int, val desc: Int)

    private val styleOptions = listOf(
        StyleOption(PlayerPrefs.STYLE_CLASSIC, R.id.pick_classic, R.drawable.preview_classic, R.string.style_classic, R.string.style_classic_desc),
        StyleOption(PlayerPrefs.STYLE_PULSE, R.id.pick_pulse, R.drawable.preview_pulse, R.string.style_pulse, R.string.style_pulse_desc),
        StyleOption(PlayerPrefs.STYLE_GLOW, R.id.pick_glow, R.drawable.preview_glow, R.string.style_glow, R.string.style_glow_desc),
    )

    private fun chooseStyle(style: Int) {
        PlayerPrefs.setStyle(this, style)
        showStyle()
        // Let the highlight show for a moment, then close.
        handler.postDelayed({ showPicker(false) }, 220)
    }

    private fun showStyle() {
        val chosen = PlayerPrefs.style(this)
        for (o in styleOptions) {
            val on = o.style == chosen
            val row = findViewById<View>(o.row)
            row.setBackgroundResource(if (on) R.drawable.bg_option_selected else R.drawable.bg_option)
            row.findViewById<ImageView>(R.id.s_radio).setImageResource(if (on) R.drawable.radio_on else R.drawable.radio_off)
        }
        val cur = styleOptions.firstOrNull { it.style == chosen } ?: styleOptions.first()
        findViewById<ImageView>(R.id.style_current_preview).setImageResource(cur.preview)
        findViewById<TextView>(R.id.style_current_name).setText(cur.name)
        findViewById<TextView>(R.id.style_current_desc).setText(cur.desc)
    }

    /** Blurs the settings behind the picker (Android 12+) and fades the picker in or out. */
    private fun showPicker(show: Boolean) {
        val picker = findViewById<View>(R.id.style_picker)
        val scroll = findViewById<View>(R.id.main_scroll)
        if (show == (picker.visibility == View.VISIBLE && picker.alpha > 0.5f)) return
        picker.animate().cancel()
        if (show) {
            picker.alpha = 0f
            picker.visibility = View.VISIBLE
            picker.animate().alpha(1f).setDuration(200).start()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val r = 18f * resources.displayMetrics.density
                scroll.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            }
        } else {
            picker.animate().alpha(0f).setDuration(180).withEndAction {
                picker.visibility = View.GONE
            }.start()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) scroll.setRenderEffect(null)
        }
    }

    @Deprecated("Back closes the style picker first.")
    override fun onBackPressed() {
        if (findViewById<View>(R.id.style_picker).visibility == View.VISIBLE) {
            showPicker(false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun showNotifSettings() {
        val on = PlayerPrefs.notifsOn(this)
        setStatus(findViewById(R.id.notifs_toggle), on, R.string.notifs_on, R.string.notifs_off)
        val installed = PlayerPrefs.notifApps(this).filter { isInstalled(it) }
        val names = installed.map { label(it) }.sorted()
        findViewById<TextView>(R.id.notifs_apps).text =
            if (names.isEmpty()) getString(R.string.notifs_apps_count, 0) else names.joinToString(", ")
        findViewById<View>(R.id.notifs_apps).alpha = if (on) 1f else 0.5f
    }

    /** Pick from installed apps that show in the launcher, plus the phone/SMS apps. */
    private fun chooseNotifApps() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val pkgs = (packageManager.queryIntentActivities(launcher, 0).map { it.activityInfo.packageName } +
            PlayerPrefs.DEFAULT_NOTIF_APPS.filter { isInstalled(it) })
            .filter { it != packageName }
            .distinct()
        val apps = pkgs.map { it to label(it) }.sortedBy { it.second.lowercase() }
        val chosen = PlayerPrefs.notifApps(this).toMutableSet()
        val checked = BooleanArray(apps.size) { apps[it].first in chosen }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.notifs_choose)
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, i, on ->
                if (on) chosen.add(apps[i].first) else chosen.remove(apps[i].first)
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Keep defaults that aren't installed, so installing one later just works.
                val keep = PlayerPrefs.notifApps(this).filter { !isInstalled(it) }
                PlayerPrefs.setNotifApps(this, chosen + keep)
                showNotifSettings()
                rebindListener()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Reconnecting the listener reloads the shown notifications with the new choice. */
    private fun rebindListener() {
        val reload = NotifHub.reload
        if (reload != null) {
            reload()
        } else {
            NotificationListenerService.requestRebind(ComponentName(this, MediaListenerService::class.java))
        }
    }

    private fun isInstalled(pkg: String): Boolean = try {
        @Suppress("DEPRECATION")
        packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun label(pkg: String): String = try {
        @Suppress("DEPRECATION")
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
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
