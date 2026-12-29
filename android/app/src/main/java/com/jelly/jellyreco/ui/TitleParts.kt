package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.lists.Title
import com.jelly.jellyreco.lists.Tmdb
import com.jelly.jellyreco.lists.TmdbProblem
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** AniList's cover colours ("#e4a15d"). */
fun coverColor(hex: String?): Color? = hex?.let { runCatching { Color(it.toColorInt()) }.getOrNull() }

/** The age on a cover: anime from Kitsu, films and shows from TMDB, looked up as it appears. */
@Composable
fun TitleAge(t: Title, modifier: Modifier = Modifier) = if (t.isAniList) AnimeAge(t.sourceId, null, modifier) else {
    val d = App.model.discovery; LaunchedEffect(t.id) { d.askAge(t) }
    d.age(t)?.let(com.jelly.jellyreco.data.Rules::age)?.let { AgeBubble(it, modifier) }; Unit
}
@Composable
fun AnimeAge(id: Int, mal: Int?, modifier: Modifier = Modifier) { val a = App.model.anilist.ages; LaunchedEffect(id) { a.ask(id, mal) }; a.label(id)?.let { AgeBubble(it, modifier) } }

/** The wand and the pink bubble of a list's row. */
@Composable
fun MatchBadge(value: Int?) { if (value != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) { Icon(R.drawable.ic_wand, size = 14.dp, color = LocalPalette.current.pink); MatchBubble(value) } }

/** A cover of a title you don't have. */
@Composable
fun TitleCard(t: Title, match: Int?, width: Dp) = Column(Modifier.width(width), Arrangement.spacedBy(6.dp)) {
    Box(Modifier.size(width, width * 1.5f).clip(RoundedCornerShape(10.dp))) {
        Picture(t.posterURL, Modifier.fillMaxSize(), if (t.isMovie) R.drawable.ic_movie else R.drawable.ic_tv)
        match?.let { MatchBubble(it, Modifier.align(Alignment.BottomStart).padding(5.dp)) }; TitleAge(t, Modifier.align(Alignment.TopStart).padding(5.dp))
    }
    Txt(t.title, size = 12.sp, weight = 600, lines = 2); Txt(t.year?.toString().orEmpty(), size = 11.sp, color = LocalPalette.current.secondary, lines = 1)
}

/** An anime's cover: match, age, the list it's on, and its score. */
@Composable
fun AnimeCard(x: Media, width: Dp) {
    val a = App.model.anilist
    Column(Modifier.width(width), Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(width, width * 1.45f).clip(RoundedCornerShape(8.dp)).background((coverColor(x.coverImage?.color) ?: Color.Gray).copy(alpha = 0.25f))) {
            Picture(x.cover, Modifier.fillMaxSize(), R.drawable.ic_tv)
            a.match(x)?.let { MatchBubble(it, Modifier.align(Alignment.BottomStart).padding(5.dp)) }; AnimeAge(x.id, x.idMal, Modifier.align(Alignment.TopStart).padding(5.dp))
            a.entry(x.id)?.let { e -> Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(26.dp).background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)), Alignment.Center) { Icon(statusIcon(e.status), size = 14.dp, color = Color.White, label = statusName(e.status)) } }
        }
        Txt(x.name(a.language), size = 12.sp, weight = 600, lines = 2); ScoreBadge(x.averageScore?.let { it / 10.0 })
    }
}

val STATUSES = listOf("CURRENT", "PLANNING", "COMPLETED", "REPEATING", "PAUSED", "DROPPED")
fun statusName(s: String) = when (s) { "CURRENT" -> "Watching"; "PLANNING" -> "Planning"; "COMPLETED" -> "Completed"; "REPEATING" -> "Rewatching"; "PAUSED" -> "Paused"; else -> "Dropped" }
fun statusIcon(s: String) = when (s) { "CURRENT" -> R.drawable.ic_play_circle; "PLANNING" -> R.drawable.ic_bookmark; "COMPLETED" -> R.drawable.ic_check_circle_fill; "REPEATING" -> R.drawable.ic_repeat; "PAUSED" -> R.drawable.ic_pause_circle; else -> R.drawable.ic_cancel }

