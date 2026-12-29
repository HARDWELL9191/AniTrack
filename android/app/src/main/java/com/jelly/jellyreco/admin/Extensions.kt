package com.jelly.jellyreco.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.ActionRow
import com.jelly.jellyreco.ui.Ask
import com.jelly.jellyreco.ui.BusyRow
import com.jelly.jellyreco.ui.Chevron
import com.jelly.jellyreco.ui.Form
import com.jelly.jellyreco.ui.FormRow
import com.jelly.jellyreco.ui.LinkRow
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.Prompt
import com.jelly.jellyreco.ui.RoundButton
import com.jelly.jellyreco.ui.SearchBox
import com.jelly.jellyreco.ui.Section
import com.jelly.jellyreco.ui.Swipe
import com.jelly.jellyreco.ui.SwipeRow
import com.jelly.jellyreco.ui.TextFieldRow
import com.jelly.jellyreco.ui.TextRow
import com.jelly.jellyreco.ui.ToggleRow
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.ValueRow
import com.jelly.jellyreco.ui.glass
import com.jelly.jellyreco.ui.openLink
import com.jelly.jellyreco.ui.press
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

// Plugins

@Composable
internal fun Plugins(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }
    suspend fun load() { m.client?.json("Plugins")?.let { all = it.objects().sortedBy { x -> x.str("Name") } } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        Section(space = 12.dp) {
            if (all == null) BusyRow()
            all?.forEach { x ->
                val status = x.str("Status").orEmpty(); val path = "Plugins/${x.str("Id")}/${x.str("Version").orEmpty()}"
                SwipeRow(when (status) { "Active" -> Swipe("Disable", R.drawable.ic_pause_circle, p.orange) { act { it.ask("POST", "$path/Disable"); load() } }; "Disabled" -> Swipe("Enable", R.drawable.ic_play_circle, p.green) { act { it.ask("POST", "$path/Enable"); load() } }; else -> null },
                    if (x.bool("CanUninstall") == true) Swipe("Uninstall", R.drawable.ic_trash, p.red) { act { it.ask("DELETE", path); load() } } else null) {
                    FormRow(onClick = { nav.open(pluginPage(x)) }) {
                        Column(Modifier.weight(1f).padding(vertical = 3.dp), Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) { Txt(x.str("Name").orEmpty(), Modifier.weight(1f), weight = 600); Txt(status, size = 12.sp, weight = 600, color = if (status == "Active") p.green else p.orange) }
                            Txt("Version ${x.str("Version") ?: "?"}", size = 12.sp, color = p.secondary); x.str("Description")?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 11.sp, color = p.secondary, lines = 3) }
                        }
                        Chevron()
                    }
                }
            }
        }
    }
}

fun newer(a: String, b: String): Boolean { val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }; val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }; for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0); if (d != 0) return d > 0 }; return false }

