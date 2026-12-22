package com.example.lockplayer

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Timeline drawn as a glowing wave up to the playhead, with a bright pulse that runs
 * from the start to the playhead. The unplayed part is a flat dim line. When playback
 * pauses the wave eases flat and the pulse stops. Drag anywhere to seek.
 */
class PulseTimelineView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    interface Listener {
        fun onSeekStart()
        fun onSeekMove(positionMs: Long)
        fun onSeekEnd(positionMs: Long)
    }

    var listener: Listener? = null

    var durationMs = 0L
        set(v) {
            field = v
            invalidate()
        }

    /** Ignored while the user is dragging, so the thumb is not overwritten. */
    var positionMs = 0L
        set(v) {
            if (!dragging && field != v) {
                field = v
                invalidate()
            }
        }

    var playing = false
        set(v) {
            if (field != v) {
                field = v
                lastFrame = 0L
                invalidate()
            }
        }

    var accent = 0xFFFFB4A2.toInt()
        set(v) {
            field = v
            glowPaint.color = withAlpha(v, 0.40f)
            dotGlowPaint.color = v
            invalidate()
        }

    var trackColor = 0x40FFDCD4
        set(v) {
            field = v
            trackPaint.color = v
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private val pad = 6f * d
    private val wavelength = 22f * d
    private val maxAmp = 4.2f * d

    private var dragging = false
    private var dragMs = 0L
    private var amp = 0f
    private var lastFrame = 0L
    private val path = Path()

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * d
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9f * d
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        maskFilter = BlurMaskFilter(6f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = BlurMaskFilter(7f * d, BlurMaskFilter.Blur.NORMAL)
    }

    init {
        // BlurMaskFilter needs a software layer; the view is small, so this is cheap.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        accent = accent
        trackColor = trackColor
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 16L else min(64L, now - lastFrame)
        lastFrame = now
        val target = if (playing) 1f else 0f
        amp += (target - amp) * min(1f, dt / 220f)

        val left = pad
        val right = width - pad
        val cy = height / 2f
        val shown = if (dragging) dragMs else positionMs
        val frac = if (durationMs > 0) (shown.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val px = left + (right - left) * frac
        val phase = (now % 4000L) / 4000f * 2f * PI.toFloat()

        fun y(x: Float): Float {
            val taper = min(1f, (x - left) / (12f * d)) * min(1f, (px - x) / (10f * d))
            return cy + maxAmp * amp * taper.coerceAtLeast(0f) *
                sin(2f * PI.toFloat() * (x - left) / wavelength - phase)
        }

        if (px < right) c.drawLine(px, cy, right, cy, trackPaint)

        if (px > left + 1f) {
            path.reset()
            var x = left
            path.moveTo(x, y(x))
            while (x < px) {
                x = min(px, x + 2f)
                path.lineTo(x, y(x))
            }
            c.drawPath(path, glowPaint)

            val pulseOn = amp > 0.02f && px - left > 24f * d
            if (pulseOn) {
                val p = (now % 1800L) / 1800f
                val qx = left + (px - left) * p
                val dim = withAlpha(accent, 0.75f)
                wavePaint.shader = LinearGradient(
                    qx - 70f * d, 0f, qx + 10f * d, 0f,
                    intArrayOf(dim, Color.WHITE, dim), floatArrayOf(0f, 70f / 80f, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawPath(path, wavePaint)
                val qy = y(qx)
                dotGlowPaint.alpha = (amp * 200).toInt()
                c.drawCircle(qx, qy, 7f * d, dotGlowPaint)
                dotPaint.alpha = (amp * 255).toInt()
                c.drawCircle(qx, qy, 3.5f * d, dotPaint)
            } else {
                wavePaint.shader = null
                wavePaint.color = withAlpha(accent, 0.85f)
                c.drawPath(path, wavePaint)
            }
        }

        val hw = (if (dragging) 4f else 3f) * d
        val hh = (if (dragging) 14f else 12f) * d
        c.drawRoundRect(px - hw, cy - hh, px + hw, cy + hh, hw, hw, headPaint)

        if (isAttachedToWindow && (playing || amp > 0.01f)) postInvalidateOnAnimation() else lastFrame = 0L
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
        if (!enabled && dragging) dragging = false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled || durationMs <= 0) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                dragMs = msAt(e.x)
                listener?.onSeekStart()
                listener?.onSeekMove(dragMs)
            }
            MotionEvent.ACTION_MOVE -> {
                dragMs = msAt(e.x)
                listener?.onSeekMove(dragMs)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked == MotionEvent.ACTION_UP) dragMs = msAt(e.x)
                dragging = false
                positionMs = dragMs
                listener?.onSeekEnd(dragMs)
                performClick()
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun msAt(x: Float): Long {
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        return (f * durationMs).toLong()
    }

    private fun withAlpha(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or ((a * 255).toInt().coerceIn(0, 255) shl 24)
}
