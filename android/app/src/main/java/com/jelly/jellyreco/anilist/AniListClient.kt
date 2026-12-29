package com.jelly.jellyreco.anilist

import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.serializer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class AniListProblem(message: String, val signIn: Boolean = false) : IOException(message)

/** AniList's GraphQL, asked the way the iPhone app does. */
class AniListClient(private val address: String = "https://graphql.anilist.co") {
    @Volatile var token: String? = null

    suspend inline fun <reified T> run(query: String, vararg vars: Pair<String, Any?>, wait: Boolean = true): T = ask(query, vars.toMap(), serializer<T>(), wait)

    /** `wait` false: when AniList is busy, fail at once instead of holding a page up. */
    suspend fun <T> ask(query: String, vars: Map<String, Any?>, type: DeserializationStrategy<T>, wait: Boolean): T {
        val whose = token   // also when it has to wait and the account changes meanwhile
        val body = JsonObject(mapOf("query" to JsonPrimitive(query), "variables" to json(vars))).toString()
        var attempt = 0
        while (true) {
            attempt++
            val (code, text, after) = try {
                withContext(Dispatchers.IO) {
                    val r = Request.Builder().url(address).header("Accept", "application/json").post(body.toRequestBody("application/json".toMediaType()))
                    if (!whose.isNullOrEmpty()) r.header("Authorization", "Bearer $whose")
                    Http.newCall(r.build()).execute().use { Triple(it.code, it.body.string(), it.header("Retry-After")?.toDoubleOrNull()) }
                }
            } catch (_: IOException) {
                // One quiet retry for a dropped connection. Reads only: a change that may be saved already is never sent twice.
                if (attempt < 2 && !query.trimStart().startsWith("mutation")) { delay(1_000); continue }
                throw AniListProblem("Couldn't reach AniList. Are you online?")
            }
            if (code == 429) {
                if (!wait || attempt >= 4) throw AniListProblem("AniList rate limit reached. Try again in a minute.")
                delay(((after ?: 5.0).coerceIn(0.0, 65.0) * 1000).toLong()); continue
            }
            val all = runCatching { AppJson.parseToJsonElement(text) as JsonObject }.getOrNull() ?: throw AniListProblem("AniList returned HTTP $code.", code == 401)
            val data = all["data"]
            if (data is JsonObject && data.values.any { it != JsonNull }) return try { AppJson.decodeFromJsonElement(type, data) } catch (_: IllegalArgumentException) { throw AniListProblem("AniList returned something unexpected.") }
            val why = (all["errors"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
            throw AniListProblem(why.ifEmpty { if (code >= 400) "AniList returned HTTP $code." else "AniList returned no data." }, code == 401 || why.contains("invalid token", true) || why.contains("unauthorized", true))
        }
    }

    private fun json(v: Any?): JsonElement = when (v) {
        null -> JsonNull; is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v)
        is Map<*, *> -> JsonObject(v.entries.associate { "${it.key}" to json(it.value) }); is Collection<*> -> JsonArray(v.map(::json)); else -> JsonPrimitive("$v")
    }
}

// What AniList answers

@Serializable data class Avatar(val large: String? = null)
@Serializable data class ViewerOptions(val titleLanguage: String? = null)
@Serializable data class Viewer(val id: Int, val name: String = "", val avatar: Avatar? = null, val options: ViewerOptions? = null)
@Serializable data class ViewerData(@SerialName("Viewer") val viewer: Viewer)
@Serializable data class ListGroup(val name: String? = null, val isCustomList: Boolean? = null, val entries: List<ListEntry>? = null)
@Serializable data class Lists(val lists: List<ListGroup>? = null)
@Serializable data class ListData(@SerialName("MediaListCollection") val all: Lists? = null)
@Serializable data class MediaPage(val media: List<Media> = emptyList())
@Serializable data class PageData(@SerialName("Page") val page: MediaPage = MediaPage())
@Serializable data class RecNode(val rating: Int? = null, val mediaRecommendation: Media? = null)
@Serializable data class RecList(val nodes: List<RecNode>? = null)
@Serializable data class SeedMedia(val id: Int, val recommendations: RecList? = null)
@Serializable data class SeedPage(val media: List<SeedMedia> = emptyList())
@Serializable data class SeedData(@SerialName("Page") val page: SeedPage = SeedPage())
@Serializable data class DetailData(@SerialName("Media") val media: SeedMedia)
@Serializable data class Saved(val id: Int, val mediaId: Int, val status: String? = null, val score: Double? = null, val progress: Int? = null, val updatedAt: Long? = null)
@Serializable data class SavedData(@SerialName("SaveMediaListEntry") val entry: Saved)
@Serializable data class Deleted(val deleted: Boolean? = null)
@Serializable data class DeletedData(@SerialName("DeleteMediaListEntry") val result: Deleted? = null)
@Serializable data class AnimeLists(val customLists: List<String>? = null)
@Serializable data class ListOptions(val animeList: AnimeLists? = null)
@Serializable data class Owner(val id: Int, val mediaListOptions: ListOptions? = null)
@Serializable data class OptionsData(@SerialName("Viewer") val viewer: Owner? = null)
@Serializable data class UpdateData(@SerialName("UpdateUser") val user: Owner? = null)
@Serializable data class Custom(val name: String, val enabled: Boolean = false)
@Serializable data class State(val status: String? = null, val hiddenFromStatusLists: Boolean? = null, val customLists: List<Custom>? = null)
@Serializable data class StateData(@SerialName("MediaList") val state: State? = null)
@Serializable data class TagInfo(val name: String, val isAdult: Boolean? = null, val isGeneralSpoiler: Boolean? = null)
@Serializable data class CategoryData(@SerialName("GenreCollection") val genres: List<String>? = null, @SerialName("MediaTagCollection") val tags: List<TagInfo>? = null)

object Ask {
    private const val MEDIA = """
fragment media on Media { id idMal title { romaji english native userPreferred } coverImage { large extraLarge color } bannerImage format status episodes duration season seasonYear averageScore meanScore
  popularity genres countryOfOrigin isAdult siteUrl nextAiringEpisode { episode airingAt } description(asHtml: false) tags { name rank isMediaSpoiler category } }"""
    private const val REL = """
fragment rel on Media { relations { edges { relationType node { id type format episodes title { romaji english } } } } }"""

