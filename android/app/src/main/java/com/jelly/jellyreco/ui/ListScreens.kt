package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.anilist.Category
import com.jelly.jellyreco.anilist.FinishedShow
import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.anilist.ShowRow
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.lists.Listed
import com.jelly.jellyreco.lists.Title
import kotlinx.coroutines.launch
import java.text.Collator
import java.util.Locale

/** "On your server" filter of the lists. */
enum class OnServer(val label: String, val short: String, val icon: Int) {
    All("All", "All", R.drawable.ic_bookmark), Yes("On your server", "On server", R.drawable.ic_server), No("Not on server yet", "Not on server", R.drawable.ic_cloud_download);
    fun keeps(on: Boolean) = this == All || on == (this == Yes)
}
private enum class Rated(val label: String) { All("All"), Yes("Rated"), No("Not rated") }

private fun ageRank(a: String?) = when (a) { "18+" -> 4; "17+" -> 3; "13+" -> 2; "PG" -> 1; else -> 0 }
private val names: Comparator<String> = Collator.getInstance().let { c -> Comparator { a, b -> c.compare(a, b) } }
private fun <T> List<T>.byKey(name: (T) -> String, key: (T) -> Int) = map { it to key(it) }.sortedWith(compareByDescending<Pair<T, Int>> { it.second }.then { a, b -> names.compare(name(a.first), name(b.first)) }).map { it.first }
private fun fits(text: String, all: List<String?>) = text.isBlank() || all.any { it?.contains(text.trim(), true) == true }

/** Saved to a library that For You runs on AniList. */
private fun AppModel.inAnimeLibrary(item: String) = library.library(item)?.let { l -> libraries.firstOrNull { it.id == l } }?.let { AnimeLibrary.of(it.name) } != null

/** A list page: title, search, the two dropdowns, then its rows, 16 from the sides. */
@Composable
private fun ListFrame(title: String, search: TextFieldState, refresh: suspend () -> Unit, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, controls: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit, rows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val m = App.model; LaunchedEffect(Unit) { m.anilist.sync(); m.library.refreshIfOlder(3); m.library.ready() }
    Frame(title, actions = actions) { padding ->
        Refreshable(refresh, padding.calculateTopPadding()) {
            LazyColumn(Modifier.fillMaxSize().imePadding(), headed(LocalEntry.current.keep("scroll") { androidx.compose.foundation.lazy.LazyListState() }), padding) {
                item(key = "search") { SearchBox(search, "Filter this list") }
                item(key = "controls") { Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 31.dp, bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically, controls) }
                rows()
            }
        }
    }
}
@Composable private fun SortButton(all: List<String>, now: String, pick: (String) -> Unit) = MenuButton({ all.map { x -> MenuItem(x, checked = x == now) { pick(x) } } }, Modifier.size(44.dp).semantics { contentDescription = "Sort" }) { Icon(R.drawable.ic_sort, size = 26.dp, color = LocalPalette.current.accent) }
@Composable private fun Says(text: String, small: Boolean = false) = Txt(text, Modifier.padding(horizontal = 16.dp, vertical = if (small) 6.dp else 11.dp), if (small) 13.sp else 17.sp, color = LocalPalette.current.secondary)
/** 105 from one row to the next, with the line from the text on. */
@Composable private fun Cell(content: @Composable () -> Unit) { Column { Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 15.dp, bottom = 14.dp)) { content() }; Box(Modifier.padding(end = 16.dp)) { Line(115) } } }

