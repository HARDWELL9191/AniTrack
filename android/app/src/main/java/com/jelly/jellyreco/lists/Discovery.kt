package com.jelly.jellyreco.lists

import androidx.compose.runtime.mutableStateMapOf
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.anilist.TitleKey
import com.jelly.jellyreco.data.Item
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.time.Year
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Serializable data class TitlePick(val title: Title, val score: Double, val match: Int, val because: List<String> = emptyList(), val highlights: List<String> = emptyList())

/** Everything on the server, every way a TMDB title could be it. */
class OwnedTitles(items: Collection<Item>, idMap: Map<String, Int> = emptyMap()) {
    private val films = HashSet<Int>(); private val shows = HashSet<Int>(); private val imdb = HashSet<String>(); private val tvdb = HashSet<Int>(); private val names = HashMap<String, MutableList<Int?>>()
    init {
        for (i in items) {
            fun id(n: String) = i.ids?.entries?.firstOrNull { it.key.equals(n, true) }?.value?.ifEmpty { null }
            (id("Tmdb")?.toIntOrNull() ?: idMap[i.id])?.let { (if (i.type == "Series") shows else films) += it }; id("Imdb")?.let { imdb += it }; id("Tvdb")?.toIntOrNull()?.let { tvdb += it }
            for (n in listOfNotNull(i.name, i.original)) names.getOrPut(TitleKey.make(n)) { ArrayList() } += i.year
        }
    }
    operator fun contains(t: Title): Boolean = t.sourceId in (if (t.isMovie) films else shows) || t.imdbId in imdb || t.tvdbId in tvdb || listOfNotNull(t.title, t.originalTitle).any { n ->
        val k = TitleKey.make(n); val years = names[k].takeIf { k.length >= 3 }
        // The same name within a year is the same work; a show's later seasons are the same show.
        years != null && (!t.isMovie || t.year == null || years.any { it == null || Math.abs(it - t.year) <= 1 })
    }
}

/**
 * For You for films and shows: titles you don't have, from TMDB (the iPhone's DiscoveryEngine). Worked out from what people who liked
 * the same titles also liked, genres and keywords, and the score. No AI: TMDB doesn't allow its data in any.
 */
class Discovery(private val m: AppModel) {
    val picks = mutableStateMapOf<String, List<TitlePick>>(); val errors = mutableStateMapOf<String, String>(); val status = mutableStateMapOf<String, String>()
    private var scope = CoroutineScope(SupervisorJob(m.scope.coroutineContext[Job]) + Dispatchers.Main.immediate)
    private val jobs = HashMap<String, Job>(); private val extra = HashMap<String, List<TitlePick>>(); private var idMap = HashMap<String, Int>(); private var idsLoaded = false
    private var tmdb: Pair<String, Tmdb>? = null; private var owned: Triple<Int, Int, OwnedTitles>? = null; private var ages: HashMap<String, String>? = null; private var agesSave: Job? = null
    private val shownAges = mutableStateMapOf<String, String>()

    val hasKey get() = m.tmdbKey.isNotBlank()
    private fun client(): Tmdb? { val k = m.tmdbKey.trim(); if (k.isEmpty()) return null; return (tmdb?.takeIf { it.first == k } ?: (k to Tmdb(k)).also { tmdb = it }).second }

    fun reset() { scope.cancel(); scope = CoroutineScope(SupervisorJob(m.scope.coroutineContext[Job]) + Dispatchers.Main.immediate); jobs.clear(); extra.clear(); picks.clear(); errors.clear(); status.clear(); owned = null; asked.clear() }
    /** A new key: what was made (or failed) without it is forgotten and built again. */
    fun keyChanged() { reset(); val s = m.library.source; if (hasKey && AnimeLibrary.of(s.name) == null) m.scope.launch { build(s.id, null) } }

    private enum class Kind { AnimeShows, AnimeMovies, Movies, Shows, Mixed, All }
    private fun kind(source: String): Kind {
        val s = m.library.sources.firstOrNull { it.id == source && it.id != ServerLibrary.ALL } ?: return Kind.All; val n = s.name.lowercase(); val films = "movie" in n || "film" in n || s.type == "movies"
        return if ("anime" in n) (if (films) Kind.AnimeMovies else Kind.AnimeShows) else if (s.type == "movies") Kind.Movies else if (s.type == "tvshows") Kind.Shows else if (films) Kind.Movies else Kind.Mixed
    }

