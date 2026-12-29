package com.jelly.jellyreco.player

import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Blu-ray picture subtitles (PGS). Media3 has its own parser, but that one leaves white at 235 of 255 (it
 * doesn't expand the video range) and only shows the last of several pictures on screen at the same time.
 * Colours come out as the video's own code values; for HDR films [HdrSubtitleColors] turns them into
 * what the screen shows.
 */
@OptIn(UnstableApi::class)
class PgsParser : SubtitleParser {
    private class Picture(val width: Int, val height: Int, val data: ByteArrayOutputStream, val total: Int)
    private class Placed(val id: Int, val x: Int, val y: Int, val crop: IntArray?)

    private val palettes = HashMap<Int, IntArray>()
    private val pictures = HashMap<Int, Picture>()
    private var placed = emptyList<Placed>()
    private var planeWidth = 0
    private var planeHeight = 0
    private var paletteId = 0

    override fun getCueReplacementBehavior() = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE

    override fun reset() { palettes.clear(); pictures.clear(); placed = emptyList() }

    override fun parse(data: ByteArray, offset: Int, length: Int, options: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
        val b = inflated(data, offset, length)
        var p = 0
        val end = b.size
        val cues = ArrayList<Cue>()
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        while (p + 3 <= end) {
            val type = u8(p)
            val size = u16(p + 1)
            val at = p + 3
            if (at + size > end) break
            when (type) {
                0x14 -> if (size >= 2) {           // palette
                    val colors = palettes.getOrPut(u8(at)) { IntArray(256) }
                    var i = at + 2
                    while (i + 5 <= at + size) {
                        colors[u8(i)] = color(u8(i + 1), u8(i + 2), u8(i + 3), u8(i + 4))
                        i += 5
                    }
                }
                0x15 -> if (size >= 4) {           // picture, possibly in several pieces
                    val id = u16(at)
                    if (u8(at + 3) and 0x80 != 0 && size >= 11) {
                        val total = (u8(at + 4) shl 16) or u16(at + 5)
                        val out = ByteArrayOutputStream(total).apply { write(b, at + 11, size - 11) }
                        pictures[id] = Picture(u16(at + 7), u16(at + 9), out, total - 4)
                    } else pictures[id]?.data?.write(b, at + 4, size - 4)
                }
                0x16 -> if (size >= 11) {          // what's on screen, and where
                    planeWidth = u16(at); planeHeight = u16(at + 2)
                    if (u8(at + 7) and 0x80 != 0) { palettes.clear(); pictures.clear() }   // a new scene
                    paletteId = u8(at + 9)
                    val list = ArrayList<Placed>()
                    var i = at + 11
                    repeat(u8(at + 10)) {
                        if (i + 8 > at + size) return@repeat
                        val cropped = u8(i + 3) and 0x80 != 0
                        val crop = if (cropped && i + 16 <= at + size) IntArray(4) { n -> u16(i + 8 + n * 2) } else null
                        list += Placed(u16(i), u16(i + 4), u16(i + 6), crop)
                        i += if (cropped) 16 else 8
                    }
                    placed = list
                }
                0x80 -> placed.forEach { cue(it)?.let(cues::add) }
            }
            p = at + size
        }
        output.accept(CuesWithTiming(cues, C.TIME_UNSET, C.TIME_UNSET))
    }

    private fun inflated(data: ByteArray, offset: Int, length: Int): ByteArray {
        val raw = data.copyOfRange(offset, offset + length)
        if (raw.isEmpty() || raw[0] != 0x78.toByte()) return raw
        val inflater = Inflater()
        return try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream(raw.size * 4)
            val buffer = ByteArray(16_384)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0) break
                out.write(buffer, 0, n)
            }
            if (inflater.finished()) out.toByteArray() else raw
        } catch (_: java.util.zip.DataFormatException) { raw } finally { inflater.end() }
    }

    private fun cue(at: Placed): Cue? {
        val picture = pictures[at.id] ?: return null
        val colors = palettes[paletteId] ?: return null
        if (planeWidth == 0 || planeHeight == 0 || picture.width == 0 || picture.height == 0 || picture.data.size() < picture.total) return null
        var bitmap = Bitmap.createBitmap(pixels(picture, colors), picture.width, picture.height, Bitmap.Config.ARGB_8888)
        at.crop?.let { (x, y, w, h) ->
            if (w > 0 && h > 0 && x + w <= picture.width && y + h <= picture.height) bitmap = Bitmap.createBitmap(bitmap, x, y, w, h)
        }
        return Cue.Builder().setBitmap(bitmap)
            .setPosition(at.x.toFloat() / planeWidth).setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(at.y.toFloat() / planeHeight, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(bitmap.width.toFloat() / planeWidth).setBitmapHeight(bitmap.height.toFloat() / planeHeight)
            .build()
    }

    private fun pixels(picture: Picture, colors: IntArray): IntArray {
        val b = picture.data.toByteArray()
        val out = IntArray(picture.width * picture.height)
        var i = 0
        var o = 0
        while (i < b.size && o < out.size) {
            val c = b[i++].toInt() and 0xFF
            if (c != 0) { out[o++] = colors[c]; continue }
            if (i >= b.size) break
            val flags = b[i++].toInt() and 0xFF
            if (flags == 0) continue                    // end of the line
            var run = flags and 0x3F
            if (flags and 0x40 != 0 && i < b.size) run = (run shl 8) or (b[i++].toInt() and 0xFF)
            val color = if (flags and 0x80 != 0 && i < b.size) colors[b[i++].toInt() and 0xFF] else colors[0]
            val to = minOf(out.size, o + run)
            java.util.Arrays.fill(out, o, to, color)
            o = to
        }
        return out
    }

    companion object {
        /** Video range (16–235) BT.709 to full range RGB, so white (235) is 255. */
        fun color(y: Int, cr: Int, cb: Int, a: Int): Int {
            val l = 1.164384 * (y - 16)
            fun c(v: Double) = Math.round(v).toInt().coerceIn(0, 255)
            val r = c(l + 1.792741 * (cr - 128))
            val g = c(l - 0.213249 * (cb - 128) - 0.532909 * (cr - 128))
            val bl = c(l + 2.112402 * (cb - 128))
            return (a shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }

    /** Picture subtitles through [PgsParser], everything else as before. */
    /** A whole .sup file next to the film: "PG", the time, then the same blocks as inside a film. */
    private class Sup : SubtitleParser {
        override fun getCueReplacementBehavior() = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
        override fun parse(data: ByteArray, offset: Int, length: Int, options: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
            val inner = PgsParser(); val set = ByteArrayOutputStream(); var p = offset; val end = offset + length
            fun u(i: Int, n: Int): Long { var v = 0L; for (k in 0 until n) v = v shl 8 or (data[i + k].toLong() and 255); return v }
            while (p + 13 <= end && data[p] == 'P'.code.toByte() && data[p + 1] == 'G'.code.toByte()) {
                val time = u(p + 2, 4) * 100 / 9; val size = u(p + 11, 2).toInt(); if (p + 13 + size > end) break
                set.write(data, p + 10, 3 + size)
                if (data[p + 10] == 0x80.toByte()) { val b = set.toByteArray(); set.reset(); inner.parse(b, 0, b.size, SubtitleParser.OutputOptions.allCues()) { c -> output.accept(CuesWithTiming(c.cues, time, C.TIME_UNSET)) } }
                p += 13 + size
            }
        }
    }

    class Factory(private val others: SubtitleParser.Factory) : SubtitleParser.Factory {
        private fun ours(f: Format) = f.sampleMimeType == MimeTypes.APPLICATION_PGS
        override fun supportsFormat(format: Format) = ours(format) || others.supportsFormat(format)
        override fun getCueReplacementBehavior(format: Format) =
            if (ours(format)) Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE else others.getCueReplacementBehavior(format)
        override fun create(format: Format): SubtitleParser = if (!ours(format)) others.create(format) else if (format.containerMimeType == null) Sup() else PgsParser()
    }
}