/** A film or show on your server as a list's row. */
@Composable
fun ServerRow(i: Item) {
    val m = App.model
    val facts = listOfNotNull(if (i.type == "Series") "TV show" else "Movie", i.year?.toString(), i.childCount?.takeIf { i.type == "Series" && it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" }, i.seconds?.takeIf { i.type == "Movie" && it > 0 }?.let(Fmt::runtime)).joinToString(" · ")
    ListRow(m.client?.poster(i, 162), i.name, facts, if (i.type == "Series") R.drawable.ic_tv else R.drawable.ic_movie, false) { ScoreBadge(i.score); MatchBadge(m.library.match(i)); i.age?.let { AgeBubble(it) } }
}

// Anime lists

private class AnimeState { var status by mutableStateOf("CURRENT"); var out by mutableStateOf(false); var picked = false; var sort by mutableStateOf("Last updated"); val text = TextFieldState(); var server by mutableStateOf(OnServer.All); var rated by mutableStateOf(Rated.All); var category by mutableStateOf<Category?>(null) }

/** Your AniList lists; anime saved to My List on your server show under Planning too. */
@Composable
fun AnimeListsScreen() {
    val m = App.model; val a = m.anilist; val nav = LocalNavigator.current; val p = LocalPalette.current; val s = LocalEntry.current.keep("state") { AnimeState() }; m.library.revision; val index = m.library.index; val text = s.text.text.toString(); val lang = a.language
    LaunchedEffect(a.signedIn) { if (a.signedIn) a.loadCategories() }
    val onList = remember(a.entries, index) { a.entries.mapNotNullTo(HashSet()) { index.find(it.media)?.id } }
    val saved: List<Pair<Listed, Item>> = m.storage?.myList.orEmpty().mapNotNull { e -> val i = e.serverId?.let(m.library::item) ?: return@mapNotNull null; if (m.inAnimeLibrary(i.id) && i.id !in onList) e to i else null }
    fun count(x: String) = a.shows(x).size + if (x == "PLANNING") saved.size else 0
    // Opens on the first list that has shows, unless you picked one.
    LaunchedEffect(a.entries.size) { if (!s.picked && !s.out && count(s.status) == 0) listOf("CURRENT", "REPEATING", "PLANNING", "COMPLETED", "PAUSED", "DROPPED").firstOrNull { count(it) > 0 }?.let { s.status = it } }
    LaunchedEffect(s.sort, s.status, s.out) { if (s.sort == "Age rating") (if (s.out) a.notForMe else a.shows(s.status).map { it.entry.media }).forEach { a.ages.ask(it.id, it.idMal) } }
    val byRating = s.status == "COMPLETED" && !s.out
    fun ok(x: Media, more: List<com.jelly.jellyreco.anilist.MediaTitle> = emptyList()) = s.category?.matches(x) != false && fits(text, (listOf(x.title) + more).flatMap { listOf(it.english, it.romaji, it.native) })
    val here = if (s.out) emptyList() else a.shows(s.status).filter { ok(it.entry.media, it.foldedTitles) }.map { it to (index.find(it.entry.media) != null) }
    fun rated(r: ShowRow, f: Rated) = !byRating || f == Rated.All || a.rated(r.entry.mediaId) == (f == Rated.Yes)
    val mine = if (s.status == "PLANNING" && !s.out && s.category == null) saved.filter { fits(text, listOf(it.second.name, it.second.original)) } else emptyList()
    val down = if (s.out) a.notForMe.filter(::ok).map { it to (index.find(it) != null) } else emptyList()
    fun counted(f: OnServer) = if (s.out) down.count { f.keeps(it.second) } else here.count { rated(it.first, s.rated) && f.keeps(it.second) } + if (f != OnServer.No) mine.size else 0
    ListFrame("Anime lists", s.text, { a.refresh() }, {
        if (a.toRate.isNotEmpty()) Box { RoundButton(R.drawable.ic_star, "Rate finished (${a.toRate.size})") { nav.sheet("Rate what you finished", if (a.completing == null) "Later" else "Close") { padding, _ -> RateFinished(m, padding) } }
            Txt("${a.toRate.size}", Modifier.align(Alignment.TopEnd).background(p.red, CircleShape).padding(horizontal = 6.dp), 12.sp, 600, Color.White, 1) }
        SortButton(listOf("Best match", "Recently added", "Last updated", "Title", "My score", "Average score", "Age rating"), s.sort) { s.sort = it }
    }, {
        Dropdown(listOfNotNull(s.server.short.takeIf { s.server != OnServer.All }, s.category?.name).joinToString(" · ").ifEmpty { "All" }, R.drawable.ic_filter, modifier = Modifier.weight(1f, false), count = counted(s.server)) {
            listOf(MenuTitle("Show")) + OnServer.entries.map { f -> MenuItem("${f.label} (${counted(f)})", f.icon, checked = f == s.server) { s.server = f } } + MenuLine + categoryMenu(m, nav, s.category) { s.category = it }
        }
        Spacer(Modifier.size(8.dp))
        Dropdown(if (s.out) "Not for me (${a.notForMe.size})" else "${statusName(s.status)} (${count(s.status)})", if (s.out) R.drawable.ic_thumb_down else statusIcon(s.status)) {
            STATUSES.map { x -> MenuItem("${statusName(x)} (${count(x)})", statusIcon(x), checked = x == s.status && !s.out) { s.picked = true; s.out = false; s.status = x } } + MenuLine + MenuItem("Not for me (${a.notForMe.size})", R.drawable.ic_thumb_down, checked = s.out) { s.picked = true; s.out = true }
        }
    }) {
        if (!a.signedIn) { item { Box(Modifier.padding(horizontal = 16.dp)) { AniListCard(AnimeLibrary.Shows) } }; return@ListFrame }
        if (s.out) {
            val rows = down.filter { s.server.keeps(it.second) }.map { it.first }.byKey({ it.name(lang) }) { when (s.sort) { "Average score" -> it.averageScore ?: 0; "Best match" -> a.match(it) ?: -1; "Age rating" -> ageRank(a.ages.label(it.id)); else -> 0 } }
            item(key = "says") { if (rows.isEmpty()) Says(if (a.dismissed.isEmpty()) "Nothing here. Shows you mark \"Not for me\" in For You appear here." else if (text.isEmpty() && s.server == OnServer.All && s.category == null) "Loading…" else "No matches.") else Says("Hidden from your picks. Swipe left on a show to bring it back.", true) }
            items(rows, key = { "n${it.id}" }) { x -> Swipeable(Swipe("Undo", R.drawable.ic_undo, Color(0xFF0A84FF)) { m.scope.launch { a.undoNotForMe(x.id) } }) { Cell { AnimeRow(m, x, listOfNotNull(x.formatLabel, x.seasonLabel).joinToString(" · ")) } } }
            return@ListFrame
        }
        if (byRating) item(key = "rated") { Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) { Segments(Rated.entries.map { f -> "${f.label} (${here.count { rated(it.first, f) && s.server.keeps(it.second) }})" }, s.rated.ordinal) { s.rated = Rated.entries[it] } } }
        val list = here.filter { rated(it.first, s.rated) && s.server.keeps(it.second) }.map { it.first }
        val rows = when (s.sort) {
            "Title" -> list.sortedWith { x, y -> names.compare(x.entry.media.name(lang), y.entry.media.name(lang)) }; "My score" -> list.sortedByDescending { it.entry.points }; "Average score" -> list.sortedByDescending { it.entry.media.averageScore ?: 0 }
            "Recently added" -> list.sortedByDescending { it.entry.createdAt ?: it.entry.updatedAt ?: 0 }; "Best match" -> list.sortedByDescending { a.match(it.entry.media) ?: it.entry.points.toInt() }
            "Age rating" -> list.byKey({ it.entry.media.name(lang) }) { ageRank(a.ages.label(it.entry.mediaId)) }; else -> list.sortedByDescending { it.entry.updatedAt ?: 0 }
        }
        val own = if (s.server == OnServer.No) emptyList() else mine
        if (rows.isEmpty() && own.isEmpty()) item(key = "says") { Says(a.listError ?: if (a.loading || !a.loadedOnce) "Loading…" else if (text.isEmpty() && s.server == OnServer.All && s.category == null) "No shows marked ${statusName(s.status).lowercase()}." else "No matches.") }
        items(rows, key = { "a${it.entry.id}" }) { r ->
            val e = r.entry; val score = e.points / 10
            val facts = listOfNotNull("${r.extraSeasons + 1} seasons".takeIf { r.extraSeasons > 0 }, "Your score ★ ${if (score == Math.rint(score)) "${score.toInt()}" else "%.1f".format(Locale.ROOT, score)}".takeIf { e.points > 0 }, e.media.formatLabel, e.media.seasonLabel).joinToString(" · ")
            // Left takes the show off your list, every season; right marks it Completed.
            Swipeable(Swipe("Remove", R.drawable.ic_trash, p.red) { m.scope.launch { a.remove(e.mediaId) } }, if (e.status == "COMPLETED") null else Swipe("Completed", R.drawable.ic_check_circle_fill, p.green) { m.scope.launch { a.complete(e.media) } }) {
                Cell { AnimeRow(m, e.media, facts, if (byRating && !a.rated(e.mediaId)) ({ a.ratePrompt = e.media }) else null) }
            }
        }
        items(own, key = { "s${it.first.id}" }) { (e, i) -> Swipeable(Swipe("Remove", R.drawable.ic_trash, p.red) { m.scope.launch { m.removeFromList(e) } }) { Cell { Box(Modifier.press { nav.open(Page.Details(i)) }) { ServerRow(i) } } } }
    }
}

@Composable
private fun AnimeRow(m: AppModel, x: Media, facts: String, rate: (() -> Unit)? = null) {
    val a = m.anilist; val nav = LocalNavigator.current; val own = m.library.index.find(x); val name = x.name(a.language)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        ListRow(x.thumb, name, facts, R.drawable.ic_tv, own == null, Modifier.weight(1f).pressHold({ listOfNotNull(own?.let { MenuItem("Open on your server", R.drawable.ic_open_in) { nav.open(Page.Details(it)) } }, MenuItem("Details", R.drawable.ic_info) { nav.titleSheet(a.title(x)) }) }) { if (own != null) nav.open(Page.Details(own)) else nav.titleSheet(a.title(x)) }, rate == null) {
            ScoreBadge(x.averageScore?.let { it / 10.0 }); MatchBadge(a.match(x)); AnimeAge(x.id, x.idMal)
        }
        rate?.let { GlassButton(it, Modifier.size(28.dp).semantics { contentDescription = "Rate $name" }) { Icon(R.drawable.ic_star, size = 16.dp, color = LocalPalette.current.accent) } }
    }
}

