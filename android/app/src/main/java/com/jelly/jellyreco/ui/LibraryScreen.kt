package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Available
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.text.Collator
import java.util.Locale

enum class LibrarySort(val label: String, val fields: List<String>) {
    Name("Name", listOf("SortName")), DateAdded("Date added", listOf("DateCreated", "SortName")), Premiere("Release date", listOf("PremiereDate", "ProductionYear", "SortName")),
    Rating("Community rating", listOf("CommunityRating", "SortName")), Critic("Critic rating", listOf("CriticRating", "SortName")), Runtime("Runtime", listOf("Runtime", "SortName")),
    Played("Date played", listOf("DatePlayed", "SortName")), Count("Play count", listOf("PlayCount", "SortName")), Random("Random", listOf("Random"));
    val down get() = this != Name
}

data class LibraryFilters(
    val watched: String = "All", val favourites: Boolean = false, val genres: Set<String> = emptySet(), val years: Set<Int> = emptySet(), val ratings: Set<String> = emptySet(), val tags: Set<String> = emptySet(),
) { val active get() = this != LibraryFilters() }

@Composable
fun gridPadding(p: PaddingValues, right: Dp = 0.dp): PaddingValues {
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    return PaddingValues(p.calculateLeftPadding(dir) + 16.dp, p.calculateTopPadding(), p.calculateRightPadding(dir) + 16.dp + right, p.calculateBottomPadding())
}

/** The Library tab: your libraries, then your own lists. */
@Composable
fun LibrariesScreen() {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current
    Frame("Library") { padding ->
        Refreshable({ m.refresh() }, padding.calculateTopPadding()) {
            LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = gridPadding(padding), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(m.libraries, key = { it.id }) { LibraryTile(it, Modifier.fillMaxWidth()) { nav.open(Page.Library(it)) } }
                item { SymbolTile("Anime lists", R.drawable.ic_edit_list, p.accent) { nav.open(Page.AnimeLists) } }
                item { SymbolTile("Movie list", R.drawable.ic_movies, p.accent) { nav.open(Page.TitleList(true)) } }
                item { SymbolTile("TV Show list", R.drawable.ic_show, p.accent) { nav.open(Page.TitleList(false)) } }
                item { SymbolTile("Not for me", R.drawable.ic_thumb_down, Color.Gray) { nav.open(Page.NotForMe) } }
                item { SymbolTile("Favourites", R.drawable.ic_heart_fill, p.pink) { nav.open(Page.Favourites) } }
                item { SymbolTile("Collections", R.drawable.ic_collections, Color(0xFFAF52DE)) { nav.open(Page.Collections) } }
            }
        }
    }
}

@Composable
private fun SymbolTile(title: String, icon: Int, tint: Color, onClick: () -> Unit) = Box(
    Modifier.fillMaxWidth().height(100.dp).press(onClick = onClick).background(Brush.linearGradient(listOf(tint.copy(alpha = 0.55f), tint.copy(alpha = 0.2f))), RoundedCornerShape(18.dp)),
) { Icon(icon, Modifier.align(Alignment.Center), 40.dp, Color.White.copy(alpha = 0.9f)); TileName(title, Modifier.align(Alignment.BottomStart)) }

// One library

private class LibraryState(val library: Item, sort: LibrarySort) {
    var sort by mutableStateOf(sort)
    var down by mutableStateOf(sort.down)
    var filters by mutableStateOf(LibraryFilters())
    var available by mutableStateOf(Available())
    var items by mutableStateOf<List<Item>>(emptyList())
    var total = 0
    var loading by mutableStateOf(false)
    var answered by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var loadedFor: Any? = null
    var jump: Job? = null
    private var turn = 0

    val types = when (library.collectionType) {
        "movies" -> listOf("Movie"); "tvshows" -> listOf("Series"); "boxsets" -> listOf("BoxSet"); "musicvideos" -> listOf("MusicVideo")
        "homevideos" -> listOf("Video", "Photo"); "music" -> listOf("MusicAlbum"); else -> listOf("Movie", "Series", "Video", "BoxSet")
    }