/** The iPhone's list row: cover, title, one line of facts, then score, match and age. */
@Composable
fun ListRow(picture: String?, title: String, facts: String, symbol: Int, missing: Boolean, modifier: Modifier = Modifier, chevron: Boolean = true, badges: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(vertical = 2.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    val p = LocalPalette.current
    Picture(picture, Modifier.size(fit(54), fit(78)).clip(RoundedCornerShape(6.dp)), symbol)
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Txt(title, size = 15.sp, weight = 600, lines = 2); Txt(facts, size = 12.sp, color = p.secondary, lines = 1)
        androidx.compose.runtime.CompositionLocalProvider(LocalListRow provides true) { Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, content = badges) }
    }
    if (missing) Icon(R.drawable.ic_cloud_download, size = 18.dp, color = p.secondary, label = "Not on your server yet")
    if (chevron) Icon(R.drawable.ic_chevron_right, size = 18.dp, color = p.secondary.copy(alpha = p.secondary.alpha * 0.5f))
}

class Swipe(val text: String, val icon: Int, val color: Color, val go: () -> Unit)

/** Swipe a row left (or right): a bit shows its button, all the way does it at once. `more`: further buttons beside `left`'s. */
@Composable
fun Swipeable(left: Swipe? = null, right: Swipe? = null, more: List<Swipe> = emptyList(), on: Color = LocalPalette.current.page, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope(); val x = remember { Animatable(0f) }; var width by remember { mutableStateOf(1) }; val one = with(LocalDensity.current) { 80.dp.toPx() }
    val lefts by rememberUpdatedState(listOfNotNull(left) + more); val rights by rememberUpdatedState(listOfNotNull(right))
    val drag = rememberDraggableState { d -> scope.launch { x.snapTo((x.value + d).coerceIn(if (lefts.isEmpty()) 0f else -width.toFloat(), if (rights.isEmpty()) 0f else width.toFloat())) } }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }.clipToBounds()) {
        val all = if (x.value < 0) lefts else if (x.value > 0) rights else emptyList()
        // The first one is at the edge, and it's the one a full swipe does.
        if (all.isNotEmpty()) Row(Modifier.matchParentSize().background((if (x.value < 0) all.last() else all.first()).color), if (x.value < 0) Arrangement.End else Arrangement.Start, Alignment.CenterVertically) {
            (if (x.value < 0) all.reversed() else all).forEach { s ->
                Column(Modifier.width(80.dp).fillMaxHeight().background(s.color).press { scope.launch { x.animateTo(0f) }; s.go() }, Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(s.icon, size = 22.dp, color = Color.White); Txt(s.text, size = 12.sp, weight = 600, color = Color.White, lines = 1) }
            }
        }
        Box(Modifier.offset { IntOffset(x.value.roundToInt(), 0) }.background(on).draggable(drag, Orientation.Horizontal, onDragStopped = { v ->
            val now = x.value; val side = if (now < 0) lefts else rights; val open = one * side.size
            if (side.isNotEmpty() && abs(now) > maxOf(width * 0.55f, open * 1.15f)) { x.animateTo(if (now < 0) -width.toFloat() else width.toFloat()); side.first().go(); x.snapTo(0f) }
            else if (side.isNotEmpty() && (abs(now) > one * 0.6f || abs(v) > 1200 && now * v > 0) && now * v > -1200) x.animateTo(if (now < 0) -open else open) else x.animateTo(0f)
        })) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(all: List<String>, color: Color = LocalPalette.current.accent) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { all.forEach { Chip(it, color) } }

/** The big cover (120 × 180) with its bubbles and shadow, the same everywhere. */
@Composable
fun BigCover(url: String?, match: Int?, symbol: Int, tint: Color? = null, modifier: Modifier = Modifier, age: @Composable (Modifier) -> Unit) = Box(modifier.shadow(8.dp, RoundedCornerShape(12.dp)).size(fit(120), fit(180)).clip(RoundedCornerShape(12.dp)).background(tint?.copy(alpha = 0.25f) ?: LocalPalette.current.card)) {
    Picture(url, Modifier.fillMaxSize(), symbol); age(Modifier.align(Alignment.TopStart).padding(6.dp)); match?.let { MatchBubble(it, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
}

/** Details of a title that isn't on your server. */
fun Navigator.titleSheet(first: Title) = sheet(null) { padding, close -> TitleDetails(first, padding, close) }
fun Navigator.moreLikeSheet(t: Title) = sheet("Like ${t.title}", rise = Rise.Half) { padding, _ -> MoreLike(t, padding) }

@Composable
private fun TitleDetails(first: Title, padding: androidx.compose.foundation.layout.PaddingValues, close: () -> Unit) {
    val m = App.model; val p = LocalPalette.current; val nav = LocalNavigator.current; val context = LocalContext.current
    var t by remember { mutableStateOf(first) }; var media by remember { mutableStateOf<Media?>(null) }; var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { t = m.discovery.details(first); if (first.isAniList) media = m.anilist.media(first.sourceId); loaded = true }
    val match = if (t.isAniList) media?.let(m.anilist::match) else if (loaded) m.discovery.match(t) else null
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(16.dp)) {
        Box(Modifier.fillMaxWidth().height(270.dp)) {
            Picture(t.backdropURL ?: t.posterURL, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.5f to Color.Transparent, 1f to p.page)))
            Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp), Alignment.Bottom) {
                BigCover(t.posterURL, match, if (t.isMovie) R.drawable.ic_movie else R.drawable.ic_tv) { TitleAge(t, it) }
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    SelectionContainer { Txt(t.title, size = 20.sp, weight = 700, lines = 3, tight = true) }
                    t.originalTitle?.takeIf { it != t.title }?.let { SelectionContainer { Txt(it, size = 12.sp, color = p.secondary) } }
                    Txt(t.facts, size = 12.sp, color = p.secondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { ScoreBadge(t.score); MatchBadge(match); TitleAge(t) }
                }
            }
        }
        val side = Modifier.padding(horizontal = 16.dp)
        Row(side, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(R.drawable.ic_cloud_download, size = 16.dp, color = p.secondary); Txt(if (t.isAniList && m.anilist.entry(t.sourceId) == null) "Not on your server or your AniList list" else "Not on your server", size = 12.sp, weight = 600, color = p.secondary)
        }
        val on = m.onList(t)
        ButtonGrid(listOf(
            GridButton(if (on) "On My List" else "Add to My List", if (on) R.drawable.ic_bookmark_fill else R.drawable.ic_bookmark, kind = ButtonKind.Accent, strong = true) { m.scope.launch { m.toggleList(t) } },
            GridButton("More like this", R.drawable.ic_stacks) { nav.moreLikeSheet(t) },
        ), side.fillMaxWidth())
        if (t.overview.isNotEmpty()) SelectionContainer(side) { Txt(t.overview, size = 15.sp, color = p.secondary) }
        if (t.genres.isNotEmpty()) Box(side) { Chips(t.genres) }
        if (t.tags.isNotEmpty()) Box(side) { Chips(t.tags.take(12), Color.Gray) }
        Row(side, Arrangement.spacedBy(10.dp)) {
            TextButton(t.site, { openLink(context, t.webUrl) }, icon = R.drawable.ic_compass)
            t.imdbId?.let { TextButton("IMDb", { openLink(context, "https://www.imdb.com/title/$it/") }, icon = R.drawable.ic_compass) }
        }
        Row(side, Arrangement.spacedBy(10.dp)) {
            TextButton("Already seen", { m.scope.launch { m.markSeen(t) }; close() })
            TextButton("Not for me", { m.scope.launch { m.markNotForMe(t) }; close() })
        }
    }
}

