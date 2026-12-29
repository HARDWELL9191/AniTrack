package com.jelly.jellyreco.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.media3.common.text.Cue

/**
 * Draws picture subtitles (PGS, VobSub, DVB) at their place. They're made for the whole 16:9 disc picture,
 * also when the film itself was cropped to a wider shape, so their frame is as wide as the video but has its
 * own height, and lines below the film land in the black bar as intended.
 */
class PictureSubtitles(context: Context) : View(context) {
    private var cues = emptyList<Pair<Cue, Bitmap>>()
    private var videoWidth = 0
    private var videoHeight = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val to = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun video(width: Int, height: Int) { videoWidth = width; videoHeight = height; invalidate() }

    fun show(new: List<Cue>, hdr: Boolean) {
        if (new.isEmpty() && cues.isEmpty()) return
        cues = new.mapNotNull { c -> c.bitmap?.let { c to if (hdr) HdrSubtitleColors.convert(it) else it } }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (videoWidth == 0) return
        for ((c, bitmap) in cues) {
            val size = c.size.takeIf { it > 0 } ?: continue
            // The disc picture's own shape follows from the subtitle's size on it.
            val planeW = bitmap.width / size
            val planeH = if (c.bitmapHeight > 0) bitmap.height / c.bitmapHeight else planeW * videoHeight / videoWidth
            var w = videoWidth.toFloat()
            var h = w * planeH / planeW
            if (h < videoHeight) { h = videoHeight.toFloat(); w = h * planeW / planeH }   // 4:3 video on a 16:9 disc
            val left = (width - w) / 2 + w * c.position - when (c.positionAnchor) { Cue.ANCHOR_TYPE_MIDDLE -> w * size / 2; Cue.ANCHOR_TYPE_END -> w * size; else -> 0f }
            val ch = w * size * bitmap.height / bitmap.width
            var top = (height - h) / 2 + h * c.line
            top = top.coerceIn(0f, maxOf(0f, height - ch))   // never off the screen
            to.set(left, top, left + w * size, top + ch)
            canvas.drawBitmap(bitmap, null, to, paint)
        }
    }
}
