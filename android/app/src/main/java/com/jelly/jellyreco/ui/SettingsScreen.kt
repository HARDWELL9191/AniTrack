package com.jelly.jellyreco.ui

import android.content.Context
import android.media.MediaCodecList
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jelly.jellyreco.App
import com.jelly.jellyreco.BuildConfig
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.AppJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Composable
fun SettingsScreen(padding: PaddingValues) {
    var page by rememberSaveable { mutableStateOf("") }
    BackHandler(page.isNotEmpty()) { page = if (page.startsWith("licence:")) "licences" else "" }
    when {
        page == "about" -> About(padding, { page = "" }) { page = "licences" }
        page == "licences" -> Licences(padding, { page = "" }) { page = "licence:$it" }
        page.startsWith("licence:") -> LicenceText(padding, page.removePrefix("licence:")) { page = "licences" }
        page == "battery" -> BatteryTest(padding) { page = "" }
        else -> Main(padding) { page = it }
    }
}

@Composable
private fun Page(padding: PaddingValues, content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = 16.dp), Arrangement.spacedBy(18.dp)) { content() }

@Composable
private fun Main(padding: PaddingValues, go: (String) -> Unit) = Page(padding) {
    val session by App.session.collectAsStateWithLifecycle()
    Title("Settings")
    session?.let { s ->
        Group("Account") {
            RowItem(s.userName, R.drawable.ic_dns, s.server)
            RowItem("Sign out", R.drawable.ic_logout, color = LocalPalette.current.red, onClick = {
                val c = App.client(); App.signedIn(null); App.scope.launch { c?.signOut() }
            })
        }
    }
    val phone = phone()
    Group("This phone", "Dolby Vision films play as HDR10 where the phone has no Dolby Vision.") { phone.forEach { (a, b) -> RowItem(a, detail = b) } }
    Group("Alpha") { RowItem("Battery test", R.drawable.ic_battery_full, chevron = true, onClick = { go("battery") }) }
    Group {
        RowItem("About JellyReco", R.drawable.ic_info, chevron = true, onClick = { go("about") })
        RowItem("Licences and credits", R.drawable.ic_favorite, chevron = true, onClick = { go("licences") })
    }
}

@Composable
private fun phone(): List<Pair<String, String>> {
    val context = LocalContext.current
    return remember {
        val display = context.display
        val hdr = display.mode?.supportedHdrTypes?.toList().orEmpty().mapNotNull {
            when (it) { Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"; Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"; Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"; Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"; else -> null }
        }
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && it.isHardwareAccelerated }.flatMap { it.supportedTypes.toList() }.toSet()
        val video = listOf("video/avc" to "H.264", "video/hevc" to "H.265", "video/av01" to "AV1", "video/x-vnd.on2.vp9" to "VP9", "video/dolby-vision" to "Dolby Vision").filter { it.first in codecs }.map { it.second }
        listOf(
            "Model" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
            "The screen can show" to hdr.ifEmpty { listOf("SDR only") }.joinToString(", "),
            "The video chip decodes" to video.ifEmpty { listOf("nothing by itself") }.joinToString(", "),
        )
    }
}

@Composable
private fun About(padding: PaddingValues, back: () -> Unit, licences: () -> Unit) = Page(padding) {
    val context = LocalContext.current
    Title("About JellyReco", back)
    Group {
        RowItem("Version", detail = "${BuildConfig.VERSION_NAME} (alpha)")
        RowItem("Source code", detail = "github.com/HARDWELL9191/AniTrack, branch jellyreco-android", chevron = true, onClick = { openLink(context, "https://github.com/HARDWELL9191/AniTrack/tree/jellyreco-android") })
        RowItem("Licences and credits", chevron = true, onClick = licences)
    }
    Txt("Unofficial client for Jellyfin, not affiliated with the Jellyfin project.", size = 14.sp, color = LocalPalette.current.secondary)
}

@Serializable
data class Part(val name: String, val by: String = "", val version: String = "", val licence: String, val file: String, val source: String = "", val note: String = "")

@Composable
private fun parts(): List<Part> {
    val context = LocalContext.current
    return remember { AppJson.decodeFromString(context.assets.open("licenses/parts.json").bufferedReader().readText()) }
}