@Composable
private fun MoreLike(t: Title, padding: androidx.compose.foundation.layout.PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; var all by remember { mutableStateOf<List<Title>?>(null) }
    LaunchedEffect(Unit) { all = m.discovery.moreLike(t) }
    val list = all
    if (list == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Spinner() }
    else if (list.isEmpty()) Box(Modifier.padding(padding)) { Empty("Nothing new", R.drawable.ic_stacks, "Everything like ${t.title} is already on your server${if (t.isAniList) ", on your AniList list" else ""} or hidden.") }
    else LazyVerticalGrid(GridCells.Adaptive(fit(104)), Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(list, key = { it.id }) { x -> Box(Modifier.fillMaxWidth(), Alignment.TopCenter) { Column(Modifier.press { nav.titleSheet(x) }, Arrangement.spacedBy(4.dp)) {
            // TMDB's rows come without the keywords the match uses: each is looked up once when it appears.
            var full by remember(x.id) { mutableStateOf<Title?>(null) }; var media by remember(x.id) { mutableStateOf<Media?>(null) }
            LaunchedEffect(x.id) { if (x.isAniList) media = m.anilist.media(x.sourceId) else full = m.discovery.details(x) }
            TitleCard(full ?: x, if (x.isAniList) media?.let(m.anilist::match) else full?.let(m.discovery::match), fit(104)); ScoreBadge((full ?: x).score)
        } } }
    }
}

/** What TMDB asks for: its logo and this sentence (Settings, About). */
@Composable
fun TmdbNotice(modifier: Modifier = Modifier) = Row(modifier, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    Icon(R.drawable.tmdb, size = 40.dp, label = "TMDB"); Txt("This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB.", size = 13.sp)
}