    private fun key(source: String, genre: String?) = if (genre == null) source else "$source|genre:$genre"
    fun visible(source: String, genre: String?): List<TitlePick> {
        val hidden = m.storage?.hidden().orEmpty(); val own = owned(false)   // saved picks against what's on the server now
        return picks[source].orEmpty().filter { p -> p.title.id !in hidden && (genre == null || genre in p.title.genres) && own?.contains(p.title) != true }
    }
    /** A category also fills from the library's full build. */
    fun building(source: String, genre: String?) = key(source, genre) in status || source in status
    fun step(source: String, genre: String?) = status[key(source, genre)] ?: status[source]
    fun error(source: String, genre: String?) = errors[key(source, genre)]
    fun genres(source: String) = picks[source].orEmpty().flatMap { it.title.genres }.groupingBy { it }.eachCount().filter { it.value >= 2 }.entries.sortedByDescending { it.value }.map { it.key }

    private fun owned(exact: Boolean): OwnedTitles? {
        val at = m.library.revision; owned?.takeIf { it.first == at && (!exact || it.second == idMap.size) }?.let { return it.third }
        val all = m.library.items; if (all.isEmpty()) return null
        return OwnedTitles(all, idMap).also { owned = Triple(at, idMap.size, it) }
    }
    private fun cacheName(source: String) = "reco-ext-${m.store.saved.server}-${m.client?.userId}-$source"

    /** Saved picks are used as they are for 12 hours; pull down for fresh ones. */
    suspend fun ensure(source: String) {
        if (!picks[source].isNullOrEmpty()) return
        val name = cacheName(source); val saved = m.cache.load(name, Kept.serializer())
        if (saved != null && saved.picks.isNotEmpty() && name == cacheName(source)) { picks[source] = saved.picks; savedAt[source] = saved.at; if (System.currentTimeMillis() - saved.at < 12 * 3_600_000L) return }
        build(source, null)
    }
    suspend fun build(source: String, genre: String?) {
        val k = key(source, genre); jobs[k]?.cancel()
        // One category at a time; the full build keeps running.
        if (genre != null) jobs.filterKeys { it != k && it.startsWith("$source|genre:") }.values.forEach { it.cancel() }
        val j = scope.launch { val me = currentCoroutineContext()[Job]; try { run(source, genre, k) } catch (e: Stop) { if (jobs[k] === me) { errors[k] = e.message!!; if (genre == null) picks.putIfAbsent(source, emptyList()) } } finally { if (jobs[k] == null || jobs[k] === me) status -= k } }
        if (j.isActive) jobs[k] = j
        j.join()
    }
    private class Stop(message: String) : Exception(message)

    private class Seed(val name: String, val tv: Boolean, val weight: Double, val liked: Boolean, val item: Item?, val id: Int?)

