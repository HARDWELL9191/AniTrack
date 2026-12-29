package com.jelly.jellyreco.ui

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.anilist.AniListProblem
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.anilist.Category
import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.anilist.Pick
import com.jelly.jellyreco.lists.ServerLibrary
import com.jelly.jellyreco.lists.Title
import com.jelly.jellyreco.lists.TitlePick
import com.jelly.jellyreco.lists.TmdbProblem
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What's chosen on For You; stays with the page. */
class ForYouState { var genre by mutableStateOf<String?>(null); var category by mutableStateOf<Category?>(null); var index by mutableIntStateOf(0); var handled by mutableIntStateOf(0); var refreshing by mutableStateOf(false); val search = TextFieldState()
    fun first() { index = 0; handled = 0 } }

private fun sourceIcon(s: ServerLibrary.Source?): Int { val n = s?.name.orEmpty().lowercase(); return if (s == null || s.id == ServerLibrary.ALL) R.drawable.ic_grid_view else if ("anime" in n) (if ("movie" in n) R.drawable.ic_sparkles else R.drawable.ic_show) else when (s.type) { "movies" -> R.drawable.ic_movies; "tvshows" -> R.drawable.ic_show; else -> R.drawable.ic_collections } }

@Composable
fun ForYouScreen() {
    val m = App.model; val nav = LocalNavigator.current; val s = LocalEntry.current.keep("state") { ForYouState() }; val a = m.anilist; val d = m.discovery; val source = m.library.source; val anime = AnimeLibrary.of(source.name)
    val scope = rememberCoroutineScope(); val canSearch = if (anime != null) a.signedIn else d.hasKey; val query = s.search.text.trim().toString()
    // Another library: its picks from the first one, in any category.
    var was by LocalEntry.current.keep("source") { mutableStateOf(source.id) }
    LaunchedEffect(source.id) { if (was != source.id) { was = source.id; s.first(); s.genre = null; s.category = null } }
    LaunchedEffect(m.account, m.client?.userId, m.libraries.size, source.id, s.category?.id, a.viewer?.id, a.signedIn, m.tmdbKey) {
        if (m.libraries.isEmpty()) return@LaunchedEffect
        if (anime != null) { if (a.signedIn) { launch { a.loadCategories() }; a.generate(anime, s.category) } } else if (d.hasKey) d.ensure(source.id)
    }
    // Few picks in this category: dig deeper into it.
    LaunchedEffect(s.genre) { val g = s.genre; if (g != null && anime == null && d.visible(source.id, g).size < 12) d.build(source.id, g) }
    fun refresh() {
        s.first(); if (s.refreshing || query.isNotEmpty()) return
        s.refreshing = true; val category = s.category
        // On its own, so the page stays usable; "Refreshing your picks…" shows on it instead.
        m.scope.launch { try { if (m.libraries.isEmpty()) m.refresh(); if (anime != null) { a.refresh(); a.generate(anime, category, true) } else d.build(source.id, null) } finally { s.refreshing = false } }
    }
    Frame("For You", actions = { ListsButton(m, anime != null, source.type) }) { padding ->
        Refreshable({ refresh() }, padding.calculateTopPadding()) {
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                SearchBox(s.search, if (anime != null) (if (anime == AnimeLibrary.Movies) "Search anime movies to plan" else "Search anime to plan") else when (source.type) { "movies" -> "Search movies for My List"; "tvshows" -> "Search shows for My List"; else -> "Search movies, shows and anime" })
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(10.dp, Alignment.End), Alignment.CenterVertically) {
                    Dropdown(source.name, sourceIcon(source), modifier = Modifier.weight(1f, false)) { m.library.sources.map { x -> MenuItem(x.name, sourceIcon(x), checked = x.id == source.id) { m.settings.recoSource = x.id } } }
                    if (anime != null) Dropdown(s.category?.name ?: "Any category", R.drawable.ic_filter, modifier = Modifier.weight(1f, false)) { categoryMenu(m, nav, s.category) { s.category = it; s.first() } }
                    else { val genres = d.genres(source.id); Dropdown(s.genre ?: "Any category", R.drawable.ic_filter, genres.isNotEmpty() || s.genre != null, Modifier.weight(1f, false)) { genreMenu(genres, emptyList(), s.genre) { s.genre = it; s.first() } } }
                }
                if (canSearch && query.isNotEmpty()) SearchResults(query, anime, source.type)
                else if (anime != null) AnimePicks(m, s, anime) else TitlePicks(m, s, source)
            }
        }
    }
}

