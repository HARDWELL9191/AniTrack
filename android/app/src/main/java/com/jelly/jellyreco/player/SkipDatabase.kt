package com.jelly.jellyreco.player

import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.DiskCache
import com.jelly.jellyreco.data.Http
import com.jelly.jellyreco.data.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** An intro, recap, credits, preview or ad. Times in seconds. */
data class Segment(val id: String, val type: String, val start: Double, val end: Double)

/** What Jellyfin answers. */
@Serializable class ServerSegment(@SerialName("Id") val id: String, @SerialName("Type") val type: String = "", @SerialName("StartTicks") val start: Long = 0, @SerialName("EndTicks") val end: Long = 0) { fun plain() = Segment(id, type, start / 1e7, end / 1e7) }

/**
 * Skip times from the open databases, for what the server has none of (the iPhone's SkipDatabase): TheIntroDB, then IntroDB for what's
 * missing, then AniSkip for anime. Only the title's ids, season, episode and length are sent; nothing about you, the server or the file.
 */
class SkipDatabase(private val anime: AniSkip, private val tidb: String = "https://api.theintrodb.org/v4/media", private val idb: String = "https://api.introdb.app/segments") {
    class Lookup(val item: String, val movie: Boolean, val tvdb: Int?, val tmdb: Int?, val imdb: String?, val season: Int?, val episode: Int?, val tvdbEpisode: Int?, val order: String?, val length: Double, val anime: AniSkip.Query)

    fun theIntroDB(l: Lookup): String? {
        val q = ArrayList<Pair<String, String>>()
        if (l.movie) q += l.tmdb?.let { "tmdb_id" to "$it" } ?: l.imdb?.let { "imdb_id" to it } ?: l.tvdb?.let { "tvdb_id" to "$it" } ?: return null
        else {
            // One id per request: the numbers are read by that id's own order. The episode's own TVDB id names it in every order.
            if (l.tvdb != null && l.tvdbEpisode != null) { q += "tvdb_id" to "${l.tvdb}"; q += "tvdb_episode_id" to "${l.tvdbEpisode}" } else if (l.tmdb != null) q += "tmdb_id" to "${l.tmdb}"
            else if (l.tvdb != null) { q += "tvdb_id" to "${l.tvdb}"; l.order?.let { q += "mapping" to it } } else q += "imdb_id" to (l.imdb ?: return null)
            q += "season" to "${l.season}"; q += "episode" to "${l.episode}"
        }
        if (l.length > 0) q += "duration_ms" to "${l.length.toLong()}"
        return address(tidb, q)
    }
    fun introDB(l: Lookup): String? = l.imdb?.let { address(idb, listOf("imdb_id" to it) + if (l.movie) listOf("is_movie" to "true") else listOf("season" to "${l.season}", "episode" to "${l.episode}")) }
    private fun address(base: String, q: List<Pair<String, String>>) = base.toHttpUrl().newBuilder().apply { q.forEach { addQueryParameter(it.first, it.second) } }.build().toString()

    private val kept = HashMap<String, List<Segment>>()

    suspend fun segments(l: Lookup, wanted: Collection<String>): List<Segment> {
        if (wanted.isEmpty()) return emptyList()
        val all = kept[l.item] ?: run {
            var all = emptyList<Segment>(); var complete = true
            fun missing() = THREE.any { t -> all.none { it.type == t } }
            theIntroDB(l)?.let { u -> try { all = ask(u, 12)?.let { parseTheIntroDB(it, l) }.orEmpty() } catch (_: IOException) { complete = false } }
            if (missing()) introDB(l)?.let { u -> try { val have = all.map { it.type }; all = all + ask(u, 12)?.let { parseIntroDB(it, l) }.orEmpty().filter { it.type !in have } } catch (_: IOException) { complete = false } }
            if (missing()) { val have = all.map { it.type }; val a = anime.segments(l.anime, l.length) { type, start, end -> segment("aniskip", type, start, end, l) }; if (!a.complete) complete = false; all = all + a.segments.filter { it.type !in have } }
            if (complete) { if (kept.size >= 300) kept.clear(); kept[l.item] = all }   // one that couldn't be reached is asked again next time
            all
        }
        return all.filter { it.type in wanted }
    }

