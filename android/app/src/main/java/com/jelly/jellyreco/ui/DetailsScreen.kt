package com.jelly.jellyreco.ui

import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.player.MediaStream
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private class Details(val item: Item) {
    var full by mutableStateOf<Item?>(null)
    var seasons by mutableStateOf<List<Item>>(emptyList())
    var season by mutableStateOf<String?>(null)
    var episodes by mutableStateOf<List<Item>>(emptyList())
    var episodesLoading by mutableStateOf(false)
    var nextUp by mutableStateOf<Item?>(null)
    var similar by mutableStateOf<List<Item>>(emptyList())
    var extras by mutableStateOf<List<Item>>(emptyList())
    var children by mutableStateOf<List<Item>>(emptyList())
    var version by mutableIntStateOf(0)
    var audio by mutableStateOf<Int?>(null)
    var subtitle by mutableStateOf<Int?>(null)
    private var loadedFor = -1
    private var episodesOf: String? = null
    val now get() = full ?: item

    suspend fun load(m: AppModel) {
        val c = m.client ?: return
        val at = m.version
        if (loadedFor == at) return
        val i = try { c.item(item.id) } catch (e: ServerProblem) { m.report(e); return }
        full = i
        suspend fun or(old: List<Item>, get: suspend () -> List<Item>) = try { get() } catch (_: ServerProblem) { old }
        val missing = m.user?.config?.displayMissingEpisodes ?: false
        when (i.type) {
            "Series" -> coroutineScope {
                val s = async { or(seasons) { c.seasons(i.id) } }; val n = async { m.seriesStart(i.id) }
                seasons = Rules.specialsLast(s.await().filter { missing || it.location != "Virtual" })
                nextUp = n.await()
                if (season == null) season = Rules.openingSeason(seasons, nextUp, m::played)
                // Nothing started yet: Play starts the first season, not a special.
                if (nextUp == null) nextUp = or(emptyList()) { c.episodes(i.id, seasons.firstOrNull { !it.isSpecialsSeason }?.id, limit = 1) }.firstOrNull()
                loadEpisodes(m, true)
            }
            "Season" -> { season = i.id; loadEpisodes(m, true); nextUp = Rules.rewatching(episodes) ?: episodes.firstOrNull { !m.played(it) } ?: episodes.firstOrNull() }
            "BoxSet", "Folder", "Playlist" -> children = or(children) {
                c.items(Query(parent = i.id, recursive = false, sort = if (i.type == "Playlist") emptyList() else listOf("ProductionYear", "PremiereDate", "SortName"), limit = 500)).items
            }
        }
        if (i.type in setOf("Movie", "Series", "Episode")) {
            if (extras.isEmpty()) extras = or(extras) { c.extras(i.id) }
            similar = (if (similar.isEmpty()) or(similar) { m.library.moreLike(i).take(16) } else similar.filter { !m.played(it) })
        }
        loadedFor = at
    }

    /** Only the season chosen last counts, however slowly an older answer comes in. */
    suspend fun loadEpisodes(m: AppModel, force: Boolean = false) {
        val c = m.client ?: return; val s = season
        if (!force && s == episodesOf && (episodesLoading || episodes.isNotEmpty())) return
        if (s != episodesOf) episodes = emptyList()
        episodesOf = s; episodesLoading = true
        val i = now; val series = if (i.type == "Series") i.id else i.seriesId ?: i.parentId ?: i.id
        val eps = try { c.episodes(series, s) } catch (_: ServerProblem) { episodes }
        if (season != s) return
        episodesLoading = false
        episodes = eps.filter { m.user?.config?.displayMissingEpisodes == true || it.location != "Virtual" }
    }
}

