package com.jelly.jellyreco.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.ActionRow
import com.jelly.jellyreco.ui.Ask
import com.jelly.jellyreco.ui.BusyRow
import com.jelly.jellyreco.ui.Chevron
import com.jelly.jellyreco.ui.Field
import com.jelly.jellyreco.ui.Form
import com.jelly.jellyreco.ui.FormRow
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.LinkRow
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.Pick
import com.jelly.jellyreco.ui.PickRow
import com.jelly.jellyreco.ui.ProgressBar
import com.jelly.jellyreco.ui.Prompt
import com.jelly.jellyreco.ui.RoundButton
import com.jelly.jellyreco.ui.SearchBox
import com.jelly.jellyreco.ui.Section
import com.jelly.jellyreco.ui.SheetAction
import com.jelly.jellyreco.ui.Swipe
import com.jelly.jellyreco.ui.SwipeRow
import com.jelly.jellyreco.ui.Switch
import com.jelly.jellyreco.ui.TextFieldRow
import com.jelly.jellyreco.ui.TextRow
import com.jelly.jellyreco.ui.ToggleRow
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.press
import com.jelly.jellyreco.ui.textStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private suspend fun scan(c: Jellyfin, id: String) { c.ask("POST", "Items/$id/Refresh", "recursive" to true, "metadataRefreshMode" to "Default", "imageRefreshMode" to "Default", "replaceAllMetadata" to false, "replaceAllImages" to false) }

@Composable
private fun Mono(text: String, modifier: Modifier = Modifier, size: Int = 12) = BasicText(text, modifier, style = textStyle(size.sp, color = if (size < 14) LocalPalette.current.secondary else LocalPalette.current.text).copy(fontFamily = FontFamily.Monospace))

internal fun librariesPage(): Page.Screen {
    var all by mutableStateOf<List<JsonObject>?>(null)
    suspend fun load() { App.model.client?.json("Library/VirtualFolders")?.let { all = it.objects() } }
    return Page.Screen("Libraries", actions = { val nav = LocalNavigator.current; RoundButton(R.drawable.ic_add, "Add library") { nav.sheet("Add library", "Cancel") { pad, close -> AddLibrary(pad) { load(); close() } } } }) { padding ->
        val nav = LocalNavigator.current; val p = LocalPalette.current
        LaunchedEffect(Unit) { while (true) { load(); delay(5000) } }
        Form(padding, ::load) {
            Section(space = 12.dp) {
                if (all == null) BusyRow()
                all?.forEach { f ->
                    val id = f.str("ItemId")
                    SwipeRow(id?.let { Swipe("Scan", R.drawable.ic_refresh, p.green) { act { c -> scan(c, it) } } }) {
                        FormRow(onClick = { nav.open(libraryPage(f)) }) {
                            Column(Modifier.weight(1f).padding(vertical = 3.dp), Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) { Txt(f.str("Name").orEmpty(), Modifier.weight(1f), weight = 600); Txt(f.str("CollectionType") ?: "mixed", size = 12.sp, color = p.secondary) }
                                f.texts("Locations").forEach { Mono(it) }
                                if (f.str("RefreshStatus") == "Active") f.num("RefreshProgress")?.let { ProgressBar(it / 100) }
                            }
                            Chevron()
                        }
                    }
                }
            }
        }
    }
}

/** Folders on the server, with a box to add one by hand and the picker. */
@Composable
private fun Folders(paths: List<String>, add: (String) -> Unit, remove: (String) -> Unit) {
    val p = LocalPalette.current; val nav = LocalNavigator.current; val typed = rememberTextFieldState()
    fun go() { val x = "${typed.text}".trim(); if (x.isNotEmpty()) { add(x); typed.clearText() } }
    paths.forEach { x -> SwipeRow(Swipe("Remove", R.drawable.ic_trash, p.red) { remove(x) }) { FormRow(icon = R.drawable.ic_folder) { Mono(x, Modifier.weight(1f), 15) } } }
    FormRow {
        Box(Modifier.weight(1f)) { Field(typed, "/path/on/server", action = ImeAction.Done, plain = true, onDone = ::go) }
        Icon(R.drawable.ic_folder_add, Modifier.press { nav.sheet("Server", "Cancel") { pad, close -> PathPicker(pad, false) { add(it); close() } } }, 24.dp, label = "Browse the server")
        Txt("Add", Modifier.press(typed.text.isNotBlank(), ::go).padding(6.dp), color = if (typed.text.isBlank()) p.secondary else p.accent)
    }
}

