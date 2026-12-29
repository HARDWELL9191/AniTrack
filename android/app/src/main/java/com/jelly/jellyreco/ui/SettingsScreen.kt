package com.jelly.jellyreco.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import com.jelly.jellyreco.App
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.BuildConfig
import com.jelly.jellyreco.R
import com.jelly.jellyreco.admin.Dashboard
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.AppSettings
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.SavedServer
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.lists.Tmdb
import com.jelly.jellyreco.lists.TmdbProblem
import com.jelly.jellyreco.player.SubtitleStyle
import com.jelly.jellyreco.player.subtitleStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// The iPhone's SettingsView.swift, page by page, with its words.

/** Opens a page of settings. */
@Composable
fun opener(): (String, @Composable (PaddingValues) -> Unit) -> Unit { val nav = LocalNavigator.current; return { title, page -> nav.open(Page.Screen(title, content = page)) } }

@Composable
fun SettingsScreen() = Frame("Settings") { padding ->
    val m = App.model; val open = opener(); val nav = LocalNavigator.current
    Form(padding) {
        Section(space = 28.dp) {
            FormRow(Modifier.padding(vertical = 8.dp), onClick = { open("Account") { Account(it) } }) { Who(54); Chevron() }
        }
        Section {
            LinkRow("Display", R.drawable.ic_palette) { open("Display") { Display(it) } }
            LinkRow("Home", R.drawable.ic_home_solid) { nav.open(homePage()) }
            LinkRow("Playback", R.drawable.ic_play_fill) { open("Playback") { Playback(it) } }
            LinkRow("Player", R.drawable.ic_player) { open("Player") { Player(it) } }
            LinkRow("Subtitles", R.drawable.ic_captions) { open("Subtitles") { Subtitles(it) } }
            LinkRow("For You", R.drawable.ic_wand) { open("For You") { ForYou(it) } }
        }
        if (m.admin) Section("Administration", "Your server's settings, users, libraries, plugins and more, organised like Jellyfin's dashboard.") { LinkRow("Dashboard", R.drawable.ic_server) { open("Dashboard") { Dashboard(it) } } }
        Section {
            LinkRow("Devices & servers", R.drawable.ic_devices) { open("Devices & servers") { Devices(it) } }
            LinkRow("About", R.drawable.ic_info_fill) { open("About") { About(it) } }
        }
    }
}

/** Your picture, name, server, and whether you run it. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.Who(size: Int) {
    val m = App.model; val p = LocalPalette.current; val s = m.store.saved; val u = s.currentUser
    Row(Modifier.weight(1f), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Face(u?.let { x -> (m.user?.image ?: x.image)?.let { m.client?.userImage(x.id, it) } }, size.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(m.user?.name ?: u?.name ?: "…", size = if (size > 60) 20.sp else 17.sp, weight = 600); Txt(s.currentServer?.name ?: "Jellyfin", size = 15.sp, color = p.secondary)
            if (m.admin) Txt("Administrator", size = 12.sp, weight = 600, color = p.secondary)
        }
    }
}

// Account

@Composable
private fun Account(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; var leaving by remember { mutableStateOf(false) }
    Form(padding) {
        Section("Profile") { FormRow(Modifier.padding(vertical = 6.dp)) { Who(64) } }
        Section("Password") { ActionRow("Change password", R.drawable.ic_key) { nav.sheet("Change password", "Cancel") { pad, close -> ChangePassword(pad, m.client?.userId ?: "", true, close) } } }
        Section("Sign in other devices", "Enter the code another device shows to sign it in as you.") { ActionRow("Approve a Quick Connect code", R.drawable.ic_qr) { nav.sheet("", "Done") { pad, _ -> QuickConnectCode(pad) } } }
        Section { ActionRow("Sign out", R.drawable.ic_logout, red = true) { leaving = true } }
    }
    if (leaving) Ask("Sign out of ${m.store.saved.currentServer?.name ?: "this server"}?", "", "Sign out", red = true, close = { leaving = false }) { m.signOut() }
}

@Composable
private fun QuickConnectCode(padding: PaddingValues) = Column(Modifier.fillMaxWidth().padding(padding).padding(horizontal = 24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
    val m = App.model; val p = LocalPalette.current; val code = rememberTextFieldState(); var result by remember { mutableStateOf<String?>(null) }; val focus = LocalFocusManager.current
    Txt("Approve Quick Connect", size = 20.sp, weight = 700)
    Box(Modifier.fillMaxWidth().background(p.text.copy(alpha = 0.08f), RoundedCornerShape(12.dp)).padding(12.dp)) { Field(code, "6-digit code", type = KeyboardType.Number, plain = true) }
    TextButton("Approve", { focus.clearFocus(); m.scope.launch { result = try { m.client?.quickConnectApprove("${code.text}".trim()); "Approved. The other device is signing in." } catch (e: ServerProblem) { e.message } } }, kind = ButtonKind.Accent, enabled = code.text.length >= 4)
    result?.let { Txt(it, size = 13.sp, color = p.secondary, align = TextAlign.Center) }
}

/** `own`: your own, which asks for the current one too. */
@Composable
fun ChangePassword(padding: PaddingValues, user: String, own: Boolean, close: () -> Unit) {
    val m = App.model; val old = rememberTextFieldState(); val a = rememberTextFieldState(); val b = rememberTextFieldState(); var problem by remember { mutableStateOf<String?>(null) }
    Form(padding) {
        Section(space = 12.dp) { if (own) FieldRow(old, "Current password", true); FieldRow(a, "New password", true); FieldRow(b, "Repeat new password", true); problem?.let { TextRow(it, true, LocalPalette.current.red) } }
        Box(Modifier.padding(top = 20.dp).fillMaxWidth()) { TextButton("Save", { m.scope.launch { try { m.client?.changePassword(user, if (own) "${old.text}" else null, "${a.text}"); close() } catch (e: ServerProblem) { problem = e.message } } }, Modifier.fillMaxWidth(), ButtonKind.Accent, "${a.text}" == "${b.text}", large = true) }
    }
}

