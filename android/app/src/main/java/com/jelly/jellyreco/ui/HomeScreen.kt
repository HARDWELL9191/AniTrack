package com.jelly.jellyreco.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private class Home {
    var sections by mutableStateOf<List<String>>(emptyList())
    var resume by mutableStateOf<List<Item>>(emptyList())
    var nextUp by mutableStateOf<List<Item>>(emptyList())
    var onNow by mutableStateOf<List<Item>>(emptyList())
    var latest by mutableStateOf<List<Pair<Item, List<Item>>>>(emptyList())
    var problem by mutableStateOf<String?>(null)
    var loaded by mutableStateOf(false)

    suspend fun load(m: AppModel): Unit = coroutineScope {
        if (m.client == null) return@coroutineScope
        if (m.libraries.isEmpty()) m.refresh()
        val c = m.client ?: return@coroutineScope
        var wrong: String? = null
        // Continue Watching and Next Up load while the home settings are fetched. No answer: what's shown stays.
        suspend fun <T> or(old: T, get: suspend () -> T): T = try { get() } catch (e: ServerProblem) { wrong = wrong ?: e.message; old }
        val r = async { or(resume) { c.resume(12) } }
        val n = async { or(nextUp) { c.nextUp(null, 24, m.settings.nextUpRewatching, m.settings.nextUpMaxDays) } }
        val order = Rules.homeSections(c.homeSettings())
        val before = latest.associate { it.first.id to it.second }
        val shelves = if ("latestmedia" !in order) emptyList() else Rules.latestLibraries(m.libraries, m.user?.config?.latestItemsExcludes.orEmpty()).map { lib ->
            async { lib to try { c.latest(lib.id, 16) } catch (_: ServerProblem) { before[lib.id].orEmpty() } }
        }.awaitAll().filter { it.second.isNotEmpty() }
        val live = if ("livetv" in order && m.libraries.any { it.collectionType == "livetv" }) try { c.onNow() } catch (_: ServerProblem) { emptyList() } else emptyList()
        val a = r.await(); val b = n.await()
        if (c !== m.client) return@coroutineScope
        resume = a; nextUp = b; onNow = live; latest = shelves; sections = order; problem = wrong; loaded = true
    }
}

@Composable
fun HomeScreen() {
    val m = App.model
    val h = LocalEntry.current.keep("home") { Home() }
    LaunchedEffect(m.version) { h.load(m) }
    // Rows with nothing in them take no room at all.
    val shown = h.sections.withIndex().filter { (_, s) ->
        when (s) { "smalllibrarytiles", "librarybuttons" -> m.libraries.isNotEmpty(); "resume" -> h.resume.isNotEmpty(); "nextup" -> h.nextUp.isNotEmpty(); "livetv" -> h.onNow.isNotEmpty(); "latestmedia" -> h.latest.isNotEmpty(); else -> false }
    }
    Frame("Home", actions = { Accounts() }) { padding ->
        Refreshable({ h.load(m) }, padding.calculateTopPadding()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(26.dp)) {
                items(shown, key = { "${it.index}${it.value}" }) { (_, s) ->
                    when (s) {
                        "smalllibrarytiles", "librarybuttons" -> MyMedia(m.libraries)
                        "resume" -> Shelf("Continue Watching", h.resume, landscape = true, playOnTap = true)
                        "nextup" -> Shelf("Next Up", h.nextUp, landscape = true, playOnTap = true)
                        "livetv" -> Shelf("On Now", h.onNow, landscape = true, playOnTap = true)
                        "latestmedia" -> Column(verticalArrangement = Arrangement.spacedBy(26.dp)) {
                            h.latest.forEach { (lib, new) -> Shelf("Recently Added in ${lib.name}", new, seeAll = Page.Library(lib, LibrarySort.DateAdded)) }
                        }
                    }
                }
                if (!h.loaded) item { Loading() }
                else if (m.libraries.isEmpty()) item {
                    if (h.problem == null) Empty("Nothing here yet", R.drawable.ic_movie, if (m.admin) "Add a library in the server dashboard." else "Ask your server admin to add a library.")
                    else Empty("Couldn't load", R.drawable.ic_cloud_off, h.problem!!)
                }
            }
        }
    }
}

/** Your servers and users, to switch between; top right on Home. */
@Composable
private fun Accounts() {
    val m = App.model; val now = m.store.saved
    MenuButton({
        buildList {
            now.servers.filter { it.users.isNotEmpty() }.forEach { s ->
                add(MenuTitle(s.name))
                s.users.forEach { u -> add(MenuItem(u.name, checked = s.id == now.server && u.id == now.user) { m.switchTo(s, u) }) }
            }
            add(MenuLine); add(MenuItem("Add server or user", R.drawable.ic_add) { m.signingIn = true })
        }
    }, Modifier.size(44.dp)) { Face(now.currentUser?.let { u -> u.image?.let { m.client?.userImage(u.id, it) } }, 30.dp) }
}

@Composable
private fun MyMedia(libraries: List<Item>) {
    if (libraries.isEmpty()) return
    val nav = LocalNavigator.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("My Media")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(libraries, key = { it.id }) { lib -> LibraryTile(lib, Modifier.width(fit(220))) { nav.open(Page.Library(lib)) } }
        }
    }
}

@Composable
fun LibraryTile(lib: Item, modifier: Modifier, onClick: () -> Unit) = Box(modifier.height(100.dp).press(onClick = onClick).clip(RoundedCornerShape(18.dp))) {
    Picture(lib.images["Primary"]?.let { App.model.client?.image(lib.id, tag = it, width = 600) }, Modifier.fillMaxSize(), R.drawable.ic_collections)
    TileName(lib.name, Modifier.align(Alignment.BottomStart))
}

@Composable
fun TileName(text: String, modifier: Modifier) = Box(modifier.padding(8.dp)) {
    Box(Modifier.videoGlass().padding(horizontal = 10.dp, vertical = 6.dp)) { Txt(text, size = 15.sp, weight = 700, color = Color.White, lines = 1) }
}
