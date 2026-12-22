package com.example.lockplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

/**
 * The clock's hour/minute separator drawn as two perfect circles (the font's colon is square).
 * Sized from [textSize] so it lines up with the digits next to it, and baseline-aligned.
 */
class ColonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = Rect()

    var textSize: Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, 80f, resources.displayMetrics,
    )
        set(value) { field = value; metricPaint.textSize = value; requestLayout(); invalidate() }

    var color: Int = 0xE6FFFFFF.toInt()
        set(value) { field = value; dot.color = value; invalidate() }

    init {
        metricPaint.textSize = textSize
        try {
            metricPaint.typeface = resources.getFont(R.font.manrope_semibold)
        } catch (e: Exception) {
            // Fall back to the default typeface's metrics.
        }
        dot.color = color
        val d = resources.displayMetrics.density
        dot.setShadowLayer(9f * d, 0f, 2f * d, 0x40000000)
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = metricPaint.fontMetrics
        setMeasuredDimension((textSize * 0.30f).toInt(), (fm.descent - fm.ascent).toInt())
    }

    override fun getBaseline(): Int = (-metricPaint.fontMetrics.ascent).toInt()

    override fun onDraw(canvas: Canvas) {
        metricPaint.getTextBounds("0", 0, 1, bounds)
        val digitHeight = bounds.height().toFloat()
        val base = baseline.toFloat()
        val r = textSize * 0.062f
        val cx = width / 2f
        canvas.drawCircle(cx, base - digitHeight * 0.16f - r * 0.2f, r, dot)
        canvas.drawCircle(cx, base - digitHeight * 0.80f + r * 0.2f, r, dot)
    }
}
