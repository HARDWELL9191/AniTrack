package com.jelly.jellyreco.anilist

import androidx.compose.runtime.mutableStateMapOf
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.DiskCache
import com.jelly.jellyreco.data.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** The seasons of a show in order, from AniList's prequel and sequel links; OVAs and movies between them are walked through (the iPhone's SeasonChain). */
class SeasonChain(private val client: AniListClient, private val roots: SeasonRoots) {
    private val kept = HashMap<Int, List<Media>>()

    suspend fun seasons(of: Media): List<Media> {
        kept[of.id]?.let { return it }
        val known = hashMapOf(of.id to of); val visited = hashSetOf(of.id); val before = ArrayList<Media>(); val after = ArrayList<Media>()
        var back = link(of, "PREQUEL"); var on = link(of, "SEQUEL"); var failed = false
        for (step in 0 until 12) {
            val wanted = listOfNotNull(back, on).filter { it !in known }.distinct()
            if (wanted.isNotEmpty()) try { client.run<PageData>(Ask.BY_IDS, "ids" to wanted, "perPage" to wanted.size).page.media.forEach { known[it.id] = it } } catch (_: AniListProblem) { failed = true; break }
            var moved = false
            back = back?.let(known::get)?.takeIf { visited.add(it.id) }?.let { m -> if (m.isSeason) before.add(0, m); moved = true; link(m, "PREQUEL") }
            on = on?.let(known::get)?.takeIf { visited.add(it.id) }?.let { m -> if (m.isSeason) after += m; moved = true; link(m, "SEQUEL") }
            if (!moved) break
        }
        var result = before + of + after
        // Also when a franchise splits into two sequels (Dragon Ball → Z → GT, and Super).
        val first = LinkedHashSet<Int>(); first += result.first().id; val more = ArrayList<Media>()
        for (m in result) roots.root(m.id)?.let { if (first.add(it.id)) more += it }
        for (id in first) more += roots.laterSeasons(id)
        val here = result.mapTo(HashSet()) { it.id }; var added = more.filter { it.isSeason && here.add(it.id) }
        if (added.isNotEmpty()) {
            // Fresh, so an airing season has its current episodes; offline, as they were.
            try { val new = client.run<PageData>(Ask.BY_IDS, "ids" to added.map { it.id }, "perPage" to minOf(added.size, 50)).page.media.associateBy { it.id }; added = added.map { new[it.id] ?: it } } catch (_: AniListProblem) {}
            result = (result + added).sortedWith(compareBy({ ShowGroups.aired(it) }, { it.id }))
        }
        if (!failed) for (m in result) kept[m.id] = result   // a partial chain is shown, but asked again next time
        return result
    }

    private fun link(m: Media, type: String): Int? = m.relations?.edges.orEmpty().filter { it.relationType == type && (it.node?.type == null || it.node.type == "ANIME") }
        .let { e -> (e.firstOrNull { Seasons.isSeries(it.node?.format) } ?: e.firstOrNull())?.node?.id }
}

/** Age ratings for AniList covers, from Kitsu by the AniList id (no guessing by title). One that's found is kept for good; a show without one is asked again after a day. */
class AgeRatings(private val scope: CoroutineScope, private val cache: DiskCache) {
    private val shown = mutableStateMapOf<Int, String>()
    private val asked = HashSet<Int>(); private val open = LinkedHashMap<Int, Int?>(); private var job: Job? = null
    private var known: HashMap<Int, Known>? = null

    fun label(id: Int): String? = shown[id]

    /** Covers ask as they appear; what comes within a moment goes in one request. */
    fun ask(id: Int, mal: Int?) {
        if (id in shown || !asked.add(id)) return
        open[id] = mal
        if (job?.isActive != true) job = scope.launch { delay(250); while (open.isNotEmpty()) next() }
    }

    private suspend fun next() {
        val all = known ?: HashMap(cache.load(NAME, SHAPE).orEmpty()).also { known = it }
        val batch = open.entries.take(30).map { it.key to it.value }; batch.forEach { open.remove(it.first) }
        val now = System.currentTimeMillis()
        batch.forEach { (id, _) -> all[id]?.label?.let { shown[id] = it } }
        for (part in batch.filter { (id, _) -> all[id].let { it == null || (it.label == null && now - it.at > 86_400_000) } }.chunked(10)) {
            val found = fetch("anilist/anime", part.map { it.first })?.toMutableMap()
            if (found == null) { batch.forEach { if (it.first !in shown) asked -= it.first }; asked -= open.keys; open.clear(); return }   // Kitsu is unreachable: asked again when they appear next
            // Brand-new shows are often linked by their MyAnimeList id only.
            val rest = part.filter { it.first !in found && it.second != null }
            if (rest.isNotEmpty()) fetch("myanimelist/anime", rest.map { it.second!! })?.let { by -> rest.forEach { (id, mal) -> if (mal in by) found[id] = by[mal] } }
            for ((id, _) in part) { all[id] = Known(found[id], now); found[id]?.let { shown[id] = it } }
            cache.save(NAME, SHAPE, HashMap(all))
        }
    }

    /** By that site's id; null in the map: linked, without a rating. */
    private suspend fun fetch(site: String, ids: List<Int>): Map<Int, String?>? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://kitsu.app/api/edge/mappings?filter%5BexternalSite%5D=$site&filter%5BexternalId%5D=${ids.joinToString(",")}&include=item&page%5Blimit%5D=20&fields%5Banime%5D=ageRating,ageRatingGuide"
            Http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).header("Accept", "application/vnd.api+json").build()).execute().use { r ->
                if (r.code != 200) return@use null
                val a = AppJson.decodeFromString<Answer>(r.body.string()); val rating = a.included.orEmpty().filter { it.type == "anime" }.associate { it.id to label(it.attributes?.ageRating, it.attributes?.ageRatingGuide) }
                val out = HashMap<Int, String?>()
                for (row in a.data.orEmpty()) { val id = row.attributes?.externalId?.toIntOrNull() ?: continue; val item = row.relationships?.item?.data?.takeIf { it.type == "anime" } ?: continue; if (id !in out) out[id] = rating[item.id] }
                out
            }
        }.getOrNull()
    }

    @Serializable class Known(val label: String? = null, val at: Long = 0)
    @Serializable private class Attributes(val externalId: String? = null, val ageRating: String? = null, val ageRatingGuide: String? = null)
    @Serializable private class Ref(val id: String = "", val type: String = "")
    @Serializable private class Linked(val data: Ref? = null)
    @Serializable private class Relations(val item: Linked? = null)
    @Serializable private class Row(val attributes: Attributes? = null, val relationships: Relations? = null)
    @Serializable private class Included(val id: String = "", val type: String = "", val attributes: Attributes? = null)
    @Serializable private class Answer(val data: List<Row>? = null, val included: List<Included>? = null)

    companion object {
        private const val NAME = "kitsu-ratings-v1"; private val SHAPE = MapSerializer(Int.serializer(), Known.serializer())
        /** Kitsu puts PG-13 under PG and says "Teens 13 or older" next to it. Unsure: the lower age. */
        fun label(code: String?, guide: String?) = when (code?.uppercase()) { "R18" -> "18+"; "R" -> "17+"; "PG" -> if (guide?.contains("13") == true) "13+" else "PG"; "G" -> "PG"; else -> null }
    }
}