    companion object {
        /** What a database can fill in; ads are never in them. */
        val TYPES = listOf("Intro", "Recap", "Outro", "Preview"); private val THREE = listOf("Intro", "Recap", "Outro")
        private val ORDERS = setOf("dvd", "absolute", "alternate", "regional", "altdvd", "alttwo")

        private fun id(i: Item, vararg n: String) = n.firstNotNullOfOrNull { x -> i.ids?.entries?.firstOrNull { it.key.equals(x, true) && it.value.isNotEmpty() }?.value?.trim() }
        private fun number(s: String?) = s?.takeIf { t -> t.isNotEmpty() && t.all { it in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }
        private fun imdb(s: String?) = s?.takeIf { Regex("tt[0-9]+").matches(it) }

        /** Null when it can't be looked up. `library`: it's in a library named Anime or Anime Movies. */
        fun lookup(i: Item, series: Item?, library: Boolean): Lookup? {
            val length = max(0.0, Math.rint((i.ticks ?: 0) / 10_000.0)); val movie = i.type == "Movie"; val owner = if (movie) i else series ?: return null
            if (!movie && (i.type != "Episode" || (i.season ?: -1) < 0 || (i.number ?: 0) < 1 || (i.numberEnd != null && i.numberEnd != i.number))) return null   // a file with several episodes: the first one's times don't fit
            val tvdb = number(id(owner, "tvdb")); val tmdb = number(id(owner, "tmdb")); val imdb = imdb(id(owner, "imdb")); val own = if (movie) null else number(id(i, "tvdb"))
            val mal = number(id(owner, "myanimelist", "mal")); val anilist = number(id(owner, "anilist")); val anidb = number(id(owner, "anidb"))
            val hint = library || mal != null || anilist != null || anidb != null || (owner.genres.orEmpty() + i.genres.orEmpty()).any { it.trim().equals("anime", true) }
            if (tvdb == null && tmdb == null && imdb == null && !hint) return null
            return Lookup(i.id, movie, tvdb, tmdb, imdb, if (movie) null else i.season, if (movie) null else i.number, own, owner.order?.lowercase()?.takeIf { it in ORDERS }, length,
                AniSkip.Query(movie, tvdb, tmdb, imdb, mal, anilist, anidb, if (movie) null else i.season, if (movie) null else i.number, movie || own != null, hint))
        }

        private fun ms(v: JsonElement?) = (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }

        /** Null when it can't be right for this file: too short, an intro in the second half or credits in the first (another cut or episode). */
        fun segment(source: String, type: String, start: Double?, end: Double?, l: Lookup): Segment? {
            val a = max(0.0, start ?: 0.0); var b = end ?: l.length; if (l.length > 0) b = min(b, l.length)
            if (b - a < 2000) return null
            if (l.length > 0) { val early = type == "Intro" || type == "Recap"; if (if (early) a >= l.length / 2 else a < l.length / 2) return null }
            return Segment("skipdb:$source:$type:${Math.rint(a).toLong()}", type, Math.rint(a) / 1000, Math.rint(b) / 1000)
        }
        fun parseTheIntroDB(o: JsonObject, l: Lookup): List<Segment> {
            // An answer for another episode isn't used (one named by its own TVDB id may come back under that order's numbers).
            if (!l.movie && !(l.tvdb != null && l.tvdbEpisode != null) && (ms(o["season"])?.let { it.toInt() != l.season } == true || ms(o["episode"])?.let { it.toInt() != l.episode } == true)) return emptyList()
            return listOf("intro" to "Intro", "recap" to "Recap", "credits" to "Outro", "preview" to "Preview").flatMap { (k, type) -> (o[k] as? JsonArray).orEmpty().take(6).mapNotNull { e ->
                val x = e as? JsonObject; val a = ms(x?.get("start_ms")); val b = ms(x?.get("end_ms")); if (a == null && b == null) null else segment("tidb", type, a, b, l)
            } }
        }
        fun parseIntroDB(o: JsonObject, l: Lookup): List<Segment> = listOf("intro" to "Intro", "recap" to "Recap", "outro" to "Outro").mapNotNull { (k, type) ->
            val x = o[k] as? JsonObject ?: return@mapNotNull null
            segment("idb", type, ms(x["start_ms"]) ?: ms(x["start_sec"])?.times(1000) ?: return@mapNotNull null, ms(x["end_ms"]) ?: ms(x["end_sec"])?.times(1000) ?: return@mapNotNull null, l)
        }
        /** The server's, plus the databases' for the types the server has none of. */
        fun merge(server: List<Segment>, found: List<Segment>) = (server + found.filter { f -> server.none { it.type == f.type } }).sortedBy { it.start }

        /** Null: it has nothing. Throws when it can't be reached or read. */
        internal suspend fun ask(url: String, seconds: Long, none: Set<Int> = setOf(404, 204)): JsonObject? = withContext(Dispatchers.IO) {
            Http.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", "JellyReco (Android)").build()).execute().use { r ->
                if (r.code in none) return@use null
                val text = r.body.string(); if (!r.isSuccessful || text.length > 1_000_000) throw IOException("HTTP ${r.code}")
                try { AppJson.parseToJsonElement(text) as? JsonObject } catch (_: IllegalArgumentException) { null } ?: throw IOException("not an answer")
            }
        }
    }
}

