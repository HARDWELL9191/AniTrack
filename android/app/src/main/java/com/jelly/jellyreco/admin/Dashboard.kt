package com.jelly.jellyreco.admin

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.RelativeDateTimeUnit
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.ActionRow
import com.jelly.jellyreco.ui.Ask
import com.jelly.jellyreco.ui.BarButton
import com.jelly.jellyreco.ui.BusyRow
import com.jelly.jellyreco.ui.Chevron
import com.jelly.jellyreco.ui.Face
import com.jelly.jellyreco.ui.FieldRow
import com.jelly.jellyreco.ui.Form
import com.jelly.jellyreco.ui.FormRow
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.LinkRow
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Navigator
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.Pick
import com.jelly.jellyreco.ui.PickRow
import com.jelly.jellyreco.ui.Picture
import com.jelly.jellyreco.ui.ProgressBar
import com.jelly.jellyreco.ui.Prompt
import com.jelly.jellyreco.ui.RoundButton
import com.jelly.jellyreco.ui.SearchBox
import com.jelly.jellyreco.ui.Section
import com.jelly.jellyreco.ui.Segments
import com.jelly.jellyreco.ui.SheetAction
import com.jelly.jellyreco.ui.Spinner
import com.jelly.jellyreco.ui.Swipe
import com.jelly.jellyreco.ui.SwipeRow
import com.jelly.jellyreco.ui.TextRow
import com.jelly.jellyreco.ui.ToggleRow
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.ValueRow
import com.jelly.jellyreco.ui.textStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.Date

// The server's dashboard, for its administrators: the same pages under the same names as jellyfin-web's and the iPhone app's.

/** Does something on the server; what goes wrong is shown. */
internal fun act(go: suspend (Jellyfin) -> Unit) { val m = App.model; val c = m.client ?: return; m.scope.launch { try { go(c) } catch (e: ServerProblem) { m.report(e) } } }
internal suspend fun quiet(go: suspend (Jellyfin) -> Unit) { val m = App.model; try { m.client?.let { go(it) } } catch (e: ServerProblem) { m.report(e) } }

fun instant(text: String?): Instant? = text?.let { t -> try { Instant.parse(if (t.endsWith("Z") || Regex("[+-]\\d\\d:\\d\\d$").containsMatchIn(t)) t else "${t}Z") } catch (_: java.time.format.DateTimeParseException) { null } }?.takeIf { it.epochSecond > 0 }
/** "2 hours ago", "yesterday". */
fun ago(at: Instant): String {
    val s = (at.toEpochMilli() - System.currentTimeMillis()) / 1000.0; val a = Math.abs(s)
    val (n, u) = when { a < 60 -> s to RelativeDateTimeUnit.SECOND; a < 3600 -> s / 60 to RelativeDateTimeUnit.MINUTE; a < 86400 -> s / 3600 to RelativeDateTimeUnit.HOUR; a < 7 * 86400 -> s / 86400 to RelativeDateTimeUnit.DAY; a < 30 * 86400 -> s / (7 * 86400) to RelativeDateTimeUnit.WEEK; a < 365 * 86400 -> s / (30 * 86400) to RelativeDateTimeUnit.MONTH; else -> s / (365 * 86400) to RelativeDateTimeUnit.YEAR }
    return RelativeDateTimeFormatter.getInstance().format(n.toLong().toDouble(), u)
}
fun when_(c: Context, at: Instant) = Date.from(at).let { DateFormat.getMediumDateFormat(c).format(it) + ", " + DateFormat.getTimeFormat(c).format(it) }

