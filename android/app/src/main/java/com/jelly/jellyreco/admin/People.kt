package com.jelly.jellyreco.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.ActionRow
import com.jelly.jellyreco.ui.Ask
import com.jelly.jellyreco.ui.BusyRow
import com.jelly.jellyreco.ui.Chevron
import com.jelly.jellyreco.ui.Face
import com.jelly.jellyreco.ui.FieldRow
import com.jelly.jellyreco.ui.Form
import com.jelly.jellyreco.ui.FormRow
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.Pick
import com.jelly.jellyreco.ui.PickRow
import com.jelly.jellyreco.ui.RoundButton
import com.jelly.jellyreco.ui.Section
import com.jelly.jellyreco.ui.SheetAction
import com.jelly.jellyreco.ui.TextFieldRow
import com.jelly.jellyreco.ui.TextRow
import com.jelly.jellyreco.ui.ToggleRow
import com.jelly.jellyreco.ui.Txt
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun usersPage(): Page.Screen { var all by mutableStateOf<List<JsonObject>?>(null)
suspend fun load() { App.model.client?.json("Users")?.let { all = it.objects() } }
    return Page.Screen("Users", actions = { val nav = LocalNavigator.current; RoundButton(R.drawable.ic_person_add, "New user") { nav.sheet("New user", "Cancel") { pad, close -> NewUser(pad) { load(); close() } } } }) { padding ->
        val m = App.model; val nav = LocalNavigator.current; val p = LocalPalette.current
        LaunchedEffect(Unit) { load() }
        Form(padding, ::load) {
            Section(space = 12.dp) {
                if (all == null) BusyRow()
                all?.forEach { u ->
                    val id = u.str("Id").orEmpty(); val rights = u.obj("Policy")
                    FormRow(onClick = { nav.open(userPage(u)) }) {
                        Face(u.str("PrimaryImageTag")?.let { m.client?.userImage(id, it) }, 38.dp)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Txt(u.str("Name").orEmpty(), weight = 600); Txt(listOfNotNull(if (rights?.bool("IsAdministrator") == true) "Administrator" else null, if (rights?.bool("IsDisabled") == true) "Disabled" else null, instant(u.str("LastActivityDate"))?.let { "Active ${ago(it)}" }).joinToString(" · "), size = 12.sp, color = p.secondary) }
                        Chevron()
                    }
                }
            }
        }
    }
}

@Composable
private fun NewUser(padding: PaddingValues, done: suspend () -> Unit) {
    val name = rememberTextFieldState(); val password = rememberTextFieldState()
    Form(padding) {
        Section(space = 12.dp) { FieldRow(name, "Name"); FieldRow(password, "Password (optional)", true) }
        SheetAction("Create", name.text.isNotBlank()) { act { c -> c.ask("POST", "Users/New", body = buildJsonObject { put("Name", "${name.text}"); if (password.text.isNotEmpty()) put("Password", "${password.text}") }); done() } }
    }
}

private class Named(val id: String, val name: String)
class RatingLimit(val label: String, val score: Int, val sub: Int?)
/** "13+ · up to age 14": one per age, not every country's own names. */
fun ratingLimits(all: List<JsonObject>): List<RatingLimit> {
    val out = ArrayList<RatingLimit>()
    for (r in all) {
        val s = r.obj("RatingScore"); val score = (s?.num("score") ?: r.num("Value"))?.toInt() ?: continue; val sub = s?.num("subScore")?.toInt(); if (out.lastOrNull()?.let { it.score == score && it.sub == sub } == true) continue
        val label = Rules.age(r.str("Name")) ?: if (score < 13) "PG" else if (score <= 16) "13+" else if (score == 17) "17+" else "18+"
        out += RatingLimit(if (score >= 21) "$label · everything rated" else if (score <= 0) "$label · all ages" else "$label · up to age $score" + if (sub != null && sub > 0) ", level ${sub + 1}" else "", score, sub)
    }
    return out
}

