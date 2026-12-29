package com.jelly.jellyreco

import com.jelly.jellyreco.anilist.Describer
import com.jelly.jellyreco.anilist.VectorFile
import com.jelly.jellyreco.anilist.WordPieces
import com.jelly.jellyreco.data.AppJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class DescriberTest {
    private val tiny = WordPieces("[PAD]\n[UNK]\n[CLS]\n[SEP]\nhello\nworld\n,\n!\nun\n##aff\n##able\ncafe\n日\n本".lines())
    @Test fun splitsWords() { assertArrayEquals(longArrayOf(2, 4, 6, 5, 7, 8, 9, 10, 11, 12, 13, 3), tiny.encode("Hello, WORLD! unaffable Café 日本")); assertArrayEquals(longArrayOf(2, 1, 4, 3), tiny.encode("zzz hello hello hello", 4)) }

    /** The same numbers as the model's own word splitter. */
    @Test fun sameAsTheMakers() {
        val samples = javaClass.getResource("/samples.json"); assumeTrue(samples != null); val w = WordPieces(javaClass.getResource("/vocab.txt")!!.readText().trimEnd('\n').lines())
        for (s in AppJson.parseToJsonElement(samples!!.readText()).jsonArray) { val o = s.jsonObject; val t = o["text"]!!.jsonPrimitive.content; assertEquals(t, o["ids"]!!.jsonArray.map { it.jsonPrimitive.long }, w.encode(t).toList()) }
    }

    @Test fun keptOnTheDisk() {
        val f = File.createTempFile("vectors", ".bin").apply { delete() }; fun v(x: Float) = FloatArray(VectorFile.SIZE) { x + it }
        VectorFile(f).add(mapOf(1L to v(1f))); VectorFile(f).add(mapOf(-2L to v(2f), 3L to v(3f))); assertEquals(setOf(1L, -2L, 3L), VectorFile(f).all.keys); assertArrayEquals(v(2f), VectorFile(f).all[-2L], 0f)
        // Cut off in the middle of the last one: that one goes, and the next is read right.
        RandomAccessFile(f, "rw").use { it.setLength(it.length() - 100) }; VectorFile(f).apply { assertEquals(setOf(1L, -2L), all.keys); add(mapOf(4L to v(4f))) }; assertArrayEquals(v(4f), VectorFile(f).all[4L], 0f)
        f.writeText("nonsense"); assertTrue(VectorFile(f).all.isEmpty()); VectorFile(f).add(mapOf(5L to v(5f))); assertEquals(setOf(5L), VectorFile(f).all.keys)
        VectorFile(f, 10).apply { add((10L..25L).associateWith { v(1f) }); assertEquals(9, all.size) }; assertEquals(9, VectorFile(f, 10).all.size); f.delete()
    }

    @Test fun closeness() {
        val a = floatArrayOf(1f, 0f, 0f); val b = floatArrayOf(0f, 1f, 0f); val c = Describer.closeness(listOf(a to 2.0, b to -1.0), mapOf(1 to a, 2 to b, 3 to floatArrayOf(0f, 0f, 1f)))!!
        assertEquals(1.0, c[1]!!, 1e-6); assertEquals(0.0, c[2]!!, 1e-6); assertTrue(c[3]!! in 0.2..0.5); assertEquals(null, Describer.closeness(emptyList(), mapOf(1 to a)))
        assertEquals(0f, Describer.withoutItself(floatArrayOf(2f, 1f, 0f), a, 2f), 1e-6f)   // without itself nothing is left that's like it
    }
}
