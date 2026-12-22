package com.example.lockplayer

import android.graphics.Bitmap
import android.graphics.Color

/** Colours for the Pulse style, derived from the album art's dominant hue. */
data class ArtPalette(
    val top: Int,
    val mid: Int,
    val bottom: Int,
    val accent: Int,
    val onSurface: Int,
) {
    companion object {
        val DEFAULT = fromHue(230f, neutral = true)

        fun from(bitmap: Bitmap?): ArtPalette {
            val hue = bitmap?.let { dominantHue(it) } ?: return DEFAULT
            return fromHue(hue, neutral = false)
        }

        private fun fromHue(h: Float, neutral: Boolean): ArtPalette {
            val s = if (neutral) 0.25f else 1f
            return ArtPalette(
                top = Color.HSVToColor(floatArrayOf(h, 0.55f * s, 0.36f)),
                mid = Color.HSVToColor(floatArrayOf(h, 0.62f * s, 0.22f)),
                bottom = Color.HSVToColor(floatArrayOf(h, 0.62f * s, 0.10f)),
                accent = Color.HSVToColor(floatArrayOf(h, if (neutral) 0.22f else 0.32f, 1f)),
                onSurface = Color.HSVToColor(floatArrayOf(h, 0.12f * s, 1f)),
            )
        }

        /** Hue with the most saturated, bright weight; null when the art is nearly grey. */
        private fun dominantHue(src: Bitmap): Float? {
            val small = try {
                Bitmap.createScaledBitmap(src, 24, 24, true)
            } catch (e: Exception) {
                return null
            }
            val buckets = FloatArray(36)
            val hueSum = FloatArray(36)
            val hsv = FloatArray(3)
            for (y in 0 until small.height) for (x in 0 until small.width) {
                Color.colorToHSV(small.getPixel(x, y), hsv)
                if (hsv[2] < 0.15f) continue
                val w = hsv[1] * hsv[1] * hsv[2]
                val b = (hsv[0] / 10f).toInt().coerceIn(0, 35)
                buckets[b] += w
                hueSum[b] += w * hsv[0]
            }
            val best = buckets.indices.maxByOrNull { buckets[it] } ?: return null
            if (buckets[best] < 1.5f) return null
            return hueSum[best] / buckets[best]
        }
    }
}