/** The server's own copy of someone's rights is changed and sent back whole. */
private class UserEditor(first: JsonObject) {
    val id = first.str("Id").orEmpty(); var user by mutableStateOf(first); var policy by mutableStateOf(JsonObject(emptyMap())); var original by mutableStateOf<JsonObject?>(null); var name by mutableStateOf(first.str("Name").orEmpty())
    var libraries by mutableStateOf<List<Named>>(emptyList()); var channels by mutableStateOf<List<Named>>(emptyList()); var devices by mutableStateOf<List<Named>>(emptyList()); var signIn by mutableStateOf<List<Named>>(emptyList()); var reset by mutableStateOf<List<Named>>(emptyList()); var ratings by mutableStateOf<List<RatingLimit>>(emptyList())
    var loaded by mutableStateOf(false); var saving by mutableStateOf(false); var message by mutableStateOf<String?>(null)
    /** Never without the server's own copy: saving would replace someone's rights with nothing. */
    val dirty get() = loaded && original != null && (policy != original || name != user.str("Name").orEmpty())

    fun flag(k: String) = policy.bool(k) ?: false
    fun put(k: String, v: JsonElement) { policy = policy.with(k, v) }
    fun put(k: String, v: Boolean) = put(k, JsonPrimitive(v))
    fun member(k: String, x: String, on: Boolean) = put(k, texts(policy.texts(k).filter { it != x } + if (on) listOf(x) else emptyList()))

    suspend fun load() {
        val c = App.model.client ?: return; val u = c.json("Users/$id") as? JsonObject; val rights = u?.obj("Policy")
        if (u == null || rights == null) { message = "Couldn't read this user from the server. Go back and open it again."; return }
        user = u; policy = rights; original = rights; name = u.str("Name").orEmpty()
        suspend fun named(path: String, vararg q: Pair<String, Any?>, label: (JsonObject) -> String? = { it.str("Name") }) = c.json(path, *q).objects().mapNotNull { o -> o.str("Id")?.let { Named(it, label(o) ?: it) } }
        libraries = named("Library/MediaFolders", "isHidden" to false); channels = named("Channels"); devices = named("Devices") { d -> "${d.str("CustomName")?.ifEmpty { null } ?: d.str("Name").orEmpty()} (${d.str("AppName").orEmpty()})" }
        signIn = named("Auth/Providers"); reset = named("Auth/PasswordResetProviders"); ratings = ratingLimits(c.json("Localization/ParentalRatings").objects()); loaded = true
    }
    fun discard() { original?.let { policy = it }; name = user.str("Name").orEmpty() }
    suspend fun save() {
        val c = App.model.client ?: return; saving = true; message = null
        try {
            if (name != user.str("Name").orEmpty()) c.ask("POST", "Users/$id", body = user.with("Name", JsonPrimitive(name)))
            var b = policy
            if (b.str("AuthenticationProviderId").isNullOrEmpty()) b = b.with("AuthenticationProviderId", JsonPrimitive("Jellyfin.Server.Implementations.Users.DefaultAuthenticationProvider"))
            if (b.str("PasswordResetProviderId").isNullOrEmpty()) b = b.with("PasswordResetProviderId", JsonPrimitive("Jellyfin.Server.Implementations.Users.DefaultPasswordResetProvider"))
            c.ask("POST", "Users/$id/Policy", body = b); load(); message = "Saved to the server."
        } catch (e: ServerProblem) { message = e.message } finally { saving = false }
    }
}

private val DAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Everyday", "Weekday", "Weekend").map { it to when (it) { "Everyday" -> "Every day"; "Weekday" -> "Weekdays"; "Weekend" -> "Weekends"; else -> it } }
private fun hour(h: Double) = if (h == 24.0) "24:00" else "%02d:%s".format(h.toInt() % 24, if (h % 1 != 0.0) "30" else "00")

