package com.example.lockplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/** A floating vertical volume slider: drag up/down anywhere on it; shows the level in %. */
class VolumeSliderView(context: Context) : View(context) {

    var max = 15
    var value = 0
        private set

    /** Called with the new level while the user drags. */
    var onChange: ((Int) -> Unit)? = null

    var panelColor = 0xF21C1C22.toInt()
        set(v) { field = v; panel.color = v; invalidate() }
    var accent = 0xFFF2EEFF.toInt()
        set(v) { field = v; fill.color = v; text.color = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = panelColor }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x29FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(8 * d, 0f, 0f, 0x80FFFFFF.toInt())
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        textSize = 11 * d
        textAlign = Paint.Align.CENTER
        typeface = try {
            resources.getFont(R.font.manrope_extrabold)
        } catch (e: Exception) {
            Typeface.DEFAULT_BOLD
        }
    }
    private val rect = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // for the thumb glow
        isClickable = true
    }

    fun setLevel(level: Int, maxLevel: Int) {
        max = maxLevel.coerceAtLeast(1)
        value = level.coerceIn(0, max)
        invalidate()
    }

    private val trackTop get() = 18 * d
    private val trackBottom get() = height - 34 * d

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        rect.set(0f, 0f, w, height.toFloat())
        canvas.drawRoundRect(rect, w / 2, w / 2, panel)
        val cx = w / 2
        val tw = 10 * d
        rect.set(cx - tw / 2, trackTop, cx + tw / 2, trackBottom)
        canvas.drawRoundRect(rect, tw / 2, tw / 2, track)
        val f = value.toFloat() / max
        val y = trackBottom - (trackBottom - trackTop) * f
        rect.set(cx - tw / 2, y, cx + tw / 2, trackBottom)
        canvas.drawRoundRect(rect, tw / 2, tw / 2, fill)
        canvas.drawCircle(cx, y, 11 * d, thumb)
        canvas.drawText("${(f * 100).toInt()}%", cx, height - 14 * d, text)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val f = ((trackBottom - e.y) / (trackBottom - trackTop)).coerceIn(0f, 1f)
                val v = Math.round(f * max)
                if (v != value) {
                    value = v
                    invalidate()
                    onChange?.invoke(v)
                } else if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    onChange?.invoke(v)
                }
            }
        }
        return true
    }
}
