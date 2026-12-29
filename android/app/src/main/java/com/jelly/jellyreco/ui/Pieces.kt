package com.jelly.jellyreco.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.data.UserData
import kotlinx.coroutines.launch
import java.util.Locale

/** A picture from the server, grey with a symbol until it's there. */
@Composable
fun Picture(url: String?, modifier: Modifier, symbol: Int = R.drawable.ic_movie, scale: ContentScale = ContentScale.Crop, align: Alignment = Alignment.Center) {
    var missing by remember(url) { mutableStateOf(url == null) }
    val p = LocalPalette.current
    Box(modifier.background(if (scale == ContentScale.Crop) p.empty else Color.Transparent), Alignment.Center) {
        if (missing) { if (scale == ContentScale.Crop) Icon(symbol, size = 24.dp, color = p.secondary) }
        else AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = scale, alignment = align, onError = { missing = true })
    }
}

@Composable
fun GlassIcon(icon: Int, tint: Color, modifier: Modifier = Modifier, label: String? = null) =
    Box(modifier.size(24.dp).background(tint, CircleShape), Alignment.Center) { Icon(icon, size = 14.dp, color = Color.White, label = label) }

@Composable
fun ProgressBar(value: Double, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(value.toFloat().coerceIn(0.02f, 1f)).background(LocalPalette.current.accent, CircleShape))
    }

/** In a list the iPhone gives a row's picture its own column: the number starts further right there, and the line under the row with it. */
val LocalListRow = androidx.compose.runtime.staticCompositionLocalOf { false }