internal fun userPage(first: JsonObject): Page.Screen {
    val e = UserEditor(first); val m = App.model; var tab by mutableStateOf(0)
    return Page.Screen(e.name.ifEmpty { "User" }, actions = { SaveButtons(e.dirty, e.saving, e::discard) { m.scope.launch { e.save() } } }) { padding ->
        val p = LocalPalette.current; LaunchedEffect(Unit) { if (!e.dirty) e.load() }; var ask by remember { mutableStateOf<String?>(null) }; val nav = LocalNavigator.current
        Form(padding) {
            Section(space = 12.dp) { PickRow("Section", tab, listOf("Profile", "Access", "Parental control", "Password").withIndex().map { it.index to it.value }, look = Pick.Low) { tab = it } }
            if (e.flag("IsDisabled")) Section { TextRow("This user is currently disabled. Turn off \"Disable this user\" to let them sign in again.", true, p.orange, R.drawable.ic_warning) }
            e.message?.let { Section { TextRow(it, true) } }
            if (!e.loaded) { if (e.message == null) Section { BusyRow() } } else when (tab) { 0 -> Profile(e) { ask = "delete" }; 1 -> Access(e); 2 -> Parental(e); else -> Password(e) { ask = "reset" } }
        }
        when (ask) {
            "delete" -> Ask("Delete ${e.user.str("Name") ?: "this user"}?", "Their watch history and settings are deleted too.", "Delete", red = true, close = { ask = null }) { act { it.ask("DELETE", "Users/${e.id}"); nav.back() } }
            "reset" -> Ask("Reset this user's password?", "They can then sign in without a password until they set one.", "Reset", red = true, close = { ask = null }) { act { it.ask("POST", "Users/Password", "userId" to e.id, body = buildJsonObject { put("ResetPassword", true) }); e.message = "Password reset." } }
        }
    }
}

@Composable
private fun Flag(e: UserEditor, label: String, k: String, help: String? = null) = ToggleRow(label, e.flag(k), help) { e.put(k, it) }
@Composable
private fun Members(e: UserEditor, all: List<Named>, k: String) = all.forEach { x -> ToggleRow(x.name, x.id in e.policy.texts(k)) { e.member(k, x.id, it) } }
@Composable
private fun Count(e: UserEditor, label: String, k: String, min: Double, scale: Double, help: String) {
    val v = (e.policy.num(k) ?: 0.0) / scale
    NumberRow(label, if (v % 1.0 == 0.0) "${v.toLong()}" else "$v", "0", help, min) { t -> val x = if (t.isBlank()) 0.0 else t.replace(',', '.').trim().toDoubleOrNull() ?: return@NumberRow; e.put(k, JsonPrimitive(Math.round(maxOf(min, x) * scale))) }
}

