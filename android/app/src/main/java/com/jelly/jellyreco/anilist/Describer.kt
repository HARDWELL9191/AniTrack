package com.jelly.jellyreco.anilist

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.concurrent.Executors
import kotlin.math.sqrt

/** BERT's own way to split words (what bge-small-en-v1.5 reads), as in the PC app. */
class WordPieces(vocab: List<String>) {
    private val ids = HashMap<String, Long>(vocab.size * 2).apply { vocab.forEachIndexed { i, w -> put(w, i.toLong()) } }
    private val unknown = ids.getValue("[UNK]"); private val start = ids.getValue("[CLS]"); private val end = ids.getValue("[SEP]")

    /** `[CLS] words [SEP]`, at most `limit` long. */
    fun encode(text: String, limit: Int = 128): LongArray {
        val out = ArrayList<Long>(limit); out += start
        words@ for (w in words(text)) for (p in pieces(w)) { if (out.size >= limit - 1) break@words; out += p }
        out += end; return out.toLongArray()
    }
    private fun pieces(word: String): List<Long> {
        val c = word.codePoints().toArray(); if (c.size > 100) return listOf(unknown)
        val out = ArrayList<Long>(); var from = 0
        while (from < c.size) {
            var to = c.size; var hit: Long? = null
            while (from < to) { hit = ids[(if (from > 0) "##" else "") + String(c, from, to - from)]; if (hit != null) break; to-- }
            out += hit ?: return listOf(unknown); from = to
        }
        return out
    }
    private fun words(text: String): List<String> {
        val spaced = StringBuilder(text.length + 16)
        text.codePoints().forEach { c -> when {
            c == 0 || c == 0xFFFD || (!space(c) && Character.getType(c).let { it == Character.CONTROL.toInt() || it == Character.FORMAT.toInt() }) -> {}
            Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN && Character.isIdeographic(c) && c != 0x3007 -> spaced.append(' ').appendCodePoint(c).append(' ')
            space(c) -> spaced.append(' '); else -> spaced.appendCodePoint(c)
        } }
        val out = ArrayList<String>()
        for (raw in spaced.split(' ')) {
            if (raw.isEmpty()) continue; val now = StringBuilder()
            Normalizer.normalize(raw.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD).codePoints().forEach { c -> when {
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> {}
                mark(c) -> { if (now.isNotEmpty()) { out += now.toString(); now.clear() }; out += String(Character.toChars(c)) }
                else -> now.appendCodePoint(c)
            } }
            if (now.isNotEmpty()) out += now.toString()
        }
        return out
    }
    private fun space(c: Int) = c == 9 || c == 10 || c == 13 || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()
    private fun mark(c: Int) = c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126 || Character.getType(c).toByte() in PUNCTUATION
    private companion object { val PUNCTUATION = setOf(Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION) }
}

/** Vectors on the disk: each description is read by the model once. A record cut off by a crash goes; behind it everything would be read shifted. */
class VectorFile(private val file: File, private val most: Int = 6000) {
    val all = LinkedHashMap<Long, FloatArray>()
    init {
        if (file.exists()) try {
            DataInputStream(file.inputStream().buffered()).use { i -> if (i.readInt() == MAGIC) while (true) { val k = try { i.readLong() } catch (_: java.io.EOFException) { break }; val b = ByteArray(SIZE * 4); try { i.readFully(b) } catch (_: java.io.EOFException) { break }; all[k] = FloatArray(SIZE).also { ByteBuffer.wrap(b).asFloatBuffer().get(it) } } }
            val right = if (all.isEmpty()) 0L else 4L + records() * STEP; if (file.length() != right) RandomAccessFile(file, "rw").use { it.setLength(right) }
        } catch (_: java.io.IOException) { all.clear(); file.delete() }
    }
    private fun records() = (file.length() - 4) / STEP
    fun add(new: Map<Long, FloatArray>) {
        if (new.isEmpty()) return; all.putAll(new)
        try {
            if (all.size > most) { val drop = all.size - most * 9 / 10; all.keys.take(drop).forEach(all::remove); val t = File(file.path + ".new"); t.outputStream().buffered().use { o -> o.write(ByteBuffer.allocate(4).putInt(MAGIC).array()); all.forEach { (k, v) -> o.write(bytes(k, v)) } }; if (!t.renameTo(file)) t.delete(); return }
            val first = !file.exists() || file.length() < 4; java.io.FileOutputStream(file, !first).buffered().use { o -> if (first) o.write(ByteBuffer.allocate(4).putInt(MAGIC).array()); new.forEach { (k, v) -> o.write(bytes(k, v)) } }
        } catch (_: java.io.IOException) {}   // worked out again next time
    }
    private fun bytes(k: Long, v: FloatArray) = ByteBuffer.allocate(STEP).putLong(k).also { b -> v.forEach(b::putFloat) }.array()
    companion object { const val SIZE = 384; private const val STEP = 8 + SIZE * 4; private const val MAGIC = 0x4A524231 }
}