@Composable
internal fun Catalog(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }; var mine by remember { mutableStateOf<List<JsonObject>>(emptyList()) }; var fresh by remember { mutableStateOf<Set<String>>(emptySet()) }; var message by remember { mutableStateOf<String?>(null) }; val word = rememberTextFieldState()
    suspend fun load() { val c = m.client ?: return; all = c.json("Packages").objects().sortedBy { it.str("Name") }; mine = c.json("Plugins").objects() }
    LaunchedEffect(Unit) { load() }
    fun id(x: JsonObject) = x.str("Guid").orEmpty() + x.str("Name").orEmpty()
    fun bare(s: String?) = s.orEmpty().replace("-", "").lowercase()
    fun install(x: JsonObject, v: JsonObject, first: Boolean) { val name = x.str("Name").orEmpty(); m.scope.launch { try { m.client?.ask("POST", "Packages/Installed/$name", "assemblyGuid" to x.str("Guid"), "version" to v.str("Version"), "repositoryUrl" to v.str("RepositoryUrl")); message = "${if (first) "Installing" else "Updating"} $name. Restart the server to finish."; fresh = fresh + id(x) } catch (e: ServerProblem) { message = e.message } } }
    Form(padding, ::load) {
        SearchBox(word, "Search plugins", 0.dp)
        message?.let { Section(space = 12.dp) { TextRow(it, true) } }; if (all == null) Section { BusyRow() }
        all.orEmpty().filter { it.str("Name").orEmpty().contains("${word.text}".trim(), true) }.groupBy { it.str("Category") ?: "Other" }.toSortedMap().forEach { (category, list) ->
            Section(category) {
                list.forEach { x ->
                    val latest = x.objects("Versions").firstOrNull(); val v = latest?.str("Version"); val have = mine.filter { bare(it.str("Id")) == bare(x.str("Guid")) || it.str("Name").equals(x.str("Name"), true) }
                    // While an update waits for the restart, two versions are listed.
                    val old = have.mapNotNull { it.str("Version") }.reduceOrNull { a, b -> if (newer(a, b)) a else b }?.takeIf { v != null && newer(v, it) && id(x) !in fresh }
                    FormRow {
                        Column(Modifier.weight(1f).padding(vertical = 6.dp).align(Alignment.Top), Arrangement.spacedBy(3.dp)) {
                            Txt(x.str("Name").orEmpty(), weight = 600); (x.str("Overview") ?: x.str("Description"))?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = p.secondary, lines = 3) }; v?.let { Txt("Latest $it" + (old?.let { o -> " · you have $o" } ?: ""), size = 11.sp, color = p.secondary) }
                        }
                        @Composable fun button(t: String) = Txt(t, Modifier.align(Alignment.Top).padding(top = 7.dp).press { latest?.let { install(x, it, have.isEmpty()) } }.glass().padding(horizontal = 10.dp, vertical = 3.dp), 15.sp, color = p.accent, lines = 1)
                        if (old != null) button("Update") else if (id(x) in fresh || have.isNotEmpty()) Txt("Installed", Modifier.align(Alignment.Top).padding(top = 7.dp), 12.sp, 600, p.green) else if (latest != null) button("Install")
                    }
                }
            }
        }
    }
}

internal fun repositoriesPage(): Page.Screen {
    var all by mutableStateOf<List<JsonObject>?>(null); var adding by mutableStateOf(false); var message by mutableStateOf<String?>(null); val m = App.model
    suspend fun load() { m.client?.json("Repositories")?.let { all = it.objects() } }
    fun save(l: List<JsonObject>) { all = l; m.scope.launch { message = try { m.client?.ask("POST", "Repositories", body = JsonArray(l)); null } catch (e: ServerProblem) { e.message } } }
    return Page.Screen("Repositories", actions = { RoundButton(R.drawable.ic_add, "Add", onClick = { if (all != null) adding = true }) }) { padding ->
        val p = LocalPalette.current; LaunchedEffect(Unit) { load() }
        Form(padding, ::load) {
            message?.let { Section(space = 12.dp) { TextRow(it, true, p.red) } }
            Section(space = 12.dp) { if (all == null) BusyRow(); val l = all.orEmpty(); l.forEachIndexed { i, r -> SwipeRow(Swipe("Delete", R.drawable.ic_trash, p.red) { save(l.filterIndexed { n, _ -> n != i }) }) { ToggleRow(r.str("Name") ?: "Repository", r.bool("Enabled") ?: true, r.str("Url")) { on -> save(l.mapIndexed { n, x -> if (n == i) x.with("Enabled", JsonPrimitive(on)) else x }) } } } }
        }
        if (adding) Prompt("Add repository", listOf("Name" to "", "Repository URL" to ""), "Add", { adding = false }) { (n, u) -> if (u.isNotBlank()) save(all.orEmpty() + buildJsonObject { put("Name", n); put("Url", u.trim()); put("Enabled", true) }) }
    }
}

// A plugin's own settings, whatever they are: every value of its configuration as a row

