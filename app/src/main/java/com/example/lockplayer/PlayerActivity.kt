package com.example.lockplayer

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.KeyguardManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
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
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView

/**
 * Full-screen remote shown over the lock screen. Controls other apps' sessions only.
 * Three styles share this activity: Classic (blurred art, white controls), Pulse (album
 * colours, glowing band timeline) and Glow (clock, round play button, smooth band).
 * The style is chosen on the setup screen.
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
    private lateinit var wakeBanner: TextView
    private lateinit var close: ImageButton

    // Classic only
    private var backdrop: ImageView? = null
    private var seek: SeekBar? = null

    // Pulse only
    private var pulse: PulseTimelineView? = null
    private var panel: View? = null
    private var chip: View? = null

    // Glow only
    private var notifs: NotifStack? = null

    /** Set when play was tapped; if playback hasn't started by then, the app is asleep. */
    private val wakeCheck = Runnable { checkStillAsleep() }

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

    /** Classic: moves the SeekBar thumb every frame so it glides instead of jumping. */
    private val smoothSeek = object : Runnable {
        override fun run() {
            val s = seek ?: return
            val state = MediaHub.current?.playbackState
            if (!dragging && seekIssuedAt == 0L && durationMs > 0 &&
                state?.state == PlaybackState.STATE_PLAYING
            ) {
                s.progress = currentPosition(state).coerceAtMost(durationMs).toInt()
            }
            s.postOnAnimation(this)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (CallState.inCall(this@PlayerActivity)) {
                stepAsideForCall()
                return
            }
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Draw under the notch instead of leaving a black bar; content is padded below.
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        // Let our views extend under the notch too (otherwise the decor insets them and the
        // window background shows as a black strip); applyCutoutPadding() adds the offset back.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }
        style = PlayerPrefs.style(this)
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        // A ringing or active call always wins: let the call screen show instead.
        if (CallState.inCall(this)) {
            stepAsideForCall()
            return
        }
        val chosen = PlayerPrefs.style(this)
        if (chosen != style) {
            style = chosen
            colorAnim?.cancel()
            if (chosen == PlayerPrefs.STYLE_CLASSIC) window.navigationBarColor = getColor(R.color.bg)
            buildUi()
        }
        MediaHub.playerShowing = true
        MediaHub.addListener(hubListener)
        render()
        notifs?.attach()
        handler.post(ticker)
        seek?.postOnAnimation(smoothSeek)
    }

    override fun onStop() {
        if (!::wakeBanner.isInitialized) {
            super.onStop()
            return
        }
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(wakeCheck)
        seek?.removeCallbacks(smoothSeek)
        notifs?.detach()
        wakeBanner.visibility = View.GONE
        MediaHub.removeListener(hubListener)
        MediaHub.playerShowing = false
        super.onStop()
    }

    override fun onDestroy() {
        colorAnim?.cancel()
        super.onDestroy()
    }

    @Deprecated("Back closes the player the same way the close button does.")
    override fun onBackPressed() {
        closeByUser()
    }

    /**
     * The window draws under the notch; push the content (and Glow's close button) down by
     * the notch height so nothing sits under the camera.
     */
    private fun applyCutoutPadding() {
        val content = findViewById<View>(R.id.content) ?: return
        val baseTop = content.paddingTop
        val closeLp = if (style == PlayerPrefs.STYLE_GLOW) {
            close.layoutParams as? ViewGroup.MarginLayoutParams
        } else {
            null
        }
        val baseCloseTop = closeLp?.topMargin ?: 0
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                insets.displayCutout?.safeInsetTop ?: 0
            } else {
                0
            }
            content.setPadding(content.paddingLeft, baseTop + top, content.paddingRight, content.paddingBottom)
            closeLp?.let {
                it.topMargin = baseCloseTop + top
                close.layoutParams = it
            }
            insets
        }
        root.requestApplyInsets()
    }

    /** Not a user close: the player may come back when the call ends. */
    private fun stepAsideForCall() {
        finish()
    }

    private fun closeByUser() {
        MediaHub.suppressedUntilScreenOn = true
        finish()
    }

    // ---------------------------------------------------------------- UI setup

    private fun buildUi() {
        val themed = style != PlayerPrefs.STYLE_CLASSIC
        setContentView(
            when (style) {
                PlayerPrefs.STYLE_PULSE -> R.layout.activity_player_pulse
                PlayerPrefs.STYLE_GLOW -> R.layout.activity_player_glow
                else -> R.layout.activity_player
            }
        )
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
        wakeBanner = findViewById(R.id.wake_banner)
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
        wakeBanner.setOnClickListener { wakeApp() }
        prev.setOnClickListener { MediaHub.current?.transportControls?.skipToPrevious() }
        next.setOnClickListener { MediaHub.current?.transportControls?.skipToNext() }
        play.setOnClickListener {
            val c = MediaHub.current ?: return@setOnClickListener
            if (MediaHub.isPlaying(c)) {
                c.transportControls.pause()
            } else {
                c.transportControls.play()
                handler.removeCallbacks(wakeCheck)
                handler.postDelayed(wakeCheck, WAKE_CHECK_MS)
            }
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

        applyCutoutPadding()
        notifs?.detach()
        notifs = findViewById<ViewGroup>(R.id.notif_overlay)?.let { ov ->
            NotifStack(this, ov, art) { item -> openNotification(item) }
        }
        pulse?.smooth = true
        pulse?.softEnergy = style == PlayerPrefs.STYLE_GLOW
        if (themed) applyColors(colors)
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
            if (style != PlayerPrefs.STYLE_CLASSIC) animateColors(ArtPalette.from(bmp))
        }

        val playing = MediaHub.isPlaying(c)
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        pulse?.playing = playing
        pulse?.setTrack(if (c == null) "" else "${c.packageName}|${title.text}|${artist.text}")
        if (playing || c == null) {
            handler.removeCallbacks(wakeCheck)
            wakeBanner.visibility = View.GONE
        }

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
        pulse?.setAnchor(
            if (state.state == PlaybackState.STATE_PLAYING) state.position else pos,
            state.lastPositionUpdateTime,
            state.playbackSpeed,
        )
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
        if (style == PlayerPrefs.STYLE_CLASSIC) return
        val glow = style == PlayerPrefs.STYLE_GLOW
        val d = resources.displayMetrics.density

        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.top, p.mid, p.bottom)
        )
        window.navigationBarColor = p.bottom
        panel?.background = if (glow) {
            // Solid card so its shadow shows: the mid colour lifted a little toward the accent.
            rounded(blendOpaque(p.mid, p.accent, 0.16f), 28f * d)
        } else {
            rounded(alpha(p.accent, 0.10f), 28f * d)
        }
        chip?.background = rounded(alpha(p.accent, 0.14f), 999f * d)

        val ripple = ColorStateList.valueOf(alpha(p.onSurface, 0.25f))
        // Glow: plain prev/next icons (ripple only), like the reference.
        val sideFill = if (glow) null else oval(alpha(p.accent, 0.14f))
        prev.background = RippleDrawable(ripple, sideFill, if (glow) oval(Color.WHITE) else null)
        next.background = RippleDrawable(ripple, sideFill, if (glow) oval(Color.WHITE) else null)
        wakeBanner.background = RippleDrawable(ripple, rounded(alpha(p.accent, 0.18f), 999f * d), null)
        wakeBanner.setTextColor(p.onSurface)
        close.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        play.background = RippleDrawable(
            ColorStateList.valueOf(alpha(p.mid, 0.25f)),
            if (glow) oval(blendOpaque(p.onSurface, p.accent, 0.25f)) else rounded(p.accent, 28f * d),
            null,
        )

        val light = ColorStateList.valueOf(p.onSurface)
        prev.imageTintList = light
        next.imageTintList = light
        close.imageTintList = light
        play.imageTintList = ColorStateList.valueOf(p.mid)

        title.setTextColor(p.onSurface)
        val clockColor = alpha(p.onSurface, 0.92f)
        findViewById<TextView>(R.id.clock_hours)?.setTextColor(clockColor)
        findViewById<TextView>(R.id.clock_minutes)?.setTextColor(clockColor)
        findViewById<ColonView>(R.id.clock_colon)?.color = clockColor
        findViewById<TextView>(R.id.date)?.setTextColor(alpha(p.onSurface, 0.78f))
        source.setTextColor(p.onSurface)
        val dim = alpha(p.onSurface, 0.70f)
        artist.setTextColor(dim)
        elapsed.setTextColor(dim)
        total.setTextColor(dim)

        pulse?.accent = p.accent
        pulse?.trackColor = alpha(p.onSurface, 0.25f)
    }

    private fun blendOpaque(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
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

    // ---------------------------------------------------------------- Sleeping apps

    /**
     * Some apps (Brave, Chrome) put a paused web page to sleep after a few minutes and ignore
     * play until they are opened. If play didn't start, offer to open the app.
     */
    private fun checkStillAsleep() {
        val c = MediaHub.current ?: return
        if (MediaHub.isPlaying(c)) return
        wakeBanner.text = getString(R.string.wake_app, appLabel(c))
        wakeBanner.visibility = View.VISIBLE
    }

    private fun wakeApp() {
        val c = MediaHub.current ?: return
        val openApp = {
            try {
                val pi = c.sessionActivity
                if (pi != null) {
                    pi.send()
                } else {
                    packageManager.getLaunchIntentForPackage(c.packageName)?.let { startActivity(it) }
                }
            } catch (e: Exception) {
                packageManager.getLaunchIntentForPackage(c.packageName)?.let { startActivity(it) }
            }
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    openApp()
                }
            })
        } else {
            openApp()
        }
    }

    /** Unlocks (the phone asks for PIN/fingerprint), then opens what the notification points to. */
    private fun openNotification(item: NotifHub.Item) {
        val open = {
            try {
                if (item.intent != null) {
                    item.intent.send()
                } else {
                    packageManager.getLaunchIntentForPackage(item.pkg)?.let { startActivity(it) }
                }
            } catch (e: Exception) {
                packageManager.getLaunchIntentForPackage(item.pkg)?.let { startActivity(it) }
            }
            NotifHub.hide(item.key)
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    open()
                }
            })
        } else {
            open()
        }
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
        private const val WAKE_CHECK_MS = 1500L

        fun formatTime(ms: Long): String {
            val totalSec = ms / 1000
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