/**
 * How alike two anime descriptions are, worked out on the phone with bge-small-en-v1.5 (the PC app's model). Only ever used for AniList's anime.
 * Off while the battery saver is on or the phone is hot; the model leaves the memory 45 seconds after it was last needed.
 */
class Describer(private val context: Context) {
    private val one = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "describer") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + one)
    private val store by lazy { VectorFile(File(context.cacheDir, "vectors-bge-small-int8-1.bin")) }
    private var words: WordPieces? = null; private var session: OrtSession? = null; private var leaving: Job? = null; private var broken = false

    val allowed: Boolean get() { val p = context.getSystemService(PowerManager::class.java); return !p.isPowerSaveMode && p.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE }

    /** What's known already; the model stays off. */
    suspend fun known(all: Collection<Media>): Map<Int, FloatArray> = withContext(one) { all.mapNotNull { m -> store.all[key(m)]?.let { m.id to it } }.toMap() }

    suspend fun vectors(all: Collection<Media>): Map<Int, FloatArray> = withContext(one) {
        val out = HashMap<Int, FloatArray>(); val new = LinkedHashMap<Long, FloatArray>()
        try {
            for (m in all) { val k = key(m); val v = store.all[k] ?: new[k] ?: run { coroutineContext.ensureActive(); if (!allowed) null else read(text(m))?.also { new[k] = it } }; if (v != null) out[m.id] = v }
        } finally { withContext(NonCancellable) { store.add(new) } }
        out
    }

    private fun read(text: String): FloatArray? {
        if (broken) return null
        leaving?.cancel()
        try {
            val env = OrtEnvironment.getEnvironment()
            val s = session ?: run {
                val model = context.assets.open("ai/model.onnx").use { it.readBytes() }
                if (words == null) words = WordPieces(context.assets.open("ai/vocab.txt").bufferedReader().readLines())
                OrtSession.SessionOptions().use { o -> o.setIntraOpNumThreads(2); env.createSession(model, o) }.also { session = it }
            }
            val ids = words!!.encode(text); val shape = longArrayOf(1, ids.size.toLong())
            fun input(v: LongArray) = OnnxTensor.createTensor(env, LongBuffer.wrap(v), shape)
            return input(ids).use { a -> input(LongArray(ids.size) { 1 }).use { b -> input(LongArray(ids.size)).use { c ->
                // The first place holds the whole text's vector.
                s.run(mapOf("input_ids" to a, "attention_mask" to b, "token_type_ids" to c)).use { r -> val f = (r[0] as OnnxTensor).floatBuffer; unit(FloatArray(VectorFile.SIZE).also { f.get(it) }) }
            } } }
        } catch (e: ai.onnxruntime.OrtException) { android.util.Log.w("JellyReco", "AI model: ${e.message}"); broken = true; return null
        } finally { leaving = scope.launch { delay(45_000); session?.close(); session = null; words = null } }
    }

    companion object {
        /** AniReco's recipe: name, genres, up to six tags, the beginning of the description. */
        fun text(m: Media) = "${m.title.english ?: m.title.romaji ?: m.title.userPreferred ?: ""}. ${m.genres.orEmpty().joinToString(", ")}. ${m.visibleTags.take(6).joinToString(", ") { it.name }}. ${m.plainDescription.take(500)}"
        fun hash(s: String): Long { var h = -0x340d631b7bdddcdbL; for (b in s.toByteArray()) { h = h xor (b.toLong() and 0xff); h *= 0x100000001b3L }; return h }
        fun key(m: Media) = hash("${m.id}|${text(m)}")
        fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }
        fun unit(v: FloatArray): FloatArray { val n = sqrt(dot(v, v)); return if (n > 0) FloatArray(v.size) { v[it] / n } else v }
        fun sum(all: List<Pair<FloatArray, Float>>): FloatArray? { if (all.isEmpty()) return null; val out = FloatArray(all[0].first.size); for ((v, w) in all) for (i in out.indices) out[i] += v[i] * w; return out }

        /** For the picks: 0 to 1 within this round. A show without a description isn't in it. */
        fun closeness(likes: List<Pair<FloatArray, Double>>, others: Map<Int, FloatArray>): Map<Int, Double>? {
            val taste = unit(sum(likes.map { it.first to it.second.toFloat() }) ?: return null); val near = others.mapValues { dot(taste, it.value) }
            val lo = near.values.minOrNull() ?: 0f; val span = maxOf((near.values.maxOrNull() ?: 1f) - lo, 0.0001f); return near.mapValues { ((it.value - lo) / span).toDouble() }
        }
        /** How close a show is to your taste without its own share in it. */
        fun withoutItself(raw: FloatArray, v: FloatArray, w: Float): Float { val rv = dot(raw, v); val n = dot(raw, raw) - 2 * w * rv + w * w; return if (n > 1e-9f) (rv - w) / sqrt(n) else 0f }
    }
}