/** "8.4/10" with a face: green from 7.5, orange from 6, else red. */
@Composable
fun ScoreBadge(score: Double?, list: Boolean = LocalListRow.current) {
    val s = score?.let { Math.round(it * 10).toInt() }?.takeIf { it > 0 } ?: return
    val p = LocalPalette.current
    val c = if (s >= 75) p.green else if (s >= 60) p.orange else p.red
    Row(horizontalArrangement = Arrangement.spacedBy(if (list) 16.7.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(if (list) Modifier.width(21.dp) else Modifier, Alignment.Center) { Icon(if (s >= 75) R.drawable.ic_face_great else if (s >= 60) R.drawable.ic_face_good else R.drawable.ic_face_meh, size = 15.dp, color = c) }
        Txt("%.1f/10".format(Locale.ROOT, s / 10.0), size = 12.sp, weight = 600, color = c, lines = 1)
    }
}

@Composable
fun Ratings(i: Item) {
    ScoreBadge(i.score)
    i.critic?.takeIf { it > 0 }?.let {
        val c = if (it >= 60) LocalPalette.current.green else LocalPalette.current.orange
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { Icon(R.drawable.ic_leaf, size = 14.dp, color = c); Txt("${it.toInt()}%", size = 12.sp, weight = 600, color = c) }
    }
}

@Composable
fun Chip(text: String, color: Color = LocalPalette.current.accent, onClick: (() -> Unit)? = null) =
    Txt(text, (if (onClick != null) Modifier.press(onClick = onClick) else Modifier).background(color.copy(alpha = 0.15f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp), 12.sp, 500, color, 1)

/** Press for one thing, press and hold for the menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.pressHold(menu: () -> List<MenuPart>, onClick: () -> Unit): Modifier {
    val overlays = LocalOverlays.current
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    var at by remember { mutableStateOf(Rect.Zero) }
    val now by rememberUpdatedState(menu)
    val picture = androidx.compose.ui.graphics.rememberGraphicsLayer()
    return this.onGloballyPositioned { at = it.boundsInRoot() }.graphicsLayer { val s = if (down) 0.97f else 1f; scaleX = s; scaleY = s }
        .drawWithContent { if (overlays.menu?.lifted === picture) picture.record { this@drawWithContent.drawContent() }; drawContent() }
        .combinedClickable(source, null, role = Role.Button, onLongClick = { overlays.menu = Menu(at, now(), picture) }, onClick = onClick)
}

/** The menu behind press and hold, the same on every cover. */
@Composable
fun itemMenu(i: Item): () -> List<MenuPart> {
    val context = LocalContext.current; val nav = LocalNavigator.current; val m = App.model
    return {
        buildList {
            if (i.playable || i.type == "Series" || i.type == "Season") {
                add(MenuItem("Play", R.drawable.ic_play_arrow) { m.play(context, i) })
                if ((m.data(i)?.position ?: 0) > 0) add(MenuItem("Play from beginning", R.drawable.ic_replay) { m.play(context, i, 0.0) })
            }
            if ((i.type == "Episode" || i.type == "Season") && i.seriesId != null) add(MenuItem("Go to show", R.drawable.ic_tv) {
                m.scope.launch { try { m.client?.item(i.seriesId)?.let { nav.open(Page.Details(it)) } } catch (_: ServerProblem) {} }
            })
            add(MenuItem("Details", R.drawable.ic_info) { nav.open(Page.Details(i)) })
            add(if (m.played(i)) MenuItem("Mark as unwatched", R.drawable.ic_visibility_off) { m.scope.launch { m.togglePlayed(i) } } else MenuItem("Mark as watched", R.drawable.ic_check_circle) { m.scope.launch { m.togglePlayed(i) } })
            add(if (m.favourite(i)) MenuItem("Remove from favourites", R.drawable.ic_heart_minus) { m.scope.launch { m.toggleFavourite(i) } } else MenuItem("Add to favourites", R.drawable.ic_heart) { m.scope.launch { m.toggleFavourite(i) } })
            if (i.type in setOf("Movie", "Series", "Season", "Episode", "Video")) add(if (m.onList(i)) MenuItem("Remove from My List", R.drawable.ic_bookmark_off) { m.toggleList(i) } else MenuItem("Add to My List", R.drawable.ic_bookmark) { m.toggleList(i) })
            if (i.type == "Movie" || i.type == "Series") add(MenuItem("More like this", R.drawable.ic_stacks) { nav.sheet("Like ${i.name}", rise = Rise.Half) { padding, _ -> MoreLikeThis(i, padding) } })
        }
    }
}

/** Unwatched titles on your server like this one, best match first. */
@Composable
private fun MoreLikeThis(i: Item, padding: PaddingValues) {
    val m = App.model; var all by remember { mutableStateOf<List<Item>?>(null) }; androidx.compose.runtime.LaunchedEffect(Unit) { all = m.library.moreLike(i) }; val list = all
    if (list == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Spinner() } else if (list.isEmpty()) Box(Modifier.padding(padding)) { Empty("Nothing similar yet", R.drawable.ic_stacks, "Nothing unwatched in your library is close to ${i.name}.") }
    else androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Adaptive(fit(104)), Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(list.size, key = { list[it].id }) { n -> Box(Modifier.fillMaxWidth(), Alignment.TopCenter) { PosterCard(list[n], fit(104)) } }
    }
}

/** A tall cover: age top left, watched or the number of episodes left top right, progress at the bottom, title below. */
@Composable
fun PosterCard(i: Item, width: Dp) {
    val m = App.model; val s = m.settings; val p = LocalPalette.current; val nav = LocalNavigator.current
    val d = m.data(i)
    Column(Modifier.width(width).pressHold(itemMenu(i)) { nav.open(Page.Details(i)) }, Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(width, width * 1.5f).clip(RoundedCornerShape(10.dp))) {
            Picture(m.client?.poster(i, (width.value * 3).toInt()), Modifier.fillMaxSize(), if (i.type == "Series") R.drawable.ic_tv else R.drawable.ic_movie)
            Row(Modifier.align(Alignment.TopStart).padding(5.dp), Arrangement.spacedBy(4.dp)) {
                m.library.age(i)?.let { AgeBubble(it) }
                if (s.showFavoriteIndicator && d?.favourite == true) GlassIcon(R.drawable.ic_heart_fill, p.pinkGlass.copy(alpha = 0.75f), label = "Favourite")
            }
            if (s.showRatingBadges) m.library.match(i)?.let { MatchBubble(it, Modifier.align(Alignment.BottomStart).padding(5.dp)) }
            Indicator(i, d, Modifier.align(Alignment.TopEnd).padding(5.dp))
            d?.percent?.takeIf { s.showProgressIndicator && it > 0 && it < 100 && !d.played }?.let { ProgressBar(it / 100, Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 7.dp)) }
        }
        if (s.showPosterLabels) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt(if (i.type == "Episode") i.seriesName ?: i.name else i.name, size = 12.sp, weight = 600, lines = 2)
            Txt(if (i.type == "Episode") i.episodeLabel.orEmpty() else i.year?.toString().orEmpty(), size = 11.sp, color = p.secondary, lines = 1)
        }
    }
}

