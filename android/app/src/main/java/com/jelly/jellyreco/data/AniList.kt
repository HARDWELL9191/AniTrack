package com.jelly.jellyreco.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable data class AniTitle(val romaji: String? = null, val english: String? = null)
@Serializable data class AniCover(val extraLarge: String? = null, val color: String? = null)
@Serializable data class AniTag(val name: String, val rank: Int = 0, val isMediaSpoiler: Boolean = false)
@Serializable data class AniNode(val format: String? = null)
@Serializable data class AniEdge(val relationType: String? = null, val node: AniNode? = null)
@Serializable data class AniEdges(val edges: List<AniEdge> = emptyList())
@Serializable
data class Anime(
    val id: Int, val title: AniTitle = AniTitle(), val coverImage: AniCover? = null, val format: String? = null, val episodes: Int? = null,
    val season: String? = null, val seasonYear: Int? = null, val averageScore: Int? = null, val genres: List<String> = emptyList(),
    val description: String? = null, val siteUrl: String? = null, val tags: List<AniTag> = emptyList(), val relations: AniEdges? = null,
) {
    val name get() = title.english ?: title.romaji ?: "Untitled"
    val facts get() = listOfNotNull(
        when (format) { "TV" -> "TV"; "TV_SHORT" -> "TV Short"; "MOVIE" -> "Movie"; else -> format },
        episodes?.let { "$it eps" },
        season?.let { s -> seasonYear?.let { s.lowercase().replaceFirstChar(Char::uppercase) + " $it" } },
    ).joinToString(" · ")
    val highlights get() = genres.take(3) + tags.filter { !it.isMediaSpoiler && it.rank >= 80 && it.name !in genres }.take(2).map { it.name }
    val synopsis get() = (description ?: "").replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&#039;", "'").replace("&amp;", "&").replace(Regex("\\n{2,}"), "\n").trim()
    /** A later season has an earlier TV series before it: only first seasons are ever shown. */
    val isLaterSeason get() = relations?.edges?.any { it.relationType == "PREQUEL" && it.node?.format in setOf("TV", "TV_SHORT") } ?: false
}

/** AniList without an account: popular, well-rated Japanese shows. Taste and lists come with the sign-in. */
object AniList {
    private const val QUERY = """
query { Page(page: 1, perPage: 50) { media(type: ANIME, sort: [POPULARITY_DESC], format_in: [TV], countryOfOrigin: "JP", isAdult: false,
  averageScore_greater: 74, status_not: NOT_YET_RELEASED) {
  id title { romaji english } coverImage { extraLarge color } format episodes season seasonYear averageScore genres description(asHtml: false) siteUrl
  tags { name rank isMediaSpoiler } relations { edges { relationType node { format } } } } } }"""

    suspend fun popular(): List<Anime> = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("query", QUERY) }.toString().toRequestBody("application/json".toMediaType())
        Http.newCall(Request.Builder().url("https://graphql.anilist.co").header("Accept", "application/json").post(body).build()).execute().use { r ->
            if (r.code == 429) throw IOException("AniList is busy right now. Try again in a minute.")
            if (!r.isSuccessful) throw IOException("AniList answered with an error (${r.code}).")
            val media = AppJson.parseToJsonElement(r.body.string()).jsonObject["data"]!!.jsonObject["Page"]!!.jsonObject["media"]!!
            AppJson.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(Anime.serializer()), media).filter { !it.isLaterSeason }
        }
    }

    private val ages = HashMap<Int, String?>()

    /** Kitsu's age rating as PG / 13+ / 17+ / 18+, by the show's AniList id (the iPhone app's rules). */
    suspend fun age(id: Int): String? = synchronized(ages) { if (id in ages) return ages[id] else null } ?: withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://kitsu.app/api/edge/mappings".toHttpUrl().newBuilder()
                .addQueryParameter("filter[externalSite]", "anilist/anime").addQueryParameter("filter[externalId]", "$id")
                .addQueryParameter("include", "item").build()
            Http.newCall(Request.Builder().url(url).header("Accept", "application/vnd.api+json").build()).execute().use { r ->
                if (!r.isSuccessful) return@withContext null
                val a: JsonObject? = AppJson.parseToJsonElement(r.body.string()).jsonObject["included"]?.jsonArray?.firstOrNull()?.jsonObject?.get("attributes")?.jsonObject
                ageLabel(a?.get("ageRating")?.jsonPrimitive?.contentOrNull, a?.get("ageRatingGuide")?.jsonPrimitive?.contentOrNull)
                    .also { synchronized(ages) { ages[id] = it } }
            }
        }.getOrNull()
    }

    fun ageLabel(code: String?, guide: String?): String? = when (code?.uppercase()) {
        "R18" -> "18+"
        "R" -> "17+"
        "PG" -> if ("13" in (guide ?: "")) "13+" else "PG"
        "G" -> "PG"
        else -> null
    }
}