private fun pluginPage(x: JsonObject): Page.Screen {
    val id = x.str("Id").orEmpty(); val m = App.model; var now by mutableStateOf(JsonObject(emptyMap())); var original by mutableStateOf<JsonObject?>(null); var pages by mutableStateOf<List<Pair<String, String>>>(emptyList()); var loaded by mutableStateOf(false); var saving by mutableStateOf(false); var message by mutableStateOf<String?>(null)
    fun save() { m.scope.launch { saving = true; val sent = now; message = try { m.client?.ask("POST", "Plugins/$id/Configuration", body = sent); original = sent; "Saved to the server." } catch (e: ServerProblem) { e.message }; saving = false } }
    // Never without the plugin's own configuration: saving would replace it with nothing.
    return Page.Screen(x.str("Name") ?: "Plugin", actions = { SaveButtons(original != null && now != original, saving, { original?.let { now = it } }, ::save) }) { padding ->
        val context = LocalContext.current; val p = LocalPalette.current
        LaunchedEffect(Unit) {
            if (original != null && now != original) return@LaunchedEffect; val c = m.client ?: return@LaunchedEffect
            try { (c.ask("GET", "Plugins/$id/Configuration") as? JsonObject)?.let { now = it; original = it } } catch (e: ServerProblem) { if (e.code != 404) { message = "Couldn't read this plugin's settings: ${e.message} Go back and open it again."; return@LaunchedEffect } }
            pages = c.json("web/ConfigurationPages").objects().filter { it.str("PluginId").orEmpty().replace("-", "").equals(id.replace("-", ""), true) }.mapNotNull { o -> o.str("Name")?.let { it to (o.str("DisplayName") ?: it) } }; loaded = true
        }
        Form(padding) {
            message?.let { Section(space = 12.dp) { TextRow(it, true) } }
            Section(space = 12.dp) { ValueRow("Version", x.str("Version") ?: "?"); ValueRow("Status", x.str("Status") ?: "?"); x.str("Description")?.takeIf { it.isNotEmpty() }?.let { TextRow(it, true) } }
            if (!loaded) { if (message == null) Section { BusyRow() } } else if (now.isEmpty()) Section { TextRow("This plugin has no settings.") } else Section("Settings") { ObjectRows({ now }) { now = it } }
            if (pages.isNotEmpty()) Section("Plugin pages", "This plugin also has its own settings page made for the web dashboard.") { pages.forEach { (n, d) -> LinkRow("Open $d in the browser", R.drawable.ic_language) { m.client?.let { openLink(context, "${"${it.server}".trimEnd('/')}/web/#/configurationpage?name=${android.net.Uri.encode(n)}") } } } }
        }
    }
}

/** "EnableHwDecoding" → "Enable Hw Decoding"; runs of capitals ("URL") stay together. */
fun spaced(key: String): String { val k = key.replaceFirstChar { it.uppercase() }; return buildString { k.forEachIndexed { i, c -> if (i > 0 && c.isUpperCase() && !(k[i - 1].isUpperCase() && (i + 1 >= k.length || k[i + 1].isUpperCase()))) append(' '); append(c) } } }

@Composable
private fun ObjectRows(get: () -> JsonObject, set: (JsonObject) -> Unit) = get().keys.sorted().forEach { k -> ValueOf(k, { get()[k] ?: JsonNull }) { set(JsonObject(get() + (k to it))) } }

@Composable
private fun ValueOf(name: String, get: () -> JsonElement, set: (JsonElement) -> Unit) {
    val label = spaced(name); val nav = LocalNavigator.current; val p = LocalPalette.current
    when (val v = get()) {
        is JsonPrimitive -> if (!v.isString && v.booleanOrNull != null) ToggleRow(label, v.booleanOrNull == true) { set(JsonPrimitive(it)) }
            else if (!v.isString && v.doubleOrNull != null) { val real = '.' in v.content || 'e' in v.content || 'E' in v.content; NumberRow(label, v.content) { t -> val x = t.replace(',', '.').trim(); if (real) x.toDoubleOrNull()?.let { set(JsonPrimitive(it)) } else (if (x.isEmpty()) 0L else x.toLongOrNull())?.let { set(JsonPrimitive(it)) } } }
            else {
                val t = v.contentOrNull.orEmpty(); val secret = Regex("password|secret|token|apikey", RegexOption.IGNORE_CASE).containsMatchIn(name)
                // Nothing typed yet stays "nothing", not an empty text.
                val change = { x: String -> if (x != t) set(JsonPrimitive(x)) }
                if (!secret && (Regex("css|script|template|description", RegexOption.IGNORE_CASE).containsMatchIn(name) || t.length > 120 || '\n' in t)) LongTextRow(label, t, null, change) else TextFieldRow(label, t, label, secret = secret, change = change)
            }
        is JsonArray -> if (v.all { it is JsonPrimitive }) { val numbers = v.firstOrNull().let { it is JsonPrimitive && !it.isString && it.doubleOrNull != null }; TagsRow(label, "Add", numbers, v.map { (it as JsonPrimitive).content }) { l -> set(if (numbers) JsonArray(l.mapNotNull { it.toLongOrNull() }.map(::JsonPrimitive)) else texts(l)) } }
            else FormRow(onClick = { nav.open(Page.Screen(label) { ListPage(it, label, { get() as? JsonArray ?: JsonArray(emptyList()) }, set) }) }) { Txt(label, Modifier.weight(1f)); Txt("${v.size}", color = p.secondary); Chevron() }
        is JsonObject -> LinkRow(label) { nav.open(Page.Screen(label) { pad -> Form(pad) { Section(space = 12.dp) { ObjectRows({ get() as? JsonObject ?: JsonObject(emptyMap()) }, set) } } }) }
    }
}

