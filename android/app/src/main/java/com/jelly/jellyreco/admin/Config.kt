package com.jelly.jellyreco.admin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.ActionRow
import com.jelly.jellyreco.ui.BarButton
import com.jelly.jellyreco.ui.Field
import com.jelly.jellyreco.ui.Form
import com.jelly.jellyreco.ui.FormRow
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.LocalNavigator
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Page
import com.jelly.jellyreco.ui.PickRow
import com.jelly.jellyreco.ui.Picture
import com.jelly.jellyreco.ui.Section
import com.jelly.jellyreco.ui.Spinner
import com.jelly.jellyreco.ui.TextFieldRow
import com.jelly.jellyreco.ui.TextRow
import com.jelly.jellyreco.ui.ToggleRow
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.ValueRow
import com.jelly.jellyreco.ui.press
import com.jelly.jellyreco.ui.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.ByteArrayOutputStream

// The server's own objects are read, changed and sent back whole, so whatever this app doesn't know stays as it is.

fun JsonObject.realKey(key: String) = if (key in this) key else keys.firstOrNull { it.equals(key, true) } ?: key
fun JsonObject.at(key: String): JsonElement? = this[realKey(key)]
fun JsonObject.str(key: String): String? = (at(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
fun JsonObject.bool(key: String): Boolean? = (at(key) as? JsonPrimitive)?.booleanOrNull
fun JsonObject.num(key: String): Double? = (at(key) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
fun JsonObject.obj(key: String): JsonObject? = at(key) as? JsonObject
fun JsonObject.objects(key: String): List<JsonObject> = at(key).objects()
fun JsonObject.texts(key: String): List<String> = (at(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
fun JsonElement?.objects(): List<JsonObject> = (this as? JsonArray ?: (this as? JsonObject)?.at("Items") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (realKey(key) to value))
fun texts(l: Collection<String>) = JsonArray(l.map(::JsonPrimitive))
fun JsonElement?.truth() = (this as? JsonPrimitive)?.booleanOrNull ?: false

/** null when it can't be read; for lists that only add to a page. */
suspend fun Jellyfin.json(path: String, vararg query: Pair<String, Any?>): JsonElement? = try { ask("GET", path, *query) } catch (_: ServerProblem) { null }
suspend fun Jellyfin.ask(method: String, path: String, vararg query: Pair<String, Any?>, body: JsonElement? = null, seconds: Long = 0): JsonElement? =
    send(method, url(path, *query), body?.toString(), seconds).let { if (it.isBlank()) null else try { AppJson.parseToJsonElement(it) } catch (_: IllegalArgumentException) { null } }

enum class Store(val path: String, val title: String) {
    system("System/Configuration", "Server"), encoding("System/Configuration/encoding", "Transcoding"), network("System/Configuration/network", "Networking"), livetv("System/Configuration/livetv", "Live TV"),
    metadata("System/Configuration/metadata", "Metadata"), xbmcmetadata("System/Configuration/xbmcmetadata", "NFO"), branding("System/Configuration/branding", "Branding"),
}

class ConfigEditor {
    val values = mutableStateMapOf<Store, JsonObject>(); private val original = mutableStateMapOf<Store, JsonObject>()
    /** Lists from the server that some dropdowns need. */
    val lists = mutableStateMapOf<String, List<ConfigOption>>()
    var loading by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); var note by mutableStateOf<String?>(null)
    val dirty get() = values.any { (k, v) -> original[k] != v }

    suspend fun load(stores: Collection<Store>, c: Jellyfin) {
        loading = true; problem = null
        for (s in stores) try { val o = c.ask("GET", s.path) as? JsonObject ?: JsonObject(emptyMap()); values[s] = o; original[s] = o } catch (e: ServerProblem) { problem = "${s.title}: ${e.message}" }
        loading = false
    }
    suspend fun save(c: Jellyfin) {
        saving = true; problem = null
        try {
            // What's changed while it's being saved stays unsaved.
            for ((s, o) in values.toMap()) if (original[s] != o) { try { c.ask("POST", s.path, body = o) } catch (e: ServerProblem) { problem = "${s.title}: ${e.message}"; return }; original[s] = o }
            note = "Saved to the server."
        } finally { saving = false }
    }
    fun discard() { original.forEach { (k, v) -> values[k] = v }; note = null }

    /** A key can be one level down: "TrickplayOptions.Interval". */
    fun value(s: Store, key: String): JsonElement? { val o = values[s] ?: return null; val (a, b) = key.split('.').let { it[0] to it.getOrNull(1) }; return (if (b == null) o.at(a) else o.obj(a)?.at(b)).takeIf { it !is JsonNull } }
    fun set(s: Store, key: String, value: JsonElement) {
        // What the server didn't send can't be changed: saving would replace all of it with this one value.
        val o = values[s] ?: return; val (a, b) = key.split('.').let { it[0] to it.getOrNull(1) }
        values[s] = if (b == null) o.with(a, value) else o.with(a, (o.obj(a) ?: JsonObject(emptyMap())).with(b, value)); note = null
    }
    fun texts(s: Store, key: String) = (value(s, key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    suspend fun context(kinds: List<String>, c: Jellyfin) {
        suspend fun list(path: String, id: String, name: String) = c.json(path).objects().mapNotNull { o -> o.str(id)?.takeIf { it.isNotEmpty() }?.let { ConfigOption(JsonPrimitive(it), o.str(name) ?: it) } }
        for (k in kinds) lists[k] = when (k) { "languages" -> list("Localization/Options", "Value", "Name"); "cultures" -> list("Localization/Cultures", "TwoLetterISOLanguageName", "DisplayName"); "countries" -> list("Localization/Countries", "TwoLetterISORegionName", "DisplayName"); else -> list("Users", "Id", "Name") }
    }
}

// What a page is made of

data class ConfigOption(val value: JsonPrimitive, val label: String)
class ConfigSwitch(val label: String, val listValue: String? = null, val flag: String? = null)
typealias Show = (ConfigEditor) -> Boolean

sealed interface Kind
data object Toggle : Kind
data object Text : Kind
data object Multiline : Kind
data object Secure : Kind
data object ReadOnly : Kind
data object PublishedUris : Kind
data object Splash : Kind
/** Kept value = shown value × `scale` (Mbps → bits, minutes → seconds). */
class Number(val min: Double? = null, val max: Double? = null, val scale: Double = 1.0, val nullable: Boolean = false, val integer: Boolean = true, val placeholder: String? = null) : Kind
class Select(val options: (ConfigEditor) -> List<ConfigOption>, val emptyAs: JsonPrimitive?) : Kind
class Switches(val list: (ConfigEditor) -> List<ConfigSwitch>) : Kind
class Tags(val numeric: Boolean, val placeholder: String) : Kind
class Path(val files: Boolean) : Kind
class Note(val warn: Boolean) : Kind

class ConfigField(val store: Store, val key: String, val label: String, val kind: Kind, val footer: String? = null, val show: Show? = null)
class ConfigSection(val title: String, val footer: String? = null, val show: Show? = null, val fields: List<ConfigField>)
class ConfigPage(val title: String, val icon: Int, val intro: String? = null, val context: List<String> = emptyList(), val sections: List<ConfigSection>) { val stores get() = sections.flatMap { s -> s.fields.map { it.store } }.distinct().sortedBy { it.name } }

internal fun o(vararg p: Pair<JsonPrimitive, String>) = p.map { ConfigOption(it.first, it.second) }
internal fun s(p: List<Pair<String, String>>) = p.map { ConfigOption(JsonPrimitive(it.first), it.second) }
internal fun fixed(l: List<ConfigOption>): (ConfigEditor) -> List<ConfigOption> = { l }
internal fun has(s: Store, key: String): Show = { it.value(s, key) != null }
internal fun fromContext(key: String, leading: List<ConfigOption> = emptyList()): (ConfigEditor) -> List<ConfigOption> = { leading + it.lists[key].orEmpty() }
internal val resolutions = s(listOf("MatchSource" to "Match source", "P2160" to "2160p", "P1440" to "1440p", "P1080" to "1080p", "P720" to "720p", "P480" to "480p", "P360" to "360p", "P240" to "240p", "P144" to "144p"))

/** What each kind of hardware can do (jellyfin-web's codecs.ts). */
internal object HW {
    val types = s(listOf("none" to "None", "amf" to "AMD AMF", "nvenc" to "Nvidia NVENC", "qsv" to "Intel Quicksync (QSV)", "vaapi" to "Video Acceleration API (VAAPI)", "rkmpp" to "Rockchip MPP (RKMPP)", "videotoolbox" to "Apple VideoToolBox", "v4l2m2m" to "Video4Linux2 (V4L2)"))
    private val hwa = listOf("amf", "nvenc", "qsv", "vaapi", "rkmpp", "videotoolbox")
    private val codecs = listOf(
        Triple("H264", "h264", hwa + "v4l2m2m"), Triple("HEVC", "hevc", hwa), Triple("MPEG1", "mpeg1video", listOf("rkmpp")), Triple("MPEG2", "mpeg2video", hwa - "videotoolbox"), Triple("MPEG4", "mpeg4", listOf("nvenc", "rkmpp")),
        Triple("VC1", "vc1", listOf("amf", "nvenc", "qsv", "vaapi")), Triple("VP8", "vp8", listOf("nvenc", "qsv", "vaapi", "rkmpp", "videotoolbox")), Triple("VP9", "vp9", hwa), Triple("AV1", "av1", hwa),
    )
    /** Older servers kept "" for none. */
    fun current(e: ConfigEditor) = (e.value(Store.encoding, "HardwareAccelerationType") as? JsonPrimitive)?.contentOrNull.orEmpty().ifEmpty { "none" }
    fun only(vararg t: String): Show = { current(it) in t }
    fun on(e: ConfigEditor) = current(e) != "none"
    fun accel(e: ConfigEditor) = current(e) in hwa
    fun decodeSwitches(e: ConfigEditor): List<ConfigSwitch> = buildList {
        val t = current(e); codecs.filter { t in it.third }.forEach { add(ConfigSwitch(it.first, it.second)) }
        if (t in hwa - "videotoolbox") { add(ConfigSwitch("HEVC 10bit", flag = "EnableDecodingColorDepth10Hevc")); add(ConfigSwitch("VP9 10bit", flag = "EnableDecodingColorDepth10Vp9")) }
        if (t in listOf("nvenc", "qsv", "vaapi")) for ((k, n) in listOf("EnableDecodingColorDepth10HevcRext" to "HEVC RExt 8/10bit", "EnableDecodingColorDepth12HevcRext" to "HEVC RExt 12bit")) if (e.value(Store.encoding, k) != null) add(ConfigSwitch(n, flag = k))
    }
}

// The pages

/** Save, and Discard when something was changed, at the top of a page. */
@Composable
fun SaveButtons(dirty: Boolean, saving: Boolean, discard: () -> Unit, save: () -> Unit) {
    if (dirty) BarButton("Discard", onClick = discard)
    BarButton("Save", dirty && !saving, true, save)
}

fun configPage(p: ConfigPage): Page.Screen {
    val e = ConfigEditor(); val m = App.model
    return Page.Screen(p.title, actions = { SaveButtons(e.dirty, e.saving, e::discard) { m.scope.launch { m.client?.let { e.save(it) } } } }) { padding ->
        val c = LocalPalette.current
        // Coming back to the page doesn't throw away what isn't saved yet.
        LaunchedEffect(Unit) { if (!e.dirty) m.client?.let { e.load(p.stores, it); e.context(p.context, it) } }
        Form(padding, { m.client?.let { e.load(p.stores, it) } }) {
            p.intro?.let { Section(space = 12.dp) { TextRow(it, true, c.orange, R.drawable.ic_warning) } }
            e.problem?.let { Section(space = 12.dp) { TextRow(it, true, c.red) } }
            if (e.values.isEmpty()) { if (e.loading) Box(Modifier.fillMaxWidth().padding(40.dp), Alignment.Center) { Spinner() } }
            else p.sections.filter { it.show?.invoke(e) ?: true }.forEach { s ->
                val fields = s.fields.filter { it.show?.invoke(e) ?: true }
                if (fields.isNotEmpty()) Section(s.title, s.footer) { fields.forEach { FieldView(it, e) } }
            }
            e.note?.let { Section { TextRow(it, icon = R.drawable.ic_check_circle_solid, color = c.green) } }
        }
    }
}

private fun plain(v: Double) = if (v % 1.0 == 0.0 && Math.abs(v) < 1e15) "${v.toLong()}" else "$v"

@Composable
private fun FieldView(f: ConfigField, e: ConfigEditor) {
    val v = e.value(f.store, f.key); val text = (v as? JsonPrimitive)?.contentOrNull.orEmpty(); val nav = LocalNavigator.current; val p = LocalPalette.current
    fun set(x: String) = e.set(f.store, f.key, JsonPrimitive(x))
    when (val k = f.kind) {
        Toggle -> ToggleRow(f.label, v.truth(), f.footer) { e.set(f.store, f.key, JsonPrimitive(it)) }
        is Switches -> k.list(e).forEach { s ->
            if (s.flag != null) ToggleRow(s.label, e.value(f.store, s.flag).truth()) { e.set(f.store, s.flag, JsonPrimitive(it)) }
            else { val all = e.texts(f.store, f.key); ToggleRow(s.label, s.listValue in all) { on -> e.set(f.store, f.key, texts(all.filter { it != s.listValue } + if (on) listOf(s.listValue!!) else emptyList())) } }
        }
        is Select -> {
            val now: JsonPrimitive = (v as? JsonPrimitive)?.takeIf { it.contentOrNull != "" } ?: k.emptyAs ?: JsonNull; val all = k.options(e).map { it.value to it.label }
            fun same(a: JsonPrimitive) = a.contentOrNull == now.contentOrNull
            val chosen = all.firstOrNull { same(it.first) }?.first ?: now
            PickRow(f.label, chosen, if (all.any { same(it.first) }) all else listOf(now to if (now is JsonNull) "Not set" else now.content) + all, f.footer) { e.set(f.store, f.key, it) }
        }
        is Number -> {
            val shown = (v as? JsonPrimitive)?.doubleOrNull?.div(k.scale)?.takeUnless { k.scale == 1_000_000.0 && it == 0.0 }?.let(::plain) ?: ""
            NumberRow(f.label, shown, k.placeholder ?: if (k.nullable) "Auto" else "", f.footer, k.min, k.max) { t ->
                val x = t.replace(',', '.').trim().toDoubleOrNull()
                e.set(f.store, f.key, if (t.isBlank()) (if (k.nullable) JsonNull else JsonPrimitive(((k.min ?: 0.0) * k.scale).toLong())) else if (x == null) return@NumberRow else if (k.integer || k.scale != 1.0) JsonPrimitive(Math.round(x * k.scale)) else JsonPrimitive(x))
            }
        }
        Text -> TextFieldRow(f.label, text, f.label, f.footer, change = ::set)
        Secure -> TextFieldRow(f.label, text, f.label, f.footer, secret = true, change = ::set)
        Multiline -> LongTextRow(f.label, text, f.footer, ::set)
        ReadOnly -> ValueRow(f.label, text.ifEmpty { "—" })
        is Tags -> TagsRow(f.label, k.placeholder, k.numeric, e.texts(f.store, f.key), f.footer) { l -> e.set(f.store, f.key, if (k.numeric) JsonArray(l.mapNotNull { it.toIntOrNull() }.map(::JsonPrimitive)) else texts(l)) }
        is Path -> { TextFieldRow(f.label, text, "Server default", f.footer, change = ::set); ActionRow("Browse the server", R.drawable.ic_folder) { nav.sheet("Server", "Cancel") { pad, close -> PathPicker(pad, k.files) { set(it); close() } } } }
        is Note -> TextRow(f.label, true, if (k.warn) p.orange else p.secondary, if (k.warn) R.drawable.ic_warning else R.drawable.ic_info)
        PublishedUris -> Uris(e, f)
        Splash -> SplashRow()
    }
}

/** A number box that keeps what you type while you type it; only what's within the limits counts, and the limits are applied when it's left. */
@Composable
fun NumberRow(title: String, value: String, hint: String = "0", help: String? = null, min: Double? = null, max: Double? = null, change: (String) -> Unit) {
    var typed by remember { mutableStateOf<String?>(null) }
    TextFieldRow(title, typed ?: value, hint, help, number = true) { t ->
        typed = t; val n = t.replace(',', '.').trim().toDoubleOrNull(); if (t.isBlank() || (n != null && Math.abs(n) < 1e12 && (min == null || n >= min) && (max == null || n <= max))) change(t)
    }
    LaunchedEffect(value) { val n = typed?.replace(',', '.')?.toDoubleOrNull(); if (n != null && n != value.toDoubleOrNull()) typed = null }
}

@Composable
fun LongTextRow(title: String, value: String, help: String?, change: (String) -> Unit) = FormRow {
    Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
        val p = LocalPalette.current; Txt(title, size = 15.sp)
val state = rememberTextFieldState(value); val go by androidx.compose.runtime.rememberUpdatedState(change)
        LaunchedEffect(value) { if ("${state.text}" != value) state.setTextAndPlaceCursorAtEnd(value) }
        LaunchedEffect(state) { androidx.compose.runtime.snapshotFlow { "${state.text}" }.drop(1).collect { go(it) } }
        androidx.compose.foundation.text.BasicTextField(state, Modifier.fillMaxWidth(), textStyle = com.jelly.jellyreco.ui.textStyle(15.sp).copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), cursorBrush = androidx.compose.ui.graphics.SolidColor(p.accent), lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(3, 10))
        help?.let { Txt(it, size = 12.sp, color = p.secondary) }
    }
}

/** Values as little buttons that go when tapped, and a box to add one. */
@Composable
fun TagsRow(title: String, hint: String, numeric: Boolean, values: List<String>, help: String? = null, change: (List<String>) -> Unit) = FormRow {
    val p = LocalPalette.current; val draft = rememberTextFieldState()
    fun add() { val v = "${draft.text}".trim(); if (v.isNotEmpty() && v !in values && (!numeric || v.toIntOrNull() != null)) { change(values + v); draft.clearText() } }
    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
        Txt(title, size = 15.sp)
        if (values.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { v -> Row(Modifier.press { change(values - v) }.glass().padding(horizontal = 10.dp, vertical = 5.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) { Txt(v, size = 12.sp); Icon(R.drawable.ic_close, size = 12.dp, color = p.text, label = "Remove $v") } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { Field(draft, hint, type = if (numeric) KeyboardType.Number else KeyboardType.Uri, action = androidx.compose.ui.text.input.ImeAction.Done, plain = true, onDone = ::add) }; Txt("Add", Modifier.press(draft.text.isNotBlank(), ::add).padding(6.dp), 17.sp, color = if (draft.text.isBlank()) p.secondary else p.accent) }
        help?.let { Txt(it, size = 12.sp, color = p.secondary) }
    }
}

/** One address for everyone, or one at home and one outside. */
@Composable
private fun Uris(e: ConfigEditor, f: ConfigField) {
    val all = e.texts(f.store, f.key); val u = if (all.size == 1 && '=' !in all[0]) mapOf("all" to all[0]) else all.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val others = all.filter { x -> '=' in x && x.substringBefore('=') !in setOf("all", "internal", "external") }   // kept as they are
    var same by remember { mutableStateOf("all" in u || ("internal" !in u && "external" !in u)) }
    fun put(m: Map<String, String?>) = e.set(f.store, f.key, texts(listOf("all", "internal", "external").mapNotNull { k -> m[k]?.takeIf { it.isNotEmpty() }?.let { "$k=$it" } } + others))
    ToggleRow("Use the same published server URI for internal and external access", same) { on -> same = on; put(if (on) mapOf("all" to (u["all"] ?: u["external"] ?: u["internal"])) else mapOf("internal" to u["all"], "external" to u["all"])) }
    @Composable fun field(title: String, hint: String, k: String, help: String) = TextFieldRow(title, u[k].orEmpty(), hint, help) { put(u + (k to it)) }
    if (same) field("Published server URI", "https://jellyfin.example.com", "all", "Overrides the address Jellyfin gives to apps.")
    else { field("Internal URI", "http://192.168.1.10:8096", "internal", "The address given to apps on your network."); field("External URI", "https://jellyfin.example.com", "external", "The address given to apps outside your network.") }
}

@Composable
private fun SplashRow() {
    val m = App.model; val context = LocalContext.current; var stamp by remember { mutableLongStateOf(System.currentTimeMillis()) }; var busy by remember { mutableStateOf(false) }; var note by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) m.scope.launch {
            busy = true
            val jpeg = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)?.let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray() } }.getOrNull() }
            note = if (jpeg == null) "Couldn't read that image." else try { m.client?.sendPicture("Branding/Splashscreen", Base64.encodeToString(jpeg, Base64.NO_WRAP)); stamp = System.currentTimeMillis(); "Splash screen uploaded." } catch (e: ServerProblem) { e.message }
            busy = false
        }
    }
    FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) { Picture(m.client?.url("Branding/Splashscreen", "t" to stamp), Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp))); Txt("Custom images should be 16:9 and at least 1920×1080.", size = 12.sp, color = LocalPalette.current.secondary) } }
    ActionRow("Upload custom image", R.drawable.ic_image, enabled = !busy) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    ActionRow("Delete custom image", R.drawable.ic_trash, red = true, enabled = !busy) { m.scope.launch { note = try { m.client?.ask("DELETE", "Branding/Splashscreen"); stamp = System.currentTimeMillis(); "Custom image deleted." } catch (e: ServerProblem) { e.message } } }
    note?.let { TextRow(it, true) }
}