private fun libraryPage(f: JsonObject): Page.Screen {
    val o = LibraryOptions(); val m = App.model; val name = f.str("Name").orEmpty(); val id = f.str("ItemId").orEmpty(); val type = f.str("CollectionType"); var paths by mutableStateOf(f.texts("Locations")); var message by mutableStateOf<String?>(null)
    return Page.Screen(name.ifEmpty { "Library" }, actions = { SaveButtons(o.dirty, o.saving, o::discard) { m.scope.launch { o.save(id) } } }) { padding ->
        val nav = LocalNavigator.current; val p = LocalPalette.current; var renaming by remember { mutableStateOf(false) }; var removing by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (o.dirty) return@LaunchedEffect
            val mine = m.client?.json("Library/VirtualFolders").objects().firstOrNull { it.str("ItemId") == id }; val options = mine?.obj("LibraryOptions")
            // Without the server's own options there's nothing to change: saving would replace them with nothing.
            if (mine == null || options == null) o.problem = "Couldn't read this library's options from the server. Go back and open it again."
            else { paths = mine.texts("Locations"); o.load(type, false, options) }
        }
        fun tell(done: String? = null, go: suspend (Jellyfin) -> Unit) { m.scope.launch { try { m.client?.let { go(it) }; message = done } catch (e: ServerProblem) { message = e.message } } }
        Form(padding) {
            Section("Folders", "Swipe a folder to remove it. Paths are on the server.") {
                Folders(paths, { x -> if (x !in paths) tell("Folder added.") { c -> c.ask("POST", "Library/VirtualFolders/Paths", "refreshLibrary" to true, body = buildJsonObject { put("Name", name); put("PathInfo", buildJsonObject { put("Path", x) }) }); paths = paths + x } }) { x -> tell { c -> c.ask("DELETE", "Library/VirtualFolders/Paths", "name" to name, "path" to x, "refreshLibrary" to true); paths = paths - x } }
            }
            Section("Manage") { ActionRow("Scan library files", R.drawable.ic_refresh) { tell("Scan started.") { scan(it, id) } }; ActionRow("Rename", R.drawable.ic_edit) { renaming = true }; ActionRow("Remove library", R.drawable.ic_trash, red = true) { removing = true } }
            message?.let { Section { TextRow(it, true) } }
            OptionSections(o, type)
            o.note?.let { Section { TextRow(it, icon = R.drawable.ic_check_circle_solid, color = p.green) } }
        }
        if (renaming) Prompt("Rename library", listOf("Name" to name), "Rename", { renaming = false }) { (n) -> tell { c -> c.ask("POST", "Library/VirtualFolders/Name", "name" to name, "newName" to n, "refreshLibrary" to true); nav.back() } }
        if (removing) Ask("Remove ${name.ifEmpty { "this library" }}?", "Removes the library from Jellyfin. Your files on disk aren't deleted.", "Remove library", red = true, close = { removing = false }) { tell { c -> c.ask("DELETE", "Library/VirtualFolders", "name" to name, "refreshLibrary" to true); nav.back() } }
    }
}

private val TYPES = listOf("movies" to "Movies", "tvshows" to "Shows", "music" to "Music", "musicvideos" to "Music videos", "homevideos" to "Home videos and photos", "boxsets" to "Collections", "books" to "Books", "mixed" to "Mixed movies and shows")