@Composable
private fun ListPage(padding: PaddingValues, label: String, get: () -> JsonArray, set: (JsonElement) -> Unit) = Form(padding) {
    Section(space = 12.dp) {
        val l = get(); if (l.isEmpty()) TextRow("Empty")
        l.indices.forEach { i -> SwipeRow(Swipe("Remove", R.drawable.ic_trash, LocalPalette.current.red) { set(JsonArray(get().filterIndexed { n, _ -> n != i })) }) { ValueOf("$label ${i + 1}", { get().getOrElse(i) { JsonNull } }) { v -> set(JsonArray(get().mapIndexed { n, x -> if (n == i) v else x })) } } }
    }
}

// Backups (Jellyfin 10.11 and newer)

@Composable
internal fun Backups(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }; var message by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var restore by remember { mutableStateOf<String?>(null) }
    var database by remember { mutableStateOf(true) }; var metadata by remember { mutableStateOf(true) }; var subtitles by remember { mutableStateOf(true) }; var trickplay by remember { mutableStateOf(false) }
    suspend fun load() { try { all = m.client?.ask("GET", "Backup").objects().sortedByDescending { it.str("DateCreated") } } catch (e: ServerProblem) { message = "Backups need Jellyfin 10.11 or newer. (${e.message})"; if (all == null) all = emptyList() } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        message?.let { Section(space = 12.dp) { TextRow(it, true) } }
        Section("Create a backup") {
            ToggleRow("Database (users, watch history, settings)", database) { database = it }; ToggleRow("Metadata and images", metadata) { metadata = it }; ToggleRow("Subtitles", subtitles) { subtitles = it }; ToggleRow("Trickplay images", trickplay, "Large") { trickplay = it }
            ActionRow("Create backup", R.drawable.ic_archive, enabled = !busy, busy = busy) { m.scope.launch { busy = true; try { m.client?.ask("POST", "Backup/Create", body = buildJsonObject { put("Metadata", metadata); put("Trickplay", trickplay); put("Subtitles", subtitles); put("Database", database) }, seconds = 3600); message = "Backup created."; load() } catch (e: ServerProblem) { message = e.message } finally { busy = false } } }
        }
        Section("Backups on the server") {
            if (all == null) BusyRow() else if (all!!.isEmpty()) TextRow("No backups yet.")
            all?.forEach { b -> SwipeRow(Swipe("Restore", R.drawable.ic_undo_restore, p.red) { restore = b.str("Path") }) { FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Txt(instant(b.str("DateCreated"))?.let { when_(context, it) } ?: b.str("DateCreated") ?: "Backup"); val on = b.obj("Options").orEmpty().filter { it.value.truth() }.keys.sorted().joinToString(", ")
                Txt(listOf("Jellyfin ${b.str("ServerVersion") ?: "?"}", on, b.str("Path").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), size = 12.sp, color = p.secondary)
            } } } }
        }
    }
    restore?.let { path -> Ask("Restore this backup?", "The server restarts and replaces its current data with this backup.", "Restore", red = true, close = { restore = null }) { m.scope.launch { message = try { m.client?.ask("POST", "Backup/Restore", body = buildJsonObject { put("ArchiveFileName", path) }); "Restoring. The server restarts." } catch (e: ServerProblem) { e.message } } } }
}