/** A few choices side by side in glass: 34 high, 4 around them. */
@Composable
fun Segments(all: List<String>, chosen: Int, pick: (Int) -> Unit) = Row(Modifier.fillMaxWidth().glass().padding(4.dp)) {
    val p = LocalPalette.current
    all.forEachIndexed { i, x -> Box(Modifier.weight(1f).height(34.dp).press { pick(i) }.semantics { selected = i == chosen }.then(if (i == chosen) Modifier.background(p.text.copy(alpha = 0.14f), CircleShape) else Modifier).padding(horizontal = 6.dp), Alignment.Center) { Txt(x, size = 13.sp, weight = 600, color = if (i == chosen) p.accent else p.text, lines = 1) } }
}

// Movie list and TV Show list

private class TitlesState { var server by mutableStateOf(OnServer.All); var genre by mutableStateOf<String?>(null); var seen by mutableStateOf(false); var sort by mutableStateOf("Recently added"); val text = TextFieldState(); val loaded = mutableStateMapOf<String, Item>() }
private class TitleRow(val entry: Listed, val item: Item?, val title: Title?) {
    val name get() = item?.name ?: title?.title ?: entry.name.orEmpty(); val genres get() = item?.genres ?: title?.genres.orEmpty(); val year get() = item?.year ?: title?.year; val score get() = item?.score ?: title?.score; val age get() = item?.age ?: title?.age
}

