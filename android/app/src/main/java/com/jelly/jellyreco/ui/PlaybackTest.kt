package com.jelly.jellyreco.ui

import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.player.Engine
import com.jelly.jellyreco.player.EngineOptions
import com.jelly.jellyreco.player.ExternalSubtitle
import com.jelly.jellyreco.player.Media
import com.jelly.jellyreco.player.Media3Engine
import com.jelly.jellyreco.player.MpvEngine
import com.jelly.jellyreco.player.PlaybackRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Plays every kind of file you have in JellyReco's real players and switches through all its tracks (the iPhone's PlaybackTestView). */
private class Tester(private val context: Context, private val scope: CoroutineScope) {
    class Failure(val title: String, val format: String, val problems: List<String>)

    var running by mutableStateOf(false); var total by mutableIntStateOf(0); var done by mutableIntStateOf(0); var passed by mutableIntStateOf(0)
    var now by mutableStateOf<String?>(null); var failures by mutableStateOf<List<Failure>>(emptyList()); var engine by mutableStateOf<Engine?>(null)
    private var job: Job? = null
    val report get() = failures.joinToString("\n\n") { f -> "${f.title}\n  ${f.format}\n" + f.problems.joinToString("\n") { "  - $it" } }

    fun stop() { job?.cancel(); drop(); running = false; now = null }
    private fun drop() { engine?.release(); engine = null }
    fun start(c: Jellyfin, libraries: List<Item>, full: Boolean) {
        stop(); failures = emptyList(); done = 0; passed = 0; total = 0; running = true
        job = scope.launch {
            val all = collect(c, libraries).let { l -> if (full) l else l.distinctBy(::format) }; total = all.size
            for (i in all) { test(c, i); done++ }
            drop(); running = false; now = null
        }
    }
    private suspend fun collect(c: Jellyfin, libraries: List<Item>): List<Item> = buildList {
        for (l in libraries) { var at = 0; while (true) {
            val p = try { c.items(Query(parent = l.id, types = listOf("Movie", "Episode", "Video", "MusicVideo"), moreFields = listOf("MediaSources", "MediaStreams"), start = at, limit = 300)) } catch (_: ServerProblem) { break }
            addAll(p.items); at += p.items.size; if (p.items.isEmpty() || at >= p.total) break
        } }
    }
    private fun format(i: Item): String {
        val s = i.sources?.firstOrNull(); val t = s?.streams.orEmpty()
        return listOf(s?.container ?: "?", t.filter { it.type == "Video" }.joinToString(",") { "${it.codec ?: "?"}/${it.profile ?: ""}/${it.bitDepth ?: 8}/${it.videoRangeType ?: ""}" }, t.filter { it.isAudio }.map { "${it.codec ?: "?"}/${it.channels ?: 0}" }.distinct().sorted().joinToString(","), t.filter { it.isSubtitle }.map { (it.codec ?: "?") + if (it.isExternal == true) "+ext" else "" }.distinct().sorted().joinToString(",")).joinToString("|")
    }
    private suspend fun test(c: Jellyfin, i: Item) {
        val title = if (i.type == "Episode") "${i.seriesName ?: ""} ${i.episodeLabel ?: ""} ${i.name}" else i.name; now = title
        fun failed(p: List<String>) { failures = failures + Failure(title, format(i), p) }
        val s = i.sources?.firstOrNull() ?: return failed(listOf("No file on the server")); val url = c.fileUrl(i.id, s)
        val apart = s.streams.filter { it.isSubtitle && it.isExternal == true }.mapNotNull { x -> PlaybackRules.subtitleFormat(x.codec, false)?.let { ExternalSubtitle(x, c.subtitleUrl(i.id, s, x, it)) } }
        val media = Media(url, if (c.ours(url)) mapOf("Authorization" to c.authorization) else emptyMap(), if ((i.seconds ?: 0.0) > 120) 60.0 else 0.0, s.streams, apart); val said = ArrayList<String>()
        // The same way as when you watch it: Media3 first, the backup player for what that can't play.
        for (backup in listOf(false, true)) {
            drop(); val options = EngineOptions(muted = true); val e = if (backup) MpvEngine(context, options, { said += it }) else Media3Engine(context, null, options); engine = e; e.open(media)
            val began = withTimeoutOrNull(20_000) { e.state.first { it.failure != null || (!it.loading && it.position > media.start + 0.3) } }
            if (began == null || began.failure != null) { if (!backup) { said += began?.failure ?: "Didn't start within 20 s"; continue }; return failed(listOf("Won't play: ${began?.failure ?: "didn't start within 20 s"}") + said.takeLast(3)) }
            val problems = ArrayList<String>()
            for (t in e.state.value.audio) { e.selectAudio(t.id); delay(300); val at = e.now; delay(1_500); if (e.now <= at || e.state.value.failure != null) problems += "Audio ${t.title} (${t.detail}): ${e.state.value.failure ?: "no sound or stuck"}" }
            for (t in e.state.value.subtitles) { e.selectSubtitle(t.id); delay(1_200); e.state.value.failure?.let { problems += "Subtitle ${t.title} (${t.detail}): $it" } }
            if (problems.isEmpty()) passed++ else failed(problems); return
        }
    }
}

@Composable
fun PlaybackTest(padding: PaddingValues) {
    val m = App.model; val p = LocalPalette.current; val context = LocalContext.current; val scope = rememberCoroutineScope(); val t = remember { Tester(context, scope) }; val window = LocalActivity.current?.window
    val all = remember(m.libraries) { m.libraries.filter { it.collectionType.orEmpty() in setOf("movies", "tvshows", "homevideos", "musicvideos", "boxsets", "mixed", "") } }; var off by remember { mutableStateOf<Set<String>>(emptySet()) }; var full by remember { mutableStateOf(false) }; val chosen = all.filter { it.id !in off }
    DisposableEffect(t.running) { if (t.running) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
    DisposableEffect(Unit) { onDispose { t.stop() } }
    Form(padding) {
        Section(space = 12.dp, footer = "Each file plays muted for a moment while every audio and subtitle track is switched on in turn. Direct play only: nothing is converted. Keep the app open; the screen stays on while testing.") {
            PickRow("Mode", full, listOf(false to "Quick (each format once)", true to "Every file"), look = Pick.Purple) { full = it }
            all.forEach { l -> ToggleRow(l.name, l.id !in off) { off = if (it) off - l.id else off + l.id } }
            ActionRow(if (t.running) "Stop" else "Start test", if (t.running) R.drawable.ic_stop else R.drawable.ic_play_fill, enabled = t.running || chosen.isNotEmpty()) { if (t.running) t.stop() else m.client?.let { t.start(it, chosen, full) } }
        }
        if (t.running || t.done > 0) Section("Progress") {
            FormRow { ProgressBar(t.done.toDouble() / maxOf(1, t.total), Modifier.weight(1f)) }
            ValueRow("Tested", "${t.done} of ${t.total}"); ValueRow("Passed", "${t.passed}"); ValueRow("Problems", "${t.failures.size}"); t.now?.let { TextRow("Now: $it", true) }
            t.engine?.let { e -> key(e) { Box(Modifier.padding(16.dp).fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp))) { AndroidView({ (e.view.parent as? ViewGroup)?.removeView(e.view); e.view }, Modifier.fillMaxWidth().height(120.dp)) } } }
        }
        if (t.failures.isNotEmpty()) Section("Problems") {
            t.failures.forEach { f -> FormRow { Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Txt(f.title, size = 15.sp, weight = 600); Txt(f.format, size = 12.sp, color = p.secondary); f.problems.forEach { Txt("• $it", size = 12.sp, color = p.red) } } } }
            ActionRow("Share", R.drawable.ic_open_in) { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.report), null)) }
        } else if (t.done > 0 && !t.running) Section { TextRow("Every tested file played with all its audio and subtitle tracks.", color = p.green) }
    }
}
