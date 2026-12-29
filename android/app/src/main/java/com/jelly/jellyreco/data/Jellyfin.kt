package com.jelly.jellyreco.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.jelly.jellyreco.BuildConfig
import com.jelly.jellyreco.player.MediaStream
import com.jelly.jellyreco.player.UserConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

val AppJson = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

val Http: OkHttpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

@Serializable
data class Session(val server: String, val token: String, val userId: String, val userName: String, val config: UserConfiguration? = null)

@Serializable
data class Item(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("Type") val type: String = "",
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("IsFolder") val isFolder: Boolean = false,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("IndexNumber") val number: Int? = null,
    @SerialName("ParentIndexNumber") val season: Int? = null,
    @SerialName("ProductionYear") val year: Int? = null,
    @SerialName("RunTimeTicks") val ticks: Long? = null,
    @SerialName("ImageTags") val images: Map<String, String> = emptyMap(),
    @SerialName("UserData") val userData: UserData? = null,
    @SerialName("MediaSources") val sources: List<Source>? = null,
    @SerialName("Chapters") val chapters: List<Chapter>? = null,
) {
    val playable get() = type == "Movie" || type == "Episode" || type == "Video" || type == "MusicVideo"
    val episodeLabel get() = if (type == "Episode" && season != null && number != null) "S$season E$number" else null
}

@Serializable data class UserData(@SerialName("PlaybackPositionTicks") val position: Long = 0, @SerialName("Played") val played: Boolean = false)
@Serializable data class Chapter(@SerialName("StartPositionTicks") val start: Long = 0, @SerialName("Name") val name: String? = null)
@Serializable data class Source(
    @SerialName("Id") val id: String,
    @SerialName("Container") val container: String? = null,
    @SerialName("DefaultAudioStreamIndex") val audio: Int? = null,
    @SerialName("DefaultSubtitleStreamIndex") val subtitle: Int? = null,
    @SerialName("MediaStreams") val streams: List<MediaStream> = emptyList(),
)
@Serializable private data class Items(@SerialName("Items") val items: List<Item> = emptyList())
@Serializable private data class SignIn(@SerialName("Username") val name: String, @SerialName("Pw") val password: String)
@Serializable private data class User(@SerialName("Id") val id: String, @SerialName("Name") val name: String, @SerialName("Configuration") val config: UserConfiguration? = null)
@Serializable private data class SignedIn(@SerialName("AccessToken") val token: String, @SerialName("User") val user: User)
@Serializable private data class Sources(@SerialName("MediaSources") val sources: List<Source> = emptyList())
@Serializable private data class SourcesBody(@SerialName("UserId") val userId: String, @SerialName("MaxStreamingBitrate") val bitrate: Long = 400_000_000)
@Serializable private data class Report(
    @SerialName("ItemId") val item: String, @SerialName("MediaSourceId") val source: String,
    @SerialName("PositionTicks") val position: Long, @SerialName("IsPaused") val paused: Boolean,
    @SerialName("PlayMethod") val method: String = "DirectPlay", @SerialName("CanSeek") val canSeek: Boolean = true,
)

/** What the server said, in words. */
class ServerProblem(message: String) : IOException(message)

class Jellyfin(private val device: String, val server: HttpUrl, val session: Session?) {
    private fun esc(s: String) = s.replace("\"", "'").filter { it.code in 32..126 }

    val authorization get() = buildString {
        append("MediaBrowser Client=\"JellyReco Android\", Device=\"${esc(Build.MODEL)}\", DeviceId=\"$device\", Version=\"${BuildConfig.VERSION_NAME}\"")
        session?.let { append(", Token=\"${it.token}\"") }
    }