    fun query(start: Int) = Query(
        parent = library.id, types = types, sort = sort.fields, descending = down, start = start, limit = 100,
        filters = listOfNotNull(when (filters.watched) { "Unwatched" -> "IsUnplayed"; "Watched" -> "IsPlayed"; "In progress" -> "IsResumable"; else -> null }, "IsFavorite".takeIf { filters.favourites }),
        genres = filters.genres, years = filters.years, ratings = filters.ratings, tags = filters.tags,
    )

    suspend fun reload(m: AppModel) {
        val c = m.client ?: return
        val mine = ++turn; loading = true
        try { val page = c.items(query(0)); if (mine == turn) { items = page.items; total = page.total; answered = true; failed = false }
        } catch (e: ServerProblem) { if (mine == turn) failed = true; m.report(e)
        } finally { if (mine == turn) loading = false }
    }

    /** The next hundred. False: nothing more came. */
    private suspend fun next(m: AppModel): Boolean {
        val c = m.client ?: return false; val mine = turn
        val page = try { c.items(query(items.size)) } catch (_: ServerProblem) { return false }
        if (mine != turn) return false
        val known = items.mapTo(HashSet()) { it.id }; val new = page.items.filter { it.id !in known }
        items = items + new
        return new.isNotEmpty()
    }

    suspend fun more(m: AppModel) { if (loading || items.size >= total) return; val mine = turn; loading = true; try { next(m) } finally { if (mine == turn) loading = false } }

    /** Where a letter starts: the server counts the titles before it, so it works in libraries of any size. */
    suspend fun find(m: AppModel, letter: Char): Int? {
        val c = m.client ?: return null
        suspend fun before(s: String) = try { c.items(query(0).copy(limit = 1, before = s)).total } catch (_: ServerProblem) { 0 }
        val at = when { letter != '#' && !down -> before("$letter"); letter != '#' -> maxOf(0, total - before(if (letter == 'Z') "{" else "${letter + 1}")); down -> maxOf(0, total - before("A")); else -> 0 }
        while (items.size <= at && items.size < total) if (!next(m)) break
        return if (items.isEmpty()) null else minOf(at, items.lastIndex)
    }
}