@Composable
private fun AddLibrary(padding: PaddingValues, done: suspend () -> Unit) {
    val m = App.model; var type by remember { mutableStateOf("movies") }; var name by remember { mutableStateOf("") }; var paths by remember { mutableStateOf<List<String>>(emptyList()) }; val o = remember { LibraryOptions() }; var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    // A new library starts with jellyfin-web's defaults; only another type starts over.
    LaunchedEffect(type) { o.load(type, true, NEW_LIBRARY) }
    Form(padding) {
        Section(space = 12.dp) { PickRow("Content type", type, TYPES, look = Pick.Purple) { type = it }; TextFieldRow("Display name", name, "Display name") { name = it } }
        Section("Folders", "Folders on the server. Swipe one to remove it.") { Folders(paths, { if (it !in paths) paths = paths + it }) { paths = paths - it } }
        OptionSections(o, type)
        problem?.let { Section { TextRow(it, true, LocalPalette.current.red) } }
        SheetAction("Create", name.isNotBlank() && paths.isNotEmpty() && !busy && o.ready, busy) { m.scope.launch {
            busy = true; problem = null
            try { m.client?.ask("POST", "Library/VirtualFolders", "name" to name.trim(), "refreshLibrary" to true, "collectionType" to type.takeIf { it != "mixed" }, body = buildJsonObject { put("LibraryOptions", o.options.with("PathInfos", JsonArray(paths.map { x -> buildJsonObject { put("Path", x) } }))) }); done() } catch (e: ServerProblem) { problem = e.message } finally { busy = false }
        } }
    }
}

// A library's options, as in jellyfin-web

private val NEW_LIBRARY = buildJsonObject {
    for (k in listOf("Enabled", "EnableRealtimeMonitor", "EnablePhotos", "EnableInternetProviders", "EnableAutomaticSeriesGrouping", "SaveSubtitlesWithMedia", "RequirePerfectSubtitleMatch", "EnableTrickplayImageExtraction", "EnableLUFSScan")) put(k, true)
    for (k in listOf("EnableArchiveMediaFiles", "SaveLocalMetadata", "EnableEmbeddedTitles", "EnableEmbeddedExtrasTitles", "EnableEmbeddedEpisodeInfos", "SkipSubtitlesIfEmbeddedSubtitlesPresent", "SkipSubtitlesIfAudioTrackMatches", "SaveLyricsWithMedia", "AutomaticallyAddToCollection", "ExtractTrickplayImagesDuringLibraryScan", "SaveTrickplayWithMedia", "EnableChapterImageExtraction", "ExtractChapterImagesDuringLibraryScan", "PreferNonstandardArtistsTag", "UseCustomTagDelimiters")) put(k, false)
    put("AutomaticRefreshIntervalDays", 0); put("SeasonZeroDisplayName", "Specials"); put("AllowEmbeddedSubtitles", "AllowAll"); for (k in listOf("CustomTagDelimiters", "DelimiterWhitelist", "TypeOptions")) put(k, JsonArray(emptyList()))
}

class Extension(val name: String, val on: Boolean)

class LibraryOptions {
    var options by mutableStateOf(JsonObject(emptyMap())); private set
    var available by mutableStateOf<JsonObject?>(null); private set
    var cultures by mutableStateOf<List<JsonObject>>(emptyList()); private set
    var countries by mutableStateOf<List<JsonObject>>(emptyList()); private set
    private var original by mutableStateOf<JsonObject?>(null)
    var problem by mutableStateOf<String?>(null); var note by mutableStateOf<String?>(null); var saving by mutableStateOf(false); private set
    val ready get() = available != null
    val dirty get() = original != null && options != original

    suspend fun load(type: String?, new: Boolean, first: JsonObject) {
        options = first; available = null; original = null; problem = null; val c = App.model.client ?: return
        try {
            val a = c.ask("GET", "Libraries/AvailableOptions", "libraryContentType" to type?.takeIf { it.isNotEmpty() && it != "mixed" }, "isNewLibrary" to new) as? JsonObject ?: JsonObject(emptyMap())
            if (cultures.isEmpty()) cultures = c.json("Localization/Cultures").objects(); if (countries.isEmpty()) countries = c.json("Localization/Countries").objects()
            options = filled(options, a); original = options; available = a
        } catch (e: ServerProblem) { problem = e.message }
    }
    fun discard() { original?.let { options = it }; note = null }
    suspend fun save(id: String) {
        val c = App.model.client ?: return; saving = true; problem = null
        try {
            // Jellyfin makes every folder again that's in what's sent: send the ones it has now, not the ones from when the page was opened.
            c.json("Library/VirtualFolders").objects().firstOrNull { it.str("ItemId") == id }?.obj("LibraryOptions")?.at("PathInfos")?.let { options = options.with("PathInfos", it) }
            val sent = options; c.ask("POST", "Library/VirtualFolders/LibraryOptions", body = buildJsonObject { put("Id", id); put("LibraryOptions", sent) }); original = sent; note = "Saved to the server."
        } catch (e: ServerProblem) { problem = e.message } finally { saving = false }
    }
    fun set(k: String, v: JsonElement) { options = options.with(k, v); note = null }
    fun set(k: String, v: Boolean) = set(k, JsonPrimitive(v))
    fun set(k: String, v: String) = set(k, JsonPrimitive(v))
    fun flag(k: String, other: Boolean = false) = options.bool(k) ?: other
    fun text(k: String, other: String = "") = options.str(k)?.ifEmpty { null } ?: other
    fun extensions(k: String) = available?.let { extensions(it, k) }.orEmpty()
    fun type(t: String) = options.objects("TypeOptions").firstOrNull { it.str("Type") == t } ?: buildJsonObject { put("Type", t) }
    fun setType(t: String, vararg change: Pair<String, JsonElement>) {
        val l = options.objects("TypeOptions"); var o = type(t); change.forEach { (k, v) -> o = o.with(k, v) }
        set("TypeOptions", JsonArray(if (l.any { it.str("Type") == t }) l.map { if (it.str("Type") == t) o else it } else l + o))
    }

