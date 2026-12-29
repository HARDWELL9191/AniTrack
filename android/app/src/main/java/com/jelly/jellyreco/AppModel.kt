package com.jelly.jellyreco

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jelly.jellyreco.anilist.AniListAccount
import com.jelly.jellyreco.anilist.AniListProblem
import com.jelly.jellyreco.anilist.AnimeSeries
import com.jelly.jellyreco.anilist.FinishedQuery
import com.jelly.jellyreco.data.AccountStore
import com.jelly.jellyreco.data.AppSettings
import com.jelly.jellyreco.data.DiskCache
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.Saved
import com.jelly.jellyreco.data.SavedServer
import com.jelly.jellyreco.data.SavedUser
import com.jelly.jellyreco.data.ServerInfo
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.data.SignedIn
import com.jelly.jellyreco.data.User
import com.jelly.jellyreco.data.UserData
import com.jelly.jellyreco.lists.Discovery
import com.jelly.jellyreco.lists.Listed
import com.jelly.jellyreco.lists.ServerLibrary
import com.jelly.jellyreco.lists.Storage
import com.jelly.jellyreco.lists.Title
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The signed-in account and everything pages share (the iPhone's AppModel). */
class AppModel(context: Context) {
    val app: Context = context.applicationContext
    val store = AccountStore(context)
    val settings = AppSettings(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
    val prefs = context.getSharedPreferences("state", Context.MODE_PRIVATE)!!
    val cache = DiskCache(File(context.cacheDir, "data"))
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var client by mutableStateOf(open(store.saved)); private set
    var user by mutableStateOf<User?>(null); private set
    var libraries by mutableStateOf<List<Item>>(emptyList()); private set
    /** The sign-in page is up, also over an open account ("Add server or user"). */
    var signingIn by mutableStateOf(client == null)
    /** Goes up with every change of account: its open pages belong to it, and close. */
    var account by mutableIntStateOf(0); private set
    /** Goes up when something was watched or changed: pages read again. */
    var version by mutableIntStateOf(0); private set
    var problem by mutableStateOf<String?>(null)
    private val changed = mutableStateMapOf<String, UserData>()

    /** The TMDB key: encrypted here, and in your account's storage on the server. */
    var tmdbKey by mutableStateOf(""); private set
    var storage by mutableStateOf<Storage?>(null); private set
    var library by mutableStateOf(ServerLibrary(this)); private set
    private var storageOwner: Any? = null
    val anilist = AniListAccount(this)
    val discovery = Discovery(this)

    init {
        settings.onChange = { storage?.changed("settings") }
        if (client != null) connect()
    }
    private fun secretKey() = "tmdb|${store.saved.server}|${store.saved.user}"

    /** The account's own lists, taste and AniList login. */
    private fun connect() {
        discovery.reset(); library.close(); library = ServerLibrary(this); tmdbKey = store.secret(secretKey()).orEmpty()
        val mine = Any(); storageOwner = mine
        storage = if (client == null) null else Storage({ client.takeIf { storageOwner === mine } }, scope, ::report).also { s ->
            s.shared = settings::shared; s.own = settings::export; s.tmdbKey = { tmdbKey }
            s.received = { phone, own, key ->
                if (phone != null || own != null) settings.import(own, phone)
                if (own == null) s.changed("settings")   // this app's first time on this account
                // The phone's key and the server's keep each other filled in.
                if (key != null && tmdbKey.isEmpty() && key.isNotEmpty()) { saveKey(key); discovery.keyChanged() } else if (key != null && tmdbKey.isNotEmpty() && key != tmdbKey) s.changed("tmdbkey")
            }
        }
        anilist.sync()
    }
    private fun saveKey(key: String) { tmdbKey = key; store.secret(secretKey(), key.ifEmpty { null }) }
    fun changeTmdbKey(key: String) { saveKey(key.trim()); storage?.changed("tmdbkey"); discovery.keyChanged() }

    /** Does what's on the server say something about you? Unless you chose: only for its administrator. */
    val learnFromLibrary get() = when (settings.learnFromLibrary) { "yes" -> true; "no" -> false; else -> admin }

    val admin get() = user?.policy?.admin ?: store.saved.currentUser?.admin ?: false

    private fun open(s: Saved): Jellyfin? {
        val server = s.currentServer ?: return null; val user = s.currentUser ?: return null
        return Jellyfin(store.device, server.urls.first().toHttpUrlOrNull() ?: return null, user.token, user.id)
    }

    fun report(e: Throwable) { if (e !is CancellationException) problem = e.message ?: "Something went wrong." }

    // Accounts

    private var refreshing: Job? = null

    /** Reads the account and its libraries again. One at a time: a second caller waits for the first. */
    suspend fun refresh() {
        val job = refreshing?.takeIf { it.isActive } ?: scope.launch { read(false) }.also { refreshing = it }
        job.join()
    }

    private suspend fun read(moved: Boolean) {
        val c = client ?: return
        try {
            val me = c.me()
            if (c !== client) return
            user = me
            store.saved.server?.let { id -> store.change { s -> s.updated(id, me.id) { it.copy(name = me.name, image = me.image, admin = me.policy?.admin ?: false) } } }
            val views = try { c.libraries() } catch (_: ServerProblem) { null }
            if (c !== client) return
            if (views != null) libraries = views
            storage?.load()
            if (c !== client) return
            library.let { l -> scope.launch { l.ready() } }
            me.config?.autoPlayNext?.let(settings::fromAccount)
            moveAnimeLists()
        } catch (e: ServerProblem) {
            if (c !== client) return
            if (e.code == 401) { problem = e.message; signOut(tell = false) }
            // No answer: the server's other addresses (home, outside), once.
            else if (!moved && e.noAnswer && move(c)) read(true)
        }
    }

    private suspend fun move(from: Jellyfin): Boolean {
        val server = store.saved.currentServer ?: return false
        for (address in server.urls.drop(1)) {
            val there = Jellyfin(store.device, address.toHttpUrlOrNull() ?: continue, from.token, from.userId)
            val ok = try { there.info(); true } catch (_: ServerProblem) { false }
            // Another account meanwhile: never put this one's session back.
            if (client !== from) return false
            if (ok) { store.change { it.withUrls(server.id, listOf(address) + (server.urls - address)) }; client = there; return true }
        }
        return false
    }

    fun setAddresses(server: SavedServer, urls: List<String>) {
        store.change { it.withUrls(server.id, urls) }
        if (server.id != store.saved.server) return
        val new = open(store.saved) ?: return
        if (new.server == client?.server) return
        refreshing?.cancel(); client = new
        scope.launch { refresh() }
    }

    fun signedIn(at: Jellyfin, info: ServerInfo, result: SignedIn) {
        val u = result.user; val token = result.token
        if (u == null || token == null) { problem = "The server didn't return a session."; return }
        val id = info.id ?: "${at.server}"
        store.change {
            it.withServer(id, info.name ?: at.server.host, "${at.server}".trimEnd('/'), info.version).signedIn(id, SavedUser(u.id, u.name, token, u.image, u.policy?.admin ?: false))
        }
        opened(); user = u
    }

    // The account's own settings on the server

    /** Changed here, not back from the server yet: the switches show these. */
    val pending = mutableStateMapOf<String, JsonElement>()
    private val queued = LinkedHashMap<String, JsonElement>(); private var saving: Job? = null; private var savingHome: Job? = null
    /** Jellyfin saves them all together: one save after the other, so none undoes another. */
    fun saveAccount(key: String, value: JsonElement) {
        pending[key] = value; queued[key] = value; if (saving?.isActive == true) return
        val c = client; val mine = account
        saving = scope.launch {
            do {
                while (queued.isNotEmpty()) { val now = queued.toMap(); queued.clear(); try { c?.changeConfiguration(now) } catch (e: ServerProblem) { if (mine == account) report(e) }; if (mine != account) return@launch }
                refresh(); if (mine != account) return@launch
            } while (queued.isNotEmpty())
            pending.clear()
        }
    }
    fun saveHome(changes: Map<String, String>) { val before = savingHome; val c = client; val mine = account; savingHome = scope.launch { before?.join(); try { c?.saveHomeSettings(changes) } catch (e: ServerProblem) { if (mine == account) report(e) } } }
    /** Home reads again. */
    fun changedHome() { version++ }
    /** Something on the server is different now: every page reads again. */
    fun changedContent() { version++; library.changed() }

    /** The iPhone's "Lock with Face ID": fingerprint, face or the phone's own code. */
    /** The app is locked until you show it's you. */
    var locked by mutableStateOf(settings.requireUnlock)
    /** Called when the whole app went to the background; not while a video is open, that may go on playing. */
    fun leftApp(playing: Boolean) { if (settings.requireUnlock && client != null && !playing) locked = true }

    fun switchTo(server: SavedServer, user: SavedUser) { store.change { it.copy(server = server.id, user = user.id) }; opened() }

    private fun opened() {
        account++
        refreshing?.cancel(); refreshing = null
        looking?.cancel()
        // What was still waiting goes to the account it was meant for.
        if (queued.isNotEmpty()) { val rest = queued.toMap(); val old = client; val running = saving; scope.launch { running?.join(); try { old?.changeConfiguration(rest) } catch (_: ServerProblem) {} } }
        queued.clear(); pending.clear(); saving = null
        user = null; libraries = emptyList(); changed.clear()
        client = open(store.saved)
        settings.dismissedPicks = emptyList(); moving?.cancel(); seenMoving?.cancel(); watchedCounts.clear(); connect()
        signingIn = client == null
        version++
        if (client != null) scope.launch { refresh() }
    }

    fun signOut(tell: Boolean = true) {
        val old = client
        if (tell && old != null) scope.launch { old.logout() }
        if (tell) forget(store.saved.server, store.saved.user)   // its AniList login too; not when only the sign-in expired
        scope.launch { cache.clear("reco-") }
        store.change { s -> (if (s.server != null && s.user != null) s.withoutUser(s.server, s.user) else s).next() }
        opened()
    }

    /** Removing a saved account also signs it out on the server. */
    fun remove(server: SavedServer, user: SavedUser) {
        if (server.id == store.saved.server && user.id == store.saved.user) return signOut()
        logout(server, listOf(user)); forget(server.id, user.id); store.change { it.withoutUser(server.id, user.id) }
    }
    fun remove(server: SavedServer) {
        val current = server.id == store.saved.server
        logout(server, server.users); server.users.forEach { forget(server.id, it.id) }; store.change { it.withoutServer(server.id) }
        if (current) { store.change(Saved::next); opened() }
    }
    private fun forget(server: String?, user: String?) { store.secret("anilist-token|$server|$user", null); store.secret("tmdb|$server|$user", null) }
    private fun logout(server: SavedServer, users: List<SavedUser>) {
        val url = server.urls.first().toHttpUrlOrNull() ?: return
        scope.launch { users.forEach { Jellyfin(store.device, url, it.token, it.id).logout() } }
    }

    // Watched and favourites

    fun data(i: Item): UserData? = changed[i.id] ?: i.userData
    fun played(i: Item) = data(i)?.played ?: false
    fun favourite(i: Item) = data(i)?.favourite ?: false

    /** Shown at once; back to what it was if the server says no. */
    private suspend fun change(i: Item, now: UserData, save: suspend (Jellyfin) -> UserData): Boolean {
        val c = client ?: return false
        val before = changed[i.id]
        changed[i.id] = now
        return try { val saved = save(c); if (c === client) changed[i.id] = saved; c === client
        } catch (e: ServerProblem) {
            if (c === client) { if (before == null) changed.remove(i.id) else changed[i.id] = before; report(e) }
            false
        }
    }
    suspend fun togglePlayed(i: Item) {
        val on = !played(i); val d = data(i) ?: UserData()
        if (change(i, if (on) d.copy(played = true, position = 0, percent = null) else d.copy(played = false)) { it.setPlayed(i.id, on).copy(played = on) }) {
            version++; library.changed()
            // A finished movie or show leaves My List; one episode of it doesn't take it off.
            if (on && i.type in setOf("Movie", "Series", "Video") && onList(i)) toggleList(i)
            if (on) scope.launch { finishedSomething(listOf(i.id)) }
        }
    }
    suspend fun toggleFavourite(i: Item) {
        val on = !favourite(i)
        if (change(i, (data(i) ?: UserData()).copy(favourite = on)) { it.setFavourite(i.id, on).copy(favourite = on) }) library.changed()
    }

    /** A video was closed and the server knows where: what was shown before is out of date. */
    fun watched(items: Collection<String>) { items.forEach(changed::remove); version++; library.changed(items.toList()); scope.launch { finishedSomething(items) } }

    /** Jellyfin's own thumbs-down. */
    fun notForMe(i: Item) = i.id in settings.dismissedPicks || data(i)?.likes == false

    // My List, Watched and Not for me. Anime is on AniList: My List is your Planning list there.

    private fun listId(i: Item) = if (i.type == "Episode" || i.type == "Season") i.seriesId ?: i.id else i.id
    fun onList(i: Item) = storage?.onList(listId(i)) ?: false
    fun onList(t: Title) = if (t.isAniList) anilist.planned(t.sourceId) else storage?.onList(t) ?: false
    fun toggleList(i: Item) { storage?.toggle(listId(i), if (listId(i) == i.id) i.name else i.seriesName ?: i.name); library.changed() }
    suspend fun toggleList(t: Title) {
        if (!t.isAniList) storage?.toggle(t) else if (anilist.planned(t.sourceId)) anilist.remove(t.sourceId) else anilist.media(t.sourceId)?.let { anilist.plan(it) }
    }
    suspend fun removeFromList(e: Listed) { if (e.external?.isAniList == true) anilist.remove(e.external.sourceId) else { storage?.remove(e); library.changed() } }
    suspend fun markSeen(t: Title) {
        if (t.isAniList) { anilist.media(t.sourceId)?.let { anilist.complete(it) }; return }
        // An anime from the movie or show picks: Completed on AniList, as every other anime.
        val here = storage
        if (t.isAnime && anilist.signedIn) (try { anilist.find(t, true) } catch (_: AniListProblem) { null })?.let { if (anilist.complete(it) && here?.onList(t) == true) here.toggle(t); return }
        here?.markSeen(t)
    }
    suspend fun markNotForMe(t: Title, on: Boolean = true) {
        if (!t.isAniList) storage?.markNotForMe(t, on) else if (!on) anilist.undoNotForMe(t.sourceId) else anilist.media(t.sourceId)?.let(anilist::turnDown)
    }

    // Finished on the server: Completed on AniList

    private var finding = false
    private val watchedCounts = HashMap<String, Triple<String, Int, Boolean>>()

    /** Your AniList list was read. */
    fun animeListRead() { moveAnimeLists(); scope.launch { findFinished() } }

    /** Regular episodes watched, and whether that's all of them. A file with two episodes counts as two. */
    private suspend fun seen(c: Jellyfin, series: String): Pair<Int, Boolean> = coroutineScope {
        val seasons = async { c.seasons(series) }; val all = c.episodes(series); val specials = seasons.await().filter { it.isSpecialsSeason }.mapTo(HashSet()) { it.id }
        val regular = all.filter { !it.isSpecialEpisode && it.seasonId !in specials && it.location != "Virtual" }; val seen = regular.filter { it.played }
        seen.sumOf { maxOf(1, (it.numberEnd ?: it.number ?: 0) - (it.number ?: 0) + 1) } to (regular.isNotEmpty() && seen.size == regular.size)
    }

    /** Was that the end of an anime show, or an anime movie? */
    private suspend fun finishedSomething(items: Collection<String>) {
        val c = client ?: return; if (!anilist.signedIn || !settings.anilistMarkFinished) return
        val done = HashSet<String>()
        for (id in items) try {
            var i = c.item(id); if (!i.played && i.type != "Series") continue
            if (i.type == "Episode" || i.type == "Season") i = c.item(i.seriesId?.takeIf(done::add) ?: continue)
            if (i.type != "Series" && i.type != "Movie") continue
            val movie = i.type == "Movie"; val ids = AnimeSeries.shared.ids(i.ids, movie); if (ids.isEmpty()) continue
            val (count, all) = if (movie) 1 to true else seen(c, i.id); if (!all) continue
            if (!anilist.loadedOnce) anilist.reload()
            val f = anilist.checkFinished(listOf(FinishedQuery(i.id, ids, movie, count))).firstOrNull()
            if (c !== client) return
            if (f != null) anilist.markFinished(f)
        } catch (e: java.io.IOException) { if (c === client) problem = "Couldn't update your AniList: ${e.message}" }   // found again when your list is read next
    }

    /** Everything finished on the server that AniList doesn't have as Completed, or without a score. */
    private suspend fun findFinished() {
        val c = client ?: return; if (finding || !anilist.signedIn) return
        finding = true
        try {
            library.ready(); val all = ArrayList<FinishedQuery>()
            for (i in library.items.toList()) {
                val movie = i.type == "Movie"; val d = data(i); val total = i.allCount ?: 0; val open = d?.unplayed ?: total
                if (if (movie) d?.played != true else total == 0 || open >= total) continue
                val ids = AnimeSeries.shared.ids(i.ids, movie); if (ids.isEmpty() || ids.all { x -> anilist.entry(x)?.let { it.status == "COMPLETED" && it.points > 0 } == true }) continue
                if (movie) { all += FinishedQuery(i.id, ids, true, 1); continue }
                val at = "$total/$open"; val n = watchedCounts[i.id]?.takeIf { it.first == at } ?: seen(c, i.id).let { Triple(at, it.first, it.second) }.also { if (c !== client) return; watchedCounts[i.id] = it }
                if (n.third) all += FinishedQuery(i.id, ids, false, n.second)
            }
            val found = anilist.checkFinished(all); if (c === client) anilist.found(found)
        } catch (_: java.io.IOException) {} finally { finding = false }   // tried again with the next refresh
    }

    // Anime saved on the server from before it moved to AniList: put there once, then taken off the server's list

    private var moving: Job? = null; private var seenMoving: Job? = null

    private fun moveAnimeLists() {
        val s = storage ?: return; val viewer = anilist.viewer?.id ?: return; if (!s.loaded || !anilist.signedIn || !anilist.loadedOnce) return
        val who = "${store.saved.server}|${client?.userId}|$viewer"
        fun here() = storage === s && anilist.viewer?.id == viewer
        val doneKey = "anilist-moved-lists|$who"
        if (moving?.isActive != true && !prefs.getBoolean(doneKey, false)) moving = scope.launch {
            var all = true
            for (t in s.myList.mapNotNull { it.external }.filter { it.isAnime && !it.isAniList }) {
                if (!here()) return@launch
                try { anilist.find(t)?.let { x -> if (anilist.entry(x.id) != null || anilist.plan(x)) { if (here() && s.onList(t)) s.toggle(t) } else all = false; delay(AniListAccount.SPACING) } } catch (_: AniListProblem) { all = false }
            }
            for (t in s.notForMe.filter { it.isAnime && !it.isAniList }) {
                if (!here()) return@launch
                try { anilist.find(t)?.let { x -> if (anilist.entry(x.id) == null) anilist.turnDown(x); s.markNotForMe(t, false) }; delay(700) } catch (_: AniListProblem) { all = false }
            }
            if (all && here()) prefs.edit().putBoolean(doneKey, true).apply()
        }
        if (seenMoving?.isActive != true) seenMoving = scope.launch {
            val key = "anilist-unknown-seen|$who"; val unknown = prefs.getStringSet(key, null).orEmpty().toMutableSet()
            for (t in s.seen.filter { it.isAnime && !it.isAniList && it.id !in unknown }) {
                if (!here()) return@launch
                try {
                    val x = anilist.find(t, true)
                    if (x == null) { unknown += t.id; prefs.edit().putStringSet(key, unknown.toSet()).apply() }
                    // One you're watching, paused or dropped there keeps its place.
                    else if (anilist.entry(x.id)?.let { it.status != "PLANNING" } == true || anilist.complete(x, false)) { if (here()) s.markSeen(t, false) }
                } catch (_: AniListProblem) {}   // next time
                delay(AniListAccount.SPACING)
            }
        }
    }

    // Playing

    private var looking: Job? = null

    /** One at a time: a second tap while the episode is still being looked up replaces the first. */
    fun play(context: Context, item: Item, from: Double? = null, audio: Int? = null, subtitle: Int? = null, source: String? = null) {
        looking?.cancel()
        looking = scope.launch {
            val c = client ?: return@launch
            val target = try {
                when {
                    item.type == "Series" || item.type == "Season" -> episodeToPlay(c, item) ?: return@launch run { problem = "Nothing to play here yet." }
                    item.isFolder && item.type != "BoxSet" ->
                        c.items(Query(parent = item.id, videos = true, limit = 1)).items.firstOrNull() ?: return@launch run { problem = "There's no video in this folder." }
                    else -> item
                }
            } catch (e: ServerProblem) { report(e); return@launch }
            context.startActivity(PlayerActivity.item(context, target.id, from, audio, subtitle, source).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** What plays after an episode. */
    suspend fun episodesAfter(c: Jellyfin, e: Item): List<Item> {
        val series = e.seriesId ?: return emptyList(); suspend fun list(from: String?) = try { c.episodes(series, from = from, limit = if (from != null) 80 else null) } catch (_: ServerProblem) { emptyList() }
        val all = list(e.id).takeIf { it.firstOrNull()?.id == e.id } ?: list(null); val at = all.indexOfFirst { it.id == e.id }
        return if (at < 0) emptyList() else all.drop(at + 1).filter { it.location != "Virtual" }.take(50)
    }

    /** Where Play starts a show: where you were, else season 1. */
    suspend fun seriesStart(series: String): Item? = coroutineScope {
        val c = client ?: return@coroutineScope null
        suspend fun <T> or(empty: T, get: suspend () -> T) = try { get() } catch (_: ServerProblem) { empty }
        val up = async { or(null) { c.nextUp(series, 1, true).firstOrNull() } }
        val all = async { or(emptyList()) { c.episodes(series) } }
        // Episodes in the Specials season are specials, also those without a number of their own ("NCOP").
        val specials = async { or(emptyList()) { c.seasons(series) }.filter { it.isSpecialsSeason }.map { it.id }.toSet() }.await()
        Rules.startEpisode(all.await().filter { it.location != "Virtual" }, up.await(), ::played) { it.isSpecialEpisode || it.seasonId in specials }
    }

    private suspend fun episodeToPlay(c: Jellyfin, i: Item): Item? {
        val series = if (i.type == "Series") i.id else i.seriesId ?: i.parentId ?: i.id
        if (i.type == "Series") seriesStart(series)?.let { return it }
        val eps = c.episodes(series, i.id.takeIf { i.type == "Season" })
        val main = eps.filterNot { it.isSpecialEpisode }
        return Rules.rewatching(eps) ?: main.firstOrNull { !it.played } ?: eps.firstOrNull { !it.played } ?: main.firstOrNull() ?: eps.firstOrNull()
    }
}