@Composable
fun TitleListScreen(movies: Boolean) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; val s = LocalEntry.current.keep("state") { TitlesState() }; m.library.revision; val index = m.library.index; val st = m.storage; val text = s.text.text.toString(); val kind = if (movies) "Movie" else "Series"
    suspend fun missing(again: Boolean) {
        val c = m.client ?: return
        try { for (ids in st?.myList.orEmpty().mapNotNull { it.serverId }.filter { again || (m.library.item(it) == null && it !in s.loaded) }.chunked(100)) c.items(Query(ids = ids, limit = ids.size, missing = null)).items.forEach { s.loaded[it.id] = it } } catch (_: ServerProblem) {}
    }
    LaunchedEffect(st?.myList, m.library.revision) { missing(false) }
    val listed = st?.myList.orEmpty().mapNotNull { e ->
        if (e.serverId != null) (m.library.item(e.serverId) ?: s.loaded[e.serverId])?.takeIf { it.type == kind && !m.inAnimeLibrary(it.id) }?.let { TitleRow(e, it, null) }
        else e.external?.takeIf { !it.isAniList && it.isMovie == movies }?.let { TitleRow(e, index.find(it), it) }
    }
    val seen = st?.seen.orEmpty().filter { !it.isAniList && it.isMovie == movies }.let { l -> l.mapIndexed { n, t -> TitleRow(Listed(external = t, addedAt = (l.size - n).toDouble()), index.find(t), t) } }
    val all = if (s.seen) seen else listed
    fun ok(r: TitleRow) = (s.genre == null || s.genre in r.genres) && fits(text, listOf(r.name, r.item?.original, r.title?.originalTitle))
    fun counted(f: OnServer) = all.count { f.keeps(it.item != null) && ok(it) }
    fun match(r: TitleRow) = r.item?.let(m.library::match) ?: r.title?.let(m.discovery::match)
    val shown = all.filter { s.server.keeps(it.item != null) && ok(it) }.let { l -> when (s.sort) {
        "Recently added" -> l.sortedByDescending { it.entry.addedAt }; "Average score" -> l.sortedByDescending { it.score ?: 0.0 }
        else -> l.byKey({ it.name }) { when (s.sort) { "Year" -> it.year ?: 0; "Age rating" -> ageRank(it.age); "Best match" -> match(it) ?: -1; else -> 0 } }
    } }
    ListFrame(if (movies) "Movie list" else "TV Show list", s.text, { st?.load(); missing(true) }, { SortButton(listOf("Best match", "Recently added", "Title", "Average score", "Age rating", "Year"), s.sort) { s.sort = it } }, {
        Dropdown(listOfNotNull(s.server.short.takeIf { s.server != OnServer.All }, s.genre).joinToString(" · ").ifEmpty { "All" }, R.drawable.ic_filter, modifier = Modifier.weight(1f, false), count = counted(s.server)) {
            listOf(MenuTitle("Show")) + OnServer.entries.map { f -> MenuItem("${f.label} (${counted(f)})", f.icon, checked = f == s.server) { s.server = f } } + MenuLine + genreMenu(all.flatMap { it.genres }.distinct().sortedWith(names), emptyList(), s.genre) { s.genre = it }
        }
        Spacer(Modifier.size(8.dp))
        Dropdown(if (s.seen) "Already seen" else "My List", if (s.seen) R.drawable.ic_visibility else R.drawable.ic_bookmark, count = all.size) { listOf(MenuItem("My List (${listed.size})", R.drawable.ic_bookmark, checked = !s.seen) { s.seen = false; s.genre = null }, MenuItem("Already seen (${seen.size})", R.drawable.ic_visibility, checked = s.seen) { s.seen = true; s.genre = null }) }
    }) {
        if (shown.isEmpty()) item(key = "says") { Says(if (all.isNotEmpty()) "No matches." else if (s.seen) "Nothing here. ${if (movies) "Movies" else "Shows"} you mark \"Already seen\" appear here." else "No ${if (movies) "movies" else "shows"} on My List yet. Add them with \"Add to My List\" on a title's page, on For You picks, or by long-pressing a poster.") }
        items(shown, key = { it.entry.id }) { r ->
            val t = r.title; val off = { m.scope.launch { m.removeFromList(r.entry) }; Unit }; val undo = { t?.let { st?.markSeen(it, false) }; Unit }
            Swipeable(if (s.seen) Swipe("Undo", R.drawable.ic_undo, Color(0xFF0A84FF), undo) else Swipe("Remove", R.drawable.ic_trash, p.red, off)) { Cell {
                Box(Modifier.pressHold({ buildList {
                    if (s.seen && t != null) { add(MenuItem("Details", R.drawable.ic_info) { nav.titleSheet(t) }); add(MenuItem("Undo Already seen", R.drawable.ic_undo, onClick = undo)); add(MenuItem("Add to My List", R.drawable.ic_bookmark) { m.scope.launch { m.toggleList(t) } }) }
                    else if (t != null && r.item == null) { add(MenuItem("Details", R.drawable.ic_info) { nav.titleSheet(t) }); add(MenuItem("Already seen", R.drawable.ic_visibility) { m.scope.launch { m.markSeen(t) } }); add(MenuItem("Not for me", R.drawable.ic_thumb_down) { m.scope.launch { m.markNotForMe(t) } }) }
                    if (!s.seen) add(MenuItem("Remove from My List", R.drawable.ic_bookmark_off, red = true, onClick = off))
                } }) { if (r.item != null) nav.open(Page.Details(r.item)) else t?.let(nav::titleSheet) }) {
                    if (r.item != null) ServerRow(r.item) else if (t != null) ListRow(t.posterURL, t.title, t.facts, if (t.isMovie) R.drawable.ic_movie else R.drawable.ic_tv, true) { ScoreBadge(t.score); MatchBadge(m.discovery.match(t)); TitleAge(t) }
                }
            } }
        }
    }
}