    companion object {
        fun extensions(o: JsonObject, k: String) = o.objects(k).mapNotNull { x -> x.str("Name")?.let { Extension(it, x.bool("DefaultEnabled") ?: false) } }
        /** In the chosen order; ones it doesn't have yet come first, as in jellyfin-web. */
        fun ordered(all: List<Extension>, order: List<String>) = all.sortedBy { order.indexOf(it.name) }
        /** jellyfin-web saves complete lists: what isn't chosen yet gets its default. */
        fun filled(first: JsonObject, a: JsonObject): JsonObject {
            var o = first
            fun JsonObject.list(k: String) = if (at(k) is JsonArray) texts(k) else null
            fun chosen(all: List<Extension>, now: List<String>?) = texts(all.filter { x -> now?.contains(x.name) ?: x.on }.map { it.name })
            fun off(all: List<Extension>, now: List<String>?) = texts(now ?: all.filter { !it.on }.map { it.name })
            fun order(all: List<Extension>, now: List<String>?) = texts(ordered(all, now.orEmpty()).map { it.name })
            o = o.with("MetadataSavers", chosen(extensions(a, "MetadataSavers"), o.list("MetadataSavers"))); o = o.with("LocalMetadataReaderOrder", order(extensions(a, "MetadataReaders"), o.list("LocalMetadataReaderOrder")))
            for ((k, off, order) in listOf(Triple("SubtitleFetchers", "DisabledSubtitleFetchers", "SubtitleFetcherOrder"), Triple("LyricFetchers", "DisabledLyricFetchers", "LyricFetcherOrder"), Triple("MediaSegmentProviders", "DisabledMediaSegmentProviders", "MediaSegmentProviderOrder"))) { val all = extensions(a, k); o = o.with(off, off(all, o.list(off))); o = o.with(order, order(all, o.list(order))) }
            val types = o.objects("TypeOptions").toMutableList()
            for (t in a.objects("TypeOptions")) {
                val type = t.str("Type") ?: continue; val i = types.indexOfFirst { it.str("Type") == type }; var x = if (i >= 0) types[i] else buildJsonObject { put("Type", type) }
                for ((from, to, order) in listOf(Triple("MetadataFetchers", "MetadataFetchers", "MetadataFetcherOrder"), Triple("ImageFetchers", "ImageFetchers", "ImageFetcherOrder"), Triple("SimilarItemProviders", "SimilarItemProviders", "SimilarItemProviderOrder"))) {
                    val all = extensions(t, from); if (from == "SimilarItemProviders" && all.isEmpty()) continue; x = x.with(to, chosen(all, x.list(to))); x = x.with(order, order(all, x.list(order)))
                }
                if (i >= 0) types[i] = x else types += x
            }
            return o.with("TypeOptions", JsonArray(types))
        }
    }
}

private val LABELS = mapOf("Series" to "Shows", "Season" to "Seasons", "Episode" to "Episodes", "Movie" to "Movies", "MusicVideo" to "Music videos", "MusicAlbum" to "Albums", "MusicArtist" to "Artists", "Audio" to "Songs", "BoxSet" to "Collections", "Book" to "Books", "AudioBook" to "Audiobooks", "Person" to "People", "Video" to "Videos", "Photo" to "Photos", "PhotoAlbum" to "Photo albums", "Trailer" to "Trailers")