@Composable
fun Dashboard(padding: PaddingValues) {
    val nav = LocalNavigator.current
    @Composable fun page(p: ConfigPage) = LinkRow(p.title, p.icon) { nav.open(configPage(p)) }
    @Composable fun link(title: String, icon: Int, page: Page) = LinkRow(title, icon) { nav.open(page) }
    Form(padding) {
        val s = ServerSettings
        Section("Server") { link("Dashboard", R.drawable.ic_gauge, Page.Screen("Dashboard") { Overview(it) }); page(s.general); page(s.branding); link("Users", R.drawable.ic_users, usersPage()) }
        Section("Libraries") { link("Libraries", R.drawable.ic_books, librariesPage()); page(s.display); page(s.metadata); page(s.nfo) }
        Section("Playback") { page(s.transcoding); page(s.resume); page(s.streaming); page(s.trickplay) }
        Section("Devices") { link("Devices", R.drawable.ic_devices, Page.Screen("Devices") { Devices(it) }); link("Activity", R.drawable.ic_activity, Page.Screen("Activity") { Activity(it) }) }
        Section("Live TV") { link("Live TV", R.drawable.ic_antenna, Page.Screen("Live TV") { LiveTvSetup(it) }); page(s.dvr) }
        Section("Plugins") { link("My plugins", R.drawable.ic_plugin, Page.Screen("My plugins") { Plugins(it) }); link("Catalog", R.drawable.ic_download, Page.Screen("Catalog") { Catalog(it) }); link("Repositories", R.drawable.ic_link, repositoriesPage()) }
        Section("Advanced") {
            page(s.networking); link("API keys", R.drawable.ic_key, keysPage()); link("Backups", R.drawable.ic_archive, Page.Screen("Backups") { Backups(it) }); link("Logs", R.drawable.ic_terminal, Page.Screen("Logs") { Logs(it) })
            link("Scheduled tasks", R.drawable.ic_schedule, Page.Screen("Scheduled tasks") { Tasks(it) })
        }
    }
}

@Composable
private fun Overview(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; var info by remember { mutableStateOf<JsonObject?>(null) }; var playing by remember { mutableStateOf(0) }; var ask by remember { mutableStateOf<Pair<String, String>?>(null) }
    suspend fun load() { val c = m.client ?: return; (c.json("System/Info") as? JsonObject)?.let { info = it }; playing = c.json("Sessions", "activeWithinSeconds" to 960).objects().count { it.obj("NowPlayingItem") != null } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        Section("Server") {
            val i = info
            if (i == null) BusyRow() else {
                ValueRow("Server", i.str("ServerName").orEmpty()); ValueRow("Version", i.str("Version").orEmpty())
                (i.str("OperatingSystemDisplayName") ?: i.str("OperatingSystem"))?.takeIf { it.isNotEmpty() }?.let { ValueRow("System", it + (i.str("SystemArchitecture")?.let { a -> " · $a" } ?: "")) }
                if (i.bool("HasPendingRestart") == true) TextRow("Restart needed to apply changes", color = p.orange, icon = R.drawable.ic_restart)
                if (i.bool("HasUpdateAvailable") == true) TextRow("Server update available", color = p.text, icon = R.drawable.ic_download)
            }
        }
        Section("Activity") { FormRow(icon = R.drawable.ic_tv_play, onClick = { nav.open(Page.Screen("Sessions") { Sessions(it) }) }) { Txt("Active sessions", Modifier.weight(1f)); Txt("$playing playing", color = p.secondary); Chevron() } }
        Section {
            ActionRow("Scan all libraries", R.drawable.ic_refresh) { ask = "Scan all libraries" to "Library/Refresh" }
            ActionRow("Restart server", R.drawable.ic_restart) { ask = "Restart server" to "System/Restart" }
            ActionRow("Shut down server", R.drawable.ic_power, red = true) { ask = "Shut down server" to "System/Shutdown" }
        }
    }
    ask?.let { (t, path) -> Ask(t, "", t, red = path.endsWith("Shutdown"), close = { ask = null }) { act { it.ask("POST", path) } } }
}

// Sessions

