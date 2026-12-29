package com.jelly.jellyreco.anilist

import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Serializable data class Pick(val media: Media, val score: Double, val match: Int, val because: List<String>, val highlights: List<String>)
@Serializable data class Feed(val picks: List<Pick>, val at: Long, val fingerprint: Long, val ai: Boolean = false, val round: Int = 1, val exhausted: Boolean = false)

/** Everything on your server, in every way an AniList show could be it: ids first, then names (movies within a year). */
class Owned(shows: List<Title> = emptyList()) {
    class Title(val movie: Boolean, val names: List<String>, val year: Int?, val ids: Map<String, String>)
    private val anilist = HashSet<Int>(); private val mal = HashSet<Int>(); private val series = HashSet<String>(); private val movies = HashMap<String, MutableList<Int?>>()
    init {
        for (t in shows) {
            for ((k, v) in t.ids) { val n = v.toIntOrNull() ?: continue; when (k.lowercase()) { "anilist" -> anilist += n; "myanimelist", "mal" -> mal += n } }
            for (n in t.names) { val k = TitleKey.make(n); if (k.length < 3) continue; if (t.movie) movies.getOrPut(k) { ArrayList() } += t.year else series += k }
        }
    }
    operator fun contains(m: Media): Boolean = m.id in anilist || m.idMal in mal || m.names.any { n ->
        val k = TitleKey.make(n)
        k.length >= 3 && if (m.isMovie) movies[k]?.any { it == null || m.seasonYear == null || Math.abs(it - m.seasonYear) <= 1 } == true else k in series
    }
}

/** Later seasons as their first season; answers are kept while the app runs. */
class SeasonRoots(private val client: AniListClient) {
    class Found(val root: Media?, val chain: List<Int>)
    private val media = HashMap<Int, Media>()
    private val saved = HashMap<Int, Found>()

    /** The first season this one is shown as, if that was looked up. */
    fun root(id: Int): Media? = saved[id]?.root
    fun laterSeasons(root: Int): List<Media> = saved.filterValues { it.root?.id == root }.keys.mapNotNull(media::get)

    suspend fun resolve(later: List<Media>, start: List<Media>, wait: Boolean): Map<Int, Found> {
        val out = HashMap<Int, Found>(); val open = later.filter { m -> saved[m.id]?.also { out[m.id] = it } == null }
        if (open.isEmpty()) return out
        val known = HashMap(media); start.forEach { known[it.id] = it }; later.forEach { media[it.id] = it }
        fun walk(m: Media): Triple<Media?, List<Int>, Int?> {
            val seen = hashSetOf(m.id); val chain = ArrayList<Int>(); var now = m; var root: Media? = null
            while (seen.size < 15) {
                val before = now.prequelId ?: break; if (!seen.add(before)) break
                val e = known[before] ?: return Triple(root, chain, before)
                chain += e.id; if (e.isSeason) root = e; now = e
            }
            return Triple(root, chain, null)
        }
        for (hop in 0 until 10) {   // long franchises (JoJo part 7 back to part 1) need that many
            val missing = open.mapNotNull { walk(it).third }.distinct(); if (missing.isEmpty()) break
            var got = false
            for (ids in missing.chunked(50)) try { client.run<PageData>(Ask.BY_IDS, "ids" to ids, "perPage" to ids.size, wait = wait).page.media.forEach { known[it.id] = it; media[it.id] = it; got = true } } catch (_: AniListProblem) {}
            if (!got) break   // offline or busy: what's known counts
        }
        for (m in open) { val (root, chain, next) = walk(m); out[m.id] = Found(root, chain).also { if (root != null && next == null) saved[m.id] = it } }
        return out
    }

    /** The same order, each later season as its first one, nothing twice and nothing dropped on a guess. */
    suspend fun collapse(items: List<Media>): List<Media> {
        val found = resolve(items.filter { it.isLaterSeason }, items, false)
        return items.map { found[it.id]?.root ?: it }.distinctBy { it.id }
    }
}

/** Anime picks from your AniList list: what fans of your favourites recommend, your genres and tags, and the score (the iPhone's Recommender). */
class Recommender(private val client: AniListClient, private val roots: SeasonRoots) {
    class Options(
        val hideChinese: Boolean, val unreleased: Boolean, val dismissed: Set<Int>, val language: String, val category: Category?, val movies: Boolean, val owned: Owned, val server: List<ServerTaste>,
        /** How close descriptions are to your taste, 0..1 within these; null without AI. */
        val ai: (suspend (likes: List<Pair<Media, Double>>, candidates: List<Media>) -> Map<Int, Double>?)? = null,
    )