/** Opening, ending and recap times of anime from AniSkip, which knows a show by its MyAnimeList id; the open anime list says which one that is. */
class AniSkip(private val cache: DiskCache?, private val site: String = "https://api.aniskip.com/v2/skip-times") {
    class Query(
        val movie: Boolean = false, val tvdb: Int? = null, val tmdb: Int? = null, val imdb: String? = null, val mal: Int? = null, val anilist: Int? = null, val anidb: Int? = null, val season: Int? = null, val episode: Int? = null,
        /** The server's numbers are most likely TVDB's. */ val tvdbNumbers: Boolean = true, /** Anime by the server's own account. */ val hint: Boolean = false,
    )
    data class Target(val mal: Int, val episode: Int)
    class Found(val segments: List<Segment>, val complete: Boolean)

    /** `shows`: mal, tvdb, its season, its offset, tmdb, its season, its offset, rank (0 TV, 1 other, 2 film). 0 in a map: anime, but no single entry. */
    @Serializable class Index(val at: Long, val shows: List<List<Int>>, val movieTmdb: Map<String, Int>, val movieImdb: Map<String, Int>, val anilist: Map<String, Int>, val anidb: Map<String, Int>) {
        val byTvdb by lazy { shows.filter { it.size == 8 && it[1] > 0 }.groupBy { it[1] } }; val byTmdb by lazy { shows.filter { it.size == 8 && it[4] > 0 }.groupBy { it[4] } }
    }

    private var memory: Index? = null; private var opened = false; private var tried = 0L; private val one = Mutex()

    /** Downloaded again once a week; the saved one stays in use when that fails. */
    private suspend fun index(): Index? = one.withLock {
        if (memory == null && !opened) { opened = true; memory = cache?.load("skipdb-anime-index", Index.serializer()) }
        val now = System.currentTimeMillis(); memory?.takeIf { now - it.at < 7 * 86_400_000L }?.let { return it }
        if (now - tried > 600_000) {
            tried = now
            withContext(Dispatchers.IO) { try { Http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build().newCall(Request.Builder().url("https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json").build()).execute().use { r -> if (r.isSuccessful) build(r.body.string(), now) else null } } catch (_: IOException) { null } }
                ?.let { memory = it; cache?.save("skipdb-anime-index", Index.serializer(), it) }
        }
        memory
    }

    suspend fun segments(q: Query, length: Double, make: (String, Double, Double) -> Segment?): Found {
        val (anime, targets) = targets(q, index()); if (!anime) return Found(emptyList(), true)
        var complete = true
        for (t in targets.take(3)) try {
            val o = SkipDatabase.ask("$site/${t.mal}/${t.episode}?types=op&types=ed&types=mixed-op&types=mixed-ed&types=recap&episodeLength=${if (length > 0) "%.3f".format(Locale.ROOT, length / 1000) else "0"}", 8, setOf(404, 400)) ?: continue
            val found = parse(o, make); if (found.isNotEmpty()) return Found(found, true)
        } catch (_: IOException) { complete = false }
        return Found(emptyList(), complete)
    }

    companion object {
        private fun JsonElement?.whole() = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it == Math.rint(it) && Math.abs(it) < 1e9 }?.toInt()
        private fun JsonElement?.positive() = max(0, whole() ?: 0)