@Composable
private fun Sessions(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; var all by remember { mutableStateOf<List<JsonObject>>(emptyList()) }; var idle by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    suspend fun load() { m.client?.json("Sessions", "activeWithinSeconds" to 960)?.let { all = it.objects() } }
    LaunchedEffect(Unit) { while (true) { load(); delay(5000) } }
    fun command(s: JsonObject, c: String) { scope.launch { quiet { it.ask("POST", "Sessions/${s.str("Id")}/Playing/$c") }; load() } }
    Form(padding, ::load) {
        Section(space = 12.dp) {
            ToggleRow("Show idle devices", idle) { idle = it }
            val shown = all.filter { idle || it.obj("NowPlayingItem") != null }.sortedWith(compareBy({ it.obj("NowPlayingItem") == null }, { it.str("UserName").orEmpty() }))
            shown.forEach { s ->
                val on = s.obj("NowPlayingItem") != null; val paused = s.obj("PlayState")?.bool("IsPaused") == true
                SwipeRow(if (on) Swipe("Stop", R.drawable.ic_stop, p.red) { command(s, "Stop") } else null, if (on) Swipe(if (paused) "Play" else "Pause", if (paused) R.drawable.ic_play_fill else R.drawable.ic_pause_solid, p.orange) { command(s, if (paused) "Unpause" else "Pause") } else null,
                    Swipe("Message", R.drawable.ic_message, p.accent) { nav.sheet("Message ${s.str("UserName").orEmpty()}", "Cancel", com.jelly.jellyreco.ui.Rise.Middle) { pad, close -> Message(pad, s.str("Id").orEmpty(), close) } }) { SessionRow(s) }
            }
            if (shown.isEmpty()) TextRow("Nobody's watching right now.")
        }
    }
}

@Composable
private fun SessionRow(s: JsonObject) = FormRow {
    val m = App.model; val p = LocalPalette.current; val state = s.obj("PlayState")
    Column(Modifier.weight(1f).padding(vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Face(s.str("UserId")?.let { m.client?.url("Users/$it/Images/Primary", "maxWidth" to 200) }, 30.dp)
            Column { Txt(s.str("UserName") ?: "Unknown", weight = 600); Txt(listOfNotNull(s.str("Client"), s.str("DeviceName"), s.str("RemoteEndPoint")).joinToString(" · "), size = 12.sp, color = p.secondary, lines = 1) }
        }
        val i = remember(s.obj("NowPlayingItem")) { s.obj("NowPlayingItem")?.let { try { AppJson.decodeFromJsonElement(Item.serializer(), it) } catch (_: IllegalArgumentException) { null } } }
        if (i != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Picture(m.client?.landscape(i, 300), Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    Txt(i.seriesName?.let { "$it · ${i.episodeLabel.orEmpty()}" } ?: i.name, size = 15.sp, weight = 600, lines = 1)
                    if (i.type == "Episode") Txt(i.name, size = 12.sp, lines = 1)
                    val at = state?.num("PositionTicks"); val total = i.ticks ?: 0
                    if (at != null && total > 0) { ProgressBar(at / total); Txt("${Fmt.clock(at / 1e7)} / ${Fmt.clock(total / 1e7)}${if (state.bool("IsPaused") == true) " · Paused" else ""}", size = 11.sp, color = p.secondary, tabular = true) }
                }
            }
            val how = state?.str("PlayMethod") ?: "DirectPlay"; val c = if (how == "Transcode") p.orange else p.green
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) { Icon(if (how == "Transcode") R.drawable.ic_chip else R.drawable.ic_seal, size = 14.dp, color = c); Txt(when (how) { "Transcode" -> "Transcoding"; "DirectStream" -> "Direct stream"; else -> "Direct play" }, size = 12.sp, weight = 600, color = c) }
                s.obj("TranscodingInfo")?.let { t ->
                    fun codec(name: String, key: String, direct: String) = t.str(key)?.let { "$name ${it.uppercase()}${if (t.bool(direct) == true) " (copy)" else ""}" }
                    Txt(listOfNotNull(codec("Video", "VideoCodec", "IsVideoDirect"), codec("Audio", "AudioCodec", "IsAudioDirect"), t.num("Bitrate")?.let { Fmt.bitrate(it.toLong()) }, t.num("Framerate")?.let { "${Math.round(it)} fps" }, t.str("HardwareAccelerationType")?.let { "HW: $it" }, t.num("CompletionPercentage")?.let { "${Math.round(it)}% done" }).joinToString(" · "), size = 11.sp, color = p.secondary)
                    val why = t.at("TranscodeReasons").let { r -> if (r is JsonArray) t.texts("TranscodeReasons") else t.str("TranscodeReasons")?.split(',')?.map(String::trim).orEmpty() }.filter { it.isNotEmpty() && it != "0" }
                    if (why.isNotEmpty()) Txt("Why: ${why.joinToString(", ")}", size = 11.sp, color = p.orange)
                }
            }
        }
    }
}