@Composable
private fun InfoCard(icon: Int, title: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(LocalPalette.current.card).padding(16.dp), Arrangement.spacedBy(14.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, size = 24.dp); Txt(title, size = 20.sp, weight = 700) }
    content()
}
@Composable
fun InputBox(content: @Composable () -> Unit) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalPalette.current.text.copy(alpha = 0.08f))) { content() }

/** Shown until a TMDB key is added. */
@Composable
fun TmdbKeyCard() = InfoCard(R.drawable.ic_wand, "Connect TMDB") {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val focus = LocalFocusManager.current; val key = rememberTextFieldState(); var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }
    fun save() {
        if (busy || key.text.isBlank()) return
        busy = true; problem = null; focus.clearFocus(); val typed = key.text.filterNot(Char::isWhitespace).trim('"', '\'').toString()
        m.scope.launch { try { Tmdb(typed).check(); m.changeTmdbKey(typed) } catch (e: TmdbProblem) { problem = e.message } finally { busy = false } }
    }
    Txt("For You finds new movies, shows and anime on TMDB, based on what you watched on your server, and never suggests anything you already have. It needs a free TMDB API key (once).", size = 15.sp, color = p.secondary)
    Txt("1. Sign up at themoviedb.org\n2. Settings → API → create a key (Developer, personal use)\n3. Copy the \"API Read Access Token\" (or the API key) and paste it here", size = 13.sp)
    TextButton("Open TMDB API settings", { openLink(context, "https://www.themoviedb.org/settings/api") }, icon = R.drawable.ic_compass)
    InputBox { Field(key, "TMDB API key or read access token", secret = true, action = ImeAction.Done, onDone = ::save) }
    problem?.let { Txt(it, size = 13.sp, color = p.red) }
    TextButton("Save and find picks", ::save, Modifier.fillMaxWidth(), ButtonKind.Accent, !busy && key.text.isNotBlank(), large = true, busy = busy)
    Txt("Saved in your account's private JellyReco storage on your server, so your other devices have it too.", size = 11.sp, color = p.secondary)
}

/** Your AniList client ID and "Log in with AniList", or a pasted token. */
@Composable
fun AniListLogin() {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val focus = LocalFocusManager.current
    val id = rememberTextFieldState(m.settings.anilistClientId); val token = rememberTextFieldState(); var problem by remember { mutableStateOf<String?>(null) }; val busy = m.anilist.signingIn
    fun go() {
        focus.clearFocus(); val typed = id.text.filter(Char::isDigit).toString(); val page = m.anilist.loginPage(typed)
        if (page == null) problem = "That isn't an AniList client ID (it's a number)." else { problem = null; m.settings.anilistClientId = typed; openLink(context, "$page") }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        InputBox { Field(id, "AniList client ID", type = KeyboardType.Number, action = ImeAction.Done, onDone = ::go) }
        TextButton("Log in with AniList", ::go, Modifier.fillMaxWidth(), ButtonKind.Accent, id.text.isNotBlank() && !busy, large = true, busy = busy)
        InputBox { Field(token, "Or paste an AniList access token", secret = true, action = ImeAction.Done) }
        if (token.text.isNotEmpty()) TextButton("Use token", { focus.clearFocus(); val t = "${token.text}"; token.edit { replace(0, length, "") }; m.scope.launch { m.anilist.logIn(t) } })
        problem?.let { Txt(it, size = 13.sp, color = p.red) }
    }
}
@Composable
fun AniListCard(library: AnimeLibrary) = InfoCard(R.drawable.ic_tv, "Connect AniList") {
    val p = LocalPalette.current; val context = LocalContext.current
    Txt("${if (library == AnimeLibrary.Movies) "Anime Movies" else "Anime"} picks come from your AniList list, the same way as in AniReco, and never include anything already on your server. Add to My List puts a show on your AniList Planning list, Not for me goes to a private \"Not for me\" list on AniList, Watched marks it Completed.", size = 15.sp, color = p.secondary)
    Txt("1. On AniList: Settings → Developer → Create New Client\n2. Redirect URL: jellyreco://auth\n3. Paste the client ID here and log in", size = 13.sp)
    TextButton("Open AniList developer settings", { openLink(context, "https://anilist.co/settings/developer") }, icon = R.drawable.ic_compass)
    AniListLogin()
    Txt("The login is kept encrypted on this phone, for this Jellyfin account only. The client ID is saved with your settings, so your other devices have it too.", size = 11.sp, color = p.secondary)
}
