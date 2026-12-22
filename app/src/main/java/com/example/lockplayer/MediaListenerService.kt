package com.example.lockplayer

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService

/**
 * Exists only so the system lets us call [MediaSessionManager.getActiveSessions].
 * It does not override onNotificationPosted/Removed and never reads, stores,
 * dismisses or modifies notifications.
 */
class MediaListenerService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var sessionManager: MediaSessionManager? = null
    private var connected = false
    private var receiverRegistered = false

    /** Controllers we follow, in the system's priority order. */
    private val tracked = LinkedHashMap<MediaSession.Token, Tracked>()

    private class Tracked(
        val controller: MediaController,
        val callback: MediaController.Callback,
        var wasPlaying: Boolean,
    )

    private val component by lazy { ComponentName(this, MediaListenerService::class.java) }

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list ->
            updateSessions(list ?: emptyList(), initial = false)
        }

    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var wasInCall = false

    /** When a call ends, show the player again if music is playing (or was just paused). */
    private fun onAudioModeChanged() {
        val inCall = CallState.inCall(this)
        if (wasInCall && !inCall) {
            handler.postDelayed({ maybeOpenPlayer(allowRecentlyPaused = true) }, 1000)
        }
        wasInCall = inCall
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                MediaHub.suppressedUntilScreenOn = false
                // Give the keyguard a moment to settle on MIUI.
                handler.postDelayed({ maybeOpenPlayer(allowRecentlyPaused = true) }, 300)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (connected) return
        connected = true
        MediaHub.listenerConnected = true
        val msm = getSystemService(MediaSessionManager::class.java)
        sessionManager = msm
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
            updateSessions(msm.getActiveSessions(component), initial = true)
        } catch (e: SecurityException) {
            // Notification access was revoked between bind and now.
        }
        if (!receiverRegistered) {
            registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
            receiverRegistered = true
        }
        wasInCall = CallState.inCall(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && modeListener == null) {
            val l = AudioManager.OnModeChangedListener { handler.post { onAudioModeChanged() } }
            getSystemService(AudioManager::class.java).addOnModeChangedListener(mainExecutor, l)
            modeListener = l
        }
    }

    override fun onListenerDisconnected() {
        teardown()
        super.onListenerDisconnected()
        requestRebind(component)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modeListener?.let { getSystemService(AudioManager::class.java).removeOnModeChangedListener(it) }
        }
        modeListener = null
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: IllegalArgumentException) {
            }
            receiverRegistered = false
        }
        if (!connected) return
        connected = false
        MediaHub.listenerConnected = false
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (e: Exception) {
        }
        tracked.values.forEach { it.controller.unregisterCallback(it.callback) }
        tracked.clear()
        handler.removeCallbacksAndMessages(null)
        MediaHub.setCurrent(null)
    }

    private fun updateSessions(list: List<MediaController>, initial: Boolean) {
        val tokens = list.map { it.sessionToken }.toSet()

        // Drop sessions that went away.
        val gone = tracked.keys.filter { it !in tokens }
        gone.forEach { token ->
            tracked.remove(token)?.let { it.controller.unregisterCallback(it.callback) }
        }

        // Rebuild in the new priority order, keeping the controllers we already follow.
        var newlyPlaying = false
        val ordered = LinkedHashMap<MediaSession.Token, Tracked>()
        for (c in list) {
            val token = c.sessionToken
            val existing = tracked[token]
            if (existing != null) {
                ordered[token] = existing
            } else {
                val playing = MediaHub.isPlaying(c)
                val t = Tracked(c, makeCallback(token), playing)
                c.registerCallback(t.callback, handler)
                ordered[token] = t
                if (playing && !initial) newlyPlaying = true
            }
        }
        tracked.clear()
        tracked.putAll(ordered)

        pickCurrent()
        if (newlyPlaying) maybeOpenPlayer()
    }

    private fun makeCallback(token: MediaSession.Token) = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val t = tracked[token] ?: return
            val playing = state?.state == PlaybackState.STATE_PLAYING
            val started = playing && !t.wasPlaying
            if (!playing && t.wasPlaying) MediaHub.lastPausedAt = SystemClock.elapsedRealtime()
            t.wasPlaying = playing
            pickCurrent()
            if (started) maybeOpenPlayer()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pickCurrent()
        }

        override fun onSessionDestroyed() {
            tracked.remove(token)?.let { it.controller.unregisterCallback(it.callback) }
            pickCurrent()
        }
    }

    /** Prefer a playing session; otherwise keep the current one if still active; else the top one. */
    private fun pickCurrent() {
        val controllers = tracked.values.map { it.controller }
        val playing = controllers.firstOrNull { MediaHub.isPlaying(it) }
        val cur = MediaHub.current
        val keep = cur?.let { c -> controllers.firstOrNull { it.sessionToken == c.sessionToken } }
        MediaHub.setCurrent(playing ?: keep ?: controllers.firstOrNull())
    }

    /**
     * Opens the player over the lock screen when music is playing. On screen-on it also
     * opens for music paused within the last [RECENT_PAUSE_MS], so it can be resumed.
     */
    private fun maybeOpenPlayer(allowRecentlyPaused: Boolean = false) {
        if (!connected) return
        if (MediaHub.suppressedUntilScreenOn || MediaHub.playerShowing) return
        // A ringing or active call always wins: never cover the call screen.
        if (CallState.inCall(this)) return
        val cur = MediaHub.current ?: return
        val recentlyPaused = allowRecentlyPaused &&
            cur.playbackState?.state == PlaybackState.STATE_PAUSED &&
            MediaHub.lastPausedAt != 0L &&
            SystemClock.elapsedRealtime() - MediaHub.lastPausedAt < RECENT_PAUSE_MS
        if (!MediaHub.isPlaying(cur) && !recentlyPaused) return
        val km = getSystemService(KeyguardManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        if (!km.isKeyguardLocked || !pm.isInteractive) return
        try {
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (e: Exception) {
            // Background start blocked (missing overlay / MIUI pop-up permission).
        }
    }

    companion object {
        private const val RECENT_PAUSE_MS = 30 * 60 * 1000L
    }
}