@Composable
private fun Message(padding: PaddingValues, session: String, close: () -> Unit) {
    val title = rememberTextFieldState("Message from the server"); val text = rememberTextFieldState()
    Form(padding) {
        Section(space = 12.dp) { FieldRow(title, "Title"); FieldRow(text, "Message") }
        SheetAction("Send", text.text.isNotEmpty()) { act { it.ask("POST", "Sessions/$session/Message", body = buildJsonObject { put("Header", "${title.text}"); put("Text", "${text.text}"); put("TimeoutMs", 8000) }); close() } }
    }
}

// Scheduled tasks

private fun ticks(minutes: Int) = minutes * 60L * 10_000_000
private fun timeOfDay(t: Double?) = ((t ?: 0.0) / 6e8).toInt().let { "%02d:%02d".format(it / 60, it % 60) }

@Composable
private fun Tasks(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; val scope = rememberCoroutineScope(); var all by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    suspend fun load() { m.client?.json("ScheduledTasks", "isHidden" to false)?.let { all = it.objects() } }
    LaunchedEffect(Unit) { while (true) { load(); delay(if (all.any { it.str("State") == "Running" }) 2000 else 8000) } }
    Form(padding, ::load) {
        if (all.isEmpty()) Section { BusyRow() }
        all.filter { it.bool("IsHidden") != true }.groupBy { it.str("Category") ?: "Other" }.toSortedMap().forEach { (category, list) ->
            Section(category) {
                list.sortedBy { it.str("Name") }.forEach { t ->
                    val on = t.str("State") == "Running"; val id = t.str("Id").orEmpty()
                    SwipeRow(if (on) Swipe("Stop", R.drawable.ic_stop, p.red) { scope.launch { quiet { it.ask("DELETE", "ScheduledTasks/Running/$id") }; load() } } else Swipe("Run", R.drawable.ic_play_fill, p.green) { scope.launch { quiet { it.ask("POST", "ScheduledTasks/Running/$id") }; load() } }) {
                        FormRow(onClick = { nav.open(Page.Screen(t.str("Name") ?: "Task") { TaskPage(it, t) }) }) {
                            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                                Txt(t.str("Name") ?: "Task", size = 15.sp, weight = 600); val r = t.obj("LastExecutionResult"); val done = t.num("CurrentProgressPercentage")
                                if (on && done != null) ProgressBar(done / 100, Modifier.padding(vertical = 4.dp))
                                else if (r != null) Txt("${r.str("Status").orEmpty()} · ${instant(r.str("EndTimeUtc"))?.let(::ago).orEmpty()}", size = 12.sp, color = if (r.str("Status") == "Completed") p.secondary else p.orange)
                                else Txt("Never run", size = 12.sp, color = p.secondary)
                            }
                            if (on) Spinner(size = 20.dp); Chevron()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskPage(padding: PaddingValues, first: JsonObject) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; val context = LocalContext.current; var t by remember { mutableStateOf(first) }; val id = first.str("Id").orEmpty(); val on = t.str("State") == "Running"
    suspend fun load() { (m.client?.json("ScheduledTasks/$id") as? JsonObject)?.let { t = it } }
    LaunchedEffect(Unit) { while (true) { load(); delay(if (t.str("State") == "Running") 2000 else 8000) } }
    fun save(l: List<JsonObject>) { act { it.ask("POST", "ScheduledTasks/$id/Triggers", body = JsonArray(l)); load() } }
    val triggers = t.objects("Triggers")
    Form(padding, ::load) {
        Section(space = 12.dp) {
            t.str("Description")?.let { TextRow(it, color = p.text) }
            ActionRow(if (on) "Stop" else "Run now", if (on) R.drawable.ic_stop else R.drawable.ic_play_fill) { act { it.ask(if (on) "DELETE" else "POST", "ScheduledTasks/Running/$id"); load() } }
        }
        t.obj("LastExecutionResult")?.let { r ->
            Section("Last run") {
                ValueRow("Result", r.str("Status").orEmpty()); val a = instant(r.str("StartTimeUtc")); val b = instant(r.str("EndTimeUtc"))
                a?.let { ValueRow("Started", when_(context, it)) }; if (a != null && b != null) ValueRow("Took", Fmt.runtime((b.toEpochMilli() - a.toEpochMilli()) / 1000.0))
                r.str("ErrorMessage")?.takeIf { it.isNotEmpty() }?.let { FormRow { SelectionContainer { Txt(it, size = 12.sp, color = p.red) } } }
            }
        }
        Section("Triggers") {
            triggers.forEachIndexed { i, x -> SwipeRow(Swipe("Delete", R.drawable.ic_trash, p.red) { save(triggers.filterIndexed { n, _ -> n != i }) }) {
                FormRow { Txt(when (x.str("Type")) { "DailyTrigger" -> "Daily at ${timeOfDay(x.num("TimeOfDayTicks"))}"; "WeeklyTrigger" -> "Every ${x.str("DayOfWeek") ?: "week"} at ${timeOfDay(x.num("TimeOfDayTicks"))}"; "IntervalTrigger" -> "Every ${Fmt.runtime((x.num("IntervalTicks") ?: 0.0) / 1e7)}"; "StartupTrigger" -> "When the server starts"; else -> x.str("Type").orEmpty() }, Modifier.weight(1f)) }
            } }
            ActionRow("Add trigger", R.drawable.ic_add) { nav.sheet("Add trigger", "Cancel") { pad, close -> AddTrigger(pad) { save(triggers + it); close() } } }
        }
    }
}

@Composable
private fun AddTrigger(padding: PaddingValues, add: (JsonObject) -> Unit) {
    var type by remember { mutableStateOf("DailyTrigger") }; var minutes by remember { mutableStateOf(180) }; var day by remember { mutableStateOf("Sunday") }; var hours by remember { mutableStateOf(24) }; val context = LocalContext.current
    Form(padding) {
        Section(space = 12.dp) {
            PickRow("Type", type, listOf("DailyTrigger" to "Daily", "WeeklyTrigger" to "Weekly", "IntervalTrigger" to "Interval", "StartupTrigger" to "On server start"), look = Pick.Purple) { type = it }
            if (type == "DailyTrigger" || type == "WeeklyTrigger") ValueRow("Time", "%02d:%02d".format(minutes / 60, minutes % 60)) { android.app.TimePickerDialog(context, { _, h, n -> minutes = h * 60 + n }, minutes / 60, minutes % 60, DateFormat.is24HourFormat(context)).show() }
            if (type == "WeeklyTrigger") PickRow("Day", day, listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday").map { it to it }, look = Pick.Purple) { day = it }
            if (type == "IntervalTrigger") PickRow("Every", hours, listOf(1, 2, 3, 4, 6, 8, 12, 24, 48, 72, 168).map { it to "$it h" }, look = Pick.Purple) { hours = it }
        }
        SheetAction("Add") { add(buildJsonObject { put("Type", type); if (type == "DailyTrigger" || type == "WeeklyTrigger") put("TimeOfDayTicks", ticks(minutes)); if (type == "WeeklyTrigger") put("DayOfWeek", day); if (type == "IntervalTrigger") put("IntervalTicks", ticks(hours * 60)) }) }
    }
}

// Devices, keys

@Composable
private fun Devices(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }; var rename by remember { mutableStateOf<JsonObject?>(null) }
    suspend fun load() { m.client?.json("Devices")?.let { all = it.objects().sortedByDescending { d -> instant(d.str("DateLastActivity")) ?: Instant.EPOCH } } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        Section(space = 12.dp) {
            if (all == null) BusyRow()
            all?.forEach { d ->
                val id = d.str("Id").orEmpty(); val name = d.str("CustomName")?.ifEmpty { null } ?: d.str("Name") ?: "Device"
                SwipeRow(if (id != m.store.device) Swipe("Sign out", R.drawable.ic_trash, p.red) { act { it.ask("DELETE", "Devices", "id" to id); load() } } else null, Swipe("Rename", R.drawable.ic_edit, p.accent) { rename = d }) {
                    FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Txt(name, weight = 600); Txt(listOfNotNull(d.str("AppName"), d.str("AppVersion"), d.str("LastUserName")).joinToString(" · "), size = 12.sp, color = p.secondary); instant(d.str("DateLastActivity"))?.let { Txt("Last used ${ago(it)}", size = 11.sp, color = p.secondary) } } }
                }
            }
        }
    }
    rename?.let { d -> Prompt("Rename device", listOf("Name" to (d.str("CustomName") ?: d.str("Name") ?: "")), "Save", { rename = null }) { (n) -> act { it.ask("POST", "Devices/Options", "id" to d.str("Id"), body = buildJsonObject { put("CustomName", n) }); load() } } }
}

private fun keysPage(): Page.Screen { var asking by mutableStateOf(false); return Page.Screen("API keys", actions = { RoundButton(R.drawable.ic_add, "New key") { asking = true } }) { Keys(it, asking) { asking = false } } }

@Composable
private fun Keys(padding: PaddingValues, asking: Boolean, close: () -> Unit) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }
    suspend fun load() { m.client?.json("Auth/Keys")?.let { all = it.objects() } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        Section(space = 12.dp) {
            if (all == null) BusyRow() else if (all!!.isEmpty()) TextRow("No API keys yet.")
            all?.forEach { k ->
                val token = k.str("AccessToken").orEmpty()
                SwipeRow(Swipe("Revoke", R.drawable.ic_trash, p.red) { act { it.ask("DELETE", "Auth/Keys/$token"); load() } }) {
                    FormRow {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { Txt(k.str("AppName") ?: "App", weight = 600); SelectionContainer { BasicText(token, style = textStyle(12.sp).copy(fontFamily = FontFamily.Monospace)) }; instant(k.str("DateCreated"))?.let { Txt("Created ${DateFormat.getMediumDateFormat(context).format(Date.from(it))}", size = 11.sp, color = p.secondary) } }
                        RoundButton(R.drawable.ic_copy, "Copy key") { (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(ClipData.newPlainText("API key", token).apply { description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) } }) }
                    }
                }
            }
        }
    }
    if (asking) Prompt("New API key", listOf("App name" to ""), "Create", close) { (n) -> act { it.ask("POST", "Auth/Keys", "app" to n); load() } }
}