@Composable
private fun Indicator(i: Item, d: UserData?, modifier: Modifier) {
    val s = App.model.settings
    if (s.showPlayedIndicator && d?.played == true) GlassIcon(R.drawable.ic_check, LocalPalette.current.accent.copy(alpha = 0.75f), modifier, "Watched")
    else if (s.showUnplayedIndicator && (i.type == "Series" || i.type == "Season")) d?.unplayed?.takeIf { it > 0 }?.let { AgeBubble("$it", modifier) }
}

/** A wide still (Continue Watching, Next Up). */
@Composable
fun LandscapeCard(i: Item, width: Dp, onClick: () -> Unit) {
    val m = App.model; val p = LocalPalette.current; val d = m.data(i)
    Column(Modifier.width(width).pressHold(itemMenu(i), onClick), Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(width, width * 9f / 16f).clip(RoundedCornerShape(14.dp))) {
            Picture(m.client?.landscape(i, (width.value * 3).toInt()), Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.55f))))
            if (d?.played == true) GlassIcon(R.drawable.ic_check, p.accent.copy(alpha = 0.75f), Modifier.align(Alignment.TopEnd).padding(6.dp), "Watched")
            if (m.settings.showRatingBadges) m.library.match(i)?.let { MatchBubble(it, Modifier.align(Alignment.TopStart).padding(6.dp)) }
            Column(Modifier.align(Alignment.BottomStart).padding(10.dp), Arrangement.spacedBy(5.dp)) {
                if (i.ticks != null && d != null && d.position > 0) Txt("${Fmt.runtime(maxOf(0, i.ticks - d.position) / 1e7)} left", size = 11.sp, weight = 600, color = Color.White.copy(alpha = 0.9f))
                d?.percent?.takeIf { it > 0 && it < 100 }?.let { ProgressBar(it / 100) }
            }
        }
        Txt(if (i.type == "Episode") i.seriesName ?: i.name else i.name, size = 15.sp, weight = 600, lines = 1)
        Txt(if (i.type == "Episode") listOfNotNull(i.episodeLabel, i.name.ifEmpty { null }).joinToString(" · ") else i.subtitle, size = 12.sp, color = p.secondary, lines = 1)
    }
}

@Composable
fun Heading(text: String, trailing: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Txt(text, Modifier.weight(1f), 20.sp, 700); trailing() }

@Composable
fun Shelf(title: String, items: List<Item>, landscape: Boolean = false, playOnTap: Boolean = false, seeAll: Page? = null) {
    if (items.isEmpty()) return
    val nav = LocalNavigator.current; val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading(title) { seeAll?.let { to -> Txt("See all", Modifier.press { nav.open(to) }.padding(vertical = 4.dp), 15.sp, 600, LocalPalette.current.accent) } }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(items, key = { n, i -> "${i.id}$n" }) { _, i ->
                if (landscape) LandscapeCard(i, fit(240)) { if (playOnTap) App.model.play(context, i) else nav.open(Page.Details(i)) } else PosterCard(i, fit(112))
            }
        }
    }
}

/** A round face, or a person where there's no picture. */
@Composable
fun Face(url: String?, size: Dp) = Picture(url, Modifier.size(size).clip(CircleShape), R.drawable.ic_person)