@Composable
fun LibraryScreen(library: Item, sort: LibrarySort) {
    val m = App.model; val set = m.settings; val nav = LocalNavigator.current; val context = LocalContext.current; val scope = rememberCoroutineScope()
    val s = LocalEntry.current.keep("library") { LibraryState(library, sort) }
    val key = Triple(s.sort, s.down, s.filters)
    var filtering by rememberState(false)
    LaunchedEffect(key) { if (s.loadedFor != key) { s.loadedFor = key; s.reload(m) } }
    LaunchedEffect(Unit) { if (s.available == Available()) try { m.client?.available(library.id, s.types)?.let { s.available = it } } catch (_: ServerProblem) {} }
    val grid = rememberLazyGridState()
    val letters = set.showLetterPicker && s.sort == LibrarySort.Name && s.items.isNotEmpty()
    val list = set.layout(library.id) == "list"
    Box(Modifier.fillMaxSize()) {
        Frame(library.name, actions = {
            if (set.showRandomButton) RoundButton(R.drawable.ic_casino, "Random") { scope.launch { try { m.client?.items(s.query(0).copy(sort = listOf("Random"), limit = 1))?.items?.firstOrNull()?.let { m.play(context, it) } } catch (e: ServerProblem) { m.report(e) } } }
            RoundButton(R.drawable.ic_filter, "Filters", if (s.filters.active) LocalPalette.current.accent else LocalPalette.current.text) { filtering = true }
            MenuButton({
                listOf(MenuTitle("Sort by")) + LibrarySort.entries.map { MenuItem(it.label, checked = s.sort == it) { s.sort = it; s.down = it.down } } + listOf(
                    MenuTitle("Order"), MenuItem("Ascending", R.drawable.ic_arrow_upward, checked = !s.down) { s.down = false }, MenuItem("Descending", R.drawable.ic_arrow_downward, checked = s.down) { s.down = true },
                    MenuTitle("Layout"), MenuItem("Grid", R.drawable.ic_grid_view, checked = !list) { set.setLayout("grid", library.id) }, MenuItem("List", R.drawable.ic_view_list, checked = list) { set.setLayout("list", library.id) },
                    MenuTitle("Posters"), MenuItem("Portrait", checked = set.libraryPosterStyle == "portrait") { set.libraryPosterStyle = "portrait" }, MenuItem("Landscape", checked = set.libraryPosterStyle == "landscape") { set.libraryPosterStyle = "landscape" },
                )
            }, Modifier.size(44.dp).semantics { contentDescription = "Sort and layout" }) { Icon(R.drawable.ic_sort, size = 24.dp, color = LocalPalette.current.accent) }
        }) { padding ->
            Refreshable({ s.reload(m) }, padding.calculateTopPadding()) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val wide = set.libraryPosterStyle == "landscape"
                    // Wider than a phone: covers stay about as large and there are more of them.
                    val columns = if (list) 1 else set.gridColumns.coerceIn(2, 6).let { if (wide) maxOf(1, it - 1) else it }.let { if (maxWidth >= 600.dp) (it * maxWidth.value / 440).toInt() else it }
                    val around = gridPadding(padding, if (letters) 14.dp else 0.dp)
                    val width = (maxWidth - 32.dp - (if (letters) 14.dp else 0.dp) - 12.dp * (columns - 1)) / columns
                    LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), grid, around, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(if (list) 10.dp else 18.dp)) {
                        itemsIndexed(s.items, key = { _, i -> i.id }) { n, i ->
                            if (n >= s.items.size - 20) LaunchedEffect(s.items.size) { s.more(m) }
                            if (list) ItemRow(i) else if (wide) LandscapeCard(i, width) { nav.open(Page.Details(i)) } else PosterCard(i, width)
                        }
                        if (s.items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            if (s.failed && !s.loading) Empty("Couldn't load this library", R.drawable.ic_cloud_off, "Pull down to try again.")
                            else if (s.loading || !s.answered) Loading()
                            else Empty(if (s.filters.active) "No matches" else "Empty library", R.drawable.ic_collections, if (s.filters.active) "Try removing some filters." else "")
                        }
                    }
                }
            }
        }
        val room = safe()
        if (letters) Letters(Modifier.align(Alignment.CenterEnd).padding(top = room.calculateTopPadding() + BAR + 12.dp, bottom = room.calculateBottomPadding() + 96.dp, end = 2.dp)) { l ->
            s.jump?.cancel(); s.jump = scope.launch { s.find(m, l)?.let { grid.animateScrollToItem(it) } }
        }
        Filters(filtering, s) { filtering = false }
    }
}

