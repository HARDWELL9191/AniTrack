package com.jelly.jellyreco.anilist

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** An anime on your server as part of your taste. `liked`: you watched it or made it a favourite; else you just have it. */
class ServerTaste(val media: Media, val weight: Double, val liked: Boolean)

/** What you like, as weights of genres and tags (the iPhone's Recommender.TasteProfile). */
class TasteProfile {
    val features = HashMap<String, Double>()
    var norm = 0.0; private set

    fun add(m: Media, weight: Double) { for ((k, v) in vector(m)) features.merge(k, v * weight, Double::plus) }
    fun finish() { norm = sqrt(features.values.sumOf { it * it }) }

    /** `without`: this show's own weight, so a show on your list is compared with the rest of it. */
    fun similarity(m: Media, without: Double = 0.0): Double {
        if (norm <= 0) return 0.0
        val v = vector(m); val size = sqrt(v.values.sumOf { it * it }); if (size <= 0) return 0.0
        var all = norm * norm; var dot = 0.0
        for ((k, x) in v) { val f = features[k] ?: 0.0; val rest = f - x * without; all += rest * rest - f * f; dot += x * rest }
        return if (all <= 1e-9) 0.0 else dot / (sqrt(all) * size)
    }
    fun highlights(m: Media, limit: Int = 3) = vector(m).map { (k, v) -> k to (features[k] ?: 0.0) * v }.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first.drop(2) }
    fun top(prefix: String, count: Int) = features.filter { it.key.startsWith(prefix) && it.value > 0 }.entries.sortedByDescending { it.value }.take(count).map { it.key.drop(prefix.length) }

    companion object {
        fun vector(m: Media): Map<String, Double> = buildMap {
            m.genres.orEmpty().forEach { put("g:$it", 1.0) }
            m.tags.orEmpty().forEach { t -> val r = (t.rank ?: 50) / 100.0; if (r >= 0.3) put("t:${t.name}", r) }
        }

        /** How strongly an entry says "I liked this" (above 0) or "not for me" (below). 10/10 = 2.0, 8 = 1.39, 6 = 0.91. */
        fun weight(e: ListEntry, mean: Double, spread: Double): Double {
            val s = e.points
            if (s > 0) return when (e.status) {
                "COMPLETED", "REPEATING", "PLANNING" -> { val t = min(1.0, s / 100); 0.3 + 1.7 * t * t }
                "DROPPED" -> -1.0 - 0.5 * (1 - min(1.0, s / 100))
                else -> min(2.0, max(-1.0, (s - mean) / max(spread, 8.0) + 0.6))
            }
            return when (e.status) { "COMPLETED", "REPEATING" -> 0.7; "CURRENT", "PLANNING" -> 0.5; "PAUSED" -> 0.1; "DROPPED" -> -1.0; else -> 0.0 }
        }

        /** A show you plan counts once, and not at all when you watched another season of it. */
        fun weights(entries: List<ListEntry>, server: List<ServerTaste> = emptyList(), series: AnimeSeries = AnimeSeries.shared): Map<Int, Double> {
            val scored = entries.map { it.points }.filter { it > 0 }
            val mean = if (scored.isEmpty()) 70.0 else scored.average()
            val spread = sqrt(if (scored.isEmpty()) 0.0 else scored.sumOf { (it - mean) * (it - mean) } / scored.size)
            val out = HashMap<Int, Double>(); for (e in entries) out[e.mediaId] = weight(e, mean, spread)
            val planned = entries.filter { it.status == "PLANNING" && it.points == 0.0 }.mapTo(HashSet()) { it.mediaId }
            for (show in ShowGroups.group(entries.map { it.media }, series)) { val open = show.filter { it.id in planned }; (if (open.size == show.size) open.drop(1) else open).forEach { out[it.id] = 0.0 } }
            val listed = entries.mapTo(HashSet()) { it.mediaId }
            for (s in server) if (s.media.id !in listed || (s.liked && s.media.id in planned)) out[s.media.id] = s.weight
            return out
        }
    }
}

/** Match % for any anime: how close it is to your AniList list. */
class Matcher(entries: List<ListEntry>, series: AnimeSeries = AnimeSeries.shared) {
    val weights = TasteProfile.weights(entries, series = series)
    private val profile = TasteProfile().apply { for (e in entries) weights[e.mediaId]?.takeIf { it != 0.0 }?.let { add(e.media, it) }; finish() }
    private val ratings = entries.filter { it.points > 0 }.associate { it.mediaId to min(1.0, it.points / 100) }
    private val low: Double; private val high: Double
    private val known = HashMap<Int, Int>()

