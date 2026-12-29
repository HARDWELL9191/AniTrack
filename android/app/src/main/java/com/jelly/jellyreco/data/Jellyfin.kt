package com.jelly.jellyreco.data

import android.os.Build
import com.jelly.jellyreco.BuildConfig
import com.jelly.jellyreco.player.MediaStream
import com.jelly.jellyreco.player.Segment
import com.jelly.jellyreco.player.ServerSegment
import com.jelly.jellyreco.player.UserConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

val AppJson = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

val Http: OkHttpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

@Serializable
data class Item(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("OriginalTitle") val original: String? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("IndexNumber") val number: Int? = null,
    @SerialName("ParentIndexNumber") val season: Int? = null,
    @SerialName("ProductionYear") val year: Int? = null,
    @SerialName("SeasonId") val seasonId: String? = null,
    @SerialName("IndexNumberEnd") val numberEnd: Int? = null,
    @SerialName("LocationType") val location: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("OfficialRating") val rating: String? = null,
    @SerialName("CommunityRating") val score: Double? = null,
    @SerialName("Status") val status: String? = null,
    @SerialName("EndDate") val ended: String? = null,
    @SerialName("Genres") val genres: List<String>? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("RunTimeTicks") val ticks: Long? = null,
    @SerialName("ImageTags") val images: Map<String, String> = emptyMap(),
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("MediaSources") val sources: List<Source>? = null,
    @SerialName("Chapters") val chapters: List<Chapter>? = null,
    @SerialName("ParentId") val parentId: String? = null,
    @SerialName("Taglines") val taglines: List<String>? = null,
    @SerialName("Tags") val tags: List<String>? = null,
    @SerialName("Studios") val studios: List<Named>? = null,
    @SerialName("People") val people: List<Person>? = null,
    @SerialName("DateCreated") val added: String? = null,
    @SerialName("PremiereDate") val premiere: String? = null,
    @SerialName("CriticRating") val critic: Double? = null,
    @SerialName("AirDays") val airDays: List<String>? = null,
    @SerialName("AirTime") val airTime: String? = null,
    @SerialName("ProductionLocations") val places: List<String>? = null,
    @SerialName("ExternalUrls") val links: List<Link>? = null,
    @SerialName("RemoteTrailers") val trailers: List<Link>? = null,
    @SerialName("LocalTrailerCount") val localTrailers: Int = 0,
    @SerialName("ProviderIds") val ids: Map<String, String>? = null,
    @SerialName("RecursiveItemCount") val allCount: Int? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("BackdropImageTags") val backdrops: List<String>? = null,
    @SerialName("ParentBackdropItemId") val parentBackdropId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdrops: List<String>? = null,
    @SerialName("ParentThumbItemId") val parentThumbId: String? = null,
    @SerialName("ParentThumbImageTag") val parentThumb: String? = null,
    @SerialName("ParentLogoItemId") val parentLogoId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogo: String? = null,
    @SerialName("SeriesPrimaryImageTag") val seriesPoster: String? = null,
    @SerialName("DisplayOrder") val order: String? = null,
    /** By file, then by width. */
    @SerialName("Trickplay") val trickplay: Map<String, Map<String, Trickplay>>? = null,
    @SerialName("ChannelId") val channel: String? = null,
    @SerialName("ChannelNumber") val channelNumber: String? = null,
    @SerialName("CurrentProgram") val program: Named? = null,
    @SerialName("StartDate") val starts: String? = null,
) {
    val playable get() = type in setOf("Movie", "Episode", "Video", "Trailer", "MusicVideo", "TvChannel", "Program", "Recording")
    val played get() = userData?.played ?: false
    val resumeTicks get() = userData?.position ?: 0
    val isSpecialsSeason get() = type == "Season" && number == 0
    val isSpecialEpisode get() = type == "Episode" && season == 0
    val seconds get() = ticks?.let { it / 1e7 }
    val age get() = Rules.age(rating)

    /** "S1E2", or "S1E2-3" for a file with two episodes. */
    val episodeLabel: String? get() {
        if (type != "Episode") return null
        val e = number?.let { n -> if (numberEnd != null && numberEnd != n) "E$n-$numberEnd" else "E$n" }
        return listOfNotNull(season?.let { "S$it" }, e).joinToString("").ifEmpty { null }
    }

    val subtitle: String get() = buildList {
        when (type) {
            "Episode" -> { episodeLabel?.let(::add); seriesName?.let(::add) }
            "Series" -> year?.let { y ->
                val end = ended?.take(4)?.toIntOrNull()
                add(if (status == "Ended" && end != null && end != y) "$y–$end" else if (status == "Continuing") "$y–present" else "$y")
            }
            else -> year?.let { add("$it") }
        }
        if (type != "Series") seconds?.takeIf { it > 0 }?.let { add(Fmt.runtime(it)) }
    }.joinToString(" · ")

    val plainOverview get() = overview.orEmpty().replace("<br>", "\n").replace(Regex("<[^>]+>"), "").trim()
}