// About

@Serializable
data class Part(val name: String, val by: String = "", val version: String = "", val licence: String, val file: String, val source: String = "", val note: String = "")

private val DATA = listOf(
    Triple("AniList", "https://anilist.co", "Anime details, covers, your lists and what fans recommend."),
    Triple("Kitsu", "https://kitsu.app", "Age ratings of anime."),
    Triple("TheIntroDB", "https://theintrodb.org", "Times of intros, recaps and credits."),
    Triple("IntroDB", "https://introdb.app", "Contains data from IntroDB (introdb.app), available under the ODbL."),
    Triple("AniSkip", "https://aniskip.com", "Skip times from AniSkip (https://aniskip.com), available under the ODbL 1.0."),
    Triple("Anime season list", "https://github.com/Fribb/anime-lists", "Contains information from Fribb/anime-lists, which is made from anime-offline-database (manami-project), available under the ODbL 1.0, and Anime-Lists/anime-lists. JellyReco's shortened copy is available under the ODbL 1.0 too."),
)

@Composable
private fun About(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val open = opener()
    Form(padding) {
        Section("About JellyReco") {
            ValueRow("Version", BuildConfig.VERSION_NAME); m.store.saved.currentServer?.version?.let { ValueRow("Server", "Jellyfin $it") }; ValueRow("Playback", "Direct play first")
        }
        Section("Credits") {
            FormRow(Modifier.padding(vertical = 4.dp), onClick = { openLink(context, "https://www.themoviedb.org") }) {
                Icon40(); Txt("This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB.", Modifier.weight(1f), 13.sp)
            }
            DATA.forEach { (name, url, text) -> FormRow(onClick = { openLink(context, url) }) { Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Txt(name, size = 17.sp, color = p.accent); Txt(text, size = 13.sp, color = p.secondary) } } }
        }
        Section(footer = "JellyReco plays with Media3, mpv and FFmpeg. mpv and FFmpeg are under the GNU Lesser General Public License (LGPL). Their source code, as used here, is on GitHub.\n\nJellyReco is an unofficial Jellyfin client, not affiliated with the Jellyfin project. Jellyfin is a trademark of Jellyfin, Inc.") {
            LinkRow("Licences") { open("Licences") { Licences(it) } }
            ActionRow("Source code of the player") { openLink(context, "https://github.com/HARDWELL9191/AniTrack/tree/jellyreco-android/android/tools") }
        }
    }
}
/** TMDB's own logo, in its own colours. */
@Composable
private fun Icon40() = androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.tmdb), "TMDB", Modifier.size(40.dp))

private fun parts(c: Context): List<Part> = AppJson.decodeFromString(c.assets.open("licenses/parts.json").bufferedReader().readText())

@Composable
fun pageInsets(padding: PaddingValues): PaddingValues { val d = androidx.compose.ui.platform.LocalLayoutDirection.current; return PaddingValues(padding.calculateLeftPadding(d) + 16.dp, padding.calculateTopPadding(), padding.calculateRightPadding(d) + 16.dp, padding.calculateBottomPadding()) }

@Composable
private fun Licences(padding: PaddingValues) {
    val c = LocalContext.current; val nav = LocalNavigator.current; val all = remember { parts(c) }
    Form(padding) {
        Section(space = 12.dp, footer = "What JellyReco is made with, by the people who made it. The parts under the LGPL are separate files inside the app: you may change them and put your own versions in.") {
            all.forEach { x -> LinkRow(x.name, detail = listOf(x.version, x.licence).filter(String::isNotEmpty).joinToString(" · ")) { nav.open(Page.Screen(x.name, actions = { if (x.source.isNotEmpty()) RoundButton(R.drawable.ic_language, "Website") { openLink(c, x.source) } }) { LicenceText(it, x) }) } }
        }
    }
}