/** The A-Z strip on the right: drag or tap; a tick and a big letter show where you are. */
@Composable
private fun Letters(modifier: Modifier, jump: (Char) -> Unit) = BoxWithConstraints(modifier.width(22.dp).fillMaxHeight(), Alignment.Center) {
    val p = LocalPalette.current; val haptic = LocalHapticFeedback.current; val go by rememberUpdatedState(jump)
    val all = remember { listOf('#') + ('A'..'Z') }
    val row = minOf(17.dp, maxOf(9.dp, (maxHeight - 24.dp) / all.size))
    var active by rememberState<Char?>(null)
    Column(
        Modifier.semantics { contentDescription = "Jump to a letter" }.pointerInput(row) {
            awaitEachGesture {
                val down = awaitFirstDown(); var y = down.position.y
                fun at() { val l = all[((y - 6.dp.toPx()) / row.toPx()).toInt().coerceIn(0, all.lastIndex)]; if (l != active) { active = l; haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); go(l) } }
                at(); down.consume()
                while (true) { val e = awaitPointerEvent().changes.first(); if (!e.pressed) break; y = e.position.y; at(); e.consume() }
                active = null
            }
        }.background(p.card.copy(alpha = 0.8f), CircleShape).padding(vertical = 6.dp),
    ) {
        all.forEach { l ->
            Box(Modifier.size(20.dp, row).background(if (l == active) p.accent else Color.Transparent, CircleShape), Alignment.Center) {
                androidx.compose.foundation.text.BasicText("$l", style = androidx.compose.ui.text.TextStyle(if (l == active) Color.White else p.accent, with(androidx.compose.ui.platform.LocalDensity.current) { minOf(11.dp, row - 2.dp).toSp() }, androidx.compose.ui.text.font.FontWeight(600), fontFamily = Inter, textAlign = TextAlign.Center))
            }
        }
    }
    active?.let { Box(Modifier.offset(x = (-60).dp).size(64.dp).background(p.accent.copy(alpha = 0.85f), CircleShape), Alignment.Center) { Txt("$it", size = 34.sp, weight = 700, color = Color.White) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(open: Boolean, s: LibraryState, close: () -> Unit) = Sheet("Filters", open, close, left = { TextButton("Reset", { s.filters = LibraryFilters() }, enabled = s.filters.active) }) { padding ->
    val f = s.filters; val p = LocalPalette.current
    @Composable fun chips(title: String, all: List<Pair<String, Boolean>>, tap: (Int) -> Unit) { if (all.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(title, size = 13.sp, weight = 600, color = p.secondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            all.forEachIndexed { n, (t, on) -> Txt(t, Modifier.press { tap(n) }.background(if (on) p.accent else p.card, CircleShape).padding(horizontal = 12.dp, vertical = 9.dp), 13.sp, 600, if (on) Color.White else p.text, 1) }
        }
    } }
    fun <T> Set<T>.flip(x: T) = if (x in this) this - x else this + x
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 16.dp), Arrangement.spacedBy(22.dp)) {
        val states = listOf("All", "Unwatched", "Watched", "In progress")
        chips("Show", states.map { it to (f.watched == it) }) { s.filters = f.copy(watched = states[it]) }
        Group { SwitchRow("Favourites only", f.favourites) { s.filters = f.copy(favourites = it) } }
        val a = s.available
        chips("Genres", a.genres.map { it to (it in f.genres) }) { s.filters = f.copy(genres = f.genres.flip(a.genres[it])) }
        val years = a.years.sortedDescending()
        chips("Years", years.map { "$it" to (it in f.years) }) { s.filters = f.copy(years = f.years.flip(years[it])) }
        // 13+ stands for PG-13, TV-14… all at once; ones that say no age keep their name, last.
        val ages = a.ratings.groupBy { Rules.age(it) ?: it }.toList().sortedWith(compareBy({ listOf("PG", "13+", "17+", "18+").indexOf(it.first).let { n -> if (n < 0) 9 else n } }, { it.first }))
        chips("Age ratings", ages.map { it.first to f.ratings.containsAll(it.second) }) { val g = ages[it].second; s.filters = f.copy(ratings = if (f.ratings.containsAll(g)) f.ratings - g.toSet() else f.ratings + g) }
        val tags = a.tags.take(80)
        chips("Tags", tags.map { it to (it in f.tags) }) { s.filters = f.copy(tags = f.tags.flip(tags[it])) }
    }
}

