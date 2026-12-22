package com.example.lockplayer

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView

/** Full-screen remote shown over the lock screen. Controls other apps' sessions only. */
class PlayerActivity : Activity() {

    private lateinit var art: ImageView
    private lateinit var backdrop: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var source: TextView
    private lateinit var seek: SeekBar
    private lateinit var elapsed: TextView
    private lateinit var total: TextView
    private lateinit var play: ImageButton

    private val handler = Handler(Looper.getMainLooper())
    private var dragging = false
    private var durationMs = 0L
    private var lastArt: Bitmap? = null

    /** After a seek, hold the thumb at the target until the app reports a newer position. */
    private var seekIssuedAt = 0L

    private val hubListener: () -> Unit = { render() }

    private val ticker = object : Runnable {
        override fun run() {
            updatePosition()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        setContentView(R.layout.activity_player)

        art = findViewById(R.id.art)
        backdrop = findViewById(R.id.backdrop)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            backdrop.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }
        title = findViewById(R.id.title)
        artist = findViewById(R.id.artist)
        source = findViewById(R.id.source)
        seek = findViewById(R.id.seek)
        elapsed = findViewById(R.id.elapsed)
        total = findViewById(R.id.total)
        play = findViewById(R.id.play)

        findViewById<View>(R.id.close).setOnClickListener { closeByUser() }
        findViewById<View>(R.id.prev).setOnClickListener {
            MediaHub.current?.transportControls?.skipToPrevious()
        }
        findViewById<View>(R.id.next).setOnClickListener {
            MediaHub.current?.transportControls?.skipToNext()
        }
        play.setOnClickListener {
            val c = MediaHub.current ?: return@setOnClickListener
            if (MediaHub.isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) elapsed.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                val c = MediaHub.current ?: return
                seekIssuedAt = SystemClock.elapsedRealtime()
                c.transportControls.seekTo(bar.progress.toLong())
            }
        })
    }

    override fun onStart() {
        super.onStart()
        MediaHub.playerShowing = true
        MediaHub.addListener(hubListener)
        render()
        handler.post(ticker)
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        MediaHub.removeListener(hubListener)
        MediaHub.playerShowing = false
        super.onStop()
    }

    @Deprecated("Back closes the player the same way the close button does.")
    override fun onBackPressed() {
        closeByUser()
    }

    private fun closeByUser() {
        MediaHub.suppressedUntilScreenOn = true
        finish()
    }

    private fun render() {
        val c = MediaHub.current
        val meta = c?.metadata

        val t = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        title.text = when {
            c == null -> getString(R.string.nothing_playing)
            t.isNullOrBlank() -> getString(R.string.unknown_title)
            else -> t
        }
        artist.text = if (c == null) {
            getString(R.string.nothing_playing_hint)
        } else {
            meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: ""
        }
        source.text = c?.let { appLabel(it) } ?: ""

        val bmp = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bmp !== lastArt || bmp == null) {
            lastArt = bmp
            if (bmp != null) {
                art.setImageBitmap(bmp)
                backdrop.setImageBitmap(softBackdrop(bmp))
            } else {
                art.setImageResource(R.drawable.art_placeholder)
                backdrop.setImageDrawable(null)
            }
        }

        val playing = MediaHub.isPlaying(c)
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)

        durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L
        val canSeek = c != null && durationMs > 0 &&
            ((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L
        if (durationMs > 0) {
            seek.max = durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            total.text = formatTime(durationMs)
        } else {
            seek.max = 1
            total.text = "--:--"
        }
        seek.isEnabled = canSeek
        seek.alpha = if (canSeek) 1f else 0.4f
        if (!canSeek) dragging = false

        updatePosition()
    }

    private fun updatePosition() {
        if (dragging) return
        val c = MediaHub.current
        val state = c?.playbackState
        if (state == null) {
            seek.progress = 0
            elapsed.text = formatTime(0)
            return
        }
        // Hold the thumb where the user dropped it until the app reports a newer position.
        if (seekIssuedAt != 0L) {
            val waited = SystemClock.elapsedRealtime() - seekIssuedAt
            if (state.lastPositionUpdateTime < seekIssuedAt && waited < SEEK_HOLD_MS) return
            seekIssuedAt = 0L
        }
        val pos = currentPosition(state)
        if (durationMs > 0) seek.progress = pos.coerceAtMost(durationMs).toInt()
        elapsed.text = formatTime(pos)
    }

    private fun currentPosition(state: PlaybackState): Long {
        var pos = state.position
        if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0) {
            val delta = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            pos += (delta * state.playbackSpeed).toLong()
        }
        if (durationMs > 0) pos = pos.coerceAtMost(durationMs)
        return pos.coerceAtLeast(0)
    }

    /** A tiny copy of the art: cheap to draw, and already soft when scaled up. */
    private fun softBackdrop(src: Bitmap): Bitmap {
        val w = 48
        val h = (w * src.height / src.width.coerceAtLeast(1)).coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun appLabel(c: MediaController): String = try {
        val info = packageManager.getApplicationInfo(c.packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (e: Exception) {
        c.packageName
    }

    companion object {
        private const val TICK_MS = 500L
        private const val SEEK_HOLD_MS = 1500L

        fun formatTime(ms: Long): String {
            val totalSec = ms / 1000
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