@Serializable data class UserData(
    @SerialName("PlaybackPositionTicks") val position: Long = 0, @SerialName("Played") val played: Boolean = false,
    @SerialName("IsFavorite") val favourite: Boolean = false, @SerialName("PlayedPercentage") val percent: Double? = null,
    @SerialName("UnplayedItemCount") val unplayed: Int? = null, @SerialName("LastPlayedDate") val lastPlayed: String? = null,
    @SerialName("PlayCount") val count: Int? = null, @SerialName("Likes") val likes: Boolean? = null,
)
/** Small pictures of the film, many on each sheet. `interval` in milliseconds. */
@Serializable data class Trickplay(
    @SerialName("Width") val width: Int = 320, @SerialName("Height") val height: Int = 180, @SerialName("TileWidth") val columns: Int = 10, @SerialName("TileHeight") val rows: Int = 10,
    @SerialName("ThumbnailCount") val count: Int = 0, @SerialName("Interval") val interval: Int = 10_000,
)
@Serializable data class Chapter(@SerialName("StartPositionTicks") val start: Long = 0, @SerialName("Name") val name: String? = null, @SerialName("ImageTag") val image: String? = null)
@Serializable data class Named(@SerialName("Name") val name: String? = null, @SerialName("Id") val id: String? = null)
@Serializable data class Link(@SerialName("Name") val name: String? = null, @SerialName("Url") val url: String? = null)
@Serializable data class Person(@SerialName("Id") val id: String, @SerialName("Name") val name: String? = null, @SerialName("Role") val role: String? = null, @SerialName("Type") val type: String? = null, @SerialName("PrimaryImageTag") val image: String? = null)
@Serializable data class Source(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("DefaultAudioStreamIndex") val audio: Int? = null,
    @SerialName("DefaultSubtitleStreamIndex") val subtitle: Int? = null,
    @SerialName("MediaStreams") val streams: List<MediaStream> = emptyList(),
    @SerialName("Protocol") val protocol: String? = null,
    @SerialName("LiveStreamId") val live: String? = null,
    @SerialName("DirectStreamUrl") val direct: String? = null,
    @SerialName("TranscodingUrl") val converted: String? = null,
    @SerialName("ETag") val tag: String? = null,
)
@Serializable data class Page(@SerialName("Items") val items: List<Item> = emptyList(), @SerialName("TotalRecordCount") val total: Int = 0)
@Serializable data class Policy(@SerialName("IsAdministrator") val admin: Boolean = false)
@Serializable data class User(
    @SerialName("Id") val id: String, @SerialName("Name") val name: String = "User", @SerialName("PrimaryImageTag") val image: String? = null,
    @SerialName("HasPassword") val hasPassword: Boolean? = null, @SerialName("Policy") val policy: Policy? = null, @SerialName("Configuration") val config: UserConfiguration? = null,
)
@Serializable data class ServerInfo(
    @SerialName("Id") val id: String? = null, @SerialName("ServerName") val name: String? = null, @SerialName("Version") val version: String? = null, @SerialName("ProductName") val product: String? = null,
)
@Serializable data class SignedIn(@SerialName("AccessToken") val token: String? = null, @SerialName("User") val user: User? = null)
@Serializable private data class Culture(@SerialName("ThreeLetterISOLanguageName") val code: String? = null, @SerialName("DisplayName") val name: String? = null)
@Serializable data class QuickConnect(@SerialName("Authenticated") val done: Boolean = false, @SerialName("Secret") val secret: String? = null, @SerialName("Code") val code: String? = null)
@Serializable data class Available(
    @SerialName("Genres") val genres: List<String> = emptyList(), @SerialName("Tags") val tags: List<String> = emptyList(),
    @SerialName("OfficialRatings") val ratings: List<String> = emptyList(), @SerialName("Years") val years: List<Int> = emptyList(),
)
@Serializable private data class SignIn(@SerialName("Username") val name: String, @SerialName("Pw") val password: String)
@Serializable private data class Secret(@SerialName("Secret") val secret: String)
@Serializable data class PlaybackInfo(@SerialName("MediaSources") val sources: List<Source> = emptyList(), @SerialName("PlaySessionId") val session: String? = null, @SerialName("ErrorCode") val error: String? = null)
@Serializable private data class Segments(@SerialName("Items") val items: List<ServerSegment> = emptyList())
/** What the server hears about playing. */
@Serializable data class Report(
    @SerialName("ItemId") val item: String, @SerialName("MediaSourceId") val source: String?, @SerialName("PlaySessionId") val session: String?,
    @SerialName("PositionTicks") val position: Long, @SerialName("IsPaused") val paused: Boolean, @SerialName("PlayMethod") val method: String,
    @SerialName("AudioStreamIndex") val audio: Int?, @SerialName("SubtitleStreamIndex") val subtitle: Int?, @SerialName("PlaybackRate") val speed: Double,
    @SerialName("LiveStreamId") val live: String?, @SerialName("Failed") val failed: Boolean? = null, @SerialName("CanSeek") val canSeek: Boolean = true,
)