@Composable
private fun ItemRow(i: Item) {
    val m = App.model; val p = LocalPalette.current; val nav = LocalNavigator.current
    Row(Modifier.fillMaxWidth().pressHold(itemMenu(i)) { nav.open(Page.Details(i)) }.padding(vertical = 2.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Picture(m.client?.poster(i, 200), Modifier.size(fit(58), fit(87)).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Txt(i.name, size = 15.sp, weight = 600, lines = 2); Txt(i.subtitle, size = 12.sp, color = p.secondary, lines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Ratings(i); i.age?.let { AgeBubble(it) }
                if (m.played(i)) Icon(R.drawable.ic_check_circle_fill, size = 18.dp, color = p.accent, label = "Watched")
                if (m.favourite(i)) Icon(R.drawable.ic_heart_fill, size = 18.dp, color = p.pink, label = "Favourite")
            }
        }
        Icon(R.drawable.ic_chevron_right, size = 20.dp, color = p.secondary)
    }
}

// Genre, collections, favourites, folders

private class Loaded { var items by mutableStateOf<List<Item>?>(null); var failed by mutableStateOf(false) }

/** Covers of one question to the server: a genre or your collections. */
@Composable
private fun Covers(title: String, q: Query, empty: String, problem: String) {
    val m = App.model; val s = LocalEntry.current.keep("covers") { Loaded() }
    suspend fun load() { try { s.items = m.client?.items(q)?.items; s.failed = false } catch (_: ServerProblem) { s.failed = s.items == null } }
    LaunchedEffect(Unit) { if (s.items == null) load() }
    Frame(title) { padding ->
        Refreshable({ load() }, padding.calculateTopPadding()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val least = fit(104); val n = maxOf(1, ((maxWidth - 32.dp + 12.dp) / (least + 12.dp)).toInt()); val width = (maxWidth - 32.dp - 12.dp * (n - 1)) / n
                LazyVerticalGrid(GridCells.Fixed(n), Modifier.fillMaxSize(), contentPadding = gridPadding(padding), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(s.items.orEmpty(), key = { it.id }) { PosterCard(it, width) }
                    if (s.items.isNullOrEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { if (s.failed) Empty(problem, R.drawable.ic_cloud_off, "Pull down to try again.") else if (s.items == null) Loading() else Empty(empty, R.drawable.ic_collections) }
                }
            }
        }
    }
}
@Composable fun GenreScreen(name: String) = Covers(name, Query(genres = listOf(name), types = listOf("Movie", "Series"), sort = listOf("CommunityRating", "SortName"), descending = true, limit = 300), "Nothing here", "Couldn't load this category")
@Composable fun CollectionsScreen() = Covers("Collections", Query(types = listOf("BoxSet"), limit = 500), "No collections", "Couldn't load your collections")

@Composable
fun FavouritesScreen() {
    val m = App.model
    class State { var groups by mutableStateOf<List<Pair<String, List<Item>>>?>(null) }
    val s = LocalEntry.current.keep("favourites") { State() }
    LaunchedEffect(m.version) {
        val c = m.client ?: return@LaunchedEffect
        s.groups = coroutineScope {
            listOf("Movies" to "Movie", "Shows" to "Series", "Episodes" to "Episode", "Collections" to "BoxSet", "People" to "Person")
                .map { (t, k) -> async { t to try { c.items(Query(filters = listOf("IsFavorite"), types = listOf(k))).items } catch (_: ServerProblem) { emptyList() } } }.awaitAll().filter { it.second.isNotEmpty() }
        }
    }
    Frame("Favourites") { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            items(s.groups.orEmpty(), key = { it.first }) { (t, i) -> Shelf(t, i, landscape = t == "Episodes") }
            if (s.groups == null) item { Loading() } else if (s.groups!!.isEmpty()) item { Empty("No favourites", R.drawable.ic_heart, "Press and hold anything and choose Add to favourites.") }
        }
    }
}

fun isFolderLibrary(i: Item) = i.collectionType.orEmpty().let { it.isEmpty() || it in setOf("folders", "mixed", "homevideos") }