/** Folders (and files) on the server. */
@Composable
fun PathPicker(padding: PaddingValues, files: Boolean, pick: (String) -> Unit) {
    val m = App.model; var at by remember { mutableStateOf<String?>(null) }; var all by remember { mutableStateOf<List<JsonObject>?>(null) }; var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(at) { problem = null; val a = at; try { all = (if (a.isNullOrEmpty()) m.client?.ask("GET", "Environment/Drives") else m.client?.ask("GET", "Environment/DirectoryContents", "path" to a, "includeFiles" to files, "includeDirectories" to true)).objects() } catch (e: ServerProblem) { problem = e.message; all = emptyList() } }
    Form(padding) {
        val now = at
        Section(now ?: "Server") {
            problem?.let { TextRow(it, true, LocalPalette.current.red) }
            if (!files && !now.isNullOrEmpty()) com.jelly.jellyreco.ui.SheetAction("Choose") { pick(now) }
            if (!now.isNullOrEmpty()) ActionRow("Up", R.drawable.ic_arrow_upward) { val t = if (now.length > 1) now.trimEnd('/', '\\') else now; val i = t.indexOfLast { it == '/' || it == '\\' }; at = if (i < 0) null else if (t == "/") null else t.take(i).ifEmpty { "/" } }
            val l = all; if (l == null) FormRow { Spinner(size = 24.dp) }
            else l.forEach { x -> val path = x.str("Path") ?: return@forEach; val file = x.str("Type") == "File"; FormRow(icon = if (file) R.drawable.ic_doc else R.drawable.ic_folder, onClick = { if (file) pick(path) else at = path }) { Txt(x.str("Name") ?: path, Modifier.weight(1f)) } }
        }
    }
}