/** The bookmark opens the list of this library; a mixed one, or All, asks which. */
@Composable
private fun ListsButton(m: AppModel, anime: Boolean, type: String?) {
    val nav = LocalNavigator.current; val icon = if (m.storage?.myList.isNullOrEmpty() && m.anilist.planning.isEmpty()) R.drawable.ic_bookmark else R.drawable.ic_bookmark_fill
    if (anime) RoundButton(icon, "Anime lists") { nav.open(Page.AnimeLists) } else if (type == "movies") RoundButton(icon, "Movie list") { nav.open(Page.TitleList(true)) } else if (type == "tvshows") RoundButton(icon, "TV Show list") { nav.open(Page.TitleList(false)) }
    else MenuButton({ listOf(MenuItem("Anime lists", R.drawable.ic_edit_list) { nav.open(Page.AnimeLists) }, MenuItem("Movie list", R.drawable.ic_movies) { nav.open(Page.TitleList(true)) }, MenuItem("TV Show list", R.drawable.ic_show) { nav.open(Page.TitleList(false)) }) },
        Modifier.size(44.dp).semantics { contentDescription = "My lists" }) { Icon(icon, size = 24.dp, color = LocalPalette.current.accent) }
}

fun genreMenu(genres: List<String>, tags: List<String>, now: String?, pick: (String?) -> Unit): List<MenuPart> = buildList {
    add(MenuItem("Any category", checked = now == null) { pick(null) })
    for ((name, all) in listOf("Genres" to genres, "Tags" to tags)) if (all.isNotEmpty()) { add(MenuLine); add(MenuTitle(name)); all.forEach { g -> add(MenuItem(g, checked = g == now) { pick(g) }) } }
}
/** Any category, the popular genres and tags, then every one there is, to search. */
fun categoryMenu(m: AppModel, nav: Navigator, now: Category?, pick: (Category?) -> Unit): List<MenuPart> = buildList {
    val known = m.anilist.categories; val top = if (known.isEmpty()) Category.FEATURED else Category.FEATURED.filter { it in known }
    add(MenuItem("Any category", checked = now == null) { pick(null) })
    for (genre in listOf(true, false)) { add(MenuLine); add(MenuTitle(if (genre) "Genres" else "Tags")); top.filter { it.genre == genre }.forEach { c -> add(MenuItem(c.name, checked = c == now) { pick(c) }) } }
    add(MenuLine); add(MenuItem("All categories…", R.drawable.ic_search) { nav.sheet("Categories", "Close", Rise.Half) { padding, close -> AllCategories(m, padding) { pick(it); close() } } })
}
@Composable
private fun AllCategories(m: AppModel, padding: PaddingValues, pick: (Category) -> Unit) {
    val text = rememberTextFieldState(); LaunchedEffect(Unit) { m.anilist.loadCategories() }
    val all = m.anilist.categories.ifEmpty { Category.FEATURED }.filter { it.name.contains(text.text.trim(), true) }.sortedBy { it.name }; val p = LocalPalette.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        item { SearchBox(text, "Isekai, Romance, Ecchi…") }
        for (genre in listOf(true, false)) { val part = all.filter { it.genre == genre }; if (part.isNotEmpty()) {
            item { Txt(if (genre) "Genres" else "Tags", Modifier.padding(start = 16.dp, top = 22.dp, bottom = 6.dp), 15.sp, 600, p.secondary) }
            items(part, key = { it.id }) { c -> Column(Modifier.press { pick(c) }) { Txt(c.name, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)); Line(16) } }
        } }
    }
}