// Logs, activity

@Composable
private fun Logs(padding: PaddingValues) {
    val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current; val context = LocalContext.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }
    suspend fun load() { m.client?.json("System/Logs")?.let { all = it.objects().sortedByDescending { f -> instant(f.str("DateModified")) ?: Instant.EPOCH } } }
    LaunchedEffect(Unit) { load() }
    Form(padding, ::load) {
        Section(space = 12.dp) {
            if (all == null) BusyRow()
            all?.forEach { f -> val name = f.str("Name").orEmpty(); FormRow(onClick = { nav.open(logPage(name)) }) { Column(Modifier.weight(1f)) { BasicText(name, style = textStyle(15.sp).copy(fontFamily = FontFamily.Monospace)); Txt(listOfNotNull(instant(f.str("DateModified"))?.let { when_(context, it) }, f.num("Size")?.let { Formatter.formatFileSize(context, it.toLong()) }).joinToString(" · "), size = 12.sp, color = p.secondary) }; Chevron() } }
        }
    }
}

private fun logPage(name: String): Page.Screen {
    var lines by mutableStateOf<List<String>?>(null); var errors by mutableStateOf(false)
    return Page.Screen(name, actions = {
        val context = LocalContext.current; val scope = rememberCoroutineScope(); val p = LocalPalette.current
        RoundButton(R.drawable.ic_warning, "Only errors and warnings", if (errors) p.orange else p.text, errors) { errors = !errors }
        RoundButton(R.drawable.ic_share, "Share", p.text) { val l = lines; if (!l.isNullOrEmpty()) scope.launch {
            // As a file: a long text can't be handed to another app.
            val f = withContext(Dispatchers.IO) { File(context.cacheDir, "shared").apply { mkdirs() }.resolve(name.replace(Regex("[^\\w.-]"), "_")).apply { writeText(l.joinToString("\n")) } }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(name, uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        } }
    }) { padding -> LogText(padding, name, lines, errors) { lines = it } }
}

@Composable
private fun LogText(padding: PaddingValues, name: String, lines: List<String>?, errors: Boolean, loaded: (List<String>) -> Unit) {
    val m = App.model; val filter = rememberTextFieldState(); val word = "${filter.text}"; var shown by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(name) { if (lines == null) { val c = m.client; try { val t = c?.send("GET", c.url("System/Logs/Log", "name" to name), seconds = 60).orEmpty(); loaded(withContext(Dispatchers.Default) { t.lines() }) } catch (e: ServerProblem) { m.report(e); loaded(emptyList()) } } }
    LaunchedEffect(lines, errors, word) { shown = withContext(Dispatchers.Default) { lines.orEmpty().filter { (!errors || "[ERR]" in it || "[WRN]" in it || "[FTL]" in it) && (word.isEmpty() || it.contains(word, true)) }.takeLast(4000) } }
    Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        SearchBox(filter, "Filter lines", 0.dp)
        if (lines == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Spinner() }
        else {
            val style = textStyle(11.sp).copy(fontFamily = FontFamily.Monospace); val one = rememberTextMeasurer().measure("0".repeat(100), style, softWrap = false).size.width / 100f; val longest = remember(shown) { shown.maxOfOrNull { it.length } ?: 0 }
            val width = with(LocalDensity.current) { (one * (longest + 2)).coerceAtMost(200_000f).toDp() }
            SelectionContainer { Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) { LazyColumn(Modifier.width(width + 32.dp), com.jelly.jellyreco.ui.headed(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = padding.calculateBottomPadding())) { items(shown) { BasicText(it, style = style, softWrap = false) } } } }
        }
    }
}