fun MediaStream.label(): String = displayTitle?.ifEmpty { null } ?: listOfNotNull(languageName(), codec?.uppercase(), title).joinToString(" · ").ifEmpty { "Track $index" }
fun MediaStream.languageName(): String? = language?.let { Locale.forLanguageTag(it).displayLanguage.ifEmpty { it } }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(item: Item) {
    val m = App.model; val nav = LocalNavigator.current; val context = LocalContext.current; val p = LocalPalette.current
    val s = LocalEntry.current.keep("details") { Details(item) }
    val i = s.now
    var info by rememberState(false)
    LaunchedEffect(m.version) { s.load(m) }
    Box(Modifier.fillMaxSize()) {
        Frame("", over = true, actions = {
          // One piece of glass, 44 high, with the three on it.
          Row(Modifier.height(44.dp).glass().padding(end = 2.dp), Arrangement.spacedBy(11.5.dp), Alignment.CenterVertically) {
            @Composable fun part(icon: Int, label: String, color: Color, on: Boolean, go: () -> Unit) = Box(Modifier.size(44.dp).press(onClick = go).semantics { contentDescription = label; selected = on }, Alignment.Center) { Icon(icon, size = 26.dp, color = color) }
            if (i.type in setOf("Movie", "Series", "Season", "Episode", "Video")) part(if (m.onList(i)) R.drawable.ic_bookmark_fill else R.drawable.ic_bookmark, "My List", p.accent, m.onList(i)) { m.toggleList(i) }
            part(if (m.favourite(i)) R.drawable.ic_heart_fill else R.drawable.ic_heart, "Favourite", if (m.favourite(i)) p.pink else p.text, m.favourite(i)) { m.scope.launch { m.toggleFavourite(i) } }
            val overlays = LocalOverlays.current; var at by remember { mutableStateOf(Rect.Zero) }
            fun menu() = buildList<MenuPart> {
                    add(MenuItem(if (m.played(i)) "Mark as unwatched" else "Mark as watched", if (m.played(i)) R.drawable.ic_visibility_off else R.drawable.ic_check_circle) { m.scope.launch { m.togglePlayed(i) } })
                    if (i.playable) add(MenuItem("Media info", R.drawable.ic_info) { info = true })
                    i.links.orEmpty().filter { it.name != null && it.url != null }.distinctBy { it.name }.forEach { l -> add(MenuItem(l.name!!, R.drawable.ic_public) { openLink(context, l.url!!) }) }
                    if (m.admin && i.type in IDENTIFIABLE) add(MenuItem("Identify", R.drawable.ic_search) { nav.sheet("Identify", "Cancel") { pad, close -> Identify(pad, i, close) } })
                    if (m.admin) add(MenuItem("Refresh metadata", R.drawable.ic_refresh) { m.scope.launch { try { m.client?.refreshMetadata(i.id) } catch (e: ServerProblem) { m.report(e) } } })
            }
            Box(Modifier.onGloballyPositioned { at = it.boundsInRoot() }) { part(R.drawable.ic_more_circle, "More", p.accent, false) { overlays.menu = Menu(at, menu()) } }
          }
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                item(key = "header") { Header(i) }
                item(key = "actions") { Actions(s) }
                item(key = "overview") { Overview(i) }
                if (i.type == "Series" || i.type == "Season") {
                    item(key = "episodes") { EpisodesHead(s) }
                    val specials = s.seasons.firstOrNull { it.id == s.season }?.isSpecialsSeason == true
                    items(s.episodes, key = { "e${it.id}" }) { EpisodeRow(it, specials || it.isSpecialEpisode) }
                    if (s.episodes.isEmpty() && s.episodesLoading) item { Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Spinner(size = 22.dp); Txt("Loading episodes…", color = p.secondary) } }
                }
                if (s.children.isNotEmpty()) item(key = "children") { Children(s.children) }
                if (i.playable && !i.chapters.isNullOrEmpty()) item(key = "chapters") { Chapters(i) }
                if (!i.people.isNullOrEmpty()) item(key = "cast") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Heading("Cast & crew")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            // By position: one person can be listed twice (director and writer).
                            itemsIndexed(i.people.take(40)) { _, a -> PersonCard(a.id, a.name.orEmpty(), a.image?.let { m.client?.image(a.id, tag = it, width = 200) }, a.role?.ifEmpty { null } ?: a.type) }
                        }
                    }
                }
                if (s.extras.isNotEmpty()) item(key = "extras") { Shelf("Extras", s.extras, landscape = true, playOnTap = true) }
                if (s.similar.isNotEmpty()) item(key = "similar") { Shelf("More like this on your server", s.similar) }
                item(key = "info") { Information(i) }
            }
        }
        MediaInfo(info, i) { info = false }
    }
}