/** Folder libraries, browsed as folders; files play straight from the list. */
@Composable
fun FolderScreen(folder: Item) {
    val m = App.model; val p = LocalPalette.current; val nav = LocalNavigator.current; val context = LocalContext.current
    val s = LocalEntry.current.keep("folder") { Loaded() }; val typed = LocalEntry.current.keep("filter") { TextFieldState() }
    suspend fun load() {
        val name = Collator.getInstance(Locale.getDefault())
        try {
            s.items = m.client?.items(Query(parent = folder.id, recursive = false, limit = 2000, missing = null, moreFields = listOf("Path", "MediaSources")))?.items
                ?.sortedWith(compareBy<Item> { !it.isFolder }.thenComparator { a, b -> natural(a.name, b.name, name) })
            s.failed = false
        } catch (_: ServerProblem) { s.failed = s.items == null }
    }
    LaunchedEffect(Unit) { if (s.items == null) load() }
    val text = typed.text.toString().trim(); val shown = s.items?.filter { it.name.contains(text, true) }
    Frame(folder.name) { padding ->
        Refreshable({ load() }, padding.calculateTopPadding()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = gridPadding(padding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Box(Modifier.fillMaxWidth().background(p.card, RoundedCornerShape(50))) { Field(typed, "Filter this folder", action = ImeAction.Search) } }
                items(shown.orEmpty(), key = { it.id }) { i ->
                    if (i.isFolder && i.type !in setOf("Series", "Season", "BoxSet")) Row(Modifier.fillMaxWidth().press { nav.open(Page.Library(i)) }.padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).background(p.accent.copy(alpha = 0.15f), RoundedCornerShape(12.dp)), Alignment.Center) { Icon(R.drawable.ic_folder, color = p.accent) }
                        Column(Modifier.weight(1f)) { Txt(i.name, size = 15.sp, weight = 600, lines = 2); (i.childCount ?: i.allCount)?.let { Txt(if (it == 1) "1 item" else "$it items", size = 12.sp, color = p.secondary) } }
                        Icon(R.drawable.ic_chevron_right, size = 20.dp, color = p.secondary)
                    } else Row(Modifier.fillMaxWidth().pressHold(itemMenu(i)) { if (i.playable) m.play(context, i) else nav.open(Page.Details(i)) }.padding(vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        Box(Modifier.size(fit(96), fit(54)).clip(RoundedCornerShape(8.dp))) {
                            Picture(m.client?.landscape(i, 300), Modifier.fillMaxSize())
                            m.data(i)?.percent?.takeIf { it > 0 && it < 100 }?.let { ProgressBar(it / 100, Modifier.align(Alignment.BottomCenter).padding(4.dp)) }
                        }
                        Column(Modifier.weight(1f)) { Txt(i.name, size = 15.sp, weight = 600, lines = 2); Txt(listOfNotNull(i.seconds?.let(Fmt::runtime), i.container?.uppercase()).joinToString(" · "), size = 12.sp, color = p.secondary) }
                        if (m.played(i)) Icon(R.drawable.ic_check_circle_fill, size = 20.dp, color = p.accent, label = "Watched")
                        Icon(if (i.playable) R.drawable.ic_play_arrow else R.drawable.ic_chevron_right, size = 24.dp, color = if (i.playable) p.accent else p.secondary)
                    }
                }
                if (s.items.isNullOrEmpty()) item { if (s.failed) Empty("Couldn't load this folder", R.drawable.ic_cloud_off, "Pull down to try again.") else if (s.items == null) Loading() else Empty("Empty folder", R.drawable.ic_folder) }
            }
        }
    }
}

private val PARTS = Regex("\\d+|\\D+")
/** "Episode 2" before "Episode 10", like a file browser. */
fun natural(a: String, b: String, words: Collator): Int {
    val x = PARTS.findAll(a).map { it.value }.toList(); val y = PARTS.findAll(b).map { it.value }.toList()
    for (n in 0 until minOf(x.size, y.size)) {
        val c = if (x[n][0].isDigit() && y[n][0].isDigit()) x[n].toBigInteger().compareTo(y[n].toBigInteger()) else words.compare(x[n], y[n])
        if (c != 0) return c
    }
    return x.size - y.size
}