// Not for me

private val TYPES = listOf("All types" to R.drawable.ic_filter, "Movies" to R.drawable.ic_movies, "TV shows" to R.drawable.ic_show, "Anime" to R.drawable.ic_sparkles, "Anime movies" to R.drawable.ic_movies)
private val ANIME_ONLY = setOf("Ecchi", "Hentai", "Mahou Shoujo", "Mecha", "Slice of Life"); private val TMDB_ONLY = setOf("Kids", "News", "Reality", "Soap", "Talk", "TV Movie")
private val SAME = mapOf("Science Fiction" to listOf("Sci-Fi"), "Sci-Fi & Fantasy" to listOf("Sci-Fi", "Fantasy"), "Action & Adventure" to listOf("Action", "Adventure"), "War & Politics" to listOf("War"))
private val TAGS = Category.FEATURED.filter { !it.genre }.map { it.name }.toSet()
/** With a type picked, a title's own genres and anime tags; with every type, only what all types share, under one name. */
internal fun categoriesOf(genres: List<String>, tags: List<String>, every: Boolean): Set<String> = if (!every) (genres + tags).toSet() else genres.filter { it !in ANIME_ONLY && it !in TMDB_ONLY }.flatMap { SAME[it] ?: listOf(it) }.toSet()

private class OutState { var type by mutableStateOf(0); var category by mutableStateOf<String?>(null); var sort by mutableStateOf("Title"); val text = TextFieldState(); var ask by mutableStateOf(false) }
private class OutRow(val title: Title, val media: Media?, val name: String, val categories: Set<String>) { val type = if (title.isAnime) (if (title.isMovie) 4 else 3) else if (title.isMovie) 1 else 2; val score get() = media?.averageScore?.let { it / 10.0 } ?: title.score }