@Composable
private fun Header(i: Item) {
    val m = App.model; val c = m.client; val p = LocalPalette.current
    Box(Modifier.fillMaxWidth(), Alignment.BottomStart) {
        Box(Modifier.fillMaxWidth().height(300.dp)) {
            Picture(c?.backdrop(i) ?: c?.landscape(i, 1280), Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to p.page)))
        }
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp), Alignment.Bottom) {
            if (i.type != "Episode") Box(Modifier.size(fit(120), fit(180)).clip(RoundedCornerShape(12.dp))) {
                Picture(c?.poster(i), Modifier.fillMaxSize()); m.library.age(i)?.let { AgeBubble(it, Modifier.align(Alignment.TopStart).padding(6.dp)) }
                if (m.settings.showRatingBadges) m.library.match(i)?.let { MatchBubble(it, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                val logo = c?.logo(i).takeIf { i.type != "Episode" }
                if (logo != null) Picture(logo, Modifier.widthIn(max = 220.dp).fillMaxWidth().height(70.dp).semantics { contentDescription = i.name }, scale = ContentScale.Fit, align = Alignment.CenterStart)
                else SelectionContainer { Column { if (i.type == "Episode") i.seriesName?.let { Txt(it, size = 15.sp, weight = 600, color = p.secondary) }; Txt(i.name, size = 22.sp, weight = 700, lines = 3) } }
                if (i.subtitle.isNotEmpty()) SelectionContainer { Txt(i.subtitle, size = 12.sp, color = p.secondary) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Ratings(i); MatchBadge(m.library.match(i)); m.library.age(i)?.let { AgeBubble(it) } }
            }
        }
    }
}

