package com.example.lockplayer

import android.content.Context
import android.media.AudioManager

/**
 * Whether a phone or VoIP call is ringing or in progress, read from the audio mode.
 * This needs no permission and covers the phone app as well as calling apps.
 */
object CallState {
    fun inCall(context: Context): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        return when (am.mode) {
            AudioManager.MODE_RINGTONE,
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_CALL_SCREENING -> true
            else -> false
        }
    }
}
