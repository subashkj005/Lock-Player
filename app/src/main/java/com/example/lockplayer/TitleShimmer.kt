package com.example.lockplayer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.TextView

/**
 * A soft band of light that sweeps slowly across the title (~1.8 s), then rests ~10 s.
 * Between sweeps the text is drawn normally (no shader).
 */
class TitleShimmer(private val tv: TextView) {
    private val handler = Handler(Looper.getMainLooper())
    private var anim: ValueAnimator? = null
    private val matrix = Matrix()
    private var running = false

    /** Return true to skip a sweep (e.g. while the art is being dragged). */
    var paused: () -> Boolean = { false }

    private val loop = object : Runnable {
        override fun run() {
            if (!running) return
            if (!paused()) sweep()
            handler.postDelayed(this, SWEEP_MS + REST_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        handler.postDelayed(loop, FIRST_DELAY_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        anim?.cancel()
        clear()
    }

    private fun sweep() {
        val w = tv.width.toFloat()
        if (w <= 0f || tv.text.isNullOrEmpty()) return
        val base = tv.currentTextColor
        val band = w * 0.38f
        val shader = LinearGradient(
            0f, 0f, band, 0f,
            intArrayOf(base, Color.WHITE, base),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        anim?.cancel()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val x = -band + (it.animatedValue as Float) * (w + band)
                matrix.setTranslate(x, 0f)
                shader.setLocalMatrix(matrix)
                tv.paint.shader = shader
                tv.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = clear()
            })
            start()
        }
    }

    private fun clear() {
        tv.paint.shader = null
        tv.invalidate()
    }

    companion object {
        private const val SWEEP_MS = 1800L
        private const val REST_MS = 10_000L
        private const val FIRST_DELAY_MS = 2500L
    }
}