@Composable
private fun Profile(e: UserEditor, delete: () -> Unit) {
    Section("Profile") {
        TextFieldRow("Name", e.name, "Name") { e.name = it }
        if (e.signIn.size > 1) PickRow("Authentication provider", e.policy.str("AuthenticationProviderId").orEmpty(), e.signIn.map { it.id to it.name }, "Checks this user's password.") { e.put("AuthenticationProviderId", JsonPrimitive(it)) }
        if (e.reset.size > 1) PickRow("Password reset provider", e.policy.str("PasswordResetProviderId").orEmpty(), e.reset.map { it.id to it.name }, "Used when this user asks to reset their password.") { e.put("PasswordResetProviderId", JsonPrimitive(it)) }
        Flag(e, "Allow remote connections to this server", "EnableRemoteAccess", "Off blocks this user's connections from outside your network.")
        Flag(e, "Allow this user to manage the server", "IsAdministrator"); Flag(e, "Allow this user to manage collections", "EnableCollectionManagement"); Flag(e, "Allow this user to edit subtitles", "EnableSubtitleManagement")
        if (e.policy.at("EnableLyricManagement") != null) Flag(e, "Allow this user to edit lyrics", "EnableLyricManagement")
    }
    Section("Feature access") { Flag(e, "Allow Live TV access", "EnableLiveTvAccess"); Flag(e, "Allow Live TV recording management", "EnableLiveTvManagement") }
    Section("Playback") {
        Flag(e, "Allow media playback", "EnableMediaPlayback"); Flag(e, "Allow audio playback that requires transcoding", "EnableAudioPlaybackTranscoding"); Flag(e, "Allow video playback that requires transcoding", "EnableVideoPlaybackTranscoding")
        Flag(e, "Allow video playback that requires conversion without re-encoding", "EnablePlaybackRemuxing", "Turning transcoding off may make some files fail to play on some apps."); Flag(e, "Force transcoding of remote media sources such as Live TV", "ForceRemoteSourceTranscoding")
        Count(e, "Internet streaming bitrate limit (Mbps)", "RemoteClientBitrateLimit", 0.0, 1e6, "Overrides the server's limit (Server settings → Streaming). 0 = no limit.")
        PickRow("SyncPlay access", e.policy.str("SyncPlayAccess")?.ifEmpty { null } ?: "CreateAndJoinGroups", listOf("CreateAndJoinGroups" to "Allow creating and joining groups", "JoinGroups" to "Allow joining groups", "None" to "No access"), "Watching together in sync with other devices.") { e.put("SyncPlayAccess", JsonPrimitive(it)) }
    }
    Section("Allow media deletion from") { Flag(e, "All libraries", "EnableContentDeletion"); if (!e.flag("EnableContentDeletion")) Members(e, e.libraries, "EnableContentDeletionFromFolders") }
    Section("Remote control") { Flag(e, "Allow remote control of other users", "EnableRemoteControlOfOtherUsers"); Flag(e, "Allow remote control of shared devices", "EnableSharedDeviceControl", "DLNA devices count as shared until a user starts controlling them.") }
    Section("Other") {
        Flag(e, "Allow media downloading", "EnableContentDownloading", "Save media on their devices (not the same as sync). Book libraries need this."); Flag(e, "Disable this user", "IsDisabled", "The server refuses their connections and ends the open ones.")
        Flag(e, "Hide this user from login screens", "IsHidden", "For private or admin accounts: they sign in by typing their name and password.")
        Count(e, "Failed login tries before the user is locked out", "LoginAttemptsBeforeLockout", -1.0, 1.0, "0 = the default (3 tries, 5 for administrators); -1 = never lock out."); Count(e, "Maximum simultaneous sessions", "MaxActiveSessions", 0.0, 1.0, "0 = no limit.")
    }
    if (!own(e)) Section { ActionRow("Delete user", R.drawable.ic_trash, red = true, onClick = delete) }
}

@Composable
private fun Access(e: UserEditor) {
    Section("Library access", "The libraries this user can see. Administrators can edit every folder with the metadata manager.") { Flag(e, "Enable access to all libraries", "EnableAllFolders"); if (!e.flag("EnableAllFolders")) Members(e, e.libraries, "EnabledFolders") }
    if (e.channels.isNotEmpty()) Section("Channel access") { Flag(e, "Enable access to all channels", "EnableAllChannels"); if (!e.flag("EnableAllChannels")) Members(e, e.channels, "EnabledChannels") }
    if (!e.flag("IsAdministrator")) Section("Device access", "Only for devices that can be told apart; doesn't block browsers. With a list, new devices need approval here first.") { Flag(e, "Enable access from all devices", "EnableAllDevices"); if (!e.flag("EnableAllDevices")) Members(e, e.devices, "EnabledDevices") }
}

