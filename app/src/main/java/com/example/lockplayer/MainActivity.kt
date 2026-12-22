package com.example.lockplayer

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView

/** Setup screen: permission status and shortcuts to the right settings pages. */
class MainActivity : Activity() {

    private lateinit var notifStatus: TextView
    private lateinit var overlayStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        notifStatus = findViewById(R.id.notif_status)
        overlayStatus = findViewById(R.id.overlay_status)

        findViewById<Button>(R.id.notif_button).setOnClickListener {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.overlay_button).setOnClickListener {
            open(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            )
        }
        findViewById<Button>(R.id.miui_perms_button).setOnClickListener {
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
        findViewById<Button>(R.id.app_info_button).setOnClickListener { open(appInfoIntent()) }
        findViewById<Button>(R.id.open_player_button).setOnClickListener {
            MediaHub.suppressedUntilScreenOn = false
            startActivity(Intent(this, PlayerActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        setStatus(notifStatus, hasNotificationAccess())
        setStatus(overlayStatus, Settings.canDrawOverlays(this))
    }

    private fun setStatus(view: TextView, granted: Boolean) {
        view.setText(if (granted) R.string.granted else R.string.not_granted)
        view.setTextColor(getColor(if (granted) R.color.ok else R.color.bad))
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
