package com.jelly.jellyreco.player

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** The same font under another name: only its table of names is new, put behind the rest. */
object FontName {
    fun renamed(font: ByteArray, family: String, style: String): ByteArray {
        val names = names(listOf(1 to family, 2 to style, 4 to "$family $style", 6 to "$family-$style")); val start = (font.size + 3) / 4 * 4
        val out = font.copyOf(start + names.size); names.copyInto(out, start); val b = ByteBuffer.wrap(out)
        for (i in 0 until b.getShort(4)) {
            val at = 12 + 16 * i
            if (String(out, at, 4, Charsets.US_ASCII) == "name") { b.putInt(at + 4, sum(names)); b.putInt(at + 8, start); b.putInt(at + 12, names.size); return out }
        }
        return font
    }
    private fun names(all: List<Pair<Int, String>>): ByteArray {
        val head = ByteArrayOutputStream(); val text = ByteArrayOutputStream(); val d = DataOutputStream(head)
        d.writeShort(0); d.writeShort(all.size); d.writeShort(6 + 12 * all.size)
        for ((id, value) in all) { val v = value.toByteArray(Charsets.UTF_16BE); for (x in listOf(3, 1, 0x409, id, v.size, text.size())) d.writeShort(x); text.write(v) }
        return (head.toByteArray() + text.toByteArray()).let { it.copyOf((it.size + 3) / 4 * 4) }
    }
    private fun sum(table: ByteArray): Int { val b = ByteBuffer.wrap(table); var s = 0; while (b.remaining() >= 4) s += b.getInt(); return s }
}