@Composable
private fun Actions(s: Details) {
    val m = App.model; val context = LocalContext.current; val i = s.now
    val show = i.type == "Series" || i.type == "Season"
    val target = if (show) s.nextUp else i
    if (!i.playable && (target == null || !show)) return
    val sources = i.sources.orEmpty(); val source = sources.getOrNull(s.version) ?: sources.firstOrNull()
    fun play(from: Double?) = m.play(context, target ?: i, from, s.audio, s.subtitle, source?.id?.takeIf { sources.size > 1 })
    val at = target?.let { m.data(it)?.position } ?: 0
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            GlassButton({ play(null) }, Modifier.weight(1f), ButtonKind.Accent) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { Icon(R.drawable.ic_play_arrow, color = Color.White); Txt(if (at > 0) "Resume" else "Play", size = 17.sp, weight = 600, color = Color.White) }
                    val below = if (show && target?.episodeLabel != null) listOfNotNull(target.episodeLabel, target.name.ifEmpty { null }).joinToString(" · ") else if (at > 0) "from ${Fmt.clock(at / 1e7)}" else null
                    below?.let { Txt(it, size = 11.sp, color = Color.White, lines = 1) }
                }
            }
            @Composable fun more(icon: Int, label: String, on: Boolean? = null, tap: () -> Unit) = GlassButton(tap, Modifier.size(76.dp, 50.dp).semantics { contentDescription = label; on?.let { this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = it } }) { Icon(icon, color = LocalPalette.current.accent) }
            if (at > 0) more(R.drawable.ic_replay, "Play from beginning") { play(0.0) }
            if (i.localTrailers > 0 || !i.trailers.isNullOrEmpty()) more(R.drawable.ic_theaters, "Trailer") {
                m.scope.launch {
                    val own = if (i.localTrailers > 0) try { m.client?.trailers(i.id)?.firstOrNull() } catch (_: ServerProblem) { null } else null
                    if (own != null) m.play(context, own, 0.0) else i.trailers?.firstOrNull()?.url?.let { openLink(context, it) }
                }
            }
            more(if (m.played(i)) R.drawable.ic_check_circle_fill else R.drawable.ic_check_circle, "Watched", m.played(i)) { m.scope.launch { m.togglePlayed(i) } }
        }
        if (i.playable && source != null) {
            val audio = source.streams.filter { it.isAudio }; val subs = source.streams.filter { it.isSubtitle }
            if (sources.size > 1 || audio.size > 1 || subs.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                @Composable fun pick(text: String, icon: Int, parts: () -> List<MenuPart>) = MenuButton(parts) { Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Icon(icon, size = 16.dp); Txt(text, size = 12.sp, weight = 600, lines = 1) } }
                // Track numbers belong to one version: another one starts from its own defaults.
                if (sources.size > 1) pick(source.name ?: "Version", R.drawable.ic_stacks) { sources.mapIndexed { n, v -> MenuItem(v.name ?: "Version ${n + 1}", checked = n == s.version) { s.version = n; s.audio = null; s.subtitle = null } } }
                if (audio.size > 1) pick(audio.firstOrNull { it.index == s.audio }?.label() ?: "Audio: default", R.drawable.ic_graphic_eq) {
                    listOf(MenuItem("Default", checked = s.audio == null) { s.audio = null }) + audio.map { t -> MenuItem(t.label(), checked = t.index == s.audio) { s.audio = t.index } }
                }
                if (subs.isNotEmpty()) pick(if (s.subtitle == -1) "Subtitles off" else subs.firstOrNull { it.index == s.subtitle }?.label() ?: "Subtitles: default", R.drawable.ic_subtitles) {
                    listOf(MenuItem("Default", checked = s.subtitle == null) { s.subtitle = null }, MenuItem("Off", checked = s.subtitle == -1) { s.subtitle = -1 }) + subs.map { t -> MenuItem(t.label(), checked = t.index == s.subtitle) { s.subtitle = t.index } }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Overview(i: Item) {
    val m = App.model; val p = LocalPalette.current; val nav = LocalNavigator.current
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp).animateContentSize(), Arrangement.spacedBy(10.dp)) {
        i.taglines?.firstOrNull()?.ifEmpty { null }?.let { SelectionContainer { Txt(it, size = 17.sp, weight = 600) } }
        val hidden = m.settings.hideSpoilers && i.type == "Episode" && !m.played(i) && !open
        if (i.plainOverview.isNotEmpty()) SelectionContainer(Modifier.press { open = !open }) { Txt(if (hidden) "Overview hidden until you've watched this episode. Tap to show." else i.plainOverview, size = 15.sp, color = p.secondary, lines = if (open) Int.MAX_VALUE else 5) }
        if (!i.genres.isNullOrEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { i.genres.forEach { g -> Chip(g) { nav.open(Page.Genre(g)) } } }
    }
}

@Composable
private fun EpisodesHead(s: Details) {
    val m = App.model
    Heading("Episodes") {
        if (s.now.type != "Series" || s.seasons.isEmpty()) return@Heading
        val chosen = s.seasons.firstOrNull { it.id == s.season }
        Dropdown(chosen?.name ?: "Season") {
            s.seasons.map { x -> MenuItem(x.name, detail = listOfNotNull(x.year?.toString(), x.childCount?.let { "$it eps" }, "Watched".takeIf { m.played(x) }).joinToString(" · "), checked = x.id == s.season) { s.season = x.id; m.scope.launch { s.loadEpisodes(m) } } } +
                chosen?.let { x -> listOf(MenuLine, MenuItem("Mark ${x.name} ${if (m.played(x)) "unwatched" else "watched"}", if (m.played(x)) R.drawable.ic_visibility_off else R.drawable.ic_check_circle) { m.scope.launch { m.togglePlayed(x) } }) }.orEmpty()
        }
    }
}

/** Tap the picture to play, the text to read it all. */
@Composable
private fun EpisodeRow(i: Item, special: Boolean) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val d = m.data(i)
    var open by rememberSaveable { mutableStateOf(false) }
    val hide = m.settings.hideSpoilers && d?.played != true
    Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().animateContentSize().pressHold(itemMenu(i)) { if (i.plainOverview.isNotEmpty()) open = !open }, Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(fit(128), fit(72)).press { m.play(context, i) }.clip(RoundedCornerShape(8.dp)).semantics { contentDescription = "Play ${i.name}" }) {
            Picture(m.client?.landscape(i, 400), Modifier.fillMaxSize().then(if (hide) Modifier.blur(14.dp) else Modifier))
            GlassIcon(R.drawable.ic_play_arrow, Color.Black.copy(alpha = 0.45f), Modifier.align(Alignment.Center))
            d?.percent?.takeIf { it > 0 && it < 100 }?.let { ProgressBar(it / 100, Modifier.align(Alignment.BottomCenter).padding(5.dp)) }
            if (d?.played == true) GlassIcon(R.drawable.ic_check, p.accent.copy(alpha = 0.75f), Modifier.align(Alignment.TopEnd).padding(4.dp), "Watched")
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            val word = if (special) "Special" else "Episode"
            Txt(listOfNotNull(i.number?.let { "$word $it" } ?: word, i.seconds?.let(Fmt::runtime)).joinToString(" · "), size = 12.sp, weight = 600, color = p.secondary)
            Txt(i.name, size = 15.sp, weight = 600, lines = 2)
            if ((!hide || open) && i.plainOverview.isNotEmpty()) Txt(i.plainOverview, size = 12.sp, color = p.secondary, lines = if (open) Int.MAX_VALUE else 3)
        }
    }
}

