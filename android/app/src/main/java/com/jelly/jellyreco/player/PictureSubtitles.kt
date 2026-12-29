package com.jelly.jellyreco.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.media3.common.text.Cue

/** Where picture subtitles go. The same rules as mpv's, with the iPhone app's own placing on top. */
object PicturePlaces {
    /** One picture on the disc's plane; `inkTop` and `inkBottom` are its first and last row that can be seen. */
    class Part(val x: Float, val y: Float, val w: Float, val h: Float, val inkTop: Float, val inkBottom: Float)
    class Place(val left: Float, val top: Float, val width: Float, val height: Float)

    /** On the video picture, in pixels from its top left. */
    fun places(parts: List<Part>, planeW: Float, planeH: Float, pictureW: Float, pictureH: Float, style: SubtitleStyle, f: Fitted): List<Place> {
        val ys = pictureH / planeH; val xs = if (planeW <= 720) pictureW / planeW else ys   // DVDs are stretched to their shape
        val keep = style.mode == "no"; val size = if (keep) 1f else style.size / f.zoom; val filled = f.hidden > 0.001f
        val out = parts.map { p ->
            val w = p.w * xs; val h = p.h * ys; val x = (pictureW - planeW * xs) / 2 + p.x * xs; val y = p.y * ys
            Place(x - w * (size - 1) / 2, y - h * (size - 1) / 2, w * size, h * size)
        }
        val bottom = parts.map { it.y + (it.inkTop + it.inkBottom) / 2 >= planeH / 2 }
        fun ink(i: Int, row: Float) = out[i].top + row * out[i].height / parts[i].h
        // The lowest line ends where plain text ends too; each group moves as one, so its lines keep their distance.
        val gap = 22f / 720 * 100 * f.text / f.zoom; val seen = 100 * (1 - f.hidden)
        val to = if (!keep) seen - gap - (100 - style.place.toFloat()) * (1 - 2 * f.hidden) else if (filled) seen - gap else null
        val low = parts.indices.filter { bottom[it] }.maxOfOrNull { ink(it, parts[it].inkBottom) }; val high = parts.indices.filterNot { bottom[it] }.minOfOrNull { ink(it, parts[it].inkTop) }
        val down = if (to != null && low != null) (pictureH * to.coerceIn(40f, 100f) / 100 - low).let { if (keep) minOf(it, 0f) else it } else 0f
        val up = if (filled && high != null) maxOf(0f, pictureH * (100 * f.hidden + gap).coerceIn(0f, 60f) / 100 - high) else 0f
        return out.mapIndexed { i, p -> Place(p.left, p.top + if (bottom[i]) down else up, p.width, p.height) }
    }
}

/** Draws picture subtitles (PGS, VobSub, DVB) above the video. */
class PictureSubtitles(context: Context) : View(context) {
    private class Shown(val cue: Cue, val bitmap: Bitmap, val inkTop: Int, val inkBottom: Int)

    private var shown = emptyList<Shown>()
    private var style = SubtitleStyle()
    private var fitted: Fitted? = null
    private var scaleW = 1f
    private var scaleH = 1f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val to = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** `w`, `h`: how much bigger the picture is than in Fit. */
    fun look(style: SubtitleStyle, fitted: Fitted, w: Float, h: Float) { this.style = style; this.fitted = fitted; scaleW = w; scaleH = h; invalidate() }

    fun show(new: List<Cue>, hdr: Boolean) {
        if (new.isEmpty() && shown.isEmpty()) return
        shown = new.mapNotNull { c -> c.bitmap?.let { b -> ink(b).let { (a, z) -> Shown(c, if (hdr) HdrSubtitleColors.convert(b) else b, a, z) } } }
        invalidate()
    }

    /** The first and last rows with more than a faint pixel. */
    private fun ink(b: Bitmap): Pair<Int, Int> {
        val row = IntArray(b.width); val s = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
        fun seen(y: Int): Boolean { s.getPixels(row, 0, s.width, 0, y, s.width, 1); return row.any { it ushr 24 > 16 } }
        val a = (0 until s.height).firstOrNull(::seen) ?: return 0 to s.height
        return a to (s.height - 1 downTo a).first(::seen) + 1
    }

    override fun onDraw(canvas: Canvas) {
        val f = fitted ?: return; val first = shown.firstOrNull() ?: return
        val planeW = first.bitmap.width / (first.cue.size.takeIf { it > 0 } ?: return)
        val planeH = if (first.cue.bitmapHeight > 0) first.bitmap.height / first.cue.bitmapHeight else planeW * 9 / 16
        val parts = shown.map { s -> val w = s.bitmap.width.toFloat(); val h = s.bitmap.height.toFloat(); PicturePlaces.Part(s.cue.position * planeW - anchor(s.cue.positionAnchor) * w, s.cue.line * planeH - anchor(s.cue.lineAnchor) * h, w, h, s.inkTop.toFloat(), s.inkBottom.toFloat()) }
        val pw = f.width * scaleW; val ph = f.height * scaleH; val left = (width - pw) / 2; val top = (height - ph) / 2
        PicturePlaces.places(parts, planeW, planeH, pw, ph, style, f).forEachIndexed { i, p -> to.set(left + p.left, top + p.top, left + p.left + p.width, top + p.top + p.height); canvas.drawBitmap(shown[i].bitmap, null, to, paint) }
    }
    private fun anchor(a: Int) = when (a) { Cue.ANCHOR_TYPE_MIDDLE -> 0.5f; Cue.ANCHOR_TYPE_END -> 1f; else -> 0f }
}
