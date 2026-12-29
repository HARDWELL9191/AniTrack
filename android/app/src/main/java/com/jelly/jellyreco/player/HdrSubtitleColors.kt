package com.jelly.jellyreco.player

import android.graphics.Bitmap
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * On HDR10 and Dolby Vision films, picture subtitles are stored in the film's own HDR colours, where normal
 * white is only about 58 % of the scale. Read as normal colours they look grey. This turns them into
 * normal ones, with HDR's reference white (203 nits, BT.2408) as full white.
 */
object HdrSubtitleColors {
    private const val WHITE = 203.0

    /** SMPTE ST 2084: a code value (0–1) to light in nits. */
    fun pqToNits(v: Double): Double {
        val p = v.pow(1 / 78.84375)
        return 10_000 * (maxOf(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p)).pow(1 / 0.1593017578125)
    }

    private val light = DoubleArray(256) { pqToNits(it / 255.0) / WHITE }

    private fun encode(v: Double): Int {
        val c = v.coerceIn(0.0, 1.0)
        val s = if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055
        return (s * 255).roundToInt()
    }

    fun convert(argb: Int): Int {
        if (argb ushr 24 == 0) return 0
        val r = light[argb shr 16 and 0xFF]; val g = light[argb shr 8 and 0xFF]; val b = light[argb and 0xFF]
        // BT.2020 to BT.709 primaries.
        val r7 = 1.660491 * r - 0.587641 * g - 0.072850 * b
        val g7 = -0.124550 * r + 1.132900 * g - 0.008349 * b
        val b7 = -0.018151 * r - 0.100579 * g + 1.118730 * b
        return (argb and -0x1000000) or (encode(r7) shl 16) or (encode(g7) shl 8) or encode(b7)
    }

    fun convert(bitmap: Bitmap): Bitmap {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        // Few different colours per picture, long runs of the same one.
        val known = HashMap<Int, Int>()
        var last = 0
        var lastOut = 0
        for (i in px.indices) {
            val c = px[i]
            if (c != last) { last = c; lastOut = known.getOrPut(c) { convert(c) } }
            px[i] = lastOut
        }
        return Bitmap.createBitmap(px, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    }
}
