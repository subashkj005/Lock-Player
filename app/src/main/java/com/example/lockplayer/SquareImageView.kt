package com.example.lockplayer

import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView

/** Square image that fits the space it is given, with rounded corners clipped to its outline. */
class SquareImageView(context: Context, attrs: AttributeSet?) : ImageView(context, attrs) {

    private val radius = 28f * resources.displayMetrics.density

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val side = if (h == 0) w else minOf(w, h)
        setMeasuredDimension(side, side)
    }
}