@Composable
private fun OptionSections(o: LibraryOptions, content: String?) {
    o.problem?.let { Section { TextRow(it, true, LocalPalette.current.red) } }; if (!o.ready) { if (o.problem == null) Section { BusyRow() }; return }
    val nav = LocalNavigator.current; val type = content.orEmpty().let { if (it == "mixed") "" else it }; val tv = type == "tvshows"; val music = type == "music"; val embedded = type !in setOf("books", "boxsets", "playlists", "music"); val subtitles = type in setOf("", "tvshows", "movies", "musicvideos", "mixed"); val chapters = type in setOf("", "homevideos", "movies", "musicvideos", "tvshows")
    @Composable fun row(label: String, help: String?, k: String, other: Boolean = false) = ToggleRow(label, o.flag(k, other), help) { o.set(k, it) }
    fun languages(three: Boolean) = o.cultures.mapNotNull { c -> c.str(if (three) "ThreeLetterISOLanguageName" else "TwoLetterISOLanguageName")?.takeIf { it.isNotEmpty() }?.let { it to (c.str("DisplayName") ?: it) } }

    Section("General") {
        row("Enabled", "Include this library in scans and on your home screen.", "Enabled", true); row("Real-time monitoring", "Changes to files are picked up straight away on supported file systems.", "EnableRealtimeMonitor")
        if (type == "homevideos" || type == "photos") row("Display photos", null, "EnablePhotos"); if (music) row("Audio normalization (LUFS scan)", "Analyses loudness so tracks play at a similar volume.", "EnableLUFSScan")
        if (tv) row("Automatically merge series spread across multiple folders", null, "EnableAutomaticSeriesGrouping"); if (type == "movies" || type.isEmpty()) row("Automatically add to collection", "Movies of the same collection (from TMDB) are grouped.", "AutomaticallyAddToCollection")
        if (tv) TextFieldRow("Season zero display name", o.text("SeasonZeroDisplayName"), "Specials") { o.set("SeasonZeroDisplayName", it) }
    }
    Section("Metadata") {
        PickRow("Preferred download language", o.text("PreferredMetadataLanguage"), listOf("" to "Server default") + languages(false)) { o.set("PreferredMetadataLanguage", it) }
        PickRow("Country/region", o.text("MetadataCountryCode"), listOf("" to "Server default") + o.countries.mapNotNull { c -> c.str("TwoLetterISORegionName")?.takeIf { it.isNotEmpty() }?.let { it to (c.str("DisplayName") ?: it) } }) { o.set("MetadataCountryCode", it) }
        val days = o.options.num("AutomaticRefreshIntervalDays")?.toInt() ?: 0; PickRow("Automatically refresh metadata from the internet", days, (listOf(0, 30, 60, 90) + days).distinct().sorted().map { it to if (it == 0) "Never" else "Every $it days" }) { o.set("AutomaticRefreshIntervalDays", JsonPrimitive(it)) }
        if (embedded) { row("Prefer embedded titles over filenames", "Uses the title stored inside the file, if there is one.", "EnableEmbeddedTitles"); if (o.flag("EnableEmbeddedTitles")) row("Prefer embedded titles for extras", null, "EnableEmbeddedExtrasTitles") }
        if (tv) row("Prefer embedded episode information over filenames", null, "EnableEmbeddedEpisodeInfos"); row("Save artwork into media folders", "Images and metadata are kept next to your media, where other apps can use them.", "SaveLocalMetadata")
    }
    val savers = o.extensions("MetadataSavers"); if (savers.isNotEmpty()) Section("Metadata savers", "File formats to save your metadata to.") { savers.forEach { x -> val now = o.options.texts("MetadataSavers"); ToggleRow(x.name, x.name in now) { on -> o.set("MetadataSavers", texts(now.filter { it != x.name } + if (on) listOf(x.name) else emptyList())) } } }
    val readers = o.extensions("MetadataReaders"); if (readers.size > 1) Ranked("Metadata readers", "Local metadata sources in order of priority. The first file found is read.", LibraryOptions.ordered(readers, o.options.texts("LocalMetadataReaderOrder")), null) { _, order -> o.set("LocalMetadataReaderOrder", texts(order)) }

    o.available!!.objects("TypeOptions").forEach { t ->
        val kind = t.str("Type").orEmpty(); val label = LABELS[kind] ?: kind; val now = o.type(kind)
        @Composable fun list(title: String, help: String, k: String, order: String, more: (@Composable () -> Unit)? = null) { val all = LibraryOptions.extensions(t, k); if (all.isNotEmpty()) Ranked("$label: $title", help, LibraryOptions.ordered(all, now.texts(order)), now.texts(k), more) { on, l -> o.setType(kind, k to texts(on), order to texts(l)) } }
        list("metadata downloaders", "Enable and rank your preferred metadata downloaders. Lower priority downloaders are only used to fill in missing information.", "MetadataFetchers", "MetadataFetcherOrder")
        list("image downloaders", "Enable and rank your preferred image fetchers in order of priority.", "ImageFetchers", "ImageFetcherOrder") { LinkRow("Fetcher settings", R.drawable.ic_photos) { nav.open(Page.Screen("$label: images") { Images(it, o, kind, t) }) } }
        list("similar item providers", "Enable and rank the sources used for similar items.", "SimilarItemProviders", "SimilarItemProviderOrder")
    }
    /** Saved as the ones that are off, and an order. */
    @Composable fun off(title: String, help: String, k: String, disabled: String, order: String) { val all = o.extensions(k); if (all.isNotEmpty()) { val no = o.options.texts(disabled); Ranked(title, help, LibraryOptions.ordered(all, o.options.texts(order)), all.map { it.name } - no.toSet()) { on, l -> o.set(disabled, texts(l - on.toSet())); o.set(order, texts(l)) } } }
    if (subtitles) {
        Section("Subtitles") {
            PickRow("Allow embedded subtitles", o.text("AllowEmbeddedSubtitles", "AllowAll"), listOf("AllowAll" to "Allow all", "AllowText" to "Allow text", "AllowImage" to "Allow image", "AllowNone" to "Allow none")) { o.set("AllowEmbeddedSubtitles", it) }
            val chosen = o.options.texts("SubtitleDownloadLanguages"); FormRow(onClick = { nav.open(Page.Screen("Download languages") { Languages(it, o, languages(true)) }) }) { Txt("Download languages", Modifier.weight(1f)); Txt(if (chosen.isEmpty()) "None" else chosen.joinToString(", "), Modifier.weight(1f, false), color = LocalPalette.current.secondary, lines = 1); Chevron() }
            row("Only download subtitles that are a perfect match for my video files", null, "RequirePerfectSubtitleMatch", true); row("Skip if the video already has embedded subtitles", null, "SkipSubtitlesIfEmbeddedSubtitlesPresent"); row("Skip if the default audio track matches the download language", null, "SkipSubtitlesIfAudioTrackMatches"); row("Save subtitles into media folders", null, "SaveSubtitlesWithMedia", true)
        }
        off("Subtitle downloaders", "Enable and rank your preferred subtitle downloaders in order of priority.", "SubtitleFetchers", "DisabledSubtitleFetchers", "SubtitleFetcherOrder")
    }
    if (music) {
        off("Lyric downloaders", "Enable and rank your preferred lyric downloaders in order of priority.", "LyricFetchers", "DisabledLyricFetchers", "LyricFetcherOrder")
        Section("Lyrics and tags") {
            row("Save lyrics into media folders", null, "SaveLyricsWithMedia"); row("Prefer the non-standard artists tag", "Use the ARTISTS tag instead of ARTIST when available.", "PreferNonstandardArtistsTag"); row("Use custom tag delimiters", null, "UseCustomTagDelimiters")
            if (o.flag("UseCustomTagDelimiters")) { TextFieldRow("Custom tag delimiters", o.options.texts("CustomTagDelimiters").joinToString(""), "e.g. ;/", "Each character splits a tag.") { x -> o.set("CustomTagDelimiters", texts(x.map { "$it" })) }; TagsRow("Delimiter whitelist", "Add a name", false, o.options.texts("DelimiterWhitelist")) { o.set("DelimiterWhitelist", texts(it)) } }
        }
    }
    off("Media segment providers", "Enable and rank the providers that find intros, credits and other segments.", "MediaSegmentProviders", "DisabledMediaSegmentProviders", "MediaSegmentProviderOrder")
    if (chapters) Section("Trickplay and chapter images") {
        row("Enable trickplay image extraction", "Preview pictures while you scrub through a video.", "EnableTrickplayImageExtraction"); row("Extract trickplay images during the library scan", "Otherwise they're made by the scheduled task.", "ExtractTrickplayImagesDuringLibraryScan"); row("Save trickplay images into media folders", null, "SaveTrickplayWithMedia")
        row("Enable chapter image extraction", null, "EnableChapterImageExtraction"); row("Extract chapter images during the library scan", null, "ExtractChapterImagesDuringLibraryScan")
    }
}