@Composable
private fun Children(all: List<Item>) = BoxWithConstraints(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
    val n = maxOf(1, ((maxWidth + 12.dp) / (fit(104) + 12.dp)).toInt()); val width = (maxWidth - 12.dp * (n - 1)) / n
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Txt("${all.size} items", size = 20.sp, weight = 700)
        all.chunked(n).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { PosterCard(it, width) } } }
    }
}

@Composable
private fun Chapters(i: Item) {
    val m = App.model; val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Chapters")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(i.chapters.orEmpty()) { n, c ->
                Column(Modifier.width(fit(180)).press { m.play(context, i, c.start / 1e7) }, Arrangement.spacedBy(4.dp)) {
                    Picture(m.client?.chapterImage(i, n), Modifier.size(fit(180), fit(101)).clip(RoundedCornerShape(10.dp)))
                    Txt(c.name ?: "Chapter ${n + 1}", size = 12.sp, weight = 600, lines = 1); Txt(Fmt.clock(c.start / 1e7), size = 11.sp, color = LocalPalette.current.secondary)
                }
            }
        }
    }
}

private fun day(s: String?): String? = s?.take(10)?.let { runCatching { LocalDate.parse(it).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) }.getOrNull() }

@Composable
private fun Information(i: Item) {
    val context = LocalContext.current
    fun people(type: String, n: Int = 99) = i.people.orEmpty().filter { it.type == type }.mapNotNull { it.name }.take(n).joinToString(", ").ifEmpty { null }
    val file = i.sources?.firstOrNull(); val v = file?.streams?.firstOrNull { it.type == "Video" }
    val rows = listOf(
        "Released" to day(i.premiere), "Rated" to i.age, "Runtime" to i.seconds?.takeIf { it > 0 }?.let(Fmt::runtime), "Studio" to i.studios?.mapNotNull { it.name }?.joinToString(", ")?.ifEmpty { null },
        "Director" to people("Director"), "Writers" to people("Writer", 3), "Status" to i.status.takeIf { i.type == "Series" },
        "Airs" to i.airDays?.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { d -> d + (i.airTime?.let { " · $it" } ?: "") },
        "File" to file?.size?.let { "${file.container?.uppercase().orEmpty()} · ${Formatter.formatFileSize(context, it)}" },
        "Video" to v?.let { listOfNotNull(it.codec?.uppercase(), it.width?.let { w -> it.height?.let { h -> "$w×$h" } }, it.videoRangeType).joinToString(" · ") },
        "Audio" to file?.streams?.firstOrNull { it.isAudio }?.label(),
    ).filter { !it.second.isNullOrEmpty() }
    if (rows.isEmpty()) return
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        Txt("Information", size = 20.sp, weight = 700)
        rows.forEach { (a, b) -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Txt(a, Modifier.width(84.dp), 15.sp, color = LocalPalette.current.secondary); SelectionContainer(Modifier.weight(1f)) { Txt(b!!, size = 15.sp) } } }
    }
}