/** The search field under a page's title: 40 high. */
@Composable
fun SearchBox(state: TextFieldState, hint: String, inset: androidx.compose.ui.unit.Dp = 16.dp) = Row(Modifier.padding(horizontal = inset).fillMaxWidth().height(40.dp).clip(CircleShape).background(LocalPalette.current.card).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Icon(R.drawable.ic_search, size = 20.dp); Box(Modifier.weight(1f)) { Field(state, hint, action = ImeAction.Search, plain = true, search = true) }
    if (state.text.isNotEmpty()) Icon(R.drawable.ic_close, Modifier.press { state.edit { replace(0, length, "") } }, 20.dp, LocalPalette.current.secondary, "Clear")
}
@Composable
fun Line(start: Int) = Spacer(Modifier.padding(start = start.dp).fillMaxWidth().height(0.5.dp).background(LocalPalette.current.line))

@Composable
private fun Working(title: String, text: String) = Column(Modifier.padding(40.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) { Spinner(size = 24.dp); Txt(title, size = 17.sp, weight = 600, align = TextAlign.Center); if (text.isNotEmpty()) Txt(text, size = 15.sp, color = LocalPalette.current.secondary, align = TextAlign.Center) }
@Composable
private fun Footer(text: String) = Txt(text, Modifier.padding(horizontal = 16.dp), 11.sp, color = LocalPalette.current.secondary, align = TextAlign.Center)
@Composable
private fun Refreshing(on: Boolean) { if (on) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Spinner(size = 16.dp); Txt("Refreshing your picks…", size = 15.sp, color = LocalPalette.current.secondary) } }
private fun ago(at: Long) = if (at <= 0 || System.currentTimeMillis() - at < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar(Char::lowercase)

/** One pick; the next one slides in. */
@Composable
private fun Slide(key: Any, content: @Composable (Any) -> Unit) = AnimatedContent(key, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), transitionSpec = { (slideInHorizontally { it } + fadeIn()) togetherWith (slideOutHorizontally { -it } + fadeOut()) }, label = "pick") { content(it) }

@Composable
private fun AnimePicks(m: AppModel, s: ForYouState, l: AnimeLibrary) {
    val a = m.anilist; val nav = LocalNavigator.current; val picks = if (a.signedIn) a.picks(l, s.category) else emptyList(); val feed = a.feed(l, s.category); val c = s.category
    fun preload(at: Int) { if (a.feed(l, c)?.exhausted == false && at >= a.picks(l, c).size - 5) m.scope.launch { a.loadMore(l, c) } }
    @Composable fun again() = TextButton("Try again", { m.scope.launch { if (!a.loadedOnce || a.entries.isEmpty()) a.reload(); a.generate(l, c, true) } }, icon = R.drawable.ic_refresh)
    when {
        !a.signedIn -> Box(Modifier.padding(horizontal = 16.dp)) { AniListCard(l) }
        picks.isEmpty() && (a.signingIn || !a.loadedOnce) -> Working("Loading your list…", "")
        picks.isEmpty() && a.building(l, c) -> Working(c?.let { "Finding ${it.name} picks for you…" } ?: "Reading your AniList list…", if (m.settings.useOnDeviceAI && a.ai != null) "Comparing your favorites with on-device AI. This only runs when your list changes." else "Comparing your favorites with what fans recommend.")
        picks.isEmpty() && a.error(l, c) != null -> Empty("Couldn't build picks", R.drawable.ic_warning, a.error(l, c)!!) { again() }
        picks.isEmpty() -> Empty("No picks yet", R.drawable.ic_wand, if (c == null) "Rate a few shows on your list, then refresh." else "Nothing new in ${c.name} right now. Try another category.") { again() }
        else -> {
            Refreshing(s.refreshing)
            val at = s.index.coerceAtMost(picks.size - 1)
            LaunchedEffect(at, picks.size) { preload(at) }
            fun next() {
                val last = at >= a.picks(l, c).size - 1; if (last && a.loadingMore(l, c)) return   // a round that's about to arrive comes first
                if (last && a.feed(l, c)?.exhausted != false) s.first() else s.index = (at + 1).coerceAtMost(picks.size - 1)
            }
            val now = picks[at]
            Slide(now.media.id) { id -> (picks.firstOrNull { it.media.id == id } ?: remember(id) { now }).let { x -> AnimePick(m, x, at + 1 + s.handled, picks.size + s.handled, feed?.exhausted == false, ::next) { s.handled++; preload(at) } } }
            if (picks.size > 1) More(picks.size) { row -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(picks, key = { _, x -> x.media.id }) { n, x -> LaunchedEffect(Unit) { if (n >= picks.size - 3) preload(n) }; Box(Modifier.press { s.index = n }) { AnimeCard(x.media, row) } }
                if (a.loadingMore(l, c)) item { Box(Modifier.size(row, fit(140)), Alignment.Center) { Spinner(size = 24.dp) } }
            } }
            feed?.let { Footer("Built ${ago(it.at)} from ${if (it.ai) "fan recommendations, your tags and on-device AI" else "fan recommendations and your tags"}." + if (it.exhausted) " You've seen everything for now. Rate more shows for new picks." else " More picks load automatically as you go.") }
        }
    }
}