@Composable
private fun LicenceText(padding: PaddingValues, part: Part) {
    val c = LocalContext.current; val p = LocalPalette.current; var text by remember { mutableStateOf<List<String>>(emptyList()) }
    // Long texts in pieces, so only what's on the screen gets laid out.
    LaunchedEffect(part.name) { text = withContext(Dispatchers.IO) { c.assets.open("licenses/${part.file}").bufferedReader().readText().split(Regex("\\n\\s*\\n")) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pageInsets(padding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Txt(listOf(part.by.ifEmpty { null }?.let { "By $it" }, part.licence, part.version.ifEmpty { null }?.let { "Version $it" }, part.source.ifEmpty { null }).filterNotNull().joinToString("\n"), size = 13.sp) }
        if (part.note.isNotEmpty()) item { Txt(part.note, size = 13.sp, color = p.secondary) }
        items(text) { SelectionContainer { androidx.compose.foundation.text.BasicText(it, style = textStyle(12.sp).copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)) } }
    }
}

// Devices & servers

@Composable
private fun Devices(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; val s = m.store.saved; val nav = LocalNavigator.current; val c = LocalContext.current; var cleared by remember { mutableStateOf(false) }; var ask by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }
    Form(padding) {
        s.servers.forEach { server ->
            Section(server.name + (server.version?.let { " · $it" } ?: "")) {
                server.users.forEach { u ->
                    val now = server.id == s.server && u.id == s.user
                    Swipeable(Swipe("Remove", R.drawable.ic_trash, p.red) { m.remove(server, u) }) {
                        FormRow(onClick = { if (!now) m.switchTo(server, u) }) {
                            Face(u.image?.let { tag -> server.urls.firstOrNull()?.toHttpUrlOrNull()?.let { Jellyfin(m.store.device, it).userImage(u.id, tag) } }, 36.dp)
                            Column(Modifier.weight(1f)) { Txt(u.name, size = 17.sp); if (u.admin) Txt("Administrator", size = 12.sp, color = p.secondary) }
                            if (now) Icon(R.drawable.ic_check, size = 20.dp, color = p.accent, label = "In use")
                        }
                    }
                }
                ActionRow("Addresses…", R.drawable.ic_network) { nav.sheet(server.name, "Cancel") { pad, close -> Addresses(pad, server, close) } }
                ActionRow("Remove server", R.drawable.ic_trash, red = true) { ask = Triple("Remove ${server.name}?", "Its users are signed out on this phone.") { m.remove(server) } }
            }
        }
        Section { ActionRow("Add server or user", R.drawable.ic_add) { m.signingIn = true } }
        Section("This phone") {
            ToggleRow("Lock with fingerprint or face", m.settings.requireUnlock, icon = R.drawable.ic_fingerprint) { m.settings.requireUnlock = it }
            ActionRow(if (cleared) "Image cache cleared" else "Clear image cache", R.drawable.ic_photos, enabled = !cleared) { SingletonImageLoader.get(c).let { l -> l.memoryCache?.clear(); m.scope.launch(Dispatchers.IO) { l.diskCache?.clear() } }; cleared = true }
        }
    }
    ask?.let { (t, x, go) -> Ask(t, x, "Remove", red = true, close = { ask = null }, go = go) }
}

/** The addresses of one server, the first in use; at home and outside. */
@Composable
private fun Addresses(padding: PaddingValues, server: SavedServer, close: () -> Unit) {
    val m = App.model; val p = LocalPalette.current; var urls by remember { mutableStateOf(server.urls) }; var ok by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }; val new = rememberTextFieldState(); val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { for (u in server.urls) { val url = u.toHttpUrlOrNull() ?: continue; val there = try { Jellyfin(m.store.device, url).info(); true } catch (_: ServerProblem) { false }; ok = ok + (u to there) } }
    Form(padding) {
        Section(space = 12.dp, footer = "The first address is used; when it can't be reached JellyReco tries the others (e.g. home network and remote).") {
            Movable(urls, { urls = it }) { u ->
                Icon(R.drawable.ic_minus, Modifier.background(p.red, androidx.compose.foundation.shape.CircleShape).press { urls = urls - u }.padding(3.dp), 16.dp, Color.White, "Remove $u")
                Txt(u, Modifier.weight(1f), 16.sp); ok[u]?.let { Icon(if (it) R.drawable.ic_check_circle_solid else R.drawable.ic_x_circle, size = 20.dp, color = if (it) p.green else p.red, label = if (it) "Answers" else "Doesn't answer") }
            }
        }
        Section("Add address") {
            FieldRow(new, "https://jellyfin.example.com", type = KeyboardType.Uri)
            ActionRow("Add") { focus.clearFocus(); Jellyfin.addresses("${new.text}").firstOrNull()?.let { val a = "$it".trimEnd('/'); if (a !in urls) urls = urls + a }; new.clearText() }
        }
        Box(Modifier.padding(top = 20.dp)) { TextButton("Save", { m.setAddresses(server, urls); close() }, Modifier.fillMaxWidth(), ButtonKind.Accent, urls.isNotEmpty(), large = true) }
    }
}