    const val VIEWER = "query { Viewer { id name avatar { large } options { titleLanguage } } }"
    const val LIST = """query (${'$'}userId: Int) { MediaListCollection(userId: ${'$'}userId, type: ANIME) { lists { name isCustomList entries {
  id mediaId status score(format: POINT_100) progress updatedAt createdAt media { ...media ...rel } } } } }""" + MEDIA + REL
    const val BY_IDS = """query (${'$'}ids: [Int], ${'$'}perPage: Int) { Page(page: 1, perPage: ${'$'}perPage) { media(id_in: ${'$'}ids, type: ANIME) { ...media ...rel } } }""" + MEDIA + REL
    const val SEARCH = """query (${'$'}search: String, ${'$'}perPage: Int) { Page(page: 1, perPage: ${'$'}perPage) { media(type: ANIME, search: ${'$'}search, sort: [SEARCH_MATCH], isAdult: false) { ...media ...rel } } }""" + MEDIA + REL
    const val BROWSE = """query (${'$'}page: Int, ${'$'}perPage: Int, ${'$'}sort: [MediaSort], ${'$'}genres: [String], ${'$'}tags: [String], ${'$'}excludeIds: [Int], ${'$'}isAdult: Boolean, ${'$'}formatNot: [MediaFormat], ${'$'}formatIn: [MediaFormat]) {
  Page(page: ${'$'}page, perPage: ${'$'}perPage) { media(type: ANIME, sort: ${'$'}sort, genre_in: ${'$'}genres, tag_in: ${'$'}tags, id_not_in: ${'$'}excludeIds, isAdult: ${'$'}isAdult, format_not_in: ${'$'}formatNot, format_in: ${'$'}formatIn) { ...media ...rel } } }""" + MEDIA + REL
    const val SEEDS = """query (${'$'}ids: [Int], ${'$'}perPage: Int, ${'$'}recsPage: Int, ${'$'}recsPerMedia: Int) { Page(page: 1, perPage: ${'$'}perPage) { media(id_in: ${'$'}ids, type: ANIME) { id
  recommendations(sort: RATING_DESC, page: ${'$'}recsPage, perPage: ${'$'}recsPerMedia) { nodes { rating mediaRecommendation { ...media ...rel } } } } } }""" + MEDIA + REL
    const val DETAIL = """query (${'$'}id: Int) { Media(id: ${'$'}id) { id recommendations(sort: RATING_DESC, page: 1, perPage: 15) { nodes { rating mediaRecommendation { ...media ...rel } } } } }""" + MEDIA + REL
    const val CATEGORIES = "query { GenreCollection MediaTagCollection { name isAdult isGeneralSpoiler } }"
    const val SAVE = """mutation (${'$'}mediaId: Int, ${'$'}status: MediaListStatus, ${'$'}progress: Int, ${'$'}scoreRaw: Int, ${'$'}private: Boolean, ${'$'}hiddenFromStatusLists: Boolean, ${'$'}customLists: [String]) {
  SaveMediaListEntry(mediaId: ${'$'}mediaId, status: ${'$'}status, progress: ${'$'}progress, scoreRaw: ${'$'}scoreRaw, private: ${'$'}private, hiddenFromStatusLists: ${'$'}hiddenFromStatusLists, customLists: ${'$'}customLists) {
  id mediaId status score(format: POINT_100) progress updatedAt } }"""
    /** Private, hidden from the normal lists, in the "Not for me" list. */
    const val NOT_FOR_ME = """mutation (${'$'}mediaId: Int, ${'$'}lists: [String]) { SaveMediaListEntry(mediaId: ${'$'}mediaId, status: PLANNING, private: true, hiddenFromStatusLists: true, customLists: ${'$'}lists) { id mediaId } }"""
    const val STATE = """query (${'$'}id: Int) { MediaList(id: ${'$'}id) { id status hiddenFromStatusLists customLists(asArray: true) } }"""
    const val DELETE = """mutation (${'$'}id: Int) { DeleteMediaListEntry(id: ${'$'}id) { deleted } }"""
    const val OPTIONS = "query { Viewer { id mediaListOptions { animeList { customLists } } } }"
    const val SET_LISTS = """mutation (${'$'}lists: [String]) { UpdateUser(animeListOptions: { customLists: ${'$'}lists }) { id mediaListOptions { animeList { customLists } } } }"""
}
