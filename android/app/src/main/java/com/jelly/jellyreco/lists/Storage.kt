package com.jelly.jellyreco.lists

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Your JellyReco data on the Jellyfin server, in your account's private storage, shared with the iPhone and PC apps:
 * mylist, notforme, seenelsewhere, tmdbkey, settings (the iPhone's; only the shared ones are touched) and
 * androidsettings (this app's own). Every save reads the record first and changes only its own keys. If it can't be
 * read, nothing is written. `client`: null once another account is in use, and then nothing is read or written any more.
 */
class Storage(private val client: () -> Jellyfin?, private val scope: CoroutineScope, private val problem: (Throwable) -> Unit) {
    var myList by mutableStateOf<List<Listed>>(emptyList()); private set
    var notForMe by mutableStateOf<List<Title>>(emptyList()); private set
    var seen by mutableStateOf<List<Title>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    private var baseList = emptyList<Listed>(); private var baseOut = emptyList<Title>(); private var baseSeen = emptyList<Title>()

    /** Settings to put into the iPhone's record, this app's own, and the TMDB key; asked for at the moment of saving. */
    var shared: () -> Map<String, JsonElement> = { emptyMap() }
    var own: () -> JsonObject = { JsonObject(emptyMap()) }
    var tmdbKey: () -> String = { "" }
    /** What the server has: the iPhone's settings, this app's own, the TMDB key. Null for what's changed here and unsaved. */
    var received: (phone: JsonObject?, own: JsonObject?, tmdbKey: String?) -> Unit = { _, _, _ -> }

    private val dirty = HashMap<String, Int>(); private val one = Mutex(); private var saving: Job? = null

    private fun obj(raw: String?) = raw?.let { runCatching { AppJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    private fun text(all: Map<String, JsonElement>, key: String) = (all[key] as? JsonPrimitive)?.contentOrNull
    private suspend fun read(c: Jellyfin): JsonObject {
        val raw = c.send("GET", c.url(PATH, "userId" to c.userId, "client" to CLIENT))
        return obj(raw) ?: throw ServerProblem("The server didn't send your lists.", 200)
    }
    private fun prefs(o: JsonObject): Map<String, JsonElement> = (o["CustomPrefs"] as? JsonObject).orEmpty()

    suspend fun load() {
        try {
            one.withLock {
                val c = client() ?: return; val all = prefs(read(c)); if (client() == null) return
                val list = Merge.array(text(all, "mylist")).mapNotNull(Listed::read); val out = Merge.array(text(all, "notforme")).mapNotNull(Title::read); val saw = Merge.array(text(all, "seenelsewhere")).mapNotNull(Title::read)
                // Changed here and not saved yet: goes on top of what the server has.
                myList = again(myList, baseList, list); notForMe = againTitles(notForMe, baseOut, out); seen = againTitles(seen, baseSeen, saw)
                baseList = list; baseOut = out; baseSeen = saw
                // Older iPhone builds kept For You picks in "wishlist": they belong on My List.
                val old = Merge.array(text(all, "wishlist")).mapNotNull(Title::read)
                if (old.isNotEmpty()) { myList = myList + old.filter { t -> myList.none { it.external?.id == t.id } }.map { Listed(name = it.title, external = it, addedAt = Listed.now()) }; mark("mylist"); mark("wishlist") }
                received(obj(text(all, "settings")).takeIf { "settings" !in dirty }, obj(text(all, "androidsettings")).takeIf { "settings" !in dirty }, text(all, "tmdbkey")?.trim().takeIf { "tmdbkey" !in dirty })
                loaded = true
            }
            if (dirty.isNotEmpty()) save()
        } catch (_: ServerProblem) { }   // what's shown stays; nothing is written before a first good read
    }

    private fun write(e: Listed): JsonElement = AppJson.encodeToJsonElement(Listed.serializer(), e.copy(external = e.external?.slim()))
    private fun write(t: Title): JsonElement = AppJson.encodeToJsonElement(Title.serializer(), t.slim())
    private fun mergeList(local: List<Listed>, base: List<Listed>, server: List<JsonElement>) = Merge.into(local, base, server, { it.id }, { Listed.read(it) }, { write(it) })
    private fun mergeTitles(local: List<Title>, base: List<Title>, server: List<JsonElement>) = Merge.into(local, base, server, { it.id }, { Title.read(it) }, { write(it) })
    private fun again(local: List<Listed>, base: List<Listed>, server: List<Listed>) = mergeList(local, base, server.map { write(it) }).mapNotNull(Listed::read)
    private fun againTitles(local: List<Title>, base: List<Title>, server: List<Title>) = mergeTitles(local, base, server.map { write(it) }).mapNotNull(Title::read)

    private fun mark(key: String) { dirty[key] = (dirty[key] ?: 0) + 1 }
    fun changed(key: String) { mark(key); save() }

    private fun save() {
        if (saving?.isActive == true || !loaded) return
        saving = scope.launch {
            delay(if (dirty.keys.all { it == "settings" }) 2_000 else 50)   // changes made together go in one save
            while (dirty.isNotEmpty()) try { one.withLock { put() } } catch (e: ServerProblem) { problem(e); return@launch }
        }
    }

    private suspend fun put() {
        val c = client() ?: return dirty.clear()
        val sent = HashMap(dirty); val fresh = read(c); if (client() == null) return dirty.clear()
        val all = prefs(fresh).toMutableMap()
        fun set(key: String, v: JsonElement) { all[key] = JsonPrimitive(v.toString()) }
        val list = myList; val out = notForMe; val saw = seen
        var newList: List<JsonElement>? = null; var newOut: List<JsonElement>? = null; var newSeen: List<JsonElement>? = null
        // The same limits as the iPhone and PC apps.
        if ("mylist" in sent) newList = mergeList(list, baseList, Merge.array(text(all, "mylist"))).take(1000).also { set("mylist", JsonArray(it)) }
        if ("wishlist" in sent) all["wishlist"] = JsonPrimitive("[]")
        if ("notforme" in sent) newOut = mergeTitles(out, baseOut, Merge.array(text(all, "notforme"))).take(1500).also { set("notforme", JsonArray(it)) }
        if ("seenelsewhere" in sent) newSeen = mergeTitles(saw, baseSeen, Merge.array(text(all, "seenelsewhere"))).take(1500).also { set("seenelsewhere", JsonArray(it)) }
        if ("tmdbkey" in sent) all["tmdbkey"] = JsonPrimitive(tmdbKey())
        if ("settings" in sent) {
            // The iPhone's record must read, or only this app's own is written.
            val phone = text(all, "settings"); val now = obj(phone)
            if (phone.isNullOrEmpty() || now != null) set("settings", JsonObject(now.orEmpty() + shared()))
            set("androidsettings", own())
        }
        val body = JsonObject(DEFAULTS + fresh.filterValues { it !is JsonNull } + mapOf("Client" to JsonPrimitive(CLIENT), "CustomPrefs" to JsonObject(all)))
        c.send("POST", c.url(PATH, "userId" to c.userId, "client" to CLIENT), body.toString())
        if (client() == null) return dirty.clear()
        for ((k, n) in sent) if (dirty[k] == n) dirty.remove(k)
        // What's saved shows here (other devices' additions too), with anything changed meanwhile on top.
        newList?.let { x -> val s = x.mapNotNull(Listed::read); baseList = s; myList = again(myList, list, s) }
        newOut?.let { x -> val s = x.mapNotNull(Title::read); baseOut = s; notForMe = againTitles(notForMe, out, s) }
        newSeen?.let { x -> val s = x.mapNotNull(Title::read); baseSeen = s; seen = againTitles(seen, saw, s) }
    }

    // My List, Not for me, Already seen

    fun onList(server: String) = myList.any { it.serverId == server }
    fun onList(t: Title) = myList.any { it.external?.id == t.id }
    fun hidden(): Set<String> = (myList.mapNotNull { it.external?.id } + notForMe.map { it.id } + seen.map { it.id }).toSet()

    fun toggle(server: String, name: String) { myList = if (onList(server)) myList.filter { it.serverId != server } else listOf(Listed(server, name, addedAt = Listed.now())) + myList; changed("mylist") }
    fun toggle(t: Title) {
        if (onList(t)) myList = myList.filter { it.external?.id != t.id }
        else {
            myList = listOf(Listed(name = t.title, external = t, addedAt = Listed.now())) + myList
            // Only lists that change are saved.
            if (notForMe.any { it.id == t.id }) { notForMe = notForMe.filter { it.id != t.id }; mark("notforme") }
            if (seen.any { it.id == t.id }) { seen = seen.filter { it.id != t.id }; mark("seenelsewhere") }
        }
        changed("mylist")
    }
    fun remove(e: Listed) { myList = myList.filter { it.id != e.id }; changed("mylist") }
    private fun offList(t: Title) { if (onList(t)) { myList = myList.filter { it.external?.id != t.id }; mark("mylist") } }
    fun markSeen(t: Title, on: Boolean = true) { seen = (if (on) listOf(t) else emptyList()) + seen.filter { it.id != t.id }; if (on) offList(t); changed("seenelsewhere") }
    fun markNotForMe(t: Title, on: Boolean = true) { notForMe = (if (on) listOf(t) else emptyList()) + notForMe.filter { it.id != t.id }; if (on) offList(t); changed("notforme") }
    fun clearNotForMe() { notForMe = emptyList(); changed("notforme") }

    private companion object {
        const val PATH = "DisplayPreferences/jellyreco-lists"; const val CLIENT = "jellyreco"
        val DEFAULTS = mapOf<String, JsonElement>(
            "Id" to JsonPrimitive("jellyreco-lists"), "SortBy" to JsonPrimitive("SortName"), "SortOrder" to JsonPrimitive("Ascending"), "ScrollDirection" to JsonPrimitive("Horizontal"), "ShowBackdrop" to JsonPrimitive(true),
            "ShowSidebar" to JsonPrimitive(false), "RememberIndexing" to JsonPrimitive(false), "RememberSorting" to JsonPrimitive(false), "PrimaryImageWidth" to JsonPrimitive(0), "PrimaryImageHeight" to JsonPrimitive(0),
        )
    }
}