@Composable
private fun Licences(padding: PaddingValues, back: () -> Unit, open: (String) -> Unit) {
    val all = parts()
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(padding.calculateLeftPadding(dir) + 16.dp, padding.calculateTopPadding(), padding.calculateRightPadding(dir) + 16.dp, padding.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Title("Licences and credits", back) }
        item { Note("JellyReco is made with the work of all these people. Thank you! Parts under the LGPL are separate files inside the app: you may change them and put your own versions in, and their exact source and build steps are linked.") }
        items(all, key = { it.name }) { Group { RowItem(it.name, detail = listOf(it.version, it.licence).filter(String::isNotEmpty).joinToString(" · "), chevron = true, onClick = { open(it.name) }) } }
    }
}

@Composable
private fun LicenceText(padding: PaddingValues, name: String, back: () -> Unit) {
    val context = LocalContext.current
    val part = parts().first { it.name == name }
    var text by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(name) {
        // Long texts in pieces, so only what's on screen gets laid out.
        text = withContext(Dispatchers.IO) { context.assets.open("licenses/${part.file}").bufferedReader().readText().split(Regex("\\n\\s*\\n")) }
    }
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(padding.calculateLeftPadding(dir) + 16.dp, padding.calculateTopPadding(), padding.calculateRightPadding(dir) + 16.dp, padding.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Title(part.name, back) }
        item {
            Group {
                if (part.by.isNotEmpty()) RowItem("By", detail = part.by)
                RowItem("Licence", detail = part.licence)
                if (part.version.isNotEmpty()) RowItem("Version", detail = part.version)
                if (part.source.isNotEmpty()) RowItem("Source", detail = part.source, chevron = true, onClick = { openLink(context, part.source) })
            }
        }
        if (part.note.isNotEmpty()) item { Note(part.note) }
        items(text) { SelectionContainer { Txt(it, size = 12.sp, color = LocalPalette.current.secondary) } }
    }
}

/** How much a film takes out of the battery, with any player: read before and after. */
@Composable
private fun BatteryTest(padding: PaddingValues, back: () -> Unit) = Page(padding) {
    val context = LocalContext.current
    val battery = remember { context.getSystemService(BatteryManager::class.java) }
    val store = remember { context.getSharedPreferences("battery", Context.MODE_PRIVATE) }
    fun charge() = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    var from by remember { mutableLongStateOf(store.getLong("charge", 0)) }
    var since by remember { mutableLongStateOf(store.getLong("time", 0)) }
    var result by remember { mutableStateOf(store.getString("last", null)) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) { while (since > 0) { now = SystemClock.elapsedRealtime(); delay(1_000) } }
    val backup = rememberFileOpener(backup = true)
    val normal = rememberFileOpener()

    Title("Battery test", back)
    Note("Copy a film to the phone, turn on flight mode, set a fixed brightness and unplug it. Press Start, play the film for an hour, come back and press Stop. Do the same with each player.")
    if (since > now) since = 0   // the phone was restarted
    if (since == 0L) TextButton("Start", {
        from = charge(); since = SystemClock.elapsedRealtime(); now = since
        store.edit { putLong("charge", from); putLong("time", since) }
    }, kind = ButtonKind.Accent)
    else {
        Txt("Running for ${(now - since) / 60_000} min", tabular = true)
        TextButton("Stop", {
            val hours = (SystemClock.elapsedRealtime() - since) / 3_600_000.0
            val used = (from - charge()) / 1000.0
            result = if (battery.isCharging) "The phone was charging, so this doesn't count." else "%.0f mAh in %.0f min = %.0f mAh per hour".format(used, hours * 60, used / hours)
            since = 0
            store.edit { putLong("time", 0); putString("last", result) }
        }, kind = ButtonKind.Accent)
    }
    result?.let { Group("Last result") { RowItem(it) } }
    Group("Play from this phone", "Normally JellyReco picks the player itself. The backup player is only here for this test.") {
        RowItem("With the main player (Media3)", R.drawable.ic_folder_open, chevron = true, onClick = normal)
        RowItem("With the backup player (mpv)", R.drawable.ic_folder_open, chevron = true, onClick = backup)
    }
}