/** Rows that can be dragged into another order by their handle. */
@Composable
private fun <T> Movable(list: List<T>, change: (List<T>) -> Unit, row: @Composable androidx.compose.foundation.layout.RowScope.(T) -> Unit) {
    var held by remember { mutableStateOf<T?>(null) }; var by by remember { mutableStateOf(0f) }; val height = with(LocalDensity.current) { 50.dp.toPx() }; val now by androidx.compose.runtime.rememberUpdatedState(list); val go by androidx.compose.runtime.rememberUpdatedState(change)
    list.forEach { x ->
        androidx.compose.runtime.key(x) {
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, if (held == x) by.toInt() else 0) }) {
                FormRow {
                    row(x)
                    Icon(R.drawable.ic_drag, Modifier.pointerInput(x) {
                        detectVerticalDragGestures({ held = x; by = 0f }, { held = null; by = 0f }, { held = null; by = 0f }) { c, d ->
                            c.consume(); by += d; val i = now.indexOf(x)
                            if (by > height / 2 && i < now.lastIndex) { go(now.toMutableList().apply { add(i + 1, removeAt(i)) }); by -= height } else if (by < -height / 2 && i > 0) { go(now.toMutableList().apply { add(i - 1, removeAt(i)) }); by += height }
                        }
                    }, 24.dp, LocalPalette.current.secondary, "Move")
                }
            }
        }
    }
}

// Display

@Composable
private fun Display(padding: PaddingValues) {
    val s = App.model.settings
    Form(padding) {
        Section("Display") {
            PickRow("Theme", s.appearance, listOf("system" to "System", "light" to "Light", "dark" to "Dark")) { s.appearance = it }
            ToggleRow("Titles under posters", s.showPosterLabels) { s.showPosterLabels = it }
            ToggleRow("Match % on posters", s.showRatingBadges) { s.showRatingBadges = it }
            ToggleRow("Blur unwatched episode thumbnails", s.hideSpoilers, "No spoilers in episode stills") { s.hideSpoilers = it }
        }
        Section("Indicators") {
            ToggleRow("Watch progress", s.showProgressIndicator) { s.showProgressIndicator = it }
            ToggleRow("Unwatched episode count", s.showUnplayedIndicator) { s.showUnplayedIndicator = it }
            ToggleRow("Watched tick", s.showPlayedIndicator) { s.showPlayedIndicator = it }
            ToggleRow("Favourite heart", s.showFavoriteIndicator) { s.showFavoriteIndicator = it }
        }
        Section("Libraries") {
            PickRow("Layout", s.libraryLayout, listOf("grid" to "Grid", "list" to "List")) { s.libraryLayout = it }
            PickRow("Posters", s.libraryPosterStyle, listOf("portrait" to "Portrait", "landscape" to "Landscape")) { s.libraryPosterStyle = it }
            StepRow("Columns: ${s.gridColumns}", s.gridColumns, 2..6) { s.gridColumns = it }
            ToggleRow("Remember layout per library", s.rememberLayoutPerLibrary) { s.rememberLayoutPerLibrary = it }
            ToggleRow("A–Z scrubber", s.showLetterPicker) { s.showLetterPicker = it }
            ToggleRow("Random button", s.showRandomButton) { s.showRandomButton = it }
        }
    }
}

// Home

private val SECTIONS = listOf(
    "smalllibrarytiles" to "My Media", "librarybuttons" to "My Media (small)", "resume" to "Continue Watching", "nextup" to "Next Up", "latestmedia" to "Recently Added Media", "livetv" to "Live TV",
    "activerecordings" to "Active Recordings", "resumeaudio" to "Continue Listening", "resumebook" to "Continue Reading", "none" to "None",
)

private class HomeSettings { var sections by mutableStateOf(Rules.homeSections(emptyMap())); var views by mutableStateOf<List<Item>>(emptyList()); var loaded by mutableStateOf(false); var editing by mutableStateOf(false) }

private fun homePage(): Page.Screen {
    val h = HomeSettings()
    return Page.Screen("Home", actions = { TextButton(if (h.editing) "Done" else "Edit", { h.editing = !h.editing }) }) { Home(it, h) }
}

