package com.example.lockplayer

import android.media.session.MediaController
import android.media.session.PlaybackState

/**
 * In-process shared state between [MediaListenerService] and [PlayerActivity].
 * Holds nothing but the currently chosen media controller and two UI flags.
 * All access happens on the main thread.
 */
object MediaHub {
    /** The session the player shows and controls. */
    var current: MediaController? = null
        private set

    /** True after the user closes the player; cleared on the next screen-on. */
    var suppressedUntilScreenOn = false

    /** True while the player is started (visible or about to be). */
    var playerShowing = false

    /** elapsedRealtime when music last stopped playing; 0 if never. */
    var lastPausedAt = 0L

    /** True while the system has our notification listener connected. */
    var listenerConnected = false

    private val listeners = LinkedHashSet<() -> Unit>()

    fun setCurrent(controller: MediaController?) {
        current = controller
        notifyChanged()
    }

    fun notifyChanged() {
        listeners.toList().forEach { it() }
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun isPlaying(c: MediaController?): Boolean =
        c?.playbackState?.state == PlaybackState.STATE_PLAYING
}