@Composable
fun PersonCard(id: String, name: String, picture: String?, below: String? = null) {
    val nav = LocalNavigator.current
    Column(Modifier.width(fit(86)).press { nav.open(Page.Person(id, name)) }, Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Face(picture, fit(76))
        Txt(name, size = 12.sp, weight = 600, lines = 2, align = TextAlign.Center)
        below?.let { Txt(it, size = 11.sp, color = LocalPalette.current.secondary, lines = 1) }
    }
}

/** A big symbol, a title and a line: nothing here, or no answer. */
@Composable
fun Empty(title: String, icon: Int, text: String = "", action: @Composable () -> Unit = {}) = Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
    val p = LocalPalette.current
    Icon(icon, size = 48.dp, color = p.secondary); Txt(title, size = 20.sp, weight = 700, align = TextAlign.Center)
    if (text.isNotEmpty()) Txt(text, size = 15.sp, color = p.secondary, align = TextAlign.Center)
    action()
}

@Composable fun Loading() = Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { Spinner() }

/** A round glass button at the top of a page. */
@Composable
fun RoundButton(icon: Int, label: String, color: Color = LocalPalette.current.accent, on: Boolean? = null, onClick: () -> Unit) =
    GlassButton(onClick, Modifier.size(44.dp).semantics { contentDescription = label; on?.let { selected = it } }) { Icon(icon, size = 24.dp, color = color) }

/** A button that opens a menu under itself. */
@Composable
fun MenuButton(parts: () -> List<MenuPart>, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val overlays = LocalOverlays.current
    var at by remember { mutableStateOf(Rect.Zero) }
    GlassButton({ overlays.menu = Menu(at, parts()) }, modifier.onGloballyPositioned { at = it.boundsInRoot() }, enabled = enabled, content = content)
}

@Composable
fun Dropdown(text: String, icon: Int? = null, enabled: Boolean = true, modifier: Modifier = Modifier, count: Int? = null, parts: () -> List<MenuPart>) = MenuButton(parts, modifier, enabled) {
    val c = LocalPalette.current.accent
    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        icon?.let { Icon(it, Modifier.height(18.dp), 18.dp, c) }
        Txt(text, Modifier.weight(1f, false), 15.sp, 600, c, 1)
        count?.let { Txt("($it)", size = 15.sp, weight = 600, color = c, lines = 1) }   // never cut off: the text gives way first
        Box(Modifier.size(11.dp, 18.dp), Alignment.Center) { Icon(R.drawable.ic_expand_more, Modifier.requiredSize(20.dp), 20.dp, c) }   // as wide as the arrow itself
    }
}

/** Pull down to read again. */
@Composable
fun Refreshable(refresh: suspend () -> Unit, top: Dp, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val far = with(LocalDensity.current) { 80.dp.toPx() }
    val pull = remember { Animatable(0f) }
    var busy by remember { mutableStateOf(false) }
    val now by rememberUpdatedState(refresh)
    val touch = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (busy || available.y >= 0 || pull.value <= 0) return Offset.Zero
                val take = maxOf(available.y, -pull.value * 2)
                scope.launch { pull.snapTo((pull.value + take / 2).coerceAtLeast(0f)) }
                return Offset(0f, take)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (busy || available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
                scope.launch { pull.snapTo((pull.value + available.y / 2).coerceAtMost(far * 1.4f)) }
                return available
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (busy || pull.value <= 0) return Velocity.Zero
                if (pull.value >= far) { busy = true; scope.launch { pull.animateTo(far * 0.8f); try { now() } finally { busy = false; pull.animateTo(0f) } } } else pull.animateTo(0f)
                return available
            }
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(touch)) {
        Box(Modifier.fillMaxSize().offset { IntOffset(0, pull.value.toInt()) }, content = content)
        if (pull.value > 4f || busy) Box(Modifier.align(Alignment.TopCenter).padding(top = top).graphicsLayer { alpha = (pull.value / far).coerceIn(0f, 1f) }) { Spinner(size = 28.dp) }
    }
}

/** Side by side while there's room, else on the next line. */
@Composable
fun Bar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp, Alignment.End), Alignment.CenterVertically, content)