/** What to list (the iPhone's ItemQuery). */
data class Query(
    val parent: String? = null, val types: List<String> = emptyList(), val recursive: Boolean = true, val sort: List<String> = listOf("SortName"), val descending: Boolean = false,
    val filters: List<String> = emptyList(), val genres: Collection<String> = emptyList(), val tags: Collection<String> = emptyList(), val years: Collection<Int> = emptyList(),
    val ratings: Collection<String> = emptyList(), val people: List<String> = emptyList(), val search: String? = null, val before: String? = null, val start: Int = 0,
    val limit: Int? = 100, val ids: List<String> = emptyList(), val missing: Boolean? = false, val videos: Boolean = false, val moreFields: List<String> = emptyList(),
)

/** What went wrong, in words. `code`: the server's answer; 0 when there was none. */
class ServerProblem(message: String, val code: Int = 0, val certificate: Boolean = false) : IOException(message) {
    val noAnswer get() = code == 0
}

class Jellyfin(private val device: String, val server: HttpUrl, val token: String? = null, val userId: String? = null) {
    private fun esc(s: String) = s.replace("\"", "'").filter { it.code in 32..126 }

    val authorization get() = "MediaBrowser Client=\"JellyReco\", Device=\"${esc(Build.MODEL)}\", DeviceId=\"$device\", Version=\"${BuildConfig.VERSION_NAME}\"" + (token?.let { ", Token=\"$it\"" } ?: "")

    fun url(path: String, vararg query: Pair<String, Any?>): String = server.newBuilder().addPathSegments(path).apply {
        for ((k, v) in query) when (v) { null -> {}; is Collection<*> -> if (v.isNotEmpty()) addQueryParameter(k, v.joinToString(",")); else -> addQueryParameter(k, "$v") }
    }.build().toString()