@Composable
fun NotForMeScreen() {
    val m = App.model; val a = m.anilist; val nav = LocalNavigator.current; val s = LocalEntry.current.keep("state") { OutState() }; m.library.revision; val index = m.library.index; val text = s.text.text.toString(); val every = s.type == 0
    val all = m.storage?.notForMe.orEmpty().map { OutRow(it, null, it.title, categoriesOf(it.genres, emptyList(), every)) } + a.notForMe.map { x -> OutRow(a.title(x), x, x.name(a.language), categoriesOf(x.genres.orEmpty(), x.tags.orEmpty().map { it.name }.filter { it in TAGS }, every)) }
    LaunchedEffect(s.sort, a.dismissed.size) { if (s.sort == "Age rating") a.notForMe.forEach { a.ages.ask(it.id, it.idMal) } }
    fun ok(r: OutRow, type: Int) = (type == 0 || r.type == type) && fits(text, listOf(r.name, r.title.title, r.title.originalTitle, r.media?.title?.english, r.media?.title?.romaji, r.media?.title?.native))
    fun match(r: OutRow) = r.media?.let(a::match) ?: m.discovery.match(r.title).takeIf { r.media == null }
    val rows = all.filter { ok(it, s.type) && (s.category == null || s.category in it.categories) }.byKey({ it.name }) { when (s.sort) { "Type" -> -it.type; "Best match" -> match(it) ?: -1; "Average score" -> ((it.score ?: 0.0) * 10).toInt(); "Age rating" -> ageRank(it.media?.let { x -> a.ages.label(x.id) } ?: it.title.age); "Year" -> it.title.year ?: 0; else -> 0 } }
    ListFrame("Not for me", s.text, { m.storage?.load(); a.refresh() }, {
        // Clears what's saved on the server; AniList's are undone one by one.
        if (!m.storage?.notForMe.isNullOrEmpty()) BarButton("Clear all") { s.ask = true }
        SortButton(listOf("Title", "Type", "Best match", "Average score", "Age rating", "Year"), s.sort) { s.sort = it }
    }, {
        Dropdown(TYPES[s.type].first, TYPES[s.type].second, modifier = Modifier.weight(1f, false), count = rows.size) { TYPES.mapIndexed { i, (n, icon) -> MenuItem("$n (${all.count { ok(it, i) }})", icon, checked = i == s.type) { s.type = i; s.category = null } } }
        Spacer(Modifier.size(8.dp))
        Dropdown(s.category ?: "Any category", R.drawable.ic_grid_view, modifier = Modifier.weight(1f, false)) { val here = all.filter { s.type == 0 || it.type == s.type }.flatMap { it.categories }.distinct().sortedWith(names); genreMenu(here.filter { it !in TAGS }, here.filter { it in TAGS }, s.category) { s.category = it } }
    }) {
        item(key = "says") { if (rows.isEmpty()) Says(if (all.isEmpty()) "Nothing here. Titles you mark \"Not for me\" in For You appear here." else "No matches.") else Says("Hidden from your picks. Swipe left on a title to bring it back.", true) }
        items(rows, key = { it.title.id }) { r ->
            val own = r.media?.let(index::find) ?: index.find(r.title); val undo = { m.scope.launch { m.markNotForMe(r.title, false) }; Unit }; val on = m.onList(r.title)
            Swipeable(Swipe("Undo", R.drawable.ic_undo, Color(0xFF0A84FF), undo)) { Cell {
                ListRow(r.media?.thumb ?: r.title.posterURL, r.name, r.media?.let { listOfNotNull(it.formatLabel, it.seasonLabel).joinToString(" · ") } ?: r.title.facts, if (r.title.isMovie) R.drawable.ic_movie else R.drawable.ic_tv, own == null, Modifier.pressHold({ listOf(
                    MenuItem("Details", R.drawable.ic_info) { nav.titleSheet(r.title) }, MenuItem("Undo Not for me", R.drawable.ic_undo, onClick = undo), MenuItem(if (on) "Remove from My List" else "Add to My List", if (on) R.drawable.ic_bookmark_off else R.drawable.ic_bookmark) { m.scope.launch { m.toggleList(r.title) } },
                ) }) { if (own != null) nav.open(Page.Details(own)) else nav.titleSheet(r.title) }) { ScoreBadge(r.score); MatchBadge(match(r)); TitleAge(r.title) }
            } }
        }
    }
    if (s.ask) Ask("Clear Not for me?", if (a.notForMe.isEmpty()) "These titles can be suggested on For You again." else "Movies and shows here can be suggested on For You again. Anime on your AniList \"Not for me\" list stay: swipe left on one to undo it.", "Clear all", red = true, close = { s.ask = false }) { m.storage?.clearNotForMe() }
}