@Composable
private fun Parental(e: UserEditor) {
    val r = e.ratings; val max = e.policy.num("MaxParentalRating")?.toInt(); val sub = e.policy.num("MaxParentalSubRating")?.toInt()
    val at = if (max == null) -1 else r.indexOfFirst { it.score == max && it.sub == sub }.takeIf { it >= 0 } ?: r.indexOfLast { it.score <= max }
    Section("Maximum allowed parental rating", "Titles rated higher are hidden from this user.") {
        PickRow("Highest allowed rating", at, listOf(-1 to "No limit") + r.mapIndexed { i, x -> i to x.label }) { i -> val x = r.getOrNull(i); e.put("MaxParentalRating", x?.let { JsonPrimitive(it.score) } ?: JsonNull); e.put("MaxParentalSubRating", x?.sub?.let { JsonPrimitive(it) } ?: JsonNull) }
    }
    Section("Block items with no or unrecognized rating") { Members(e, listOf("Book" to "Books", "ChannelContent" to "Channels", "LiveTvChannel" to "Live TV", "Movie" to "Movies", "Music" to "Music", "Trailer" to "Trailers", "Series" to "Shows").map { Named(it.first, it.second) }, "BlockUnratedItems") }
    Section("Allow items with tags", "Only show media with at least one of these tags. Empty = no limit.") { TagsRow("Tags", "Add a tag", false, e.policy.texts("AllowedTags")) { e.put("AllowedTags", texts(it)) } }
    Section("Block items with tags", "Hide media with at least one of these tags.") { TagsRow("Tags", "Add a tag", false, e.policy.texts("BlockedTags")) { e.put("BlockedTags", texts(it)) } }
    if (!e.flag("IsAdministrator")) {
        val all = e.policy.objects("AccessSchedules")
        fun set(l: List<JsonObject>) = e.put("AccessSchedules", JsonArray(l))
        Section("Access schedule", "Limit sign-ins to certain hours. With no schedule, the user can sign in any time.") { ActionRow("Add", R.drawable.ic_add) { set(all + buildJsonObject { put("DayOfWeek", "Sunday"); put("StartHour", 0.0); put("EndHour", 24.0) }) } }
        all.forEachIndexed { i, s ->
            val a = s.num("StartHour") ?: 0.0; val b = s.num("EndHour") ?: 24.0
            fun put(k: String, v: JsonPrimitive) = set(all.mapIndexed { n, x -> if (n == i) x.with(k, v) else x })
            Section("Schedule ${i + 1}") {
                PickRow("Day", s.str("DayOfWeek") ?: "Sunday", DAYS, look = Pick.Low) { put("DayOfWeek", JsonPrimitive(it)) }
                PickRow("From", a, (0..47).map { it / 2.0 }.filter { it < b }.map { it to hour(it) }, look = Pick.Low) { put("StartHour", JsonPrimitive(it)) }
                PickRow("To", b, (1..48).map { it / 2.0 }.filter { it > a }.map { it to hour(it) }, look = Pick.Low) { put("EndHour", JsonPrimitive(it)) }
                ActionRow("Remove schedule", R.drawable.ic_trash, red = true) { set(all.filterIndexed { n, _ -> n != i }) }
            }
        }
    }
}

private fun plainId(s: String?) = s?.replace("-", "")?.lowercase()
private fun own(e: UserEditor) = plainId(e.id) == plainId(App.model.client?.userId)

@Composable
private fun Password(e: UserEditor, reset: () -> Unit) {
    val m = App.model; val now = rememberTextFieldState(); val a = rememberTextFieldState(); val b = rememberTextFieldState(); var problem by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; val p = LocalPalette.current; val same = "${a.text}" == "${b.text}"
    Section("Password") {
        // Jellyfin asks for the current one when you change your own.
        if (own(e)) FieldRow(now, "Current password", true); FieldRow(a, "New password", true); FieldRow(b, "Confirm new password", true)
        if (b.text.isNotEmpty() && !same) TextRow("The passwords don't match.", true, p.red); problem?.let { TextRow(it, true, p.red) }
    }
    Section {
        ActionRow("Save password", enabled = a.text.isNotEmpty() && same && !busy) {
            m.scope.launch { busy = true; problem = null; try { m.client?.ask("POST", "Users/Password", "userId" to e.id, body = buildJsonObject { if (own(e)) put("CurrentPw", "${now.text}"); put("NewPw", "${a.text}") }); now.clearText(); a.clearText(); b.clearText(); e.message = "Password changed." } catch (x: ServerProblem) { problem = if (x.code == 403 && own(e)) "The current password is wrong." else x.message } finally { busy = false } }
        }
        ActionRow("Reset password", red = true, onClick = reset)
    }
}
