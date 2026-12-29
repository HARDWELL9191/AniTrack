package com.jelly.jellyreco.lists

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.anilist.TitleKey
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.data.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Genres, tags, studios and decades of titles, as weights (the iPhone's TasteProfile). */
class Profile {
    val features = HashMap<String, Double>(); var norm = 0.0; private set
    fun add(v: Map<String, Double>, w: Double) { for ((k, x) in v) features.merge(k, x * w, Double::plus) }
    fun finish() = apply { norm = sqrt(features.values.sumOf { it * it }) }
    fun similarity(v: Map<String, Double>, without: Double = 0.0): Double {
        if (norm <= 0) return 0.0
        val size = sqrt(v.values.sumOf { it * it }); if (size <= 0) return 0.0
        var all = norm * norm; var dot = 0.0
        for ((k, x) in v) { val f = features[k] ?: 0.0; val rest = f - x * without; all += rest * rest - f * f; dot += x * rest }
        return if (all <= 1e-9) 0.0 else dot / (sqrt(all) * size)
    }
    fun top(prefix: String, n: Int) = features.filter { it.key.startsWith(prefix) && it.value > 0 }.entries.sortedByDescending { it.value }.take(n).map { it.key.drop(prefix.length) }
    fun best(v: Map<String, Double>) = v.map { (k, x) -> k to (features[k] ?: 0.0) * x }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    companion object {
        fun vector(genres: List<String>, tags: List<String>, studios: List<String>, year: Int?): Map<String, Double> = buildMap {
            genres.forEach { put("g:$it", 1.0) }; tags.take(15).forEach { put("t:${it.lowercase()}", 0.6) }; studios.take(3).forEach { put("s:$it", 0.45) }; year?.let { put("d:${it / 10 * 10}", 0.15) }
        }
        fun vector(i: Item) = vector(i.genres.orEmpty(), i.tags.orEmpty(), i.studios.orEmpty().mapNotNull { it.name }, i.year)
        /** TMDB's shows have joined genres ("Action & Adventure"); your server usually has both halves. */
        fun vector(t: Title) = vector(t.genres.flatMap { g -> if ('&' in g) g.split('&').map(String::trim) + g else listOf(g) }, t.tags, emptyList(), t.year)
    }
}

/** What watching, favourites and thumbs say about a title; `planned` when they say nothing. */
object Signal {
    fun of(i: Item, d: UserData?, planned: Double? = null, watchingCounts: Boolean = true, now: Instant = Instant.now()): Double? {
        if (d?.likes == false) return -1.0
        var w = planned; val days = d?.lastPlayed?.let { runCatching { ChronoUnit.HOURS.between(Instant.parse(it), now) / 24.0 }.getOrNull() } ?: 0.0
        val percent = d?.percent ?: 0.0
        if (d?.played == true) w = 1.0 + min(0.4, max(0, (d.count ?: 1) - 1) * 0.2)   // seen again = loved
        else if (i.type == "Series") {
            val total = i.allCount ?: 0; val watched = max(0, total - (d?.unplayed ?: total))
            if (total > 0 && watched > 0) { val part = watched.toDouble() / total; if (part < 0.35 && days > 60) w = -0.6 else if (watchingCounts) w = 0.4 + 0.6 * part }
        } else if (percent > 0) w = if (percent < 25 && days > 30) -0.4 else if (watchingCounts) max(w ?: 0.0, 0.4) else w
        if (d?.favourite == true) w = max(w ?: 0.0, 0.0) + 0.9
        if (d?.likes == true) w = max(w ?: 0.0, 0.0) + 0.5
        return w
    }
}

enum class Why { Liked, Planned, Have }
class Taste(val item: Item, val weight: Double, val why: Why)

/** Every way a saved title could be one on your server: ids first, then names. */
class ServerIndex(items: Collection<Item> = emptyList()) {
    private val anilist = HashMap<Int, Item>(); private val mal = HashMap<Int, Item>(); private val names = HashMap<String, MutableList<Item>>()
    private val tmdb = HashMap<String, Item>(); private val imdb = HashMap<String, Item>(); private val tvdb = HashMap<String, Item>()
    init {
        for (i in items) {
            val k = if (i.type == "Series") "s" else if (i.type == "Movie") "m" else continue
            for ((n, v) in i.ids.orEmpty()) when (n.lowercase()) {
                "anilist" -> v.toIntOrNull()?.let { anilist[it] = i }; "myanimelist", "mal" -> v.toIntOrNull()?.let { mal[it] = i }
                "tmdb" -> tmdb["$k:$v"] = i; "imdb" -> imdb[v] = i; "tvdb" -> if (k == "s") tvdb[v] = i
            }
            for (n in setOfNotNull(i.name, i.original)) { val key = TitleKey.make(n); if (key.length >= 3) names.getOrPut("$k:$key") { ArrayList() } += i }
        }
    }
    private fun named(all: List<String>, movie: Boolean, year: Int?): Item? = all.firstNotNullOfOrNull { n ->
        val same = names["${if (movie) "m" else "s"}:${TitleKey.make(n)}"].orEmpty()
        // A remake isn't the film you have; a show's later seasons are the same show.
        same.firstOrNull { year == null || it.year == null || Math.abs(it.year - year) <= 1 } ?: if (movie) null else same.firstOrNull()
    }
    fun find(m: Media): Item? = anilist[m.id] ?: m.idMal?.let(mal::get) ?: named(m.names, m.isMovie, m.seasonYear)
    fun find(t: Title): Item? {
        val byId = if (t.isAniList) anilist[t.sourceId] else tmdb["${if (t.isMovie) "m" else "s"}:${t.sourceId}"] ?: t.imdbId?.let(imdb::get) ?: t.tvdbId?.let { tvdb["$it"] }
        return byId ?: named(listOfNotNull(t.title, t.originalTitle), t.isMovie, t.year)
    }
}

/** Your server's films and shows, what they say about your taste, and match % (the iPhone's RecoEngine; no AI on TMDB's titles). Only ever reads from the server. */
class ServerLibrary(private val m: AppModel) {
    /** Goes up when the libraries were read again. */
    var revision by mutableIntStateOf(0); private set
    /** Goes up when percentages changed. */
    var version by mutableIntStateOf(0); private set
    var problem by mutableStateOf<String?>(null); private set
    private var byLibrary = emptyMap<String, List<Item>>(); private var byId = emptyMap<String, Item>(); private var libraryOf = emptyMap<String, String>()
    var index = ServerIndex(); private set
    private var profile = Profile(); private var weights = emptyMap<String, Pair<Double, Why>>(); private var low = 0.0; private var high = 1.0
    private var fans = emptyMap<String, Double>(); private val matches = HashMap<String, Int>()
    private var readAt = 0L; private var job: Job? = null; private var later: Job? = null

    val items get() = byId.values
    fun item(id: String) = byId[id]
    fun library(item: String) = libraryOf[item]

    class Source(val id: String, val name: String, val type: String?)
    /** For You's first choice: your libraries (never one called placeholder or playlists), then All. */
    val sources: List<Source> get() = m.libraries.filter { it.collectionType.orEmpty() in setOf("movies", "tvshows", "mixed", "homevideos", "") && !excluded(it.name) }.map { Source(it.id, it.name, it.collectionType) } + Source(ALL, "All", null)
    val source: Source get() {
        val all = sources; val saved = m.settings.recoSource
        fun plain(s: Source) = s.name.lowercase().let { "anime" in it && "movie" !in it && "film" !in it }
        return all.firstOrNull { it.id == saved } ?: all.firstOrNull { it.name.equals("Anime", true) } ?: all.firstOrNull(::plain) ?: all.first()
    }

    private fun cacheName(c: Jellyfin) = "reco-${m.store.saved.server}-${c.userId}"

    /** Waits until the libraries were read at least once. */
    suspend fun ready() { if (byId.isEmpty() || readAt == 0L) read() }
    fun refreshIfOlder(minutes: Int) { if (job?.isActive != true && byId.isNotEmpty() && System.currentTimeMillis() - readAt > minutes * 60_000L) m.scope.launch { read() } }
    suspend fun read() { (job?.takeIf { it.isActive } ?: m.scope.launch { load() }.also { job = it }).join() }
    /** The account is gone: nothing that's still running may land in the next one. */
    fun close() { job?.cancel(); later?.cancel() }

    private suspend fun load() {
        val c = m.client ?: return; problem = null
        val shape = MapSerializer(String.serializer(), ListSerializer(Item.serializer()))
        // The copy saved last time shows match % at once.
        if (byId.isEmpty()) m.cache.load(cacheName(c), shape)?.let { use(it); rebuild() }
        if (m.libraries.isEmpty()) m.refresh()
        val libs = sources.filter { it.id != ALL }
        if (libs.isEmpty()) { if (byId.isEmpty()) problem = "Couldn't read your library from the server. Pull down to try again."; return }
        val fresh = try { coroutineScope { libs.map { l -> async { l.id to library(c, l) } }.awaitAll().toMap() } } catch (e: ServerProblem) { if (byId.isEmpty()) problem = e.message; return }
        use(fresh); readAt = System.currentTimeMillis(); rebuild()
        m.cache.save(cacheName(c), shape, fresh)
        similar(c)
    }

    private suspend fun library(c: Jellyfin, l: Source): List<Item> {
        val types = when (l.type) { "movies" -> listOf("Movie"); "tvshows" -> listOf("Series"); else -> listOf("Movie", "Series") }
        val out = ArrayList<Item>()
        while (true) { val p = c.items(Query(parent = l.id, types = types, start = out.size, limit = 400, missing = null, moreFields = FIELDS)); out += p.items; if (p.items.isEmpty() || out.size >= p.total || out.size > 20_000) return out }
    }

    private suspend fun use(all: Map<String, List<Item>>) {
        val ids = HashMap<String, Item>(); val libs = HashMap<String, String>()
        for ((l, x) in all) for (i in x) { ids[i.id] = i; libs[i.id] = l }
        val new = withContext(Dispatchers.Default) { ServerIndex(ids.values) }
        byLibrary = all; byId = ids; libraryOf = libs; index = new; revision++
    }

    /** Something was watched, favourited or listed: worked out again a moment later. What was just played is read again. */
    fun changed(played: List<String> = emptyList()) {
        later?.cancel()
        later = m.scope.launch {
            delay(4_000)
            val c = m.client ?: return@launch; val ids = played.filter(byId::containsKey)
            if (ids.isNotEmpty()) try {
                val new = c.items(Query(ids = ids, limit = null, missing = null, moreFields = FIELDS)).items.associateBy { it.id }
                byLibrary = byLibrary.mapValues { (_, l) -> l.map { new[it.id] ?: it } }; byId = byId + new
            } catch (_: ServerProblem) {}
            if (System.currentTimeMillis() - readAt > 15 * 60_000) read() else rebuild()
        }
    }

    private class Built(val profile: Profile, val weights: Map<String, Pair<Double, Why>>, val low: Double, val high: Double)
    private suspend fun rebuild() {
        val all = byId.values.toList(); val data = all.associate { it.id to m.data(it) }; val list = m.storage?.myList.orEmpty().mapNotNullTo(HashSet()) { it.serverId }
        val watching = m.settings.includeWatchingAsLiked; val learn = m.learnFromLibrary; val gone = m.settings.dismissedPicks.toSet()
        val r = withContext(Dispatchers.Default) {
            val p = Profile(); val w = HashMap<String, Pair<Double, Why>>(); val have = ArrayList<Item>(); val liked = ArrayList<Pair<Map<String, Double>, Double>>(); var sum = 0.0
            for (i in all) {
                val own = if (i.id in gone) -1.0 else Signal.of(i, data[i.id], null, watching)
                val s = if (i.id in gone) -1.0 else Signal.of(i, data[i.id], if (i.id in list) 0.5 else null, watching)
                if (s == null) { have += i; continue }
                w[i.id] = s to if (own == null) Why.Planned else Why.Liked
                if (s > 0) sum += s
                val v = Profile.vector(i); p.add(v, s); if (s > 0.5) liked += v to s
            }
            // What you have but haven't watched never counts more than half of what you liked, all together.
            if (learn && have.isNotEmpty() && sum > 0) { val each = min(0.3, 0.5 * sum / have.size); for (i in have) { w[i.id] = each to Why.Have; p.add(Profile.vector(i), each) } }
            p.finish()
            val good = liked.map { p.similarity(it.first, it.second) }.sorted(); val every = all.take(2000).map { p.similarity(Profile.vector(it), w[it.id]?.first ?: 0.0) }.sorted()
            val hi = if (good.isEmpty()) 0.55 else good[min(good.size - 1, (good.size * 0.75).toInt())]; val lo = if (every.isEmpty()) 0.0 else min(every[((every.size - 1) * 0.1).toInt()], hi * 0.4)
            Built(p, w, lo, max(hi, lo + 0.05))
        }
        profile = r.profile; weights = r.weights; low = r.low; high = r.high; matches.clear(); version++
    }

    /** Jellyfin's own similar titles for what you liked most. */
    private suspend fun similar(c: Jellyfin) {
        val seeds = weights.entries.filter { it.value.first > 0.6 }.sortedByDescending { byId[it.key]?.userData?.lastPlayed.orEmpty() }.sortedByDescending { it.value.first }.take(16)
        val votes = HashMap<String, Double>()
        val answers = coroutineScope { seeds.map { s -> async { s.value.first to try { c.similar(s.key, 30).map { it.id } } catch (_: ServerProblem) { emptyList() } } }.awaitAll() }
        for ((w, ids) in answers) ids.forEachIndexed { n, id -> votes.merge(id, w * (1 - n / 32.0), Double::plus) }
        val most = max(votes.values.maxOrNull() ?: 1.0, 0.0001); fans = votes.mapValues { min(1.0, it.value / most) }; matches.clear(); version++
    }

    fun age(i: Item): String? { version; return i.age ?: i.seriesId?.let { byId[it]?.age } }

    fun match(i: Item): Int? {
        version
        val t = i.seriesId?.takeIf { i.type == "Episode" || i.type == "Season" }?.let(byId::get) ?: byId[i.id] ?: i
        if (profile.norm <= 0 || (t.type != "Movie" && t.type != "Series")) return null
        return matches.getOrPut(t.id) { percent(Profile.vector(t), weights[t.id]?.first ?: 0.0, fans[t.id] ?: 0.0) }
    }
    /** A title you don't have, measured like the ones on your server. */
    fun match(t: Title): Int? { version; return if (profile.norm <= 0) null else percent(Profile.vector(t), 0.0, 0.0) }
    private fun percent(v: Map<String, Double>, without: Double, fan: Double): Int {
        var z = ((profile.similarity(v, without) - low) / (high - low)).coerceIn(-1.0, 1.0)
        if (fan > 0 && z < 1) z += (1 - z) * 0.5 * fan
        return (if (z >= 0) 50 + 49 * min(z, 1.0) else 50 + 30 * z).roundToInt()
    }

    /** Your history; titles of this library count 1.5 times. */
    fun history(source: String): List<Taste> = weights.mapNotNull { (id, w) -> byId[id]?.let { Taste(it, w.first * if (source == ALL || libraryOf[id] == source) 1.5 else 1.0, w.second) } }

    /** Unwatched titles on your server close to this one. */
    suspend fun moreLike(i: Item): List<Item> {
        val c = m.client ?: return emptyList(); ready()
        val id = if (i.type == "Episode" || i.type == "Season") i.seriesId ?: i.id else i.id
        val base = byId[id] ?: try { c.item(id) } catch (_: ServerProblem) { i }
        val near = try { c.similar(id, 40).map { byId[it.id] ?: it } } catch (_: ServerProblem) { emptyList() }
        val one = Profile().apply { add(Profile.vector(base), 1.0) }.finish(); val all = byId.values.toList()
        val scored = withContext(Dispatchers.Default) { all.filter { it.type == base.type && it.id != id }.map { it to one.similarity(Profile.vector(it)) }.sortedByDescending { it.second }.take(80) }
        val pool = LinkedHashMap<String, Item>(); near.forEach { pool[it.id] = it }; scored.forEach { pool[it.first.id] = it.first }; pool.remove(id)
        val own = scored.associate { it.first.id to it.second }
        return pool.values.filter { !m.played(it) && !m.notForMe(it) }.map { it to 0.65 * (own[it.id] ?: one.similarity(Profile.vector(it))) + 0.35 * (match(it) ?: 60) / 100.0 }.sortedByDescending { it.second }.take(30).map { it.first }
    }

    companion object {
        const val ALL = "all"
        private val FIELDS = listOf("ProductionLocations", "OriginalTitle", "ProviderIds", "DateCreated")
        fun excluded(name: String) = name.trim().let { "placeholder" in it.lowercase() || it.equals("playlist", true) || it.equals("playlists", true) }
    }
}