// Rating

private fun scoreColor(p: Palette, v: Int) = if (v >= 8) p.green else if (v >= 5) p.orange else p.red

/** "How did you like it?" */
@Composable
fun RatePrompt(m: AppModel, x: Media, finished: Boolean, close: () -> Unit) {
    val p = LocalPalette.current; var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(bottom = safe().calculateBottomPadding()).padding(20.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Picture(x.thumb, Modifier.size(fit(46), fit(66)).clip(RoundedCornerShape(6.dp)), R.drawable.ic_tv)
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Txt("How did you like it?", size = 17.sp, weight = 600); Txt(x.name(m.anilist.language), size = 15.sp, color = p.secondary, lines = 2)
                if (finished) Txt("You finished it, so it's Completed on AniList now.", size = 12.sp, color = p.secondary)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (row in (1..10).chunked(5)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (v in row) GlassButton({ busy = true; m.scope.launch { if (m.anilist.rate(x, v)) close(); busy = false } }, Modifier.weight(1f).height(56.dp), enabled = !busy) { Txt("$v", size = 20.sp, weight = 600, color = scoreColor(p, v)) } } }
        Txt("Skip", Modifier.press(onClick = close).padding(8.dp), color = p.secondary)
    }
}

/** Everything finished on the server that's still planned, or has no score, on AniList. */
@Composable
private fun RateFinished(m: AppModel, padding: PaddingValues) {
    val a = m.anilist; val p = LocalPalette.current; val scores = remember { mutableStateMapOf<String, Int>() }; val chosen = remember { mutableStateMapOf<String, Boolean>() }; val rows = a.toRate; val busy = a.completing
    fun on(f: FinishedShow) = chosen[f.key] ?: (f.key in scores || a.openSeasons(f).isNotEmpty())
    val picked = rows.filter { on(it) }
    fun state(f: FinishedShow): String { if (!a.isListed(f)) return "Finished, not on your AniList yet"; val open = a.openSeasons(f); return if (open.isEmpty()) "Completed, not rated" else if (open.any { a.planned(it.id) }) "Finished, still on Planning" else "Finished, not Completed yet" }
    if (rows.isEmpty()) { Box(Modifier.padding(padding)) { Empty("All caught up", R.drawable.ic_check_circle_fill, "Everything you finished is Completed and rated on AniList.") }; return }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), rememberLazyListState(), PaddingValues(top = padding.calculateTopPadding(), bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Txt("You watched every season of these on your server (specials don't count). Rate the ones you like; the ones you don't rate are still marked Completed. Untick what you don't want on AniList.", size = 13.sp, color = p.secondary) }
            items(rows, key = { it.key }) { f ->
                val name = f.main.name(a.language)
                Column(Modifier.alpha(if (on(f)) 1f else 0.6f).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(p.card).padding(12.dp), Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Picture(f.main.thumb, Modifier.size(fit(42), fit(60)).clip(RoundedCornerShape(6.dp)), R.drawable.ic_tv)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Txt(name, size = 15.sp, weight = 600, lines = 2); Txt(listOfNotNull("${f.seasons.size} seasons".takeIf { f.seasons.size > 1 }, state(f)).joinToString(" · "), size = 12.sp, color = p.secondary) }
                        Box(Modifier.size(44.dp).press(busy == null) { chosen[f.key] = !on(f) }.semantics { selected = on(f) }, Alignment.Center) { Icon(if (on(f)) R.drawable.ic_check_circle_fill else R.drawable.ic_circle, size = 26.dp, color = if (on(f)) p.accent else p.secondary, label = "Include $name") }
                    }
                    val open = busy == null && !a.isRated(f)
                    Row(Modifier.alpha(if (a.isRated(f)) 0.5f else 1f).fillMaxWidth().background(if (LocalPalette.current.dark) Color(0xFF212122) else LocalPalette.current.page, CircleShape).border(0.5.dp, LocalPalette.current.line, CircleShape).padding(3.dp)) { for (v in 1..10) {
                        val mine = scores[f.key] == v
                        Box(Modifier.weight(1f).height(38.dp).press(open) { if (mine) scores.remove(f.key) else { scores[f.key] = v; chosen[f.key] = true } }.semantics { selected = mine }.then(if (mine) Modifier.background(p.accent, CircleShape) else Modifier), Alignment.Center) { Txt("$v", size = 15.sp, weight = 600, color = if (mine) Color.White else scoreColor(p, v)) } } }
                }
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = padding.calculateBottomPadding()), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Txt(busy?.let { (done, total) -> "Saving ${minOf(done + 1, total)} of $total… You can close this, it carries on." } ?: "${picked.size} selected, ${picked.count { it.key in scores }} rated", size = 13.sp, color = p.secondary, align = TextAlign.Center)
            TextButton("Mark ${picked.size} Completed", { a.completeAll(picked.map { it to scores[it.key] }) }, Modifier.fillMaxWidth(), ButtonKind.Accent, busy == null && picked.isNotEmpty())
        }
    }
}
