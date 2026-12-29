package com.jelly.jellyreco

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jelly.jellyreco.data.AccountStore
import com.jelly.jellyreco.data.AppSettings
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
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The signed-in account and everything pages share (the iPhone's AppModel). */
class AppModel(context: Context) {
    val store = AccountStore(context)
    val settings = AppSettings(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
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
            if (c === client && views != null) libraries = views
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

    fun switchTo(server: SavedServer, user: SavedUser) { store.change { it.copy(server = server.id, user = user.id) }; opened() }

    private fun opened() {
        account++
        refreshing?.cancel(); refreshing = null
        looking?.cancel()
        user = null; libraries = emptyList(); changed.clear()
        client = open(store.saved)
        signingIn = client == null
        version++
        if (client != null) scope.launch { refresh() }
    }

    fun signOut(tell: Boolean = true) {
        val old = client
        if (tell && old != null) scope.launch { old.logout() }
        store.change { s -> (if (s.server != null && s.user != null) s.withoutUser(s.server, s.user) else s).next() }
        opened()
    }

    /** Removing a saved account also signs it out on the server. */
    fun remove(server: SavedServer, user: SavedUser) {
        if (server.id == store.saved.server && user.id == store.saved.user) return signOut()
        logout(server, listOf(user)); store.change { it.withoutUser(server.id, user.id) }
    }
    fun remove(server: SavedServer) {
        val current = server.id == store.saved.server
        logout(server, server.users); store.change { it.withoutServer(server.id) }
        if (current) { store.change(Saved::next); opened() }
    }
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
        if (change(i, if (on) d.copy(played = true, position = 0, percent = null) else d.copy(played = false)) { it.setPlayed(i.id, on).copy(played = on) }) version++
    }
    suspend fun toggleFavourite(i: Item) {
        val on = !favourite(i)
        change(i, (data(i) ?: UserData()).copy(favourite = on)) { it.setFavourite(i.id, on).copy(favourite = on) }
    }

    /** A video was closed and the server knows where: what was shown before is out of date. */
    fun watched(items: Collection<String>) { items.forEach(changed::remove); version++ }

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
