package com.jelly.jellyreco.lists

import com.jelly.jellyreco.anilist.TitleKey
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Http
import com.jelly.jellyreco.data.Rules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class TmdbProblem(message: String) : IOException(message)

/** TMDB (themoviedb.org), only ever read. Takes the long "API Read Access Token" or the short API key. Its titles never go into any AI. */
class Tmdb(typed: String, private val address: String = "https://api.themoviedb.org/3") {
    private val key = typed.filterNot(Char::isWhitespace).trim('"', '\'')
    private val bearer = key.length > 40
    private val at = Semaphore(8); private val one = Mutex()
    private var genres: Map<Boolean, Map<Int, String>> = emptyMap()   // by "is a show"
    private val known = ConcurrentHashMap<String, Title>()
    @Volatile var failed = 0; @Volatile var lastFailure: String? = null

    private suspend fun get(path: String, vararg q: Pair<String, String>): JsonObject = try { raw(path, q) } catch (e: TmdbProblem) { failed++; lastFailure = e.message; throw e }
    private suspend fun raw(path: String, q: Array<out Pair<String, String>>): JsonObject {
        if (key.isEmpty()) throw TmdbProblem(NO_KEY)
        val url = address.toHttpUrl().newBuilder().addPathSegments(path).apply { q.forEach { addQueryParameter(it.first, it.second) }; addQueryParameter("language", "en-US"); if (!bearer) addQueryParameter("api_key", key) }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").apply { if (bearer) header("Authorization", "Bearer $key") }.build()
        for (attempt in 0 until 4) {
            // The address can hold the key: it never goes into a message.
            val (code, text, after) = try { at.withPermit { withContext(Dispatchers.IO) { Http.newCall(request).execute().use { Triple(it.code, it.body.string(), it.header("Retry-After")?.toDoubleOrNull()) } } } } catch (_: IOException) { throw TmdbProblem("Couldn't reach TMDB. Are you online?") }
            if (code == 429) { delay(((after ?: (attempt + 1.0)).coerceIn(0.0, 10.0) * 1000).toLong()); continue }
            val o = runCatching { AppJson.parseToJsonElement(text) as JsonObject }.getOrNull(); val why = o?.str("status_message")?.let { ": $it" }.orEmpty()
            if (code == 401) throw TmdbProblem("TMDB didn't accept the key$why. Paste the API Read Access Token (the long one) or the API key.")
            if (code !in 200..299 || o == null) throw TmdbProblem("TMDB error $code$why.")
            return o
        }
        throw TmdbProblem("TMDB error 429: Too many requests, try again in a minute.")
    }

    /** Is the key right? */
    suspend fun check() { get("configuration") }

    suspend fun loadGenres() = one.withLock {
        if (genres.isEmpty()) genres = listOf(false, true).associateWith { tv -> (get("genre/${if (tv) "tv" else "movie"}/list")["genres"] as? JsonArray).orEmpty().mapNotNull { g -> (g as? JsonObject)?.let { (it.int("id") ?: return@mapNotNull null) to it.str("name").orEmpty() } }.toMap() }
    }
    /** Among that kind's genres: shows have joined ones ("Action & Adventure"), and a film's genre id finds no shows. */
    fun genre(name: String, tv: Boolean): Int? { val l = genres[tv].orEmpty().entries.sortedBy { it.key }; return (l.firstOrNull { it.value.equals(name, true) } ?: l.firstOrNull { it.value.contains(name, true) || name.contains(it.value, true) })?.key }

    @Serializable private class Raw(
        val id: Int, val title: String? = null, val name: String? = null, @SerialName("original_title") val originalTitle: String? = null, @SerialName("original_name") val originalName: String? = null,
        @SerialName("original_language") val language: String? = null, val overview: String? = null, @SerialName("poster_path") val poster: String? = null, @SerialName("backdrop_path") val backdrop: String? = null,
        @SerialName("genre_ids") val genres: List<Int>? = null, @SerialName("release_date") val released: String? = null, @SerialName("first_air_date") val aired: String? = null,
        @SerialName("vote_average") val score: Double? = null, @SerialName("vote_count") val votes: Int? = null, val popularity: Double? = null, val adult: Boolean? = null,
    )
    private fun titles(o: JsonObject, tv: Boolean): List<Title> { val all = genres.values.flatMap { it.entries }.associate { it.key to it.value }
        return (o["results"] as? JsonArray).orEmpty().mapNotNull { runCatching { AppJson.decodeFromJsonElement(Raw.serializer(), it) }.getOrNull() }.map { r ->
            Title(if (tv) "tmdbTV" else "tmdbMovie", r.id, (if (tv) r.name else r.title) ?: r.name ?: r.title ?: "Untitled", if (tv) r.originalName else r.originalTitle, r.language, (if (tv) r.aired else r.released)?.take(4)?.toIntOrNull(), r.overview.orEmpty(),
                r.genres.orEmpty().mapNotNull(all::get), posterURL = r.poster?.let { "${IMAGES}w500$it" }, backdropURL = r.backdrop?.let { "${IMAGES}w1280$it" }, score = r.score, voteCount = r.votes, popularity = r.popularity, isAdult = r.adult ?: false)
        }
    }
    private fun kind(tv: Boolean) = if (tv) "tv" else "movie"