    init {
        // Shows you liked say what a very high match is, the spread of your list what a low one is.
        fun own(e: ListEntry) = profile.similarity(e.media, weights[e.mediaId] ?: 0.0)
        val liked = entries.filter { (weights[it.mediaId] ?: 0.0) > 0.5 }.map(::own).sorted(); val all = entries.filter { it.status != "PLANNING" }.map(::own).sorted()
        val hi = if (liked.isEmpty()) 0.6 else liked[min(liked.size - 1, (liked.size * 0.75).toInt())]
        low = if (all.isEmpty()) 0.0 else min(all[((all.size - 1) * 0.1).toInt()], hi * 0.4); high = max(hi, low + 0.05)
    }

    /** `ai`: how close its description is to your taste, -1..1, once the phone has worked it out. Null while your list is empty. */
    fun match(m: Media, ai: Double? = null): Int? {
        if (profile.norm <= 0) return null
        if (ai == null) known[m.id]?.let { return it }
        var z = ((profile.similarity(m, weights[m.id] ?: 0.0) - low) / (high - low)).coerceIn(-1.0, 1.0)
        if (ai != null) z = 0.55 * z + 0.45 * ai
        val r = ratings[m.id]
        val out = (if (r != null) 20 + 79 * (0.95 * r + 0.05 * z.coerceIn(0.0, 1.0)) else if (z >= 0) 50 + 49 * min(z, 1.0) else 50 + 30 * z).roundToInt()
        if (ai == null) known[m.id] = out
        return out
    }
}

/**
 * The AI part of match %: how close a show's description is to your taste. Shows nobody read yet wait until scrolling has settled, then go in small batches.
 * It belongs to one state of your list; a changed list gets a new one. Everything here runs on the main thread, the reading doesn't.
 */
class Closeness(private val reader: Describer, private val entries: List<ListEntry>, private val matcher: Matcher, private val scope: CoroutineScope, private val changed: () -> Unit) {
    private val near = HashMap<Int, Double>(); private val shown = HashMap<Int, Int?>(); private val waiting = LinkedHashMap<Int, Media>(); private val asked = HashSet<Int>()
    private var raw: FloatArray? = null; private var taste = FloatArray(0); private var own = emptyMap<Int, Float>(); private var low = 0.5f; private var high = 0.95f
    private var batch: Job? = null; private val start = scope.launch { prepare() }

    fun match(m: Media): Int? = if (m.id in shown) shown[m.id] else { val n = near[m.id]; if (n == null && asked.add(m.id)) { waiting[m.id] = m; schedule() }; matcher.match(m, n).also { shown[m.id] = it } }
    fun stop() { start.cancel(); batch?.cancel() }

    private suspend fun prepare() {
        if (!reader.allowed) return
        val w = matcher.weights; val strong = entries.filter { Math.abs(w[it.mediaId] ?: 0.0) >= 0.4 }.sortedByDescending { Math.abs(w[it.mediaId] ?: 0.0) }.take(40).map { it.media }; if (strong.isEmpty()) return
        val v = reader.vectors(strong); val share = v.mapValues { (w[it.key] ?: 0.0).toFloat() }; val sum = Describer.sum(v.map { it.value to share.getValue(it.key) }) ?: return
        // What your own list looks like says what's close and what isn't.
        val sims = reader.known(entries.filter { it.status != "PLANNING" }.take(150).map { it.media }).map { (id, x) -> Describer.withoutItself(sum, x, share[id] ?: 0f) }.sorted()
        if (sims.size >= 3) { low = sims[((sims.size - 1) * 0.1).toInt()]; high = sims[((sims.size - 1) * 0.9).toInt()] }
        own = share; taste = Describer.unit(sum); raw = sum; put(reader.known(waiting.values.toList())); if (waiting.isNotEmpty()) schedule()
    }
    private fun put(v: Map<Int, FloatArray>) {
        val sum = raw ?: return; if (v.isEmpty()) return; val span = maxOf(high - low, 0.0001f)
        for ((id, x) in v) { val c = own[id]?.let { Describer.withoutItself(sum, x, it) } ?: Describer.dot(taste, x); near[id] = ((c - low) / span).toDouble().coerceIn(-1.0, 1.0); waiting.remove(id); shown.remove(id) }
        changed()
    }
    private fun schedule() { if (raw == null) return; batch?.cancel(); batch = scope.launch { delay(2_500); while (waiting.isNotEmpty() && reader.allowed) { val now = waiting.values.take(30); now.forEach { waiting.remove(it.id) }; put(reader.vectors(now)) } } }
}