private fun AppModel.flag(key: String, saved: Boolean?, else_: Boolean = false) = (pending[key] as? JsonPrimitive)?.booleanOrNull ?: saved ?: else_
private fun AppModel.word(key: String, saved: String?, else_: String = "") = (pending[key] as? JsonPrimitive)?.contentOrNull ?: saved ?: else_
private fun AppModel.ids(key: String, saved: List<String>?) = (pending[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: saved.orEmpty()
private fun list(l: List<String>): JsonElement = JsonArray(l.map(::JsonPrimitive))

@Composable
private fun Home(padding: PaddingValues, h: HomeSettings) {
    val m = App.model; val s = m.settings; val c = m.user?.config; val p = LocalPalette.current
    LaunchedEffect(Unit) { if (!h.loaded) m.client?.let { x -> h.sections = Rules.homeSections(x.homeSettings()).map { v -> v.takeIf { k -> SECTIONS.any { it.first == k } } ?: "none" }; h.views = try { x.libraries(hidden = true) } catch (_: ServerProblem) { m.libraries }; h.loaded = true } }
    DisposableEffect(Unit) { onDispose { m.changedHome() } }
    @Composable fun shown(key: String, saved: List<String>?) = h.views.forEach { lib ->
        val out = m.ids(key, saved); ToggleRow(lib.name, out.none { Rules.sameId(it) == Rules.sameId(lib.id) }) { on -> m.saveAccount(key, list(out.filter { Rules.sameId(it) != Rules.sameId(lib.id) } + if (on) emptyList() else listOf(lib.id))) }
    }
    Form(padding) {
        Section("Home sections", "Saved on your server, the same as Jellyfin web → Settings → Home.") {
            h.sections.forEachIndexed { i, v -> PickRow("Section ${i + 1}", v, SECTIONS, enabled = h.loaded) { n -> h.sections = h.sections.toMutableList().also { it[i] = n }; m.saveHome(mapOf("homesection$i" to n)) } }
        }
        Section("Library order", "Tap Edit, then drag to reorder your libraries.") {
            if (h.editing) Movable(h.views, { h.views = it; m.saveAccount("OrderedViews", list(it.map(Item::id))) }) { Txt(it.name, Modifier.weight(1f), 17.sp) }
            else h.views.forEach { FormRow { Icon(R.drawable.ic_drag, size = 24.dp, color = p.accent); Txt(it.name, Modifier.weight(1f), 17.sp) } }
        }
        Section("Show in My Media") { shown("MyMediaExcludes", c?.myMediaExcludes) }
        Section("Show in Recently Added") { shown("LatestItemsExcludes", c?.latestItemsExcludes); ToggleRow("Hide watched content from Recently Added", m.flag("HidePlayedInLatest", c?.hidePlayedInLatest)) { m.saveAccount("HidePlayedInLatest", JsonPrimitive(it)) } }
        Section("Libraries (saved in your Jellyfin account)") {
            ToggleRow("Display a Collections view", m.flag("DisplayCollectionsView", c?.displayCollections)) { m.saveAccount("DisplayCollectionsView", JsonPrimitive(it)) }
            ToggleRow("Display missing episodes within seasons", m.flag("DisplayMissingEpisodes", c?.displayMissingEpisodes), "Episodes you don't have, inside seasons") { m.saveAccount("DisplayMissingEpisodes", JsonPrimitive(it)) }
        }
        Section("Next Up (this device)", "Like Jellyfin web, these are per device. Jellyfin's default is 365 days.") {
            PickRow("Max days in Next Up", s.nextUpMaxDays, listOf(7, 14, 30, 60, 90, 180, 365).map { it to "$it days" } + (0 to "No limit")) { s.nextUpMaxDays = it }
            ToggleRow("Rewatching in Next Up", s.nextUpRewatching) { s.nextUpRewatching = it }
        }
    }
}

// Playback

@Composable
private fun Playback(padding: PaddingValues) {
    val m = App.model; val s = m.settings; val c = m.user?.config; var languages by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(m.client) { languages = try { m.client?.languages().orEmpty() } catch (_: ServerProblem) { emptyList() } }
    val names = listOf("" to "Any") + languages + listOfNotNull(c?.audioLanguagePreference, c?.subtitleLanguagePreference).distinct().filter { x -> x.isNotEmpty() && languages.none { it.first == x } }.map { it to it }
    fun save(key: String, v: Boolean) = m.saveAccount(key, JsonPrimitive(v))
    fun save(key: String, v: String) = m.saveAccount(key, JsonPrimitive(v))
    Form(padding) {
        Section("Languages (your Jellyfin account)", "Smart: subtitles on when the audio isn't in your language. These are your account's settings on the server, the same as in Jellyfin web.") {
            PickRow("Audio language", m.word("AudioLanguagePreference", c?.audioLanguagePreference), names) { save("AudioLanguagePreference", it) }
            ToggleRow("Play default audio track", m.flag("PlayDefaultAudioTrack", c?.playDefaultAudioTrack, true)) { save("PlayDefaultAudioTrack", it) }
            PickRow("Subtitle language", m.word("SubtitleLanguagePreference", c?.subtitleLanguagePreference), names) { save("SubtitleLanguagePreference", it) }
            PickRow("Subtitles", m.word("SubtitleMode", c?.subtitleMode, "Default"), listOf("Default" to "Default", "Smart" to "Smart", "OnlyForced" to "Only forced", "Always" to "Always", "None" to "None")) { save("SubtitleMode", it) }
            ToggleRow("Remember my audio choices per show", m.flag("RememberAudioSelections", c?.rememberAudioSelections, true)) { save("RememberAudioSelections", it) }
            ToggleRow("Remember my subtitle choices per show", m.flag("RememberSubtitleSelections", c?.rememberSubtitleSelections, true)) { save("RememberSubtitleSelections", it) }
            ToggleRow("Play the next episode automatically", m.flag("EnableNextEpisodeAutoPlay", c?.autoPlayNext, s.autoPlayNext)) { s.autoPlayNext = it; save("EnableNextEpisodeAutoPlay", it) }
        }
        Section("Next episode & skipping", "Intro and credits times come from your server's media segments (e.g. the Intro Skipper plugin or chapter names). With the online intro database on, an episode or movie the server has no times for gets them from the community databases: TheIntroDB and IntroDB (as in Infuse), and for anime AniSkip for whatever those two have no times for, so intros can be skipped even when nothing is marked in your files. Only the title's TVDB / TMDB / IMDb / MyAnimeList ID, the season and episode number and the runtime are sent.") {
            if (s.autoPlayNext) {
                StepRow("Countdown: ${s.creditsCountdown} s", s.creditsCountdown, 3..30) { s.creditsCountdown = it }
                PickRow("Ask \"Still watching?\"", s.stillWatchingAfter, listOf(0 to "Never") + listOf(2, 3, 4, 5, 6, 8).map { it to "After $it episodes" }) { s.stillWatchingAfter = it }
            }
            AppSettings.SEGMENT_NAMES.forEach { (type, name) -> PickRow(name, s.segmentAction(type), listOf("ask" to "Show a skip button", "skip" to "Skip automatically", "skipOnce" to "Skip the first time", "none" to "Never")) { s.segmentActions = s.segmentActions + (type to it) } }
            ToggleRow("Online intro database", s.onlineSkipDatabase) { s.onlineSkipDatabase = it }
        }
        Section("Starting") {
            StepRow("Rewind on resume: ${s.resumeOffset} s", s.resumeOffset, 0..30) { s.resumeOffset = it }
            PickRow("Jump back", s.jumpBackward, listOf(5, 10, 15, 30, 45, 60).map { it to "$it s" }) { s.jumpBackward = it }
            PickRow("Jump forward", s.jumpForward, listOf(5, 10, 15, 30, 45, 60, 90).map { it to "$it s" }) { s.jumpForward = it }
        }
        Section("Quality", "Every file plays directly on your phone, as stored. If a file still can't play, ${if (s.transcodeFallback) "your server converts it as a last resort" else "you'll see why instead (the server never converts)"}.") {
            ToggleRow("Server conversion as a fallback", s.transcodeFallback) { s.transcodeFallback = it }
        }
    }
}

// Player

@Composable
private fun Player(padding: PaddingValues) {
    val s = App.model.settings; val open = opener()
    Form(padding) {
        Section("Picture") {
            ToggleRow("Hardware decoding", s.hardwareDecoding) { s.hardwareDecoding = it }
            PickRow("Default picture", s.defaultAspect, listOf("fit" to "Fit", "fill" to "Fill", "stretch" to "Stretch")) { s.defaultAspect = it }
            ToggleRow("Thumbnail previews on the timeline", s.trickplayPreviews) { s.trickplayPreviews = it }
            ToggleRow("Chapter marks on the timeline", s.showChaptersOnSlider) { s.showChaptersOnSlider = it }
        }
        Section("Sound") {
            ToggleRow("Downmix to stereo", s.stereoDownmix) { s.stereoDownmix = it }
            PickRow("Default speed", s.defaultSpeed, listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).map { it to (if (it % 1f == 0f) "${it.toInt()}" else "$it") + "×" }) { s.defaultSpeed = it }
        }
        Section("Controls") {
            PickRow("Time on the right", s.timestampStyle, listOf("remaining" to "Time remaining", "total" to "Total duration")) { s.timestampStyle = it }
            ToggleRow("Start in landscape", s.startInLandscape) { s.startInLandscape = it }
            ToggleRow("Picture in Picture when leaving the app", s.pipAutomatically) { s.pipAutomatically = it }
            ToggleRow("Keep playing audio in the background", s.backgroundAudio) { s.backgroundAudio = it }
        }
        Section(footer = "Plays your files on this phone and lists anything that fails to decode.") { LinkRow("Playback test", R.drawable.ic_seal) { open("Playback test") { PlaybackTest(it) } } }
        Section { ActionRow("Reset player settings", red = true) { s.resetPlayer() } }
    }
}

// Subtitles

@Composable
private fun Subtitles(padding: PaddingValues) {
    val s = App.model.settings; val look = s.subtitleStyle()
    fun plain(v: Float) = if (v % 1f == 0f) "${v.toInt()}" else "$v"
    Form(padding) {
        SubtitlePreview(look)
        Section("Subtitle style", "100% is where subtitles normally sit. Lower numbers move them up; above 100% moves them down, as far as the bottom edge (Blu-ray and DVD picture subtitles can go further, since they start higher).") {
            SliderRow("Size: ${Math.round(s.subtitleSize * 100)}%", s.subtitleSize, 0.6f..2f, 0.05f) { s.subtitleSize = Math.round(it * 100) / 100f }
            ToggleRow("Bold", s.subtitleBold) { s.subtitleBold = it }
            PickRow("Text color", s.subtitleColor, listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green")) { s.subtitleColor = it }
            PickRow("Background", s.subtitleBackground, listOf("outline" to "Outline", "shadow" to "Drop shadow", "box" to "Dark box")) { s.subtitleBackground = it }
            if (s.subtitleBackground == "outline") SliderRow("Outline: ${plain(s.subtitleOutlineSize)}", s.subtitleOutlineSize, 0f..6f, 0.5f) { s.subtitleOutlineSize = it }
            SliderRow("Vertical position: ${s.subtitlePosition}%", s.subtitlePosition.toFloat(), 50f..110f, 1f) { s.subtitlePosition = it.toInt() }
        }
        Section(footer = "Styled subtitles are ASS/SSA (typical for anime typesetting). They keep their own fonts, colours and positions unless you choose Force my style or Plain text. Force my style, keep fonts uses your size, colour and outline with each file's own fonts.") {
            PickRow("Styled subtitles", s.subtitleASSMode, listOf("no" to "Keep their own styling", "scale" to "Keep styling, use my size", "force" to "Force my style", "forcefonts" to "Force my style, keep fonts", "strip" to "Plain text")) { s.subtitleASSMode = it }
        }
    }
}

/** A line as the player draws it, on a 16:9 picture as wide as the page. */
@Composable
private fun SubtitlePreview(s: SubtitleStyle) = androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(26.dp)).background(Brush.verticalGradient(listOf(Color(0xFF6B78FF), Color.Black))), Alignment.BottomCenter) {
    val d = LocalDensity.current; val unit = maxHeight / 720; val text = "The quick brown fox jumps."; val color = Color(0xFF000000 or s.rgb.toLong(16))
    // libass takes a font's size as its whole height, Inter's is 1.21 of its letters.
    val style = with(d) { TextStyle(color, (unit * 52 * s.size / 1.21f).toSp(), FontWeight(if (s.bold) 700 else 400), fontFamily = Inter, textAlign = TextAlign.Center) }
    val low = maxOf(0.dp, unit * 22 + maxHeight * ((100 - s.place) / 100).toFloat())
    Box(Modifier.padding(horizontal = 8.dp).offset(y = -low).then(if (s.box) Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = unit * 3) else Modifier), Alignment.Center) {
        val line = with(d) { (unit * s.border * s.size).toPx() }; val drop = with(d) { (unit * s.shadow * s.size).toPx() }
        if (!s.box) androidx.compose.foundation.text.BasicText(text, style = style.copy(color = Color.Black, drawStyle = Stroke(line * 2, join = androidx.compose.ui.graphics.StrokeJoin.Round), shadow = if (drop > 0) Shadow(Color.Black, Offset(drop, drop), 0.1f) else null))
        androidx.compose.foundation.text.BasicText(text, style = style)
    }
}