private fun rate(b: Long) = if (b >= 1_000_000) "%.1f Mbps".format(Locale.ROOT, b / 1e6) else "${b / 1000} kbps"

@Composable
private fun MediaInfo(open: Boolean, i: Item, close: () -> Unit) = Sheet("Media info", open, close) { padding ->
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = gridPadding(padding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        i.sources.orEmpty().forEachIndexed { n, s ->
            item { Facts(s.name ?: "Version ${n + 1}", listOf("Container" to s.container?.uppercase(), "Size" to s.size?.let { Formatter.formatFileSize(context, it) }, "Bitrate" to s.bitrate?.let(::rate), "Path" to s.path)) }
            items(s.streams) { t ->
                Facts("${t.type ?: "Stream"} #${t.index}", listOf(
                    "Title" to t.label(), "Codec" to t.codec?.uppercase()?.let { c -> c + (t.profile?.let { " ($it)" } ?: "") }, "Language" to t.languageName(), "Resolution" to t.width?.let { w -> t.height?.let { "$w×$it" } },
                    "Range" to t.videoRangeType, "Bit depth" to t.bitDepth?.let { "$it-bit" }, "Frame rate" to (t.realFrameRate ?: t.averageFrameRate)?.let { "%.3f fps".format(Locale.ROOT, it) },
                    "Channels" to (t.channelLayout ?: t.channels?.let { "$it ch" }), "Sample rate" to t.sampleRate?.let { "$it Hz" }, "Bitrate" to t.bitRate?.let(::rate),
                    "Default" to "Yes".takeIf { t.isDefault == true }, "Forced" to "Yes".takeIf { t.isForced == true }, "External" to "Yes".takeIf { t.isExternal == true },
                ))
            }
        }
    }
}
@Composable private fun Facts(title: String, rows: List<Pair<String, String?>>) = Group(title) { SelectionContainer { Column { rows.forEach { (a, b) -> if (!b.isNullOrEmpty()) RowItem(a, detail = b) } } } }

private class PersonState { var person by mutableStateOf<Item?>(null); var movies by mutableStateOf<List<Item>>(emptyList()); var shows by mutableStateOf<List<Item>>(emptyList()); var loaded = false }

@Composable
fun PersonScreen(id: String, name: String) {
    val m = App.model; val p = LocalPalette.current
    val s = LocalEntry.current.keep("person") { PersonState() }
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val c = m.client ?: return@LaunchedEffect
        if (s.loaded) return@LaunchedEffect
        suspend fun of(type: String) = try { c.items(Query(people = listOf(id), types = listOf(type), sort = listOf("PremiereDate", "ProductionYear", "SortName"), descending = true, limit = 200)).items } catch (_: ServerProblem) { emptyList() }
        coroutineScope {
            launch { try { s.person = c.item(id) } catch (_: ServerProblem) {} }
            launch { s.movies = of("Movie") }
            launch { s.shows = of("Series") }
        }
        s.loaded = true
    }
    Frame(name) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item {
                Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Picture(m.client?.image(id, tag = s.person?.images?.get("Primary"), width = 400), Modifier.size(fit(110), fit(150)).clip(RoundedCornerShape(14.dp)), R.drawable.ic_person)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                        SelectionContainer { Txt(name, size = 22.sp, weight = 700) }
                        day(s.person?.premiere)?.let { Txt("Born $it", size = 12.sp, color = p.secondary) }; s.person?.places?.firstOrNull()?.let { Txt(it, size = 12.sp, color = p.secondary) }
                    }
                }
            }
            s.person?.plainOverview?.ifEmpty { null }?.let { item { SelectionContainer(Modifier.padding(horizontal = 16.dp).press { open = !open }) { Txt(it, size = 15.sp, color = p.secondary, lines = if (open) Int.MAX_VALUE else 6) } } }
            item { Shelf("Movies", s.movies) }
            item { Shelf("Shows", s.shows) }
        }
    }
}