@Composable
private fun TitlePicks(m: AppModel, s: ForYouState, source: ServerLibrary.Source) {
    val d = m.discovery; val g = s.genre; val picks = d.visible(source.id, g)
    @Composable fun again() = TextButton("Try again", { m.scope.launch { d.build(source.id, null) } }, icon = R.drawable.ic_refresh)
    when {
        !d.hasKey -> Box(Modifier.padding(horizontal = 16.dp)) { TmdbKeyCard() }
        picks.isEmpty() && d.building(source.id, g) -> Working("Learning from ${source.name}…", d.step(source.id, g) ?: "Comparing what you finished on your server with what's out there.")
        picks.isEmpty() && d.error(source.id, g) != null -> Empty("Couldn't build picks", R.drawable.ic_warning, d.error(source.id, g)!!) { again() }
        picks.isEmpty() -> Empty("No picks yet", R.drawable.ic_wand, if (g == null) "Tap Try again to look for picks." else "Nothing new in $g right now.") { again() }
        else -> {
            Refreshing(s.refreshing)
            val at = s.index.coerceAtMost(picks.size - 1); val now = picks[at]
            Slide(now.title.id) { id -> (picks.firstOrNull { it.title.id == id } ?: remember(id) { now }).let { x -> TitlePickCard(m, x, at + 1 + s.handled, picks.size + s.handled, { s.index = if (at + 1 >= picks.size) 0 else at + 1 }) { s.handled++ } } }
            if (picks.size > 1) More(picks.size) { row -> LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { itemsIndexed(picks, key = { _, x -> x.title.id }) { n, x -> Box(Modifier.press { s.index = n }) { TitleCard(x.title, x.match, row) } } } }
            Footer("Built ${ago(d.builtAt(source.id))} from what you watched in ${source.name}, TMDB's also-liked lists. Nothing here is on your server yet.")
        }
    }
}
@Composable
private fun More(count: Int, row: @Composable (androidx.compose.ui.unit.Dp) -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { Txt("More picks", Modifier.padding(horizontal = 16.dp), 20.sp, 700); row(fit(96)) }

/** What both kinds of card have in common: cover and facts, why, chips, the text and six buttons on a tinted surface. */
@Composable
private fun PickFrame(tint: List<Color>, cover: @Composable () -> Unit, place: String, title: String, match: Int, facts: String, score: Double?, because: AnnotatedString?, chips: List<String>, text: String, buttons: List<GridButton>) {
    val p = LocalPalette.current; val behind = rememberLayerBackdrop()
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))) {
        // The card's own surface: what the glass buttons bend.
        Box(Modifier.matchParentSize().layerBackdrop(behind).background(p.card).background(Brush.verticalGradient(tint)))
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                cover()
                Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                    Txt(place, size = 12.sp, color = p.secondary); SelectionContainer { Txt(title, size = 20.sp, weight = 700, lines = 3, tight = true) }
                    Txt("$match% match", size = 17.sp, weight = 600, color = p.pink); Txt(facts, size = 12.sp, color = p.secondary); ScoreBadge(score)
                }
            }
            because?.let { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Icon(R.drawable.ic_heart_fill, size = 18.dp, color = p.pink); androidx.compose.foundation.text.BasicText(it, style = textStyle(15.sp)) } }
            if (chips.isNotEmpty()) Chips(chips)
            if (text.isNotEmpty()) SelectionContainer { Txt(text, size = 15.sp, color = p.secondary, lines = 6) }
            CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) behind else null) { ButtonGrid(buttons, Modifier.fillMaxWidth()) }
        }
    }
}
private fun because(verb: String, names: List<String>) = if (names.isEmpty()) null else buildAnnotatedString { append("Because you $verb "); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(names.joinToString(", ")) } }