// For You

private const val ANILIST = "For You on the libraries named Anime and Anime Movies runs on your AniList account, the same way as AniReco: picks are learned from your AniList list, the anime you watched on your server and what fans recommend, My List for anime is your AniList Planning list, Not for me is a private, hidden \"Not for me\" list on AniList (the same one AniReco uses), and Already seen marks a show Completed. With Mark finished anime as Completed on, a show goes to Completed when you've watched every season on your server (specials don't count), and you can rate it. Anything already on your server is never picked. Your AniList client's redirect URL must be jellyreco://auth."
private const val LEARN = "For You never suggests anything already on your server: titles are matched by the TMDB, IMDb and TVDB ids Jellyfin stored, then by title and year. Your taste comes from what you finished, favourited or are watching on your server (the chosen library counts most), what you plan to watch, what you gave up on, and what you marked Not for me. With Learn from what's on this server on, titles you have but haven't watched count a little too: best when you choose what's on it. For You reads your library with read-only requests: it can't change, move or delete anything. My List, Not for me, Already seen and your settings are saved in your account's private JellyReco storage on your server, so they follow you to every device. The on-device AI is only for AniList picks (TMDB doesn't allow AI on its movies and shows) and pauses in battery saver or when the phone is hot."
private fun masked(key: String): String { val k = key.trim(); return if (k.length <= 8) "•".repeat(k.length) else "${k.take(4)}…${k.takeLast(4)} (${if (k.length > 40) "read access token" else "API key"})" }

