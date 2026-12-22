package com.example.lockplayer

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView

/**
 * Full-screen remote shown over the lock screen. Controls other apps' sessions only.
 * Two styles share this activity: Classic (blurred art, white controls) and
 * Pulse (album colours, wave timeline). The palette button switches between them.
 */
class PlayerActivity : Activity() {

    private var style = PlayerPrefs.STYLE_CLASSIC

    private lateinit var root: View
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var source: TextView
    private lateinit var elapsed: TextView
    private lateinit var total: TextView
    private lateinit var play: ImageButton
    private lateinit var prev: ImageButton
    private lateinit var next: ImageButton
    private lateinit var palette: ImageButton
    private lateinit var close: ImageButton

    // Classic only
    private var backdrop: ImageView? = null
    private var seek: SeekBar? = null

    // Pulse only
    private var pulse: PulseTimelineView? = null
    private var panel: View? = null
    private var chip: View? = null

    private var sheet: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private var dragging = false
    private var durationMs = 0L
    private var lastArt: Bitmap? = null
    private var artApplied = false

    private var colors = ArtPalette.DEFAULT
    private var colorAnim: ValueAnimator? = null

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
        style = PlayerPrefs.style(this)
        buildUi()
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

    override fun onDestroy() {
        colorAnim?.cancel()
        super.onDestroy()
    }

    @Deprecated("Back closes the style sheet, or the player like the close button does.")
    override fun onBackPressed() {
        if (sheet != null) hideSheet() else closeByUser()
    }

    private fun closeByUser() {
        MediaHub.suppressedUntilScreenOn = true
        finish()
    }

    // ---------------------------------------------------------------- UI setup

    private fun buildUi() {
        val pulseStyle = style == PlayerPrefs.STYLE_PULSE
        setContentView(if (pulseStyle) R.layout.activity_player_pulse else R.layout.activity_player)
        sheet = null
        dragging = false
        artApplied = false
        lastArt = null

        root = findViewById(R.id.root)
        art = findViewById(R.id.art)
        title = findViewById(R.id.title)
        artist = findViewById(R.id.artist)
        source = findViewById(R.id.source)
        elapsed = findViewById(R.id.elapsed)
        total = findViewById(R.id.total)
        play = findViewById(R.id.play)
        prev = findViewById(R.id.prev)
        next = findViewById(R.id.next)
        palette = findViewById(R.id.palette)
        close = findViewById(R.id.close)
        backdrop = findViewById(R.id.backdrop)
        seek = findViewById(R.id.seek)
        pulse = findViewById(R.id.pulse)
        panel = findViewById(R.id.panel)
        chip = findViewById(R.id.chip)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            backdrop?.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }

        close.setOnClickListener { closeByUser() }
        palette.setOnClickListener { showSheet() }
        prev.setOnClickListener { MediaHub.current?.transportControls?.skipToPrevious() }
        next.setOnClickListener { MediaHub.current?.transportControls?.skipToNext() }
        play.setOnClickListener {
            val c = MediaHub.current ?: return@setOnClickListener
            if (MediaHub.isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
        }

        seek?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) elapsed.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                seekTo(bar.progress.toLong())
            }
        })

        pulse?.listener = object : PulseTimelineView.Listener {
            override fun onSeekStart() {
                dragging = true
            }

            override fun onSeekMove(positionMs: Long) {
                elapsed.text = formatTime(positionMs)
            }

            override fun onSeekEnd(positionMs: Long) {
                dragging = false
                seekTo(positionMs)
            }
        }

        if (pulseStyle) applyColors(colors)
        render()
    }

    private fun seekTo(ms: Long) {
        val c = MediaHub.current ?: return
        seekIssuedAt = SystemClock.elapsedRealtime()
        c.transportControls.seekTo(ms)
    }

    // ---------------------------------------------------------------- Rendering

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
        if (!artApplied || bmp !== lastArt) {
            artApplied = true
            lastArt = bmp
            if (bmp != null) art.setImageBitmap(bmp) else art.setImageResource(R.drawable.art_placeholder)
            backdrop?.let { b ->
                if (bmp != null) b.setImageBitmap(softBackdrop(bmp)) else b.setImageDrawable(null)
            }
            if (style == PlayerPrefs.STYLE_PULSE) animateColors(ArtPalette.from(bmp))
        }

        val playing = MediaHub.isPlaying(c)
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        pulse?.playing = playing

        durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L
        val canSeek = c != null && durationMs > 0 &&
            ((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L
        total.text = if (durationMs > 0) formatTime(durationMs) else "--:--"

        seek?.let { s ->
            s.max = if (durationMs > 0) durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 1
            s.isEnabled = canSeek
            s.alpha = if (canSeek) 1f else 0.4f
        }
        pulse?.let { p ->
            p.durationMs = durationMs
            p.isEnabled = canSeek
        }
        if (!canSeek) dragging = false

        updatePosition()
    }

    private fun updatePosition() {
        if (dragging) return
        val state = MediaHub.current?.playbackState
        if (state == null) {
            seek?.progress = 0
            pulse?.positionMs = 0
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
        if (durationMs > 0) seek?.progress = pos.coerceAtMost(durationMs).toInt()
        pulse?.positionMs = pos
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

    // ---------------------------------------------------------------- Pulse colours

    private fun animateColors(target: ArtPalette) {
        colorAnim?.cancel()
        val from = colors
        if (from == target) {
            applyColors(target)
            return
        }
        val ev = ArgbEvaluator()
        fun mix(a: Int, b: Int, f: Float) = ev.evaluate(f, a, b) as Int
        colorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 450
            addUpdateListener {
                val f = it.animatedValue as Float
                applyColors(
                    ArtPalette(
                        mix(from.top, target.top, f),
                        mix(from.mid, target.mid, f),
                        mix(from.bottom, target.bottom, f),
                        mix(from.accent, target.accent, f),
                        mix(from.onSurface, target.onSurface, f),
                    )
                )
            }
            start()
        }
    }

    private fun applyColors(p: ArtPalette) {
        colors = p
        if (style != PlayerPrefs.STYLE_PULSE) return
        val d = resources.displayMetrics.density

        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.top, p.mid, p.bottom)
        )
        window.navigationBarColor = p.bottom
        panel?.background = rounded(alpha(p.accent, 0.10f), 28f * d)
        chip?.background = rounded(alpha(p.accent, 0.14f), 999f * d)

        val ripple = ColorStateList.valueOf(alpha(p.onSurface, 0.25f))
        prev.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        next.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        palette.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        close.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        play.background = RippleDrawable(
            ColorStateList.valueOf(alpha(p.mid, 0.25f)), rounded(p.accent, 28f * d), null
        )

        val light = ColorStateList.valueOf(p.onSurface)
        prev.imageTintList = light
        next.imageTintList = light
        palette.imageTintList = light
        close.imageTintList = light
        play.imageTintList = ColorStateList.valueOf(p.mid)

        title.setTextColor(p.onSurface)
        source.setTextColor(p.onSurface)
        val dim = alpha(p.onSurface, 0.70f)
        artist.setTextColor(dim)
        elapsed.setTextColor(dim)
        total.setTextColor(dim)

        pulse?.accent = p.accent
        pulse?.trackColor = alpha(p.onSurface, 0.25f)
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(color)
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun alpha(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or ((a * 255).toInt().coerceIn(0, 255) shl 24)

    // ---------------------------------------------------------------- Style sheet

    private fun showSheet() {
        if (sheet != null) return
        val content = findViewById<FrameLayout>(android.R.id.content)
        val v = LayoutInflater.from(this).inflate(R.layout.style_sheet, content, false)
        content.addView(v, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        sheet = v

        val classic = v.findViewById<View>(R.id.opt_classic)
        val pulseOpt = v.findViewById<View>(R.id.opt_pulse)
        val isPulse = style == PlayerPrefs.STYLE_PULSE
        classic.setBackgroundResource(if (isPulse) R.drawable.bg_option else R.drawable.bg_option_selected)
        pulseOpt.setBackgroundResource(if (isPulse) R.drawable.bg_option_selected else R.drawable.bg_option)
        v.findViewById<ImageView>(R.id.radio_classic)
            .setImageResource(if (isPulse) R.drawable.radio_off else R.drawable.radio_on)
        v.findViewById<ImageView>(R.id.radio_pulse)
            .setImageResource(if (isPulse) R.drawable.radio_on else R.drawable.radio_off)

        classic.setOnClickListener { chooseStyle(PlayerPrefs.STYLE_CLASSIC) }
        pulseOpt.setOnClickListener { chooseStyle(PlayerPrefs.STYLE_PULSE) }
        v.findViewById<View>(R.id.sheet_scrim).setOnClickListener { hideSheet() }

        val card = v.findViewById<View>(R.id.sheet)
        val scrim = v.findViewById<View>(R.id.sheet_scrim)
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(200).start()
        card.post {
            card.translationY = card.height.toFloat()
            card.animate().translationY(0f).setDuration(240).start()
        }
    }

    private fun hideSheet() {
        val v = sheet ?: return
        sheet = null
        val card = v.findViewById<View>(R.id.sheet)
        v.findViewById<View>(R.id.sheet_scrim).animate().alpha(0f).setDuration(180).start()
        card.animate().translationY(card.height.toFloat()).setDuration(200).withEndAction {
            (v.parent as? ViewGroup)?.removeView(v)
        }.start()
    }

    private fun chooseStyle(newStyle: Int) {
        if (newStyle == style) {
            hideSheet()
            return
        }
        style = newStyle
        PlayerPrefs.setStyle(this, newStyle)
        colorAnim?.cancel()
        if (newStyle == PlayerPrefs.STYLE_CLASSIC) window.navigationBarColor = getColor(R.color.bg)
        buildUi()
    }

    // ---------------------------------------------------------------- Helpers

    /** A tiny copy of the art: cheap to draw, and already soft when scaled up. */
    private fun softBackdrop(src: Bitmap): Bitmap {
        val w = 48
        val h = (w * src.height / src.width.coerceAtLeast(1)).coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun appLabel(c: MediaController): String = try {
        @Suppress("DEPRECATION")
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
