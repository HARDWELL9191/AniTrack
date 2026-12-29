package com.jelly.jellyreco.lists

import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Rules
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** A title that isn't on your server, in exactly the shape the iPhone and PC apps save it: the iPhone needs the marked fields, also when they're empty. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Title(
    val source: String, val sourceId: Int, @EncodeDefault val title: String = "", val originalTitle: String? = null, val originalLanguage: String? = null, val year: Int? = null, @EncodeDefault val overview: String = "",
    @EncodeDefault val genres: List<String> = emptyList(), @EncodeDefault val tags: List<String> = emptyList(), val posterURL: String? = null, val backdropURL: String? = null, val score: Double? = null, val voteCount: Int? = null,
    val popularity: Double? = null, val episodes: Int? = null, val seasons: Int? = null, val runtime: Int? = null, val imdbId: String? = null, val tvdbId: Int? = null, val status: String? = null,
    @EncodeDefault val isAdult: Boolean = false, val ageRating: String? = null, val ageRatingCountry: String? = null, val format: String? = null,
) {
    val id get() = "$source:$sourceId"
    val isAniList get() = source == "anilist"
    val isMovie get() = if (isAniList) format == "MOVIE" else source == "tmdbMovie"
    val isAnime get() = isAniList || (originalLanguage == "ja" && "Animation" in genres)
    val webUrl get() = if (isAniList) "https://anilist.co/anime/$sourceId" else "https://www.themoviedb.org/${if (isMovie) "movie" else "tv"}/$sourceId"
    val site get() = if (isAniList) "AniList" else "TMDB"
    val age get() = Rules.age(ageRating)
    val facts get() = listOfNotNull(
        if (isAnime) (if (isMovie) "Anime movie" else "Anime") else if (isMovie) "Movie" else "TV show", year?.toString(), seasons?.takeIf { !isMovie }?.let { if (it == 1) "1 season" else "$it seasons" },
        episodes?.takeIf { isAniList && !isMovie && it > 0 }?.let { if (it == 1) "1 episode" else "$it episodes" }, runtime?.takeIf { isMovie && it > 0 }?.let { Fmt.runtime(it * 60.0) },
    ).joinToString(" · ")
    fun slim() = copy(overview = overview.take(400), tags = tags.take(8))

    companion object {
        /** An AniList anime in this shape, so every card, sheet and list shows it. */
        fun of(m: Media, language: String): Title {
            val shown = m.name(language)
            return Title(
                "anilist", m.id, shown, listOfNotNull(m.title.romaji, m.title.english, m.title.native).firstOrNull { it != shown }, when (m.countryOfOrigin) { "JP" -> "ja"; "CN", "TW" -> "zh"; "KR" -> "ko"; else -> null },
                m.seasonYear, m.plainDescription, m.genres.orEmpty(), m.visibleTags.filter { (it.rank ?: 0) >= 40 }.take(12).map { it.name }, m.cover, m.bannerImage, (m.averageScore ?: m.meanScore)?.let { it / 10.0 },
                popularity = m.popularity?.toDouble(), episodes = m.episodes, runtime = m.duration.takeIf { m.isMovie }, isAdult = m.isAdult == true, format = m.format,
            )
        }

        /** Null for what this version can't read; such an entry stays as it is on the server. */
        fun read(e: JsonElement?): Title? {
            val o = e as? JsonObject ?: return null
            if ((o["source"] as? JsonPrimitive)?.contentOrNull !in setOf("tmdbMovie", "tmdbTV", "anilist") || "sourceId" !in o) return null
            fun decode(x: Map<String, JsonElement>) = runCatching { AppJson.decodeFromJsonElement(serializer(), JsonObject(x)) }.getOrNull()
            // One odd field doesn't lose the title: only what reads by itself is kept.
            return decode(o) ?: decode(o.filterKeys { k -> decode(mapOf("source" to o["source"]!!, "sourceId" to o["sourceId"]!!, k to o[k]!!)) != null })
        }
    }
}

/** A line on My List: a title on your server, or a pick you don't have yet. `addedAt`: seconds since 2001, as the iPhone writes it. */
@Serializable
data class Listed(val serverId: String? = null, val name: String? = null, val external: Title? = null, val addedAt: Double) {
    val id get() = serverId?.let { "server:$it" } ?: external?.id ?: "entry:$name:$addedAt"
    companion object {
        fun now() = System.currentTimeMillis() / 1000.0 - 978_307_200
        fun read(e: JsonElement?): Listed? {
            val o = e as? JsonObject ?: return null
            fun text(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val t = Title.read(o["external"]); val s = text("serverId"); val n = text("name")
            // Nothing to go by, or a title of a newer app: left alone on the server.
            if (s == null && t == null && (n == null || o["external"] is JsonObject)) return null
            return Listed(s, n, t, (o["addedAt"] as? JsonPrimitive)?.doubleOrNull ?: 0.0)
        }
    }
}

object Merge {
    /**
     * This phone's changes since `base` (added here, removed here) on top of the server's copy: what another device
     * added stays, also what this version can't read. What's added here goes on top (at the end if it was put there).
     */
    fun <T> into(local: List<T>, base: List<T>, server: List<JsonElement>, id: (T) -> String, read: (JsonElement) -> T?, write: (T) -> JsonElement): List<JsonElement> {
        val before = base.mapTo(HashSet(), id); val here = local.mapTo(HashSet(), id); val top = ArrayList<JsonElement>(); val bottom = ArrayList<JsonElement>(); val added = HashSet<String>(); var past = false
        for (x in local) { val i = id(x); if (i in before) { past = true; continue }; if (added.add(i)) (if (past) bottom else top) += write(x) }
        return top + server.filter { e -> val i = read(e)?.let(id); i == null || (i !in added && !(i in before && i !in here)) } + bottom
    }
    fun array(raw: String?): List<JsonElement> = raw?.let { runCatching { AppJson.parseToJsonElement(it) as? JsonArray }.getOrNull() }.orEmpty()
}