    /** "People who liked this also liked". */
    suspend fun recommendations(id: Int, tv: Boolean, page: Int = 1): List<Title> { loadGenres(); return titles(get("${kind(tv)}/$id/recommendations", "page" to "$page"), tv) }
    suspend fun discover(tv: Boolean, genre: Int?, anime: Boolean?, page: Int, sort: String = "vote_average.desc", votes: Int = 200): List<Title> {
        loadGenres(); val g = listOfNotNull(genre, 16.takeIf { anime == true && genre != 16 })
        return titles(get("discover/${kind(tv)}", *listOfNotNull("page" to "$page", "sort_by" to sort, "include_adult" to "false", "vote_count.gte" to "$votes", ("with_original_language" to "ja").takeIf { anime == true },
            ("without_genres" to "16").takeIf { anime == false }, if (g.isEmpty()) null else "with_genres" to g.joinToString(",")).toTypedArray()), tv)
    }
    suspend fun named(text: String, tv: Boolean): List<Title> { loadGenres(); return titles(get("search/${kind(tv)}", "query" to text, "include_adult" to "false"), tv) }

    /** Keywords, IMDb and TVDB ids, seasons, runtime and age rating; the title as it was when TMDB can't be asked. */
    suspend fun details(t: Title): Title {
        known[t.id]?.let { return it }; val tv = !t.isMovie
        val o = try { get("${kind(tv)}/${t.sourceId}", "append_to_response" to if (tv) "keywords,external_ids,content_ratings" else "keywords,external_ids,release_dates") } catch (_: TmdbProblem) { return t }
        val ids = o["external_ids"] as? JsonObject; val k = o["keywords"] as? JsonObject; val age = certification(o, tv, Locale.getDefault().country)
        return t.copy(
            tags = ((k?.get("keywords") ?: k?.get("results")) as? JsonArray).names(), imdbId = ids?.str("imdb_id") ?: o.str("imdb_id"), tvdbId = ids?.int("tvdb_id"), seasons = o.int("number_of_seasons"), episodes = o.int("number_of_episodes"),
            runtime = o.int("runtime"), status = o.str("status"), genres = (o["genres"] as? JsonArray)?.names() ?: t.genres, ageRating = age?.first ?: t.ageRating, ageRatingCountry = age?.second ?: t.ageRatingCountry,
        ).also { if (known.size > 3000) known.clear(); known[t.id] = it }
    }

    suspend fun find(id: String, source: String, tv: Boolean): Int? {
        val i = id.trim(); if (!Regex(if (source == "imdb_id") "tt\\d+" else "\\d+").matches(i)) return null
        return try { ((get("find/$i", "external_source" to source)["${kind(tv)}_results"] as? JsonArray)?.firstOrNull() as? JsonObject)?.int("id") } catch (_: TmdbProblem) { null }
    }
    suspend fun search(title: String, year: Int?, tv: Boolean): Int? {
        val all = try { titles(get("search/${kind(tv)}", *listOfNotNull("query" to title, "include_adult" to "false", year?.let { (if (tv) "first_air_date_year" else "year") to "$it" }).toTypedArray()), tv) } catch (_: TmdbProblem) { return null }
        val k = TitleKey.make(title); return (all.firstOrNull { TitleKey.make(it.title) == k } ?: all.firstOrNull())?.sourceId
    }

    companion object {
        const val IMAGES = "https://image.tmdb.org/t/p/"; const val NO_KEY = "Add your free TMDB API key in Settings → For You."
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.ifEmpty { null }
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonArray?.names() = orEmpty().mapNotNull { (it as? JsonObject)?.str("name") }

        /** The age rating and its country: your phone's, then the US, the UK, any other. Films: the one from cinemas first. */
        fun certification(o: JsonObject, tv: Boolean, region: String?): Pair<String, String>? {
            fun ok(v: String?) = v?.trim()?.takeIf { it.isNotEmpty() && it.uppercase() !in setOf("NR", "UR", "UNRATED", "NOT RATED") }
            val by = HashMap<String, String>(); val list = ((o[if (tv) "content_ratings" else "release_dates"] as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            for (r in list) {
                val c = r.str("iso_3166_1") ?: continue; val order = listOf(3, 2, 4, 5, 6, 1)
                val v = if (tv) ok(r.str("rating")) else (r["release_dates"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.sortedBy { d -> order.indexOf(d.int("type") ?: 0).let { if (it < 0) 9 else it } }.firstNotNullOfOrNull { ok(it.str("certification")) }
                if (v != null) by[c] = v
            }
            return (listOfNotNull(region?.ifEmpty { null }, "US", "GB") + by.keys.sorted()).firstOrNull { by[it]?.let(Rules::age) != null }?.let { by[it]!! to it }
        }
    }
}