    fun url(path: String, vararg query: Pair<String, String?>): String = server.newBuilder().addPathSegments(path).apply {
        query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v) }
    }.build().toString()

    private suspend fun call(request: Request): String = withContext(Dispatchers.IO) {
        try {
            Http.newCall(request).execute().use { r ->
                if (r.code == 401) throw ServerProblem(if (session == null) "Wrong user name or password." else "Your sign-in isn't valid any more. Sign in again.")
                if (!r.isSuccessful) throw ServerProblem("The server answered with an error (${r.code}).")
                r.body.string()
            }
        } catch (e: ServerProblem) { throw e
        } catch (e: javax.net.ssl.SSLException) {
            throw ServerProblem("The server's certificate isn't trusted by this phone. If it's your own, install it in Android's settings first.")
        } catch (e: IOException) {
            throw ServerProblem("The server doesn't answer. Is the address right, and are you on your home network or VPN?")
        }
    }

    private fun builder(url: String) = Request.Builder().url(url).header("Authorization", authorization)
    private suspend inline fun <reified T> get(url: String): T = AppJson.decodeFromString(call(builder(url).build()))
    private suspend inline fun <reified B> post(url: String, body: B) =
        call(builder(url).post(AppJson.encodeToString(body).toRequestBody("application/json".toMediaType())).build())

    suspend fun signIn(name: String, password: String): Session {
        val r = AppJson.decodeFromString<SignedIn>(post(url("Users/AuthenticateByName"), SignIn(name, password)))
        return Session(server.toString().trimEnd('/'), r.token, r.user.id, r.user.name, r.user.config)
    }

    /** The account's language settings may have changed since signing in. */
    suspend fun configuration(): UserConfiguration? = get<User>(url("Users/Me")).config

    /** The phone forgets the sign-in either way, also when the server can't be told. */
    suspend fun signOut() {
        try { call(builder(url("Sessions/Logout")).post(ByteArray(0).toRequestBody()).build()) } catch (_: IOException) {}
    }

    suspend fun libraries(): List<Item> =
        get<Items>(url("UserViews", "userId" to session?.userId)).items.filter { it.collectionType !in setOf("music", "books", "livetv", "playlists") }

    suspend fun children(parent: Item): List<Item> = when (parent.type) {
        "Series" -> get<Items>(url("Shows/${parent.id}/Seasons", "userId" to session?.userId)).items
        "Season" -> get<Items>(url("Shows/${parent.seriesId ?: parent.id}/Episodes", "userId" to session?.userId, "seasonId" to parent.id)).items
        else -> get<Items>(url(
            "Items", "userId" to session?.userId, "parentId" to parent.id, "sortBy" to "IsFolder,SortName", "sortOrder" to "Ascending",
            "includeItemTypes" to when (parent.collectionType) { "movies" -> "Movie"; "tvshows" -> "Series"; else -> null },
            "recursive" to if (parent.collectionType in setOf("movies", "tvshows")) "true" else null,
        )).items
    }

    suspend fun search(text: String): List<Item> = get<Items>(url(
        "Items", "userId" to session?.userId, "searchTerm" to text, "recursive" to "true", "includeItemTypes" to "Movie,Series,Episode", "limit" to "60",
    )).items

    suspend fun item(id: String): Item = get(url("Items/$id", "userId" to session?.userId))

    /** The file and the tracks the server picks for this account. */
    suspend fun source(id: String): Source =
        AppJson.decodeFromString<Sources>(post(url("Items/$id/PlaybackInfo", "userId" to session?.userId), SourcesBody(session?.userId ?: ""))).sources.firstOrNull()
            ?: throw ServerProblem("The server has no file for this title.")

    fun fileUrl(item: String, source: Source) = url("Videos/$item/stream", "static" to "true", "mediaSourceId" to source.id)
    fun subtitleUrl(item: String, source: Source, s: MediaStream): String {
        val ext = when (s.codec?.lowercase()) { "ass", "ssa" -> "ass"; "vtt", "webvtt" -> "vtt"; else -> "srt" }
        return url("Videos/$item/${source.id}/Subtitles/${s.index}/0/Stream.$ext")
    }
    fun poster(i: Item, width: Int = 360): String? = i.images["Primary"]?.let { url("Items/${i.id}/Images/Primary", "maxWidth" to "$width", "tag" to it) }

    suspend fun report(what: String, item: String, source: String, seconds: Double, paused: Boolean) {
        // Playing goes on without the server knowing.
        try { post(url("Sessions/Playing$what"), Report(item, source, (seconds * 10_000_000).toLong(), paused)) } catch (_: IOException) {}
    }

    companion object {
        /** "192.168.1.5:8096" and "https://my.server/web/" are fine too. */
        fun addresses(typed: String): List<HttpUrl> {
            val s = typed.trim().removeSuffix("/index.html").trimEnd('/').removeSuffix("/web")
            if (s.isEmpty()) return emptyList()
            val all = if ("://" in s) listOf(s) else listOf("https://$s", "http://$s") + if (':' in s) emptyList() else listOf("http://$s:8096")
            return all.mapNotNull { it.toHttpUrlOrNull() }
        }
    }
}

/** Finds the server behind what was typed, then signs in. */
suspend fun signIn(device: String, typed: String, name: String, password: String): Session {
    var problem: Exception = ServerProblem("That's not a server address.")
    for (address in Jellyfin.addresses(typed)) {
        val there = withContext(Dispatchers.IO) {
            runCatching {
                Http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build().newCall(Request.Builder().url(address.newBuilder().addPathSegments("System/Info/Public").build()).build())
                    .execute().use { it.isSuccessful && "Id" in it.body.string() }
            }
        }
        if (there.getOrDefault(false)) return Jellyfin(device, address, null).signIn(name, password)
        problem = ServerProblem(
            if (there.exceptionOrNull() is javax.net.ssl.SSLException) "The server's certificate isn't trusted by this phone. If it's your own, install it in Android's settings first."
            else "No Jellyfin server answers at this address. Is it right, and are you on your home network or VPN?")
    }
    throw problem
}

/** The sign-in, encrypted with a key that never leaves the phone's secure hardware (Android Keystore). */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    val device: String = prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("device", it) } }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    fun load(): Session? = runCatching {
        val (iv, data) = (prefs.getString("session", null) ?: return null).split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        AppJson.decodeFromString<Session>(c.doFinal(data).decodeToString())
    }.getOrNull()

    fun save(session: Session?) {
        if (session == null) return prefs.edit { remove("session") }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.doFinal(AppJson.encodeToString(session).encodeToByteArray())
        prefs.edit { putString("session", Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)) }
    }

    private companion object { const val ALIAS = "jellyreco-session" }
}
