package com.jelly.jellyreco.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.admin.ask
import com.jelly.jellyreco.admin.json
import com.jelly.jellyreco.admin.num
import com.jelly.jellyreco.admin.obj
import com.jelly.jellyreco.admin.objects
import com.jelly.jellyreco.admin.str
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.ServerProblem
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** What Jellyfin can look up again (jellyfin-web's list). */
val IDENTIFIABLE = setOf("Movie", "Trailer", "Series", "BoxSet", "Person", "MusicAlbum", "MusicArtist", "MusicVideo")

private class IdBox(val key: String, val label: String) { val text = TextFieldState() }

/** Tell the server what a title really is: search by name, year or id, pick, and it reads everything about it again. */
@Composable
fun Identify(padding: PaddingValues, i: Item, close: () -> Unit) {
    val m = App.model; val name = rememberTextFieldState(i.name); val year = rememberTextFieldState(); var path by remember { mutableStateOf<String?>(null) }; var ids by remember { mutableStateOf<List<IdBox>>(emptyList()) }
    var found by remember { mutableStateOf<List<JsonObject>?>(null) }; var busy by remember { mutableStateOf(false) }; var pick by remember { mutableStateOf<JsonObject?>(null) }; val years = i.type != "Person" && i.type != "BoxSet"
    LaunchedEffect(Unit) {
        val c = m.client ?: return@LaunchedEffect; path = (c.json("Items/${i.id}", "userId" to c.userId) as? JsonObject)?.str("Path")
        ids = c.json("Items/${i.id}/ExternalIdInfos").objects().mapNotNull { o -> val k = o.str("Key"); val n = o.str("Name"); if (k == null || n == null) null else IdBox(k, "$n${o.str("Type")?.let { " $it" } ?: ""} Id") }
    }
    val can = !busy && (name.text.isNotBlank() || ids.any { it.text.text.isNotEmpty() })
    fun search() { if (can) m.scope.launch {
        busy = true
        val body = buildJsonObject { put("SearchInfo", buildJsonObject {
            put("ProviderIds", buildJsonObject { ids.forEach { if (it.text.text.isNotBlank()) put(it.key, "${it.text.text}".trim()) } }); if (name.text.isNotBlank()) put("Name", "${name.text}".trim()); if (years) "${year.text}".trim().toIntOrNull()?.let { put("Year", it) }
        }); put("ItemId", i.id) }
        try { found = m.client?.ask("POST", "Items/RemoteSearch/${i.type}", body = body, seconds = 120).objects() } catch (e: ServerProblem) { m.report(e) } finally { busy = false }
    } }
    val chosen = pick
    if (chosen != null) { SheetBack(chosen.str("Name") ?: "Untitled") { pick = null }; Confirm(padding, i, chosen, close); return }
    Form(padding) {
        Section(footer = path?.takeIf { it.isNotEmpty() }?.let { "On the server: $it" }) { FieldRow(name, "Name", action = ImeAction.Search, onDone = ::search); if (years) FieldRow(year, "Year", type = KeyboardType.Number) }
        if (ids.isNotEmpty()) Section("Provider IDs", "An id finds the exact title (e.g. the number in its TMDB or TVDB link). Leave them empty to search by name.") { ids.forEach { FieldRow(it.text, it.label, type = KeyboardType.Ascii) } }
        Section { ActionRow("Search", enabled = can, busy = busy, onClick = ::search) }
        found?.let { l -> Section("Results") { if (l.isEmpty()) TextRow("No matches. Try another name, the year, or a provider id."); l.forEach { x -> FormRow(onClick = { pick = x }) { Match(x, Modifier.weight(1f)); Chevron() } } } }
    }
}

@Composable
private fun Match(x: JsonObject, modifier: Modifier) = androidx.compose.foundation.layout.Row(modifier.padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.Top) {
    val p = LocalPalette.current; Picture(x.str("ImageUrl"), Modifier.size(fit(54), fit(80)).clip(RoundedCornerShape(6.dp)))
    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
        val name = x.str("Name") ?: "Untitled"; Txt(x.num("ProductionYear")?.let { "$name (${it.toInt()})" } ?: name, weight = 600); x.str("SearchProviderName")?.let { Txt(it, size = 12.sp, color = p.secondary) }
        val ids = x.obj("ProviderIds").orEmpty().toSortedMap().entries.joinToString(" · ") { "${it.key} ${(it.value as? JsonPrimitive)?.contentOrNull.orEmpty()}" }; if (ids.isNotEmpty()) Txt(ids, size = 11.sp, color = p.secondary, lines = 2)
        x.str("Overview")?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = p.secondary, lines = 3) }
    }
}

@Composable
private fun Confirm(padding: PaddingValues, i: Item, x: JsonObject, close: () -> Unit) {
    val m = App.model; var pictures by remember { mutableStateOf(true) }; var busy by remember { mutableStateOf(false) }
    // It stays open until the server is done.
    LocalSheetBar.current?.let { bar -> androidx.compose.runtime.SideEffect { bar.fixed = busy } }
    Form(padding) {
        Section { FormRow { Match(x, Modifier.weight(1f)) } }
        Section(footer = "${i.name} becomes ${x.str("Name") ?: "Untitled"}: the server sets its provider ids and refreshes all of its metadata. For a show with many episodes this takes a moment.") { ToggleRow("Replace existing images", pictures) { pictures = it } }
        // The server answers once it's done; the pick goes back exactly as it came.
        Section { ActionRow(if (busy) "Identifying…" else "Identify", enabled = !busy, busy = busy) { m.scope.launch { busy = true; try { m.client?.ask("POST", "Items/RemoteSearch/Apply/${i.id}", "replaceAllImages" to pictures, body = x, seconds = 600); m.changedContent(); close() } catch (e: ServerProblem) { m.report(e) } finally { busy = false } } } }
    }
}