@Composable
private fun AnimePick(m: AppModel, x: Pick, position: Int, total: Int, coming: Boolean, next: () -> Unit, handled: () -> Unit) {
    val a = m.anilist; val p = LocalPalette.current; val nav = LocalNavigator.current; val media = x.media; val title = a.title(media); val color = coverColor(media.coverImage?.color); var adding by remember { mutableStateOf(false) }; val match = a.match(media) ?: x.match
    PickFrame(
        listOf((color ?: p.accent).copy(alpha = 0.22f), Color.Transparent), { BigCover(media.cover, match, R.drawable.ic_tv, color ?: Color.Gray, Modifier.press { nav.titleSheet(title) }) { AnimeAge(media.id, media.idMal, it) } },
        if (coming) "Pick $position" else "Pick $position of $total", media.name(a.language), match, media.facts, media.averageScore?.let { it / 10.0 }, because("liked", x.because), x.highlights, media.plainDescription,
        listOf(
            GridButton("Plan to watch", R.drawable.ic_bookmark_fill, kind = ButtonKind.Vivid, enabled = !adding) { adding = true; m.scope.launch { if (a.plan(media)) handled(); adding = false } },
            GridButton("Details", R.drawable.ic_info) { nav.titleSheet(title) },
            GridButton("Not for me", R.drawable.ic_thumb_down, p.red) { handled(); a.turnDown(media) },
            // Only counts as handled when AniList saved it; else it stays.
            GridButton("Watched", R.drawable.ic_eye_fill) { m.scope.launch { if (a.complete(media)) handled() } },
            GridButton("More like this", R.drawable.ic_stacks) { nav.moreLikeSheet(title) }, GridButton("Another pick", R.drawable.ic_shuffle, onClick = next),
        ),
    )
}
@Composable
private fun TitlePickCard(m: AppModel, x: TitlePick, position: Int, total: Int, next: () -> Unit, handled: () -> Unit) {
    val p = LocalPalette.current; val nav = LocalNavigator.current; val t = x.title; val on = m.onList(t)
    PickFrame(
        listOf(p.accent.copy(alpha = 0.18f), p.pink.copy(alpha = 0.06f), Color.Transparent), { BigCover(t.posterURL, x.match, R.drawable.ic_movie, modifier = Modifier.press { nav.titleSheet(t) }) { TitleAge(t, it) } },
        "Pick $position of $total", t.title, x.match, t.facts, t.score, because("watched", x.because), x.highlights, t.overview,
        listOf(
            GridButton(if (on) "On My List" else "Add to My List", if (on) R.drawable.ic_bookmark_fill else R.drawable.ic_bookmark, kind = ButtonKind.Accent, strong = true) { m.scope.launch { m.toggleList(t); if (!on) handled() } },
            GridButton("Details", R.drawable.ic_info) { nav.titleSheet(t) },
            GridButton("Not for me", R.drawable.ic_thumb_down, p.red) { handled(); m.scope.launch { m.markNotForMe(t) } },
            GridButton("Already seen", R.drawable.ic_eye_fill) { handled(); m.scope.launch { m.markSeen(t) } },
            GridButton("More like this", R.drawable.ic_stacks) { nav.moreLikeSheet(t) }, GridButton("Another pick", R.drawable.ic_shuffle, onClick = next),
        ),
    )
}

// Search: any title by name, to plan it right away. Anime always comes from AniList once you're signed in, never twice.

private class Hit(val title: Title, val media: Media?)