    suspend fun send(method: String, url: String, body: String? = null, seconds: Long = 0): String = withContext(Dispatchers.IO) {
        val content = body?.toRequestBody("application/json".toMediaType()) ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        val http = if (seconds > 0) Http.newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build() else Http
        try {
            http.newCall(Request.Builder().url(url).header("Authorization", authorization).header("Accept", "application/json").method(method, content).build()).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) throw ServerProblem(when (r.code) {
                    401 -> "Your session has expired. Sign in again."
                    403 -> "Your account isn't allowed to do that on this server."
                    404 -> "Not found on the server."
                    else -> if (text.isNotEmpty() && text.length < 300) "Server error ${r.code}: $text" else "Server error ${r.code}."
                }, r.code)
                text
            }
        } catch (e: ServerProblem) { throw e
        } catch (e: javax.net.ssl.SSLException) {
            throw ServerProblem("Your phone doesn't trust the certificate of ${server.host}. If it's your own, install it in Android's settings. It also has to be made for this address.", certificate = true)
        } catch (_: IOException) { throw ServerProblem("The server doesn't answer.") }
    }

    private inline fun <reified T> read(text: String): T =
        try { AppJson.decodeFromString(text) } catch (_: IllegalArgumentException) { throw ServerProblem("Unexpected server response (${T::class.simpleName}).", 200) }
    private suspend inline fun <reified T> get(path: String, vararg query: Pair<String, Any?>): T = read(send("GET", url(path, *query)))

    // Signing in

    suspend fun info(): ServerInfo = read(send("GET", url("System/Info/Public"), seconds = 12))
    suspend fun publicUsers(): List<User> = get("Users/Public")
    suspend fun signIn(name: String, password: String): SignedIn = read(send("POST", url("Users/AuthenticateByName"), AppJson.encodeToString(SignIn(name, password))))
    suspend fun quickConnectOn(): Boolean = runCatching { send("GET", url("QuickConnect/Enabled")).trim() == "true" }.getOrDefault(false)
    suspend fun quickConnectStart(): QuickConnect = read(send("POST", url("QuickConnect/Initiate")))
    suspend fun quickConnectState(secret: String): QuickConnect = get("QuickConnect/Connect", "secret" to secret)
    suspend fun quickConnectSignIn(secret: String): SignedIn = read(send("POST", url("Users/AuthenticateWithQuickConnect"), AppJson.encodeToString(Secret(secret))))
    /** Lets another device in with the code it shows. */
    suspend fun quickConnectApprove(code: String) { send("POST", url("QuickConnect/Authorize", "code" to code, "userId" to userId)) }
    /** The phone forgets the sign-in either way, also when the server can't be told. */
    suspend fun logout() { try { send("POST", url("Sessions/Logout"), seconds = 5) } catch (_: IOException) {} }

    // The account

    suspend fun me(): User = get("Users/Me")

    /** Changes some of the account's settings; every other one stays exactly as the server has it. */
    suspend fun changeConfiguration(changes: Map<String, JsonElement>) {
        val now = AppJson.parseToJsonElement(send("GET", url("Users/Me"))).jsonObject["Configuration"]?.jsonObject ?: throw ServerProblem("Unexpected server response (user configuration).", 200)
        send("POST", url("Users/Configuration", "userId" to userId), JsonObject(now + changes).toString())
    }

    private suspend fun webSettings() = AppJson.parseToJsonElement(send("GET", url("DisplayPreferences/usersettings", "userId" to userId, "client" to "emby"))).jsonObject

    /** Jellyfin web's own settings: Home's sections. */
    suspend fun homeSettings(): Map<String, String> = try {
        (webSettings()["CustomPrefs"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k.lowercase() to it } }.toMap()
    } catch (_: ServerProblem) { emptyMap() }

    suspend fun saveHomeSettings(changes: Map<String, String>) {
        val all = webSettings()
        val prefs = (all["CustomPrefs"] as? JsonObject).orEmpty().toMutableMap()
        for ((k, v) in changes) prefs[prefs.keys.firstOrNull { it.equals(k, true) } ?: k] = JsonPrimitive(v)
        send("POST", url("DisplayPreferences/usersettings", "userId" to userId, "client" to "emby"), JsonObject(all + ("CustomPrefs" to JsonObject(prefs))).toString())
    }

    // Browsing

    /** `hidden`: also the ones left out of My Media. */
    suspend fun libraries(hidden: Boolean = false): List<Item> = get<Page>("UserViews", "userId" to userId, "includeHidden" to if (hidden) true else null).items
    /** Three-letter code and name, as Jellyfin keeps them. */
    suspend fun languages(): List<Pair<String, String>> = get<List<Culture>>("Localization/Cultures").filter { !it.code.isNullOrEmpty() }.distinctBy { it.code }.map { it.code!! to (it.name ?: it.code) }
    suspend fun changePassword(user: String, old: String?, new: String) { send("POST", url("Users/Password", "userId" to user), buildJsonObject { old?.let { put("CurrentPw", it) }; put("NewPw", new); put("ResetPassword", false) }.toString()) }

    suspend fun items(q: Query): Page = get(
        "Items", "userId" to userId, "parentId" to q.parent, "includeItemTypes" to q.types, "recursive" to q.recursive, "sortBy" to q.sort,
        "sortOrder" to if (q.descending) "Descending" else "Ascending", "filters" to q.filters, "genres" to q.genres.joinToString("|").ifEmpty { null },
        "tags" to q.tags.joinToString("|").ifEmpty { null }, "years" to q.years, "officialRatings" to q.ratings.joinToString("|").ifEmpty { null },
        "personIds" to q.people.joinToString("|").ifEmpty { null }, "searchTerm" to q.search, "nameLessThan" to q.before, "startIndex" to q.start, "limit" to q.limit,
        "fields" to LIST + q.moreFields, "ids" to q.ids, "enableUserData" to true, "imageTypeLimit" to 1, "enableImageTypes" to "Primary,Backdrop,Thumb,Logo",
        "enableTotalRecordCount" to true, "isMissing" to q.missing, "mediaTypes" to if (q.videos) "Video" else null,
    )

    suspend fun item(id: String): Item = get("Items/$id", "userId" to userId, "fields" to DETAIL)

    suspend fun resume(limit: Int): List<Item> = get<Page>(
        "UserItems/Resume", "userId" to userId, "limit" to limit, "mediaTypes" to "Video", "fields" to LIST, "enableUserData" to true, "imageTypeLimit" to 1, "enableImageTypes" to IMAGES,
    ).items

    suspend fun nextUp(series: String? = null, limit: Int, rewatching: Boolean, days: Int = 0): List<Item> = get<Page>(
        "Shows/NextUp", "userId" to userId, "seriesId" to series, "limit" to limit, "fields" to LIST, "enableUserData" to true, "enableRewatching" to rewatching, "imageTypeLimit" to 1,
        "enableImageTypes" to IMAGES, "enableResumable" to false, "nextUpDateCutoff" to if (days > 0) "${Instant.now().minus(days.toLong(), ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)}" else null,
    ).items

    /** Newest shows and films of a library, each show once as the whole show. */
    suspend fun latest(library: String, limit: Int): List<Item> {
        val raw = get<List<Item>>("Items/Latest", "userId" to userId, "parentId" to library, "limit" to limit * 2, "fields" to LIST, "imageTypeLimit" to 1, "enableImageTypes" to IMAGES, "groupItems" to true)
        val order = Rules.latestIds(raw); val known = raw.associateBy { it.id }.toMutableMap()
        val shows = order - known.keys
        if (shows.isNotEmpty()) items(Query(ids = shows, limit = null, missing = null)).items.associateByTo(known) { it.id }
        return order.mapNotNull(known::get).take(limit)
    }

    suspend fun onNow(): List<Item> = get<Page>(
        "LiveTv/Programs/Recommended", "userId" to userId, "isAiring" to true, "limit" to 12, "imageTypeLimit" to 1, "enableImageTypes" to IMAGES, "enableTotalRecordCount" to false, "fields" to "ChannelInfo,PrimaryImageAspectRatio",
    ).items

    suspend fun channels(): List<Item> = get<Page>("LiveTv/Channels", "userId" to userId, "addCurrentProgram" to true, "enableImageTypes" to "Primary", "sortBy" to "SortName", "enableFavoriteSorting" to true).items
    /** What's on, and what comes next. */
    suspend fun programs(channels: List<String>, hours: Long): List<Item> { val now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS); return get<Page>("LiveTv/Programs", "userId" to userId, "channelIds" to channels, "maxStartDate" to now.plusSeconds(hours * 3600), "minEndDate" to now, "sortBy" to "StartDate", "limit" to 500).items }

    suspend fun seasons(series: String): List<Item> = get<Page>("Shows/$series/Seasons", "userId" to userId, "fields" to LIST, "enableUserData" to true).items
    suspend fun episodes(series: String, season: String? = null, from: String? = null, limit: Int? = null, around: String? = null): List<Item> =
        get<Page>("Shows/$series/Episodes", "userId" to userId, "seasonId" to season, "startItemId" to from, "adjacentTo" to around, "limit" to limit, "fields" to LIST, "enableUserData" to true).items
    suspend fun similar(id: String, limit: Int): List<Item> = get<Page>("Items/$id/Similar", "userId" to userId, "limit" to limit, "fields" to LIST).items
    suspend fun extras(id: String): List<Item> = get("Items/$id/SpecialFeatures", "userId" to userId)
    suspend fun trailers(id: String): List<Item> = get("Items/$id/LocalTrailers", "userId" to userId)
    suspend fun available(library: String?, types: List<String>): Available = get("Items/Filters", "userId" to userId, "parentId" to library, "includeItemTypes" to types)
    suspend fun genres(types: List<String>): List<Item> = get<Page>("Genres", "userId" to userId, "includeItemTypes" to types, "sortBy" to "SortName", "recursive" to true).items
    suspend fun search(text: String, type: String, limit: Int = 40, genre: String? = null): List<Item> = items(Query(search = text, types = listOf(type), limit = limit, genres = listOfNotNull(genre))).items
    suspend fun searchPeople(text: String): List<Item> = get<Page>("Persons", "userId" to userId, "searchTerm" to text, "limit" to 20, "enableImageTypes" to "Primary").items

    suspend fun setPlayed(id: String, on: Boolean): UserData = read(send(if (on) "POST" else "DELETE", url("UserPlayedItems/$id", "userId" to userId)))
    suspend fun setFavourite(id: String, on: Boolean): UserData = read(send(if (on) "POST" else "DELETE", url("UserFavoriteItems/$id", "userId" to userId)))
    suspend fun refreshMetadata(id: String) { send("POST", url("Items/$id/Refresh", "metadataRefreshMode" to "FullRefresh", "imageRefreshMode" to "FullRefresh", "replaceAllMetadata" to false, "replaceAllImages" to false)) }

    // Playing

    /** The file as it is; or, `convert`, made into something every phone plays. */
    suspend fun playback(id: String, source: String?, convert: Boolean, from: Double, audio: Int?, subtitle: Int?, stereo: Boolean): PlaybackInfo {
        val body = buildJsonObject {
            put("UserId", userId ?: ""); put("MaxStreamingBitrate", if (convert) 40_000_000 else 400_000_000); put("StartTimeTicks", (from * 1e7).toLong()); if (convert) { audio?.let { put("AudioStreamIndex", it) }; subtitle?.let { put("SubtitleStreamIndex", it) } }
            put("MaxAudioChannels", if (stereo) 2 else 8); source?.let { put("MediaSourceId", it) }; put("DeviceProfile", profile(convert))
            put("EnableDirectPlay", !convert); put("EnableDirectStream", convert); put("EnableTranscoding", convert); put("AllowVideoStreamCopy", convert); put("AllowAudioStreamCopy", convert); put("AutoOpenLiveStream", true)
        }
        return read(send("POST", url("Items/$id/PlaybackInfo", "userId" to userId), body.toString()))
    }

    /** Everything is played as it is: every kind of file is allowed. Converting is only the last way out. */
    private fun profile(convert: Boolean) = buildJsonObject {
        put("Name", if (convert) "JellyReco (fallback)" else "JellyReco"); put("MaxStreamingBitrate", 400_000_000); put("MaxStaticBitrate", 400_000_000); put("MusicStreamingTranscodingBitrate", 384_000)
        putJsonArray("DirectPlayProfiles") { if (!convert) for (t in listOf("Video", "Audio")) addJsonObject { put("Container", ""); put("Type", t) } }
        putJsonArray("TranscodingProfiles") {
            if (convert) for ((c, t, v, a, p) in listOf(listOf("ts", "Video", "hevc,h264", "aac,ac3,eac3,mp3,flac,opus", "hls"), listOf("mp3", "Audio", "", "mp3", "http"))) addJsonObject {
                put("Container", c); put("Type", t); put("VideoCodec", v); put("AudioCodec", a); put("Protocol", p); put("Context", "Streaming"); put("MaxAudioChannels", "8"); put("MinSegments", 1); put("BreakOnNonKeyFrames", true); put("EnableSubtitlesInManifest", false); put("CopyTimestamps", false)
            }
        }
        putJsonArray("ContainerProfiles") {}; putJsonArray("CodecProfiles") {}
        putJsonArray("SubtitleProfiles") {
            fun add(f: String, m: String) = addJsonObject { put("Format", f); put("Method", m) }
            for (f in SUBTITLES) { if (!convert) add(f, "Embed"); add(f, "External") }
            if (convert) { add("pgssub", "Encode"); add("dvdsub", "Encode") }
        }
    }

    /** The file's versions, with the tracks the server picks for this account. */
    suspend fun sources(id: String): List<Source> = playback(id, null, false, 0.0, null, null, false).sources

    fun ours(address: String) = address.toHttpUrlOrNull()?.let { it.host == server.host && it.port == server.port } == true
    /** An address from the server's answer, as a whole one. */
    fun absolute(address: String): String = if (address.startsWith("http", true)) address else server.toString().trimEnd('/') + "/" + address.trimStart('/')
    fun fileUrl(item: String, s: Source, session: String? = null): String = when {
        // A link instead of a file (.strm): played itself, as Jellyfin's web player does.
        s.protocol.equals("Http", true) && s.path?.startsWith("http", true) == true -> s.path
        !s.direct.isNullOrEmpty() && s.live != null -> absolute(s.direct)
        else -> url("Videos/$item/stream", "static" to "true", "mediaSourceId" to s.id, "deviceId" to device, "playSessionId" to session, "Tag" to s.tag, "LiveStreamId" to s.live)
    }
    fun subtitleUrl(item: String, source: Source, s: MediaStream, format: String): String =
        s.deliveryUrl?.takeIf { it.isNotEmpty() && format != "pgssub" && format != "mks" }?.let(::absolute) ?: url("Videos/$item/${source.id}/Subtitles/${s.index}/0/Stream.$format")

    suspend fun segments(id: String): List<Segment> = try { get<Segments>("MediaSegments/$id").items.map { it.plain() } } catch (_: ServerProblem) { emptyList() }
    /** The folders and the library an item is in, the nearest first. */
    suspend fun ancestors(id: String): List<Item> = try { get("Items/$id/Ancestors", "userId" to userId) } catch (_: ServerProblem) { emptyList() }
    fun trickplaySheet(item: String, source: String, width: Int, n: Int) = url("Videos/$item/Trickplay/$width/$n.jpg", "mediaSourceId" to source)

    /** `what`: "" at the start, "/Progress" or "/Stopped". */
    suspend fun report(what: String, r: Report) {
        // Playing goes on without the server knowing.
        try { send("POST", url("Sessions/Playing$what"), AppJson.encodeToString(r)) } catch (_: IOException) {}
    }
    suspend fun stopConverting(session: String) { try { send("DELETE", url("Videos/ActiveEncodings", "deviceId" to device, "playSessionId" to session)) } catch (_: IOException) {} }
    /** Frees the TV tuner. */
    suspend fun closeLive(id: String) { try { send("POST", url("LiveStreams/Close", "liveStreamId" to id)) } catch (_: IOException) {} }

    /** Jellyfin wants pictures as Base64 text. */
    suspend fun sendPicture(path: String, base64: String): Unit = withContext(Dispatchers.IO) {
        try { Http.newCall(Request.Builder().url(url(path)).header("Authorization", authorization).post(base64.toRequestBody("image/jpeg".toMediaType())).build()).execute().use { r -> if (!r.isSuccessful) throw ServerProblem("Server error ${r.code}.", r.code) } }
        catch (e: ServerProblem) { throw e } catch (_: IOException) { throw ServerProblem("The server doesn't answer.") }
    }

    // Pictures

    fun image(id: String, type: String = "Primary", tag: String? = null, index: Int? = null, width: Int) =
        url("Items/$id/Images/$type" + (index?.let { "/$it" } ?: ""), "maxWidth" to width, "quality" to 90, "tag" to tag)
    fun userImage(id: String, tag: String, width: Int = 200) = url("Users/$id/Images/Primary", "maxWidth" to width, "tag" to tag)

    /** Its own poster; an episode's show's. */
    fun poster(i: Item, width: Int = 360): String? = when {
        i.type == "Episode" && i.seriesId != null && i.seriesPoster != null -> image(i.seriesId, tag = i.seriesPoster, width = width)
        "Primary" in i.images -> image(i.id, tag = i.images["Primary"], width = width)
        i.seriesId != null -> image(i.seriesId, width = width)
        else -> null
    }
    fun landscape(i: Item, width: Int = 640): String? = when {
        i.type == "Episode" && "Primary" in i.images -> image(i.id, tag = i.images["Primary"], width = width)
        "Thumb" in i.images -> image(i.id, "Thumb", i.images["Thumb"], width = width)
        !i.backdrops.isNullOrEmpty() -> image(i.id, "Backdrop", i.backdrops[0], 0, width)
        i.parentThumbId != null && i.parentThumb != null -> image(i.parentThumbId, "Thumb", i.parentThumb, width = width)
        i.parentBackdropId != null && !i.parentBackdrops.isNullOrEmpty() -> image(i.parentBackdropId, "Backdrop", i.parentBackdrops[0], 0, width)
        else -> poster(i, width)
    }
    fun backdrop(i: Item, width: Int = 1280): String? = when {
        !i.backdrops.isNullOrEmpty() -> image(i.id, "Backdrop", i.backdrops[0], 0, width)
        i.parentBackdropId != null && !i.parentBackdrops.isNullOrEmpty() -> image(i.parentBackdropId, "Backdrop", i.parentBackdrops[0], 0, width)
        else -> null
    }
    fun logo(i: Item, width: Int = 600): String? = when {
        "Logo" in i.images -> image(i.id, "Logo", i.images["Logo"], width = width)
        i.parentLogoId != null && i.parentLogo != null -> image(i.parentLogoId, "Logo", i.parentLogo, width = width)
        else -> null
    }
    fun chapterImage(i: Item, n: Int): String? = i.chapters?.getOrNull(n)?.image?.let { image(i.id, "Chapter", it, n, 400) }

    companion object {
        private val SUBTITLES = listOf("ass", "ssa", "srt", "subrip", "vtt", "webvtt", "pgs", "pgssub", "sup", "dvdsub", "vobsub", "sub", "idx", "dvbsub", "dvb_subtitle", "mov_text", "tx3g", "ttml", "smi", "microdvd", "mpl2", "eia_608", "cc_dec", "xsub")
        private const val IMAGES = "Primary,Backdrop,Thumb"
        val LIST = listOf(
            "PrimaryImageAspectRatio", "Overview", "Genres", "Tags", "ProductionYear", "PremiereDate", "OfficialRating", "CommunityRating", "RunTimeTicks", "ChildCount",
            "RecursiveItemCount", "SeriesPrimaryImageTag", "ParentId", "Status", "EndDate", "Studios", "DateCreated",
        )
        val DETAIL = LIST + listOf(
            "People", "Taglines", "ProviderIds", "ExternalUrls", "RemoteTrailers", "MediaSources", "MediaStreams", "Chapters", "Trickplay", "OriginalTitle", "AirTime",
            "ProductionLocations", "Path", "LocalTrailerCount", "Width", "Height", "CustomRating", "CriticRating",
        )

        /** What was typed, as on the iPhone: http unless said otherwise, then https. */
        fun addresses(typed: String): List<HttpUrl> {
            var s = typed.trim().trimEnd('/')
            for (end in listOf("/web/index.html", "/web")) if (s.endsWith(end, true)) s = s.dropLast(end.length)
            if (s.isEmpty()) return emptyList()
            return (if (s.startsWith("http://", true) || s.startsWith("https://", true)) listOf(s) else listOf("http://$s", "https://$s")).mapNotNull { it.toHttpUrlOrNull() }
        }

        /** Finds the server behind what was typed. */
        suspend fun find(device: String, typed: String): Pair<Jellyfin, ServerInfo> {
            var problem: ServerProblem? = null
            for (address in addresses(typed)) {
                val c = Jellyfin(device, address)
                try {
                    val info = c.info()
                    if (info.product?.contains("jellyfin", true) == false) throw ServerProblem("That's not a Jellyfin server.", 200)
                    return c to info
                } catch (e: ServerProblem) {
                    if (e.code == 200 && "not a Jellyfin" in e.message!!) throw e
                    // A certificate problem says more than "no answer".
                    if (problem?.certificate != true) problem = e
                }
            }
            throw problem?.takeIf { it.certificate }
                ?: ServerProblem("Couldn't reach the server (${problem?.message ?: "That server address doesn't look right."}). Check the address and that your phone is on the right network.")
        }
    }
}