        fun build(text: String, at: Long): Index? {
            val list = runCatching { AppJson.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return null
            val shows = ArrayList<List<Int>>(); val tm = HashMap<String, Int>(); val im = HashMap<String, Int>(); val al = HashMap<String, Int>(); val ad = HashMap<String, Int>()
            fun once(m: HashMap<String, Int>, k: String, mal: Int) { m[k] = if (m[k]?.let { it != mal } == true) 0 else mal }
            for (e in list) {
                val o = e as? JsonObject ?: continue; val mal = o["mal_id"].positive(); val type = (o["type"] as? JsonPrimitive)?.contentOrNull.orEmpty().uppercase(); val db = o["themoviedb_id"] as? JsonObject; val s = o["season"] as? JsonObject; val f = o["episode_offset"] as? JsonObject
                val tvdb = o["tvdb_id"].positive(); val tmdb = db?.get("tv").positive()
                fun season(k: String, has: Boolean) = s?.get(k).whole()?.takeIf { it >= 0 } ?: if (has) 1 else -1
                if (tvdb > 0 || tmdb > 0) shows += listOf(mal, tvdb, season("tvdb", tvdb > 0), f?.get("tvdb").positive(), tmdb, season("tmdb", tmdb > 0), f?.get("tmdb").positive(), if (type == "MOVIE") 2 else if (type == "TV") 0 else 1)
                (db?.get("movie") as? JsonArray).orEmpty().map { it.positive() }.filter { it > 0 }.forEach { once(tm, "$it", mal) }
                if (type == "MOVIE") (o["imdb_id"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { Regex("tt[0-9]+").matches(it) }.forEach { once(im, it, mal) }
                if (mal > 0) { o["anilist_id"].positive().takeIf { it > 0 }?.let { al["$it"] = mal }; o["anidb_id"].positive().takeIf { it > 0 }?.let { ad["$it"] = mal } }
            }
            return if (shows.size > 1000) Index(at, shows, tm, im, al, ad) else null   // a list this short isn't the list
        }

        private fun row(rows: List<List<Int>>?, at: Int, season: Int, episode: Int): Target? =
            rows.orEmpty().filter { it[at + 1] == season && it[7] != 2 && it[at + 2] < episode }.sortedWith(compareByDescending<List<Int>> { it[at + 2] }.thenBy { it[7] }).firstOrNull()?.takeIf { it[0] > 0 }?.let { Target(it[0], episode - it[at + 2]) }

        /** Is it anime, and where AniSkip would have it, the most likely first. */
        fun targets(q: Query, index: Index?): Pair<Boolean, List<Target>> {
            val out = LinkedHashSet<Target>(); val direct = q.mal ?: q.anilist?.let { index?.anilist?.get("$it") } ?: q.anidb?.let { index?.anidb?.get("$it") } ?: 0; var known = q.hint || q.mal != null || q.anilist != null || q.anidb != null
            fun add(t: Target?) { if (t != null && t.mal > 0 && t.episode > 0) out += t }
            if (q.movie) {
                add(Target(direct, 1)); val a = q.tmdb?.let { index?.movieTmdb?.get("$it") }; val b = q.imdb?.let { index?.movieImdb?.get(it) }
                a?.let { add(Target(it, 1)) }; b?.let { add(Target(it, 1)) }; return (known || a != null || b != null) to out.toList()
            }
            val tv = q.tvdb?.let { index?.byTvdb?.get(it) }; val tm = q.tmdb?.let { index?.byTmdb?.get(it) }; if (!tv.isNullOrEmpty() || !tm.isNullOrEmpty()) known = true
            val season = q.season ?: -1; val episode = q.episode ?: 0; if (episode < 1) return known to emptyList()
            // An anime plugin's id names one entry: the series as the server has it, when it isn't a later season.
            if (season <= 1) add(Target(direct, episode))
            if (season >= 1) { val a = row(tv, 1, season, episode); val b = row(tm, 4, season, episode); (if (q.tvdbNumbers) listOf(a, b) else listOf(b, a)).forEach(::add) }
            return known to out.toList()
        }

        private val KINDS = mapOf("op" to "Intro", "ed" to "Outro", "recap" to "Recap", "mixed-op" to "Intro", "mixed-ed" to "Outro")
        fun parse(o: JsonObject, make: (String, Double, Double) -> Segment?): List<Segment> {
            val all = (o["results"] as? JsonArray).orEmpty().take(12).mapNotNull { e ->
                val x = e as? JsonObject; val kind = (x?.get("skipType") as? JsonPrimitive)?.contentOrNull; val type = KINDS[kind] ?: return@mapNotNull null; val t = x?.get("interval") as? JsonObject
                val a = (t?.get("startTime") as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null; val b = (t["endTime"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                if (a < 0 || b <= a) null else make(type, a * 1000, b * 1000)?.let { kind!!.startsWith("mixed") to it }
            }
            // One mixed with the story only stands in when there's no plain one.
            val plain = all.filter { !it.first }.map { it.second }; return plain + all.filter { it.first && plain.none { p -> p.type == it.second.type } }.map { it.second }
        }
    }
}
