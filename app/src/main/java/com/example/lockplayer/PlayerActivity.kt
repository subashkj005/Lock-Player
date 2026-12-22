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
import android.media.AudioManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView

import kotlin.math.abs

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

    // Glow: art swipe, title shine, art cross-fade
    private var shimmer: TitleShimmer? = null
    private var artSwiping = false
    private var artAnim: android.animation.Animator? = null
    private var skipPending = false
    private var artChangedSinceSkip = false
    private var awaitingArt = false
    private val giveUpWaiting = Runnable { stopAwaitingArt() }

    // Volume
    private var volumeBtn: ImageButton? = null
    private var volumePopup: VolumeSliderView? = null
    private val hideVolume = Runnable { showVolume(false) }

    // Swipe up to close
    private var swipeCandidate = false
    private var swiping = false
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeProgress = 0f
    private var swipeAnim: ValueAnimator? = null
    private var swipeTracker: VelocityTracker? = null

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
        shimmer?.start()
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
        shimmer?.stop()
        handler.removeCallbacks(giveUpWaiting)
        handler.removeCallbacks(hideVolume)
        volumePopup?.visibility = View.GONE
        swipeAnim?.cancel()
        if (swiping || swipeProgress > 0f) applySwipe(0f)
        swiping = false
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

    // ---------------------------------------------------------------- Glow: art

    private fun setIfChanged(tv: TextView, text: CharSequence) {
        if (tv.text.toString() != text.toString()) tv.text = text
    }

    /** Default art in the album colours: a soft gradient with a music note. */
    private fun themedPlaceholder(): android.graphics.drawable.Drawable {
        val d = resources.displayMetrics.density
        val size = (300 * d).toInt()
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(blendOpaque(colors.mid, colors.accent, 0.30f), blendOpaque(colors.bottom, colors.mid, 0.5f)),
        ).apply { setSize(size, size) }
        val note = getDrawable(R.drawable.ic_music_note)!!.mutate().apply { setTint(alpha(colors.onSurface, 0.45f)) }
        return android.graphics.drawable.LayerDrawable(arrayOf(bg, note)).apply {
            val n = (96 * d).toInt()
            setLayerSize(1, n, n)
            setLayerGravity(1, Gravity.CENTER)
        }
    }

    /** Centre square of the art, so cross-fading layers never stretch it. */
    private fun squareCrop(b: Bitmap): Bitmap {
        if (b.width == b.height) return b
        val side = minOf(b.width, b.height)
        return Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
    }

    /** Glow: new art (or the default) cross-fades in smoothly instead of popping. */
    private fun showGlowArt(bmp: Bitmap?) {
        if (skipPending) artChangedSinceSkip = true
        if (awaitingArt) {
            awaitingArt = false
            handler.removeCallbacks(giveUpWaiting)
        }
        val next = if (bmp != null) {
            android.graphics.drawable.BitmapDrawable(resources, squareCrop(bmp))
        } else {
            themedPlaceholder()
        }
        val cur = art.drawable
        if (cur == null || !artFadeAllowed) {
            art.setImageDrawable(next)
            artFadeAllowed = true
            return
        }
        val fade = android.graphics.drawable.TransitionDrawable(arrayOf(cur, next)).apply { isCrossFadeEnabled = true }
        art.setImageDrawable(fade)
        fade.startTransition(ART_FADE_MS)
    }

    private var artFadeAllowed = false

    /** The skip went out but no new art came: put the old art back. */
    private fun stopAwaitingArt() {
        if (!awaitingArt) return
        awaitingArt = false
        artApplied = false
        render()
    }

    private fun applyArtBlur(radius: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val r = maxOf(radius, notifs?.blurPx ?: 0f)
        art.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
    }

    /** Swipe the art: left = next, right = previous. Slides straight; blurs past the skip point. */
    private inner class ArtSwipe : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@PlayerActivity).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var tracker: VelocityTracker? = null
        private val maxBlur get() = 18f * resources.displayMetrics.density

        private fun blurFor(dx: Float): Float {
            val th = art.width * SKIP_FRACTION
            val over = ((abs(dx) - th) / (art.width * 0.5f)).coerceIn(0f, 1f)
            return over * maxBlur
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (artAnim?.isRunning == true) return false
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dx = e.rawX - downX
                    if (!dragging && !swiping && abs(dx) > slop && abs(dx) > abs(e.rawY - downY) * 1.2f) {
                        dragging = true
                        artSwiping = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        art.translationX = dx
                        applyArtBlur(blurFor(dx))
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val t = tracker
                    tracker = null
                    t?.addMovement(e)
                    t?.computeCurrentVelocity(1000)
                    val vx = t?.xVelocity ?: 0f
                    t?.recycle()
                    if (dragging) {
                        dragging = false
                        val dx = art.translationX
                        val th = art.width * SKIP_FRACTION
                        val fling = abs(vx) > 1000 * resources.displayMetrics.density && vx * dx > 0 && abs(dx) > th * 0.5f
                        if (e.actionMasked == MotionEvent.ACTION_UP && (abs(dx) > th || fling) && MediaHub.current != null) {
                            slideOut(if (dx < 0) -1 else 1)
                        } else {
                            springBack()
                        }
                    }
                }
            }
            return true
        }

        private fun springBack() {
            val from = art.translationX
            val fromBlur = blurFor(from)
            artAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 200
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener {
                    val f = it.animatedValue as Float
                    art.translationX = from * f
                    applyArtBlur(fromBlur * f)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        artSwiping = false
                        notifs?.reapplyBlur()
                    }
                })
                start()
            }
        }

        /** dir -1 = slid left (next song), +1 = slid right (previous song). */
        private fun slideOut(dir: Int) {
            val from = art.translationX
            val fromBlur = blurFor(from)
            val far = root.width.toFloat() * dir
            artAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 170
                interpolator = android.view.animation.AccelerateInterpolator()
                addUpdateListener {
                    val f = it.animatedValue as Float
                    art.translationX = from + (far - from) * f
                    applyArtBlur(fromBlur + (maxBlur - fromBlur) * f)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        skipPending = true
                        artChangedSinceSkip = false
                        val tc = MediaHub.current?.transportControls
                        if (dir < 0) tc?.skipToNext() else tc?.skipToPrevious()
                        slideIn(dir)
                    }
                })
                start()
            }
        }

        /** The new art comes in from the opposite side, blurred, sharpening as it settles. */
        private fun slideIn(dir: Int) {
            if (!artChangedSinceSkip) {
                // Art not here yet: show the default until it arrives (then it cross-fades in).
                art.setImageDrawable(themedPlaceholder())
                awaitingArt = true
                handler.removeCallbacks(giveUpWaiting)
                handler.postDelayed(giveUpWaiting, AWAIT_ART_MS)
            }
            skipPending = false
            val start = -dir * root.width * 0.55f
            art.translationX = start
            artAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 260
                interpolator = android.view.animation.DecelerateInterpolator(1.6f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    art.translationX = start * f
                    applyArtBlur(maxBlur * 0.7f * f)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        art.translationX = 0f
                        artSwiping = false
                        applyArtBlur(0f)
                        notifs?.reapplyBlur()
                    }
                })
                start()
            }
        }
    }

    // ---------------------------------------------------------------- Volume

    private fun setupVolume() {
        val btn = findViewById<ImageButton>(R.id.volume)
        volumeBtn = btn
        val d = resources.displayMetrics.density
        val popup = VolumeSliderView(this).apply {
            visibility = View.GONE
            elevation = 30 * d
            onChange = { level ->
                setVolume(level)
                handler.removeCallbacks(hideVolume)
                handler.postDelayed(hideVolume, VOLUME_HIDE_MS)
            }
        }
        (root as? FrameLayout)?.addView(popup, FrameLayout.LayoutParams((54 * d).toInt(), (210 * d).toInt()))
        volumePopup = popup
        btn?.setOnClickListener { showVolume(popup.visibility != View.VISIBLE) }
    }

    /** Media volume of the current app: its own remote volume, else the phone's music stream. */
    private fun readVolume(): Pair<Int, Int> {
        val info = MediaHub.current?.playbackInfo
        if (info != null && info.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            return info.currentVolume to info.maxVolume
        }
        val am = getSystemService(AudioManager::class.java)
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) to am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }

    private fun setVolume(level: Int) {
        val c = MediaHub.current
        val info = c?.playbackInfo
        if (info != null && info.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE) {
            c.setVolumeTo(level, 0)
        } else {
            try {
                getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            } catch (e: SecurityException) {
                // Do Not Disturb can block volume changes.
            }
        }
    }

    /** Pops the slider next to the speaker: above it when the button is low, below when high. */
    private fun showVolume(show: Boolean) {
        val popup = volumePopup ?: return
        val btn = volumeBtn ?: return
        handler.removeCallbacks(hideVolume)
        if (!show) {
            if (popup.visibility == View.VISIBLE) {
                popup.animate().alpha(0f).scaleY(0.9f).setDuration(150)
                    .withEndAction { popup.visibility = View.GONE }.start()
            }
            btn.isActivated = false
            btn.isSelected = false
            return
        }
        val (cur, max) = readVolume()
        popup.setLevel(cur, max)
        val d = resources.displayMetrics.density
        val rl = IntArray(2).also { root.getLocationInWindow(it) }
        val bl = IntArray(2).also { btn.getLocationInWindow(it) }
        val bx = bl[0] - rl[0]
        val by = bl[1] - rl[1]
        val w = (54 * d).toInt()
        val h = (210 * d).toInt()
        val gap = (10 * d).toInt()
        val x = (bx + btn.width / 2 - w / 2).coerceIn(gap, root.width - w - gap)
        val below = by < root.height / 2
        val y = if (below) by + btn.height + gap else by - h - gap
        (popup.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = x
            topMargin = y.coerceAtLeast(gap)
        }
        popup.requestLayout()
        popup.pivotY = if (below) 0f else h.toFloat()
        popup.alpha = 0f
        popup.scaleY = 0.9f
        popup.visibility = View.VISIBLE
        popup.animate().alpha(1f).scaleY(1f).setDuration(170).start()
        handler.postDelayed(hideVolume, VOLUME_HIDE_MS)
    }

    // ---------------------------------------------------------------- Swipe up to close

    private fun addGrabBar() {
        val d = resources.displayMetrics.density
        val bar = View(this).apply { setBackgroundResource(R.drawable.grab_bar) }
        (root as? FrameLayout)?.addView(
            bar,
            FrameLayout.LayoutParams((46 * d).toInt(), (5 * d).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = (9 * d).toInt() },
        )
    }

    /** True if the touch starts on something that has its own gestures or taps. */
    private fun onInteractive(x: Float, y: Float): Boolean {
        val views = listOfNotNull(
            panel, seek, pulse, volumePopup, play.parent as? View,
            findViewById<View>(R.id.notif_overlay)?.takeIf { it.visibility == View.VISIBLE },
        )
        val r = android.graphics.Rect()
        return views.any { v -> v.visibility == View.VISIBLE && v.getGlobalVisibleRect(r) && r.contains(x.toInt(), y.toInt()) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!::root.isInitialized) return super.dispatchTouchEvent(ev)
        val popup = volumePopup
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && popup?.visibility == View.VISIBLE) {
            val r = android.graphics.Rect()
            val inPopup = popup.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt())
            val inBtn = volumeBtn?.let { it.getGlobalVisibleRect(r) && r.contains(ev.rawX.toInt(), ev.rawY.toInt()) } == true
            if (!inPopup && !inBtn) {
                showVolume(false)
                return true
            }
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeAnim?.cancel()
                swiping = false
                swipeDownX = ev.rawX
                swipeDownY = ev.rawY
                swipeCandidate = !onInteractive(ev.rawX, ev.rawY)
                swipeTracker?.recycle()
                swipeTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                swipeTracker?.addMovement(ev)
                val dy = swipeDownY - ev.rawY
                val dx = abs(ev.rawX - swipeDownX)
                if (swipeCandidate && !swiping && !artSwiping &&
                    dy > ViewConfiguration.get(this).scaledTouchSlop * 1.5f && dy > dx * 1.3f
                ) {
                    swiping = true
                    val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    swipeDownY = ev.rawY // progress starts here: no jump
                }
                if (swiping) {
                    applySwipe(((swipeDownY - ev.rawY) / (root.height * SWIPE_FRACTION)).coerceAtLeast(0f))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val t = swipeTracker
                swipeTracker = null
                if (swiping) {
                    swiping = false
                    t?.addMovement(ev)
                    t?.computeCurrentVelocity(1000)
                    val vy = t?.yVelocity ?: 0f
                    t?.recycle()
                    val fling = vy < -1200 * resources.displayMetrics.density && swipeProgress > 0.15f
                    if (ev.actionMasked == MotionEvent.ACTION_UP && (swipeProgress >= 1f || fling)) {
                        animateSwipe(1.25f) { closeBySwipe() }
                    } else {
                        animateSwipe(0f, null)
                    }
                    return true
                }
                t?.recycle()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** 0 = sharp player; 1 = blurred and mostly see-through; beyond 1 fades out fully. */
    private fun applySwipe(p: Float) {
        swipeProgress = p
        val d = resources.displayMetrics.density
        root.alpha = when {
            p <= 1f -> 1f - 0.72f * p
            else -> (0.28f * (1f - (p - 1f) / 0.25f)).coerceAtLeast(0f)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radius = p.coerceAtMost(1.25f) * 30f * d
            root.setRenderEffect(
                if (radius < 0.5f) null else RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            )
        }
    }

    private fun animateSwipe(target: Float, end: (() -> Unit)?) {
        swipeAnim?.cancel()
        swipeAnim = ValueAnimator.ofFloat(swipeProgress, target).apply {
            duration = if (target > 0f) 240 else 200
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { applySwipe(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) end?.invoke()
                }
            })
            start()
        }
    }

    private fun closeBySwipe() {
        closeByUser()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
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
        artFadeAllowed = false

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
        setupVolume()
        addGrabBar()
        swiping = false
        swipeProgress = 0f
        shimmer?.stop()
        shimmer = null
        artSwiping = false
        skipPending = false
        awaitingArt = false
        if (style == PlayerPrefs.STYLE_GLOW) {
            shimmer = TitleShimmer(title).also { it.paused = { artSwiping } }
            art.setOnTouchListener(ArtSwipe())
            artist.isSelected = true // runs the marquee for long names
            // Reserve room for a two-line title + artist, so one- and two-line titles
            // leave the same space for the art (which then keeps one size).
            findViewById<View>(R.id.title_block)?.minimumHeight =
                title.lineHeight * 2 + artist.lineHeight + (2 * resources.displayMetrics.density).toInt()
        }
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
        setIfChanged(title, when {
            c == null -> getString(R.string.nothing_playing)
            t.isNullOrBlank() -> getString(R.string.unknown_title)
            else -> t
        })
        setIfChanged(artist, if (c == null) {
            getString(R.string.nothing_playing_hint)
        } else {
            meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: ""
        })
        source.text = c?.let { appLabel(it) } ?: ""

        val bmp = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (!artApplied || bmp !== lastArt) {
            artApplied = true
            lastArt = bmp
            if (style == PlayerPrefs.STYLE_GLOW) {
                showGlowArt(bmp)
            } else if (bmp != null) {
                art.setImageBitmap(bmp)
            } else {
                art.setImageResource(R.drawable.art_placeholder)
            }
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

        // Glow: a touch under full white so the title shine can show.
        title.setTextColor(if (glow) alpha(p.onSurface, 0.88f) else p.onSurface)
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
        volumeBtn?.imageTintList = light
        if (!glow) volumeBtn?.background = RippleDrawable(ripple, oval(alpha(p.accent, 0.14f)), null)
        volumePopup?.panelColor = blendOpaque(p.mid, p.accent, 0.24f)
        volumePopup?.accent = blendOpaque(p.onSurface, p.accent, 0.12f)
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
        private const val VOLUME_HIDE_MS = 3000L
        private const val SKIP_FRACTION = 0.25f
        private const val ART_FADE_MS = 300
        private const val AWAIT_ART_MS = 4000L
        private const val SWIPE_FRACTION = 0.33f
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