    private suspend fun run(source: String, genre: String?, k: String) {
        errors -= k; if (genre == null) extra -= source
        status[k] = "Reading your library…"; val t = client() ?: throw Stop(Tmdb.NO_KEY); t.failed = 0; t.lastFailure = null
        val library = m.library; library.ready()
        if (library.items.isEmpty()) throw Stop(library.problem?.let { "Couldn't read your library: $it" } ?: "Couldn't read your library from the server. Pull down to try again.")
        if (genre == null) library.refreshIfOlder(3)
        if (!idsLoaded) { idsLoaded = true; m.cache.load("tmdb-idmap", IDS)?.let { idMap = HashMap(it + idMap) } }
        status[k] = "Connecting to TMDB…"; try { t.loadGenres() } catch (e: TmdbProblem) { throw Stop(e.message!!) }

        val kind = kind(source); val history = library.history(source); val storage = m.storage
        val planned = storage?.myList.orEmpty().mapNotNull { it.external }.filter { !it.isAniList }
        if (history.isEmpty() && planned.isEmpty()) throw Stop("Finish or favourite a few titles on your server first: For You learns from them.")
        val profile = Profile().apply { history.forEach { add(Profile.vector(it.item), it.weight) }; planned.forEach { add(Profile.vector(it), 0.5) } }.finish()

        // 1) Your strongest likes of the right kind, a few you plan and a few you have, on TMDB.
        val tv = when (kind) { Kind.AnimeShows, Kind.Shows -> true; Kind.AnimeMovies, Kind.Movies -> false; else -> null }
        val fits = history.filter { (tv == null || (it.item.type == "Series") == tv) && (kind != Kind.AnimeShows && kind != Kind.AnimeMovies || library.library(it.item.id) == source || animeLike(it.item)) }.sortedByDescending { it.weight }
        val newest = fits.filter { it.weight > 0 }.sortedByDescending { it.item.added.orEmpty() }
        val places = fits.filter { it.why == Why.Liked && it.weight > 0.6 }.take(18) + newest.filter { it.why == Why.Planned }.take(5) + newest.filter { it.why == Why.Have }.take(5)
        val seeds = places.map { Seed(it.item.name, it.item.type == "Series", it.weight, it.why == Why.Liked, it.item, null) } + planned.filter { tv == null || it.isMovie != tv }.take(5).map { Seed(it.title, !it.isMovie, 0.5, false, null, it.sourceId) }
        status[k] = "Finding ${seeds.size} of your titles on TMDB…"
        val votes = HashMap<String, Double>(); val reasons = HashMap<String, MutableList<String>>(); val found = LinkedHashMap<String, Title>()
        val answers = coroutineScope { seeds.map { s -> async {
            val id = s.id ?: s.item?.let { tmdbId(it, t) } ?: return@async s to emptyList()
            suspend fun page(n: Int) = try { t.recommendations(id, s.tv, n) } catch (_: TmdbProblem) { emptyList() }
            s to page(1) + if (s.weight > 1.2) page(2) else emptyList()
        } }.awaitAll() }
        for ((s, recs) in answers) recs.forEachIndexed { rank, r ->
            votes.merge(r.id, s.weight * (1 - rank / 45.0), Double::plus); found.putIfAbsent(r.id, r)
            if (s.liked) reasons.getOrPut(r.id) { ArrayList() }.let { if (s.name !in it) it += s.name }   // only what you watched is named
        }

        // 2) Well-rated titles in your favourite genres, or in the category.
        status[k] = "Exploring your favourite genres…"
        val anime = when (kind) { Kind.AnimeShows, Kind.AnimeMovies -> true; Kind.All -> null; else -> if (library.sources.any { "anime" in it.name.lowercase() }) false else null }
        for (x in tv?.let(::listOf) ?: listOf(true, false)) {
            val ids = genre?.let { t.genre(it, x) }?.let(::listOf) ?: profile.top("g:", 4).mapNotNull { t.genre(it, x) }
            val asks: List<suspend () -> List<Title>> = ids.take(3).flatMap { g -> (1..2).map { p -> suspend { t.discover(x, g, anime, p, votes = if (anime == true) 80 else 300) } } } + if (genre == null) listOf(suspend { t.discover(x, null, anime, 1, "popularity.desc", 150) }) else emptyList()
            coroutineScope { asks.map { a -> async { try { a() } catch (_: TmdbProblem) { emptyList() } } }.awaitAll() }.flatten().forEach { found.putIfAbsent(it.id, it) }
        }
        if (found.isEmpty()) throw Stop(if (t.failed > 0) "TMDB didn't answer (${t.failed} requests failed). ${t.lastFailure.orEmpty()}" else "TMDB found nothing for your favourites. Pull down to try again.")

        // 3) Nothing you have, have seen, listed or turned down.
        status[k] = "Removing what you already have…"
        val own = owned(true) ?: throw Stop("Couldn't read your library from the server. Pull down to try again."); val hidden = storage?.hidden().orEmpty(); val now = Year.now().value
        fun allowed(x: Title) = x !in own && x.id !in hidden && !x.isAdult && (tv == null || x.isMovie != tv) && (anime == null || x.isAnime == anime) && x.overview.isNotEmpty() && (x.voteCount ?: 0) >= 15 && x.year != null && x.year <= now
        val most = max(votes.values.maxOrNull() ?: 1.0, 0.0001)
        fun fan(x: Title) = (votes[x.id] ?: 0.0) / most
        fun taste(x: Title) = max(0.0, profile.similarity(Profile.vector(x)))
        val short = withContext(Dispatchers.Default) { found.values.filter(::allowed).map { it to 0.45 * fan(it) + 0.35 * taste(it) + 0.20 * quality(it) }.sortedByDescending { it.second }.take(90).map { it.first } }

        // 4) Keywords and ids of the short list, checked against your server once more.
        status[k] = "Reading details of ${short.size} titles…"
        val full = coroutineScope { short.map { async { t.details(it) } }.awaitAll() }.filter { it !in own }
        val ranked = full.map { it to 0.45 * fan(it) + 0.37 * taste(it) + 0.18 * quality(it) }.sortedByDescending { it.second }; val top = max(ranked.firstOrNull()?.second ?: 1.0, 0.0001)
        val result = ranked.take(60).map { (x, s) -> TitlePick(x, s, ((0.56 + 0.43 * s / top).coerceIn(0.5, 0.99) * 100).roundToInt(), reasons[x.id].orEmpty().take(3), profile.best(Profile.vector(x)).filter { it[0] == 'g' || it[0] == 't' }.take(3).map { it.drop(2).replaceFirstChar(Char::uppercase) }) }
        currentCoroutineContext().ensureActive()
        if (result.isEmpty()) throw Stop("Everything TMDB suggested (${found.size} titles) is already on your server, on My List, or marked Seen / Not for me. Pull down to try again, or pick another category.")
        if (genre != null) {
            // A category adds to the library's list.
            val here = picks[source].orEmpty(); val ids = here.mapTo(HashSet()) { it.title.id }; val new = result.filter { it.title.id !in ids && genre in it.title.genres }
            picks[source] = here + new; if (source in status) extra[source] = extra[source].orEmpty() + new
        } else { val ids = result.mapTo(HashSet()) { it.title.id }; picks[source] = result + extra.remove(source).orEmpty().filter { it.title.id !in ids } }
        if (genre == null) savedAt[source] = System.currentTimeMillis()
        m.cache.save(cacheName(source), Kept.serializer(), Kept(picks[source]!!, savedAt[source] ?: 0)); m.cache.save("tmdb-idmap", IDS, HashMap(idMap))
    }
    private val savedAt = mutableStateMapOf<String, Long>()
    fun builtAt(source: String) = savedAt[source] ?: 0L