// Live TV: where channels and guides come from

@Composable
internal fun LiveTvSetup(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; val nav = LocalNavigator.current; var config by remember { mutableStateOf<JsonObject?>(null) }; var types by remember { mutableStateOf<List<String>>(emptyList()) }; var message by remember { mutableStateOf<String?>(null) }; var asking by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }
    suspend fun load() { val c = m.client ?: return; (c.json("System/Configuration/livetv") as? JsonObject)?.let { config = it }; types = c.json("LiveTv/TunerHosts/Types").objects().mapNotNull { it.str("Name") } }
    LaunchedEffect(Unit) { load() }
    fun tell(done: String, go: suspend (com.jelly.jellyreco.data.Jellyfin) -> Unit) { m.scope.launch { message = try { m.client?.let { go(it) }; done } catch (e: ServerProblem) { e.message }; load() } }
    Form(padding, ::load) {
        message?.let { Section(space = 12.dp) { TextRow(it, true) } }
        Section("Tuners", if (types.isEmpty()) null else "Supported: ${types.joinToString(", ")}. Swipe a tuner to remove it.") {
            config?.objects("TunerHosts")?.forEach { t -> SwipeRow(Swipe("Remove", R.drawable.ic_trash, p.red) { tell("Removed.") { it.ask("DELETE", "LiveTv/TunerHosts", "id" to t.str("Id")) } }) { FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Txt(t.str("FriendlyName")?.ifEmpty { null } ?: t.str("Url") ?: "Tuner"); Txt("${t.str("Type").orEmpty()} · ${t.str("Url").orEmpty()}", size = 12.sp, color = p.secondary) } } } }
            ActionRow("Add tuner", R.drawable.ic_add) { asking = "tuner" }
        }
        Section("TV guide") {
            config?.objects("ListingProviders")?.forEach { g -> SwipeRow(Swipe("Remove", R.drawable.ic_trash, p.red) { tell("Removed.") { it.ask("DELETE", "LiveTv/ListingProviders", "id" to g.str("Id")) } }) { FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Txt(g.str("Type") ?: "Guide"); Txt(g.str("Path") ?: g.str("ListingsId").orEmpty(), size = 12.sp, color = p.secondary) } } } }
            ActionRow("Add XMLTV", R.drawable.ic_add) { asking = "guide" }
            ActionRow("Refresh guide data", R.drawable.ic_refresh, enabled = !busy) { m.scope.launch { busy = true; message = try { val id = m.client?.ask("GET", "ScheduledTasks").objects().firstOrNull { it.str("Key") == "RefreshGuide" }?.str("Id"); if (id == null) "The server has no guide refresh task." else { m.client?.ask("POST", "ScheduledTasks/Running/$id"); "Refreshing the guide." } } catch (e: ServerProblem) { e.message }; busy = false } }
        }
        Section { LinkRow("DVR (recording options)", R.drawable.ic_record) { nav.open(configPage(ServerSettings.dvr)) } }
    }
    if (asking == "tuner") Prompt("Add a tuner", listOf("M3U URL or HDHomeRun address" to ""), "Add", { asking = null }) { (x) ->
        // An address without .m3u is an HDHomeRun, as on the PC.
        val u = x.trim(); val box = (u.firstOrNull()?.isDigit() == true || u.contains("hdhomerun", true)) && !u.contains(".m3u", true)
        if (u.isNotEmpty()) tell("Tuner added.") { it.ask("POST", "LiveTv/TunerHosts", body = buildJsonObject { put("Type", if (box) "hdhomerun" else "m3u"); put("Url", u); put("ImportFavoritesOnly", false); put("AllowHWTranscoding", true); put("EnableStreamLooping", false) }) }
    }
    if (asking == "guide") Prompt("Add an XMLTV guide", listOf("XMLTV file path or URL" to ""), "Add", { asking = null }) { (x) -> if (x.isNotBlank()) tell("Guide added.") { it.ask("POST", "LiveTv/ListingProviders", "validateListings" to false, "validateLogin" to false, body = buildJsonObject { put("Type", "xmltv"); put("Path", x.trim()); put("EnableAllTuners", true) }) } }
}
