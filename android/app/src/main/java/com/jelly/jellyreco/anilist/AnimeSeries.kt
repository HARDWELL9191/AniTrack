package com.jelly.jellyreco.anilist

import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Which AniList entries are seasons of one show, by the show's IMDb id (else TVDB, TMDB), from the open anime
 * list (Fribb/anime-lists). Checked online at most every 6 hours; the built-in copy is for offline.
 */
class AnimeSeries(text: String) {
    data class Entry(val series: String, val special: Boolean)
    private class Parsed(val map: Map<Int, Entry>, val names: Map<String, List<Int>>)

    var text = text; private set
    @Volatile private var data = parse(text)
    fun use(new: String) { val p = parse(new); text = new; data = p }
    fun entry(id: Int): Entry? = data.map[id]
    val size get() = data.map.size

    /** The AniList entries of a server title: a show's seasons in order (no specials), or the one movie. */
    fun ids(providers: Map<String, String>?, movie: Boolean): List<Int> {
        fun id(n: String) = providers?.entries?.firstOrNull { it.key.equals(n, true) }?.value?.trim().orEmpty()
        return (if (movie) listOf("M${id("imdb")}", "Mn${id("tmdb")}") else listOf(id("imdb"), "v${id("tvdb")}", "m${id("tmdb")}")).firstNotNullOfOrNull { data.names[it] }.orEmpty()
    }

    private var folder: File? = null; private var checked = 0L; private var tried = 0L; private val one = Mutex()

    /** `builtIn`: when the app's own copy was made, then the list. The one saved last counts if it's newer. */
    fun open(folder: File, builtIn: String) {
        val (at, own) = builtIn.split("\n", limit = 2)
        val saved = runCatching { File(folder, FILE).readText().split("\n", limit = 3) }.getOrNull()?.takeIf { it.size == 3 && it[2].length > 10_000 && (it[0].toLongOrNull() ?: 0) / 1000 > at.toDouble() }
        if (saved != null) { checked = saved[0].toLong(); etag = saved[1]; use(saved[2]) } else use(own.trim())
        this.folder = folder
    }
    private var etag = ""

    /** Checks the list online when it's due. True when it changed. */
    suspend fun refresh(): Boolean = one.withLock {
        val now = System.currentTimeMillis()
        if (folder == null || now - checked in 0 until 6 * 3_600_000L || now - tried < 600_000) return false
        tried = now
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url("https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json").apply { if (etag.isNotEmpty()) header("If-None-Match", etag) }.build()
                Http.newBuilder().callTimeout(90, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
                    if (r.code == 304) { checked = now; save(); return@use false }
                    val new = if (r.isSuccessful) build(r.body.string()) else null
                    if (new == null) return@use false
                    val changed = new != text
                    use(new); etag = r.header("ETag").orEmpty(); checked = now; save(); changed
                }
            } catch (_: IOException) { false }
        }
    }
    private fun save() { folder?.let { f -> val t = File(f, "$FILE.new"); t.writeText("$checked\n$etag\n$text"); t.renameTo(File(f, FILE)) } }

    companion object {
        private const val FILE = "anime_series.txt"
        /** Replaced by the built-in list when the app starts. */
        val shared = AnimeSeries("")

        private fun parse(text: String): Parsed {
            val map = HashMap<Int, Entry>(); val names = HashMap<String, List<Int>>(); val film = HashMap<String, MutableList<Int>>()
            for (part in text.split(';')) {
                val at = part.indexOf(':'); if (at <= 0) continue
                val ids = part.substring(at + 1).split(',').mapNotNull { it.toIntOrNull() }; val key = part.substring(0, at)
                if (key[0] == 'M') { key.drop(1).split('|').forEach { film.getOrPut("M$it") { ArrayList() } += ids }; continue }
                val keys = key.split('|')
                for (i in ids) map[Math.abs(i)] = Entry(keys[0], i < 0)
                val regular = ids.filter { it > 0 }
                if (regular.isNotEmpty()) for (n in keys) names.putIfAbsent(n, regular)
            }
            // An id shared by several films names none of them.
            for ((n, ids) in film) if (ids.size == 1) names[n] = ids
            return Parsed(map, names)
        }

        private fun JsonElement?.int() = (this as? JsonPrimitive)?.intOrNull
        /** The online list in the short form above; null when it isn't the list. */
        fun build(json: String): String? {
            val list = runCatching { AppJson.parseToJsonElement(json) as JsonArray }.getOrNull() ?: return null
            class Row(val id: Int, val imdb: String?, val tvdb: Int, val tmdb: Int, val special: Boolean, val a: Int, val b: Int, val c: Int)
            val rows = ArrayList<Row>(); val movies = StringBuilder(); val seen = HashSet<Int>(); val byTvdb = HashMap<Int, String>(); val byTmdb = HashMap<Int, String>()
            for (x in list) {
                val e = x as? JsonObject ?: continue
                val id = e["anilist_id"].int() ?: continue; if (id <= 0 || id in seen) continue
                val t = e["themoviedb_id"] as? JsonObject; val tvdb = maxOf(e["tvdb_id"].int() ?: 0, 0); val tmdb = maxOf(t?.get("tv").int() ?: 0, 0)
                val type = (e["type"] as? JsonPrimitive)?.contentOrNull
                val imdb = (e["imdb_id"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.firstOrNull { Regex("tt[0-9]+").matches(it) }
                if (type == "MOVIE") {
                    val films = (t?.get("movie") as? JsonArray).orEmpty().mapNotNull { it.int() }.filter { it > 0 }.map { "n$it" }
                    if (imdb != null || films.isNotEmpty()) { seen += id; movies.append(";M").append((listOfNotNull(imdb) + films).joinToString("|")).append(":$id") }
                    continue
                }
                if (tvdb <= 0 && tmdb <= 0) continue
                seen += id
                val from = if (tvdb > 0) "tvdb" else "tmdb"
                val season = (e["season"] as? JsonObject)?.get(from).int(); val offset = (e["episode_offset"] as? JsonObject)?.get(from).int()
                val series = type == "TV" || type == "ONA"
                rows += Row(id, imdb, tvdb, tmdb, season == 0, if (series) 0 else 1, season ?: 999, offset ?: 0)
                if (imdb != null && season != 0 && series) { if (tvdb > 0) byTvdb.putIfAbsent(tvdb, imdb); if (tmdb > 0) byTmdb.putIfAbsent(tmdb, imdb) }
            }
            if (rows.size < 5000) return null
            val shows = LinkedHashMap<String, MutableList<Row>>(); val names = HashMap<String, LinkedHashSet<String>>()
            for (r in rows) {
                val shared = byTvdb[r.tvdb] ?: byTmdb[r.tmdb]
                val key = (if (r.special) shared ?: r.imdb else r.imdb ?: shared) ?: if (r.tvdb > 0) "v${r.tvdb}" else "m${r.tmdb}"
                shows.getOrPut(key) { ArrayList() } += r
                if (!r.special) listOfNotNull("v${r.tvdb}".takeIf { r.tvdb > 0 }, "m${r.tmdb}".takeIf { r.tmdb > 0 }).filter { it != key }.forEach { names.getOrPut(key) { LinkedHashSet() } += it }
            }
            return shows.entries.joinToString(";") { (key, all) ->
                (listOf(key) + names[key].orEmpty()).joinToString("|") + ":" + all.sortedWith(compareBy({ it.a }, { it.b }, { it.c })).joinToString(",") { if (it.special) "-${it.id}" else "${it.id}" }
            } + movies
        }
    }
}