@Composable
private fun ForYou(padding: PaddingValues) {
    val m = App.model; val s = m.settings; val a = m.anilist; val scope = rememberCoroutineScope(); val focus = LocalFocusManager.current
    val draft = rememberTextFieldState(); var status by remember { mutableStateOf<String?>(null) }; var checking by remember { mutableStateOf(false) }; var building by remember { mutableStateOf(false) }; var leaving by remember { mutableStateOf(false) }
    val typed = draft.text.isNotBlank()
    fun check() {
        focus.clearFocus(); checking = true; val key = if (typed) "${draft.text}".filterNot(Char::isWhitespace).trim('"', '\'') else m.tmdbKey
        scope.launch { status = try { Tmdb(key).check(); if (typed) { m.changeTmdbKey(key); draft.clearText(); "Key works and is saved. For You is building your picks." } else { m.discovery.keyChanged(); "Key works." } } catch (e: TmdbProblem) { e.message } finally { checking = false } }
    }
    Form(padding) {
        Section("TMDB", "For You looks for new titles on TMDB (free key from themoviedb.org → Settings → API). Your library itself keeps using Jellyfin's own metadata. The Anime and Anime Movies libraries use AniList instead (below).") {
            if (m.tmdbKey.isNotEmpty() && !typed) ValueRow("Saved key", masked(m.tmdbKey))
            FieldRow(draft, if (m.tmdbKey.isEmpty()) "TMDB API key or read access token" else "Paste a new key to replace it", true)
            ActionRow(if (typed) "Check and save" else "Check saved key", enabled = (typed || m.tmdbKey.isNotEmpty()) && !checking, busy = checking, onClick = ::check)
            status?.let { TextRow(it, true) }
        }
        Section("AniList (Anime libraries)", ANILIST) {
            if (a.signedIn) {
                ValueRow("Logged in as", a.viewer?.name ?: "…"); ActionRow("Rebuild anime picks now") { a.invalidate(); m.scope.launch { a.refresh() } }; ActionRow("Log out of AniList", red = true) { leaving = true }
            } else FormRow(Modifier.padding(vertical = 4.dp)) { Box(Modifier.weight(1f)) { AniListLogin() } }
            ToggleRow("Hide Chinese animation", s.anilistHideChinese) { s.anilistHideChinese = it; a.invalidate() }
            ToggleRow("Include unreleased anime", s.anilistIncludeUnreleased) { s.anilistIncludeUnreleased = it; a.invalidate() }
            ToggleRow("Mark finished anime as Completed", s.anilistMarkFinished) { s.anilistMarkFinished = it }
            PickRow("Titles in", s.anilistTitleLanguage, listOf("" to "AniList setting", "english" to "English", "romaji" to "Romaji", "native" to "Native (日本語)")) { s.anilistTitleLanguage = it }
        }
        Section(footer = LEARN) {
            ToggleRow("On-device AI ranking for anime", s.useOnDeviceAI) { s.useOnDeviceAI = it; m.library.changed() }
            ToggleRow("Count shows I'm watching as liked", s.includeWatchingAsLiked) { s.includeWatchingAsLiked = it; m.library.changed() }
            ToggleRow("Learn from what's on this server", m.learnFromLibrary) { s.learnFromLibrary = if (it) "yes" else "no"; m.library.changed() }
            ActionRow("Rebuild picks now", enabled = !building, busy = building) {
                building = true; m.scope.launch { try { m.library.read(); val x = m.library.source; val l = AnimeLibrary.of(x.name); if (l != null) { a.invalidate(); a.generate(l, null, true) } else m.discovery.build(x.id, null) } finally { building = false } }
            }
            ActionRow("Reset \"Not for me\" on For You picks", enabled = m.storage?.notForMe?.isNotEmpty() == true) { m.storage?.clearNotForMe() }
            ValueRow("AI explanations for anime", "Unavailable")
        }
        Section("Libraries offered") { m.library.sources.forEach { ValueRow(it.name, if (it.id == m.library.source.id) "Selected" else "") } }
    }
    if (leaving) Ask("Log out of AniList?", "Anime picks stop until you log in again. Nothing on your AniList changes.", "Log out", red = true, close = { leaving = false }) { a.logOut() }
}