    suspend fun run(entries: List<ListEntry>, o: Options, round: Int = 1, exclude: Set<Int> = emptySet()): Pair<List<Pick>, Boolean> {
        val weights = TasteProfile.weights(entries, o.server); val onList = entries.associateBy { it.mediaId }
        val known = entries.map { it.media } + o.server.map { it.media }.filter { it.id !in onList }
        fun w(m: Media) = weights[m.id] ?: 0.0
        val profile = TasteProfile().apply { for (m in known) if (w(m) != 0.0) add(m, w(m)); finish() }
        val watchedHere = o.server.filter { it.liked }.mapTo(HashSet()) { it.media.id }
        fun at(m: Media) = onList[m.id]?.updatedAt ?: 0
        fun plan(m: Media) = onList[m.id]?.let { it.status == "PLANNING" && it.points == 0.0 && m.id !in watchedHere } ?: false
        fun just(m: Media) = m.id !in onList && m.id !in watchedHere

        // Your strongest likes lead, newest first among equals. What you plan and have always gets places of its own.
        val positive = known.filter { w(it) > 0 }
        val likes = positive.filter { !plan(it) && !just(it) && w(it) > 0.3 }.sortedWith(compareByDescending<Media> { w(it) }.thenByDescending { at(it) })
        val plans = positive.filter(::plan).sortedByDescending(::at); val have = positive.filter(::just)
        val taken = likes.take(22).mapTo(HashSet()) { it.id }
        fun turn(list: List<Media>, count: Int) = (0 until min(count, list.size)).mapNotNull { i -> val n = (round - 1) * count + i; val m = list[n % list.size]; if (taken.add(m.id)) m to n / list.size + 1 else null }
        val seeds = (likes.take(22).map { it to round } + turn(plans, 10) + turn(have, 6)).sortedBy { it.second }

        val collab = HashMap<Int, Double>(); val reasons = HashMap<Int, MutableList<String>>(); var candidates = LinkedHashMap<Int, Media>()
        // 1) What fans of these recommend, deeper on later rounds.
        var first = true
        for (batch in seeds.groupBy { it.second }.values.flatMap { it.chunked(6) }) {
            try {
                val of = batch.associate { it.first.id to it.first }
                for (seed in client.run<SeedData>(Ask.SEEDS, "ids" to of.keys, "perPage" to of.size, "recsPage" to batch[0].second, "recsPerMedia" to 8).page.media) {
                    val m = of[seed.id] ?: continue; val why = if (plan(m) || just(m)) null else m.name(o.language)
                    for (n in seed.recommendations?.nodes.orEmpty()) {
                        val r = n.mediaRecommendation ?: continue; val rating = n.rating ?: 0; if (r.id == seed.id || rating <= 0) continue
                        collab.merge(r.id, (weights[seed.id] ?: 0.5) * ln(1.0 + rating), Double::plus); candidates[r.id] = r
                        if (why != null) reasons.getOrPut(r.id) { ArrayList() }.let { if (why !in it) it += why }
                    }
                }
            } catch (e: AniListProblem) { if (first && round == 1) throw e }   // the first one failing means something is really wrong
            first = false; delay(300)
        }
        // 2) Beyond what fans linked: your top tags and genres, and the chosen category.
        val tags = profile.top("t:", 3); val genres = profile.top("g:", 2); val c = o.category
        val base = mapOf("page" to round, "perPage" to 40, "isAdult" to (c?.adult == true), "excludeIds" to onList.keys, (if (o.movies) "formatIn" else "formatNot") to listOf("MOVIE"))
        val more = if (c != null) {
            val here = base + ((if (c.genre) "genres" else "tags") to listOf(c.name))
            listOf(here + ("sort" to listOf("SCORE_DESC")), here + ("sort" to listOf("POPULARITY_DESC"))) + if (c.genre && tags.isNotEmpty()) listOf(here + ("tags" to tags.take(1)) + ("sort" to listOf("SCORE_DESC"))) else emptyList()
        } else listOfNotNull(
            if (tags.isEmpty()) null else base + ("tags" to tags) + ("sort" to listOf("SCORE_DESC")),
            if (genres.isEmpty()) null else base + ("genres" to genres) + ("sort" to listOf("POPULARITY_DESC")) + if (tags.isEmpty()) emptyMap() else mapOf("tags" to tags.take(1)),
        )
        for (v in more) { try { client.run<PageData>(Ask.BROWSE, *v.toList().toTypedArray()).page.media.forEach { candidates.putIfAbsent(it.id, it) } } catch (_: AniListProblem) {}; delay(300) }

        // One pick per show: a later season becomes the first one, and shows you have any season of are left out.
        val franchises = ListFranchises(onList.values.map { it.media }); val found = roots.resolve(candidates.values.filter { it.isLaterSeason }, candidates.values.toList(), true)
        val shows = LinkedHashMap<Int, Media>()
        for ((id, m) in candidates) {
            if (m in franchises) continue
            if (!m.isLaterSeason) { shows.putIfAbsent(id, m); continue }
            val f = found[id]; if (f?.chain?.any { it in onList } == true) continue
            val root = f?.root ?: m
            if (root.id != id) {
                if (root.id in onList || root in franchises) continue
                collab.merge(root.id, collab[id] ?: 0.0, Double::plus)
                reasons[id]?.let { r -> reasons.getOrPut(root.id) { ArrayList() }.let { to -> r.forEach { if (it !in to) to += it } } }
            }
            shows[root.id] = root
        }
        candidates = shows

        // 3) A short list by fans, taste and score.
        val most = max(collab.values.maxOrNull() ?: 1.0, 0.0001)
        fun allowed(m: Media) = m.id !in onList && m.id !in exclude && !(m.isAdult == true && c?.adult != true) && !(o.hideChinese && m.countryOfOrigin == "CN") && m.format != "MUSIC" && o.movies == m.isMovie &&
            m !in o.owned && (o.unreleased || m.status != "NOT_YET_RELEASED") && m.id !in o.dismissed && (c == null || c.matches(m))
        class Scored(val m: Media, val fans: Double, val taste: Double, val quality: Double) { val score = 0.5 * fans + 0.38 * taste + 0.12 * quality }
        val short = candidates.values.filter(::allowed).map { Scored(it, (collab[it.id] ?: 0.0) / most, max(0.0, profile.similarity(it)), (it.averageScore ?: it.meanScore ?: 60) / 100.0) }.sortedByDescending { it.score }.take(80)

        // 4) The descriptions, compared on the phone.
        val strong = known.filter { Math.abs(w(it)) >= 0.4 && !plan(it) && !just(it) }.sortedByDescending { Math.abs(w(it)) }
        val close = if (short.isEmpty()) null else o.ai?.invoke((strong.take(40) + plans.take(15) + have.take(10)).map { it to w(it) }, short.map { it.m })
        val ranked = short.map { s -> s.m to if (close == null) s.score else 0.38 * s.fans + 0.24 * s.taste + 0.28 * (close[s.m.id] ?: 0.5) + 0.10 * s.quality }.sortedByDescending { it.second }
        val top = max(ranked.firstOrNull()?.second ?: 1.0, 0.0001)
        return ranked.take(40).map { (m, s) -> Pick(m, s, ((0.55 + 0.44 * s / top - (round - 1) * 0.04).coerceIn(0.5, 0.99) * 100).roundToInt(), reasons[m.id].orEmpty().take(3), profile.highlights(m)) } to (close != null)
    }

    companion object {
        /** Says whether picks still fit your list and settings. */
        fun fingerprint(entries: List<ListEntry>, o: Options, ai: Boolean): Long {
            val text = entries.sortedBy { it.id }.joinToString("") { "${it.id}:${it.status}:${it.points.toInt()};" } + o.server.sortedBy { it.media.id }.joinToString("") { "s${it.media.id}:${if (it.liked) (it.weight * 10).roundToInt() else "have"};" } +
                "|${o.hideChinese}|${o.unreleased}|$ai|${o.category?.id ?: "any"}|${o.movies}|"
            var h = -0x340d631b7bdddcdbL; for (b in text.encodeToByteArray()) { h = h xor (b.toLong() and 0xff); h *= 0x100000001b3L }; return h
        }
    }
}