@Composable
private fun Activity(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; var all by remember { mutableStateOf<List<JsonObject>?>(null) }; var total by remember { mutableStateOf(0) }; var people by remember { mutableStateOf(false) }; var busy by remember { mutableStateOf(false) }; val scope = rememberCoroutineScope()
    suspend fun load(more: Boolean) {
        if (more && busy) return; busy = true
        try { val mine = people; val o = m.client?.json("System/ActivityLog/Entries", "startIndex" to if (more) all.orEmpty().size else 0, "limit" to 50, "hasUserId" to if (mine) true else null) as? JsonObject ?: return; if (mine != people) return
            all = (if (more) all.orEmpty() else emptyList()) + o.objects("Items"); total = o.num("TotalRecordCount")?.toInt() ?: all.orEmpty().size } finally { busy = false }
    }
    LaunchedEffect(people) { load(false) }
    com.jelly.jellyreco.ui.Refreshable({ load(false) }, padding.calculateTopPadding()) {
        LazyColumn(Modifier.fillMaxSize(), com.jelly.jellyreco.ui.headed(), com.jelly.jellyreco.ui.pageInsets(padding)) {
            item { Segments(listOf("All", "User activity"), if (people) 1 else 0) { people = it == 1 }; Box(Modifier.height(16.dp)) }
            val l = all
            if (l == null) item { BusyRow() } else items(l.size) { n ->
                val e = l[n]; if (n == l.lastIndex && l.size < total) LaunchedEffect(l.size) { scope.launch { load(true) } }
                val t = e.str("Type").orEmpty(); val c = when (e.str("Severity")) { "Error", "Critical" -> p.red; "Warning" -> p.orange; else -> p.accent }
                com.jelly.jellyreco.ui.CardPart(n == 0, n == l.lastIndex) { FormRow {
                    Icon(when { "Playback" in t -> R.drawable.ic_play_circle; "Authentication" in t -> R.drawable.ic_key; "Plugin" in t -> R.drawable.ic_plugin; "Task" in t -> R.drawable.ic_schedule; else -> R.drawable.ic_info_fill }, Modifier.align(Alignment.Top), 22.dp, c)
                    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Txt(e.str("Name").orEmpty(), size = 15.sp); (e.str("ShortOverview") ?: e.str("Overview"))?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = p.secondary, lines = 3) }; instant(e.str("Date"))?.let { Txt(ago(it), size = 11.sp, color = p.secondary) } }
                } }
            }
        }
    }
}