/** Extensions with arrows for their order, and a switch when they can be off (`on` null: they can't). */
@Composable
private fun Ranked(title: String, help: String, all: List<Extension>, on: List<String>?, more: (@Composable () -> Unit)? = null, change: (List<String>, List<String>) -> Unit) = Section(title, help) {
    val names = all.map { it.name }; val p = LocalPalette.current
    fun move(i: Int, d: Int) = change(on.orEmpty(), names.toMutableList().apply { add(i + d, removeAt(i)) })
    names.forEachIndexed { i, n -> FormRow {
        if (on == null) Icon(R.drawable.ic_stacks, size = 20.dp, color = p.secondary); Txt(n, Modifier.weight(1f))
        @Composable fun arrow(icon: Int, label: String, can: Boolean, d: Int) = Box(Modifier.press(can) { move(i, d) }.padding(4.dp)) { Icon(icon, size = 22.dp, color = p.text.copy(alpha = if (can) 1f else 0.3f), label = label) }
        arrow(R.drawable.ic_arrow_up, "Higher priority", i > 0, -1); arrow(R.drawable.ic_expand_more, "Lower priority", i < names.lastIndex, 1)
        if (on != null) Box(Modifier.press { change(if (n in on) on - n else on + n, names) }) { Switch(n in on) }
    } }
    more?.invoke()
}

