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
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Timeline for the Pulse style. The played part is a soft glowing band whose bottom edge
 * sits flat on the line and whose top swells upward. The swell shape is different for each
 * track (seeded from the track) and is laid along the whole song. While playing, a bright
 * energy glow runs from the start to the playhead again and again. When paused the shape
 * stays, dims, and the energy stops. The unplayed part is a thin dim line. Drag to seek.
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

    var accent = 0xFFFFB4C8.toInt()
        set(v) {
            field = v
            invalidate()
        }

    var trackColor = 0x47FFE1EB
        set(v) {
            field = v
            linePaint.color = v
            invalidate()
        }

    /** Style 3: the thumb glides every frame, worked out from the playback speed. */
    var smooth = false

    /** Style 3: slower energy that fades in and out as a wide soft glow, with no spark. */
    var softEnergy = false
        set(v) {
            field = v
            energyMs = if (v) SOFT_ENERGY_MS else ENERGY_MS
        }

    private var energyMs = ENERGY_MS
    private var anchorPos = 0L
    private var anchorAt = 0L
    private var anchorSpeed = 1f

    /**
     * Where playback was at [atElapsed] (elapsedRealtime) and how fast it moves. In smooth
     * mode the thumb is extrapolated from this every frame. Ignored while dragging.
     */
    fun setAnchor(positionMs: Long, atElapsed: Long, speed: Float) {
        if (dragging) return
        anchorPos = positionMs
        anchorAt = atElapsed
        anchorSpeed = speed
        this.positionMs = positionMs
    }

    private fun smoothPosition(): Long {
        if (!playing || anchorAt <= 0L) return positionMs
        val p = anchorPos + ((SystemClock.elapsedRealtime() - anchorAt) * anchorSpeed).toLong()
        return if (durationMs > 0) p.coerceIn(0L, durationMs) else p.coerceAtLeast(0L)
    }

    private val d = resources.displayMetrics.density
    private val pad = 9f * d
    private val baseThick = 2.5f * d
    private val maxSwell = 14f * d

    private var dragging = false
    private var dragMs = 0L
    private var energyAlpha = 0f
    private var lastFrame = 0L
    private var energyStart = SystemClock.uptimeMillis()

    /** Swell height 0..1 sampled along the whole song. */
    private val profile = FloatArray(SAMPLES)
    private var seed = 0

    private val path = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(6f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val sparkGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        maskFilter = BlurMaskFilter(7f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        alpha = 64
        maskFilter = BlurMaskFilter(6f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    init {
        // BlurMaskFilter needs a software layer; the view is small, so this is cheap.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        linePaint.color = trackColor
        setTrack("")
    }

    /** Gives each track its own swell shape. The same track always gets the same shape. */
    fun setTrack(key: String) {
        val s = key.hashCode()
        if (s == seed && key.isNotEmpty()) return
        seed = s
        val r = Random(s)
        val count = 3 + r.nextInt(3)
        val centers = FloatArray(count) { 0.05f + r.nextFloat() * 0.90f }
        val widths = FloatArray(count) { 0.05f + r.nextFloat() * 0.09f }
        val heights = FloatArray(count) { 0.45f + r.nextFloat() * 0.55f }
        for (i in 0 until SAMPLES) {
            val f = i / (SAMPLES - 1f)
            var sum = 0f
            for (k in 0 until count) {
                val z = (f - centers[k]) / widths[k]
                sum += heights[k] * exp(-z * z)
            }
            profile[i] = tanh(1.2f * sum)
        }
        energyStart = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun swellAt(f: Float): Float {
        val x = f.coerceIn(0f, 1f) * (SAMPLES - 1)
        val i = x.toInt().coerceAtMost(SAMPLES - 2)
        val t = x - i
        return profile[i] * (1 - t) + profile[i + 1] * t
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 16L else min(64L, now - lastFrame)
        lastFrame = now
        val target = if (playing) 1f else 0f
        energyAlpha += (target - energyAlpha) * min(1f, dt / 200f)

        val left = pad
        val right = width - pad
        val span = right - left
        val lineY = height * 0.64f
        val shown = when {
            dragging -> dragMs
            smooth -> smoothPosition()
            else -> positionMs
        }
        val frac = if (durationMs > 0) (shown.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val px = left + span * frac

        // Unplayed part
        if (px < right) c.drawLine(px, lineY, right, lineY, linePaint)

        // Played band: flat bottom, top swells upward
        if (px > left + 1f) {
            val bottom = lineY + 1.5f * d
            path.reset()
            path.moveTo(left, bottom)
            var x = left
            while (true) {
                val ease = max(0.15f, min(1f, (px - x) / (8f * d)))
                val top = lineY - 1.5f * d - baseThick - maxSwell * swellAt((x - left) / span) * ease
                path.lineTo(x, top)
                if (x >= px) break
                x = min(px, x + 2f)
            }
            path.lineTo(px, bottom)
            path.close()

            val dim = 0.6f + 0.4f * energyAlpha
            glowPaint.color = withAlpha(accent, 0.35f * dim)
            c.drawPath(path, glowPaint)

            if (softEnergy && energyAlpha > 0.02f && px - left > 24f * d) {
                // Wide soft glow that fades in at the start and melts into the thumb.
                val p = ((now - energyStart) % energyMs) / energyMs.toFloat()
                val ex = left + (px - left) * p
                val fade = kotlin.math.sin(PI_F * p)
                val base = withAlpha(accent, 0.72f)
                val bright = blend(base, withAlpha(Color.WHITE, 0.95f), 0.85f * fade * energyAlpha)
                val back = 0.22f * span
                val ahead = 0.13f * span
                fillPaint.shader = LinearGradient(
                    ex - back, 0f, ex + ahead, 0f,
                    intArrayOf(base, bright, base),
                    floatArrayOf(0f, back / (back + ahead), 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawPath(path, fillPaint)
                fillPaint.shader = null
            } else if (energyAlpha > 0.02f && px - left > 24f * d) {
                val p = ((now - energyStart) % energyMs) / energyMs.toFloat()
                val ex = left + (px - left) * p
                val base = withAlpha(accent, 0.72f)
                val bright = blend(base, Color.WHITE, energyAlpha)
                fillPaint.shader = LinearGradient(
                    ex - 60f * d, 0f, ex + 14f * d, 0f,
                    intArrayOf(base, bright, withAlpha(accent, 0.8f)),
                    floatArrayOf(0f, 60f / 74f, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawPath(path, fillPaint)
                fillPaint.shader = null

                val sy = lineY - 1.5f * d
                sparkGlowPaint.alpha = (energyAlpha * 140).toInt()
                c.drawCircle(ex, sy, 9f * d, sparkGlowPaint)
                sparkPaint.alpha = (energyAlpha * 255).toInt()
                c.drawCircle(ex, sy, 2.6f * d, sparkPaint)
            } else {
                fillPaint.shader = null
                fillPaint.color = withAlpha(accent, 0.75f * dim)
                c.drawPath(path, fillPaint)
            }
        }

        // Thumb with halo
        val r = (if (dragging) 10f else 8f) * d
        c.drawCircle(px, lineY, 13f * d, haloPaint)
        c.drawCircle(px, lineY, r, thumbPaint)

        if (isAttachedToWindow && (playing || energyAlpha > 0.01f)) postInvalidateOnAnimation() else lastFrame = 0L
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
                anchorPos = dragMs
                anchorAt = SystemClock.elapsedRealtime()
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

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - t) + ((b shr shift) and 0xFF) * t).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    companion object {
        private const val SAMPLES = 256
        private const val ENERGY_MS = 2200L
        private const val SOFT_ENERGY_MS = 4500L
        private const val PI_F = 3.1415927f
    }
}