@Composable
private fun SearchResults(query: String, anime: AnimeLibrary?, type: String?) {
    val m = App.model; val request = listOf(query, anime, type, m.anilist.signedIn); var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }; var done by remember { mutableStateOf<Any?>(null) }; var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        delay(350)   // while you type
        val films = if (anime != null) anime == AnimeLibrary.Movies else when (type) { "movies" -> true; "tvshows" -> false; else -> null }; val fromAniList = anime != null || m.anilist.signedIn; val lists = ArrayList<List<Hit>>(); var failed: String? = null
        if (anime == null && m.discovery.hasKey) for (tv in listOf(false, true)) if (films == null || films == !tv) try { lists += m.discovery.search(query, tv).filter { !(fromAniList && it.isAnime) }.map { Hit(it, null) } } catch (e: TmdbProblem) { failed = e.message }
        if (fromAniList) try { lists += m.anilist.search(query, films).map { Hit(m.anilist.title(it), it) } } catch (e: AniListProblem) { failed = e.message }
        // The best of each site in turn, so neither buries the other's.
        hits = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }; problem = failed.takeIf { lists.isEmpty() }; done = request
    }
    when {
        problem != null && done == request -> Empty("The search didn't answer", R.drawable.ic_warning, problem!!)
        done != request && hits.isEmpty() -> Loading()
        hits.isEmpty() -> Empty("No Results for “$query”", R.drawable.ic_search, "Check the spelling or try a new search.")
        else -> Column { hits.forEach { h -> androidx.compose.runtime.key(h.title.id) { SearchRow(m, h); Line(82) } } }
    }
}

@Composable
private fun SearchRow(m: AppModel, h: Hit) {
    val nav = LocalNavigator.current; val a = m.anilist; var full by remember { mutableStateOf<Title?>(null) }; var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (h.media == null) full = m.discovery.details(h.title) }   // TMDB's search leaves out what the match uses
    val t = full ?: h.title; m.library.revision; val own = h.media?.let(m.library.index::find) ?: m.library.index.find(t); val status = h.media?.let { a.entry(it.id)?.status }; val seen = h.media == null && m.storage?.seen.orEmpty().any { it.id == t.id }; val on = m.onList(t)
    fun open() { if (own != null) nav.open(Page.Details(own)) else nav.titleSheet(t) }
    val place = status?.let { if (it == "PLANNING") "Planned" else statusName(it) } ?: if (seen) "Already seen" else if (h.media == null && on) "On My List" else null
    val facts = h.media?.let { listOfNotNull(it.formatLabel, it.seasonLabel).joinToString(" · ") } ?: t.facts
    Row(Modifier.pressHold({ listOfNotNull(own?.let { MenuItem("Open on your server", R.drawable.ic_open_in) { nav.open(Page.Details(it)) } }, MenuItem("Details", R.drawable.ic_info) { nav.titleSheet(t) }, MenuItem("Already seen", R.drawable.ic_visibility) { m.scope.launch { m.markSeen(t) } }, MenuItem("Not for me", R.drawable.ic_thumb_down) { m.scope.launch { m.markNotForMe(t) } }) }, ::open).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        ListRow(h.media?.thumb ?: t.posterURL, h.media?.name(a.language) ?: t.title, listOfNotNull(place, facts).joinToString(" · "), if (t.isMovie) R.drawable.ic_movie else R.drawable.ic_tv, own == null, Modifier.weight(1f), false) {
            ScoreBadge(h.media?.averageScore?.let { it / 10.0 } ?: t.score); MatchBadge(h.media?.let(a::match) ?: own?.let(m.library::match) ?: full?.let(m.discovery::match)); TitleAge(t)
        }
        @Composable fun round(icon: Int, label: String, go: () -> Unit) = GlassButton(go, Modifier.size(28.dp).semantics { contentDescription = "$label: ${t.title}" }, enabled = !busy) { Icon(icon, size = 16.dp, color = LocalPalette.current.accent) }
        if (own != null) round(R.drawable.ic_play_arrow, "Open on your server", ::open) else if (status != null && status != "PLANNING") round(statusIcon(status), statusName(status)) { nav.titleSheet(t) } else if (seen) round(R.drawable.ic_visibility, "Already seen") { nav.titleSheet(t) }
        else round(if (on) R.drawable.ic_check else R.drawable.ic_add, if (h.media != null) (if (on) "Remove from Planning" else "Plan to watch") else if (on) "Remove from My List" else "Add to My List") { busy = true; m.scope.launch { m.toggleList(t); busy = false } }
    }
}