/** Which pictures to download, and how many backdrops. */
@Composable
private fun Images(padding: PaddingValues, o: LibraryOptions, type: String, available: JsonObject) {
    val kinds = available.texts("SupportedImageTypes")
    fun config(k: String) = o.type(type).objects("ImageOptions").firstOrNull { it.str("Type") == k } ?: available.objects("DefaultImageOptions").firstOrNull { it.str("Type") == k }
    fun limit(k: String) = config(k)?.num("Limit")?.toInt() ?: if (k == "Primary" && config(k) == null) 1 else 0
    fun width(k: String) = config(k)?.num("MinWidth")?.toInt() ?: 0
    fun set(k: String, n: Int, w: Int) = o.setType(type, "ImageOptions" to JsonArray((kinds - "Backdrop" + kinds.filter { it == "Backdrop" }).map { x -> buildJsonObject { put("Type", x); put("Limit", if (x == k) n else limit(x)); put("MinWidth", if (x == k) w else width(x)) } }))
    Form(padding) {
        Section("Images to download") { (kinds - "Backdrop").forEach { k -> ToggleRow(if (k == "BoxRear") "Box (rear)" else k, limit(k) > 0) { set(k, if (it) 1 else 0, 0) } } }
        if ("Backdrop" in kinds) Section("Backdrops") {
            NumberRow("Maximum number of backdrops per item", "${limit("Backdrop")}", min = 0.0) { set("Backdrop", it.toIntOrNull() ?: 0, width("Backdrop")) }; NumberRow("Minimum backdrop download width", "${width("Backdrop")}", min = 0.0) { set("Backdrop", limit("Backdrop"), it.toIntOrNull() ?: 0) }
        }
    }
}

@Composable
private fun Languages(padding: PaddingValues, o: LibraryOptions, all: List<Pair<String, String>>) {
    val word = rememberTextFieldState(); val w = "${word.text}".trim(); val chosen = o.options.texts("SubtitleDownloadLanguages")
    Form(padding) {
        SearchBox(word, "Search languages", 0.dp)
        Section(space = 16.dp) { all.filter { w.isEmpty() || it.second.contains(w, true) || it.first.contains(w, true) }.forEach { (code, name) -> val on = code in chosen; FormRow(onClick = { o.set("SubtitleDownloadLanguages", texts(if (on) chosen - code else chosen + code)) }) { Txt(name, Modifier.weight(1f)); if (on) Icon(R.drawable.ic_check, size = 20.dp, label = "Chosen") } } }
    }
}