    private fun animeLike(i: Item): Boolean { val g = i.genres.orEmpty().map { it.lowercase() }; return "anime" in g || ("animation" in g && i.places.orEmpty().any { it.contains("japan", true) }) }

    /** From the ids Jellyfin has; by name only as a last resort. */
    private suspend fun tmdbId(i: Item, t: Tmdb): Int? {
        idMap[i.id]?.let { return it }; val tv = i.type == "Series"; fun id(n: String) = i.ids?.entries?.firstOrNull { it.key.equals(n, true) }?.value?.ifEmpty { null }
        val r = id("Tmdb")?.toIntOrNull() ?: id("Imdb")?.let { t.find(it, "imdb_id", tv) } ?: id("Tvdb")?.takeIf { tv }?.let { t.find(it, "tvdb_id", true) } ?: t.search(i.original ?: i.name, i.year, tv) ?: i.original?.let { t.search(i.name, i.year, tv) }
        return r?.also { idMap[i.id] = it }
    }

    suspend fun moreLike(t: Title): List<Title> {
        if (t.isAniList) return m.anilist.moreLike(t.sourceId).map(m.anilist::title)
        val c = client() ?: return emptyList(); val all = try { c.recommendations(t.sourceId, !t.isMovie) } catch (_: TmdbProblem) { return emptyList() }; val own = owned(true); val hidden = m.storage?.hidden().orEmpty()
        return all.filter { own?.contains(it) != true && it.id !in hidden && !it.isAdult }
    }
    suspend fun search(text: String, tv: Boolean): List<Title> = (client() ?: throw TmdbProblem(Tmdb.NO_KEY)).named(text, tv)
    /** A pick keeps the number its card shows; anything else is measured like your own titles. */
    fun match(t: Title): Int? = picks.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.title.id == t.id }?.match } ?: m.library.match(t)
    suspend fun details(t: Title): Title = if (t.isAniList) t else client()?.details(t) ?: t

    // Age ratings of covers, kept on the phone
    private val asked = HashSet<String>()
    fun age(t: Title): String? = t.ageRating ?: shownAges[t.id]
    fun askAge(t: Title) {
        if (t.ageRating != null || t.isAniList || !asked.add(t.id)) return
        scope.launch {
            val all = ages ?: HashMap(m.cache.load("tmdb-ages", AGES).orEmpty()).also { if (ages == null) ages = it }.let { ages!! }
            all[t.id]?.let { shownAges[t.id] = it; return@launch }
            val found = details(t).ageRating ?: return@launch asked.remove(t.id).let {}
            all[t.id] = found; shownAges[t.id] = found
            agesSave?.cancel(); agesSave = m.scope.launch { delay(2_000); m.cache.save("tmdb-ages", AGES, HashMap(all)) }
        }
    }

    @Serializable private class Kept(val picks: List<TitlePick>, val at: Long)
    companion object {
        private val IDS = MapSerializer(String.serializer(), Int.serializer()); private val AGES = MapSerializer(String.serializer(), String.serializer())
        /** The score, trusted fully at 10,000 votes. */
        fun quality(t: Title) = (t.score ?: 6.0) / 10 * (0.6 + 0.4 * min(1.0, log10(max(t.voteCount ?: 1, 1).toDouble()) / 4))
    }
}
