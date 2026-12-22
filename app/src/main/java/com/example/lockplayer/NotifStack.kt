package com.example.lockplayer

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

/**
 * Style 3's notification cards over the album art: up to [MAX] cards, extras as a text line,
 * swipe a card sideways to hide it from the player, "Clear all" hides them all. While any
 * card is shown the art is blurred; the blur fades out when the last one goes.
 */
class NotifStack(
    private val activity: Activity,
    private val overlay: ViewGroup,
    private val art: View,
    private val openNotification: (NotifHub.Item) -> Unit,
) {
    private val stack: ViewGroup = overlay.findViewById(R.id.notif_stack)
    private val more: TextView = overlay.findViewById(R.id.notif_more)
    private val clear: View = overlay.findViewById(R.id.notif_clear)
    private val inflater = LayoutInflater.from(activity)
    private val handler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density

    private val cards = HashMap<String, View>()
    private val icons = HashMap<String, Drawable?>()
    private var blur = 0f
    private var blurAnim: ValueAnimator? = null
    private var attached = false

    private val hubListener: () -> Unit = { render() }
    private val timeTick = object : Runnable {
        override fun run() {
            refreshTimes()
            handler.postDelayed(this, 30_000)
        }
    }
    private val hideOverlay = Runnable { if (cards.isEmpty()) overlay.visibility = View.GONE }

    init {
        clear.setOnClickListener { clearAll() }
        // Animate siblings sliding up when one leaves.
        stack.layoutTransition?.enableTransitionType(android.animation.LayoutTransition.CHANGING)
    }

    fun attach() {
        if (attached) return
        attached = true
        NotifHub.addListener(hubListener)
        render()
        handler.postDelayed(timeTick, 30_000)
    }

    fun detach() {
        if (!attached) return
        attached = false
        NotifHub.removeListener(hubListener)
        handler.removeCallbacksAndMessages(null)
    }

    private fun render() {
        val all = if (PlayerPrefs.notifsOn(activity)) NotifHub.visible() else emptyList()
        val top = all.take(MAX)
        val rest = all.drop(MAX)
        val keys = top.map { it.key }.toSet()

        cards.keys.filter { it !in keys }.forEach { key ->
            cards.remove(key)?.let { stack.removeView(it) }
        }
        top.forEachIndexed { i, item ->
            val v = cards[item.key] ?: newCard().also { cards[item.key] = it }
            bind(v, item)
            val at = stack.indexOfChild(v)
            if (at != i) {
                if (at >= 0) stack.removeView(v)
                stack.addView(v, i.coerceAtMost(stack.childCount))
            }
        }

        more.text = if (rest.isEmpty()) "" else activity.getString(
            R.string.notif_more, rest.size, rest.map { it.app }.distinct().joinToString(", "),
        )

        handler.removeCallbacks(hideOverlay)
        if (top.isNotEmpty()) {
            overlay.visibility = View.VISIBLE
        } else {
            handler.postDelayed(hideOverlay, 320)
        }
        setBlurred(top.isNotEmpty())
    }

    private fun newCard(): View {
        val v = inflater.inflate(R.layout.item_notif, stack, false)
        v.setOnTouchListener(SwipeToHide())
        return v
    }

    private fun bind(v: View, item: NotifHub.Item) {
        v.tag = item
        v.findViewById<ImageView>(R.id.n_icon).setImageDrawable(icon(item.pkg))
        v.findViewById<TextView>(R.id.n_app).text = item.app
        v.findViewById<TextView>(R.id.n_title).text = item.title
        v.findViewById<TextView>(R.id.n_text).apply {
            text = item.text
            visibility = if (item.text.isBlank()) View.GONE else View.VISIBLE
        }
        v.findViewById<TextView>(R.id.n_count).apply {
            text = item.count.toString()
            visibility = if (item.count > 1) View.VISIBLE else View.GONE
        }
        v.findViewById<TextView>(R.id.n_time).text = ago(item.postTime)
    }

    private fun refreshTimes() {
        cards.values.forEach { v ->
            (v.tag as? NotifHub.Item)?.let { v.findViewById<TextView>(R.id.n_time).text = ago(it.postTime) }
        }
    }

    private fun icon(pkg: String): Drawable? = icons.getOrPut(pkg) {
        try {
            activity.packageManager.getApplicationIcon(pkg)
        } catch (e: Exception) {
            null
        }
    }

    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> activity.getString(R.string.notif_now)
            m < 60 -> "${m}m"
            m < 24 * 60 -> "${m / 60}h"
            else -> "${m / (24 * 60)}d"
        }
    }

    private fun clearAll() {
        val views = (0 until stack.childCount).map { stack.getChildAt(it) }
        views.forEachIndexed { i, v ->
            v.animate().translationX(stack.width.toFloat()).alpha(0f)
                .setStartDelay(i * 45L).setDuration(200).start()
        }
        handler.postDelayed({ NotifHub.hideAll() }, 200 + views.size * 45L)
    }

    /** Blurs and dims the art while cards are shown; animates both ways. */
    private fun setBlurred(on: Boolean) {
        val target = if (on) 1f else 0f
        if (blur == target && blurAnim == null) return
        blurAnim?.cancel()
        blurAnim = ValueAnimator.ofFloat(blur, target).apply {
            duration = 420
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyBlur(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (blurAnim === animation) blurAnim = null
                }
            })
            start()
        }
    }

    /** Current blur radius on the art, in px (so the art swipe can combine with it). */
    val blurPx: Float get() = blur * 22f * density

    fun reapplyBlur() = applyBlur(blur)

    private fun applyBlur(f: Float) {
        blur = f
        art.alpha = 1f - 0.22f * f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val r = f * 22f * density
            art.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
        }
    }

    /** Drag sideways to hide; a plain tap opens the notification. */
    private inner class SwipeToHide : View.OnTouchListener {
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        private val minFling = ViewConfiguration.get(activity).scaledMinimumFlingVelocity * 4
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var tracker: VelocityTracker? = null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    tracker = VelocityTracker.obtain().also { it.addMovement(e) }
                    v.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(e)
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) {
                        dragging = true
                        v.isPressed = false
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        v.translationX = dx
                        v.alpha = (1f - abs(dx) / v.width.coerceAtLeast(1)).coerceIn(0.2f, 1f)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    val t = tracker
                    t?.addMovement(e)
                    t?.computeCurrentVelocity(1000)
                    val vx = t?.xVelocity ?: 0f
                    t?.recycle()
                    tracker = null
                    val item = v.tag as? NotifHub.Item
                    if (dragging) {
                        val dx = v.translationX
                        val away = abs(dx) > v.width * 0.35f || (abs(vx) > minFling && vx * dx > 0)
                        if (away && item != null) {
                            val dir = if (dx > 0) 1 else -1
                            v.animate().translationX(dir * v.width.toFloat()).alpha(0f).setDuration(160)
                                .withEndAction { NotifHub.hide(item.key) }.start()
                        } else {
                            v.animate().translationX(0f).alpha(1f).setDuration(180).start()
                        }
                    } else if (e.actionMasked == MotionEvent.ACTION_UP && item != null) {
                        openNotification(item)
                    }
                    dragging = false
                }
            }
            return true
        }
    }

    companion object {
        const val MAX = 3
    }
}
