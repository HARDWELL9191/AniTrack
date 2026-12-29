package com.jelly.jellyreco.player

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.database.ContentObserver
import android.media.AudioManager
import android.media.MediaRouter2
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Fmt
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.Inter
import com.jelly.jellyreco.ui.LocalPalette
import com.jelly.jellyreco.ui.Picture as RemotePicture
import com.jelly.jellyreco.ui.ProgressBar
import com.jelly.jellyreco.ui.Spinner
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.press
import com.jelly.jellyreco.ui.videoGlass
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
}

/** `next`: opens another menu in its place; `stays`: the menu stays open for several taps in a row. */
private class Entry(val text: String, val detail: String = "", val icon: Int? = null, val on: Boolean = false, val enabled: Boolean = true, val next: (() -> List<Entry>)? = null, val stays: Boolean = false, val line: Boolean = false, val head: Boolean = false, val tap: () -> Unit = {})
private enum class Panel { Chapters, Episodes }

private fun rate(v: Float) = (if (v % 1f == 0f) "${v.toInt()}" else "$v") + "×"
private fun shift(v: Double) = String.format(Locale.ROOT, "%+.1f s", v)

/** The iPhone player's screen: same places, sizes and menus, drawn over the video. */
@Composable
fun PlayerScreen(activity: PlayerActivity) {
    val model = activity.model
    val engine by model.engine.collectAsStateWithLifecycle()
    val pip by activity.inPip.collectAsStateWithLifecycle()
    val problem by model.problem.collectAsStateWithLifecycle()
    val st = engine?.state?.collectAsStateWithLifecycle()?.value ?: EngineState()
    val item by model.item.collectAsStateWithLifecycle()
    val chapters by model.chapters.collectAsStateWithLifecycle()
    val segment by model.segment.collectAsStateWithLifecycle()
    val countdown by model.countdown.collectAsStateWithLifecycle()
    val asking by model.asking.collectAsStateWithLifecycle()
    val previous by model.previous.collectAsStateWithLifecycle()
    val next by model.next.collectAsStateWithLifecycle()
    val picture by model.picture.collectAsStateWithLifecycle()

    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    // Each entry makes its rows anew, so the checks are always right.
    var menus by remember { mutableStateOf<List<() -> List<Entry>>>(emptyList()) }
    var locked by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var rotation by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Double?>(null) }
    var hud by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var touched by remember { mutableIntStateOf(0) }
    val volume = rememberVolume()
    var volumeAlone by remember { mutableStateOf(false) }
    // A skip button stays 8 seconds, then it only shows together with the controls.
    var rested by remember { mutableStateOf<String?>(null) }

    val shown = controls || panel != null || menus.isNotEmpty()
    val up = shown && !locked && !pip
    val loading = st.loading && problem == null && !st.ended
    LaunchedEffect(engine, shown, info) { model.visible(shown || info) }
    // Gone 4 seconds after the last touch; they stay while paused, in a menu or a panel, and while seeking.
    LaunchedEffect(controls, touched, st.paused, menus.isEmpty(), panel, scrub != null) { if (controls && !st.paused && menus.isEmpty() && panel == null && scrub == null) { delay(4_000); controls = false } }
    LaunchedEffect(hud) { if (hud != null) { delay(900); hud = null } }
    LaunchedEffect(volume.changes) { if (volume.changes > 0) { volumeAlone = true; delay(1_500); volumeAlone = false } }
    LaunchedEffect(segment?.id) { rested = null; segment?.id?.let { delay(8_000); rested = it } }
    LaunchedEffect(item?.id) { panel = null }
    BackHandler(menus.isNotEmpty() || panel != null || locked) { if (menus.isNotEmpty()) menus = menus.dropLast(1) else if (panel != null) panel = null else controls = true }
    fun open(rows: () -> List<Entry>) { menus = listOf(rows); touched++ }

    fun timing(what: String, icon: Int, value: () -> Double, set: (Double) -> Unit) = Entry(what, shift(value()), icon, next = {
        fun step(t: String, by: Double) = Entry(t, stays = true) { set(Math.round((value() + by) * 10) / 10.0) }
        listOf(Entry(what, head = true, detail = shift(value())), step("Earlier by 0.5 s", -0.5), step("Earlier by 0.1 s", -0.1), step("Later by 0.1 s", 0.1), step("Later by 0.5 s", 0.5), Entry("Reset", enabled = value() != 0.0, stays = true) { set(0.0) })
    })
    fun audioRows(): List<Entry> {
        val s = model.engine.value?.state?.value ?: EngineState(); val server = model.serverAudio.value
        val tracks = if (server != null) server.first.map { t -> Entry(t.displayTitle ?: t.language ?: "Track ${t.index}", listOfNotNull(t.codec?.uppercase(), t.channelLayout).joinToString(" · "), on = t.index == server.second) { model.serverAudio(t) } }
        else s.audio.map { t -> Entry(t.title, t.detail, on = t.id == s.audioId) { model.audio(t) } }.ifEmpty { listOf(Entry("No sound in this video", enabled = false)) }
        return listOf(Entry("Audio", head = true)) + tracks + Entry("", line = true) + timing("Audio Timing", R.drawable.ic_graphic_eq, { model.audioDelay.value }, model::delayAudio)
    }
    fun subtitleRows(): List<Entry> {
        val s = model.engine.value?.state?.value ?: EngineState(); val size = App.model.settings.subtitleSize
        return listOf(Entry("Subtitles", head = true), Entry("Off", on = s.subtitleId == null) { model.subtitle(null) }) + s.subtitles.map { t -> Entry(t.title, t.detail, on = t.id == s.subtitleId) { model.subtitle(t) } } + Entry("", line = true) +
            timing("Subtitle Timing", R.drawable.ic_timer, { model.subtitleDelay.value }, model::delaySubtitles) +
            Entry("Subtitle Size", icon = R.drawable.ic_format_size, next = { listOf(Entry("Subtitle Size", head = true)) + listOf("Small" to 0.8f, "Medium" to 1f, "Large" to 1.25f, "Extra Large" to 1.5f).map { (t, v) -> Entry(t, on = abs(size - v) < 0.01f) { model.subtitleSize(v) } } })
    }
    fun moreRows(): List<Entry> = buildList {
        if (chapters.isNotEmpty()) add(Entry("Chapters", icon = R.drawable.ic_ballot) { panel = Panel.Chapters })
        if (item?.type == "Episode") add(Entry("Episodes", icon = R.drawable.ic_stacks) { panel = Panel.Episodes })
        if (isNotEmpty()) add(Entry("", line = true))
        val v = model.engine.value?.state?.value?.speed ?: 1f; val now = model.picture.value
        add(Entry("Playback Speed", if (abs(v - 1) < 0.01f) "Normal" else rate(v), R.drawable.ic_speed, next = { listOf(Entry("Playback Speed", head = true)) + listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).map { x -> Entry(if (x == 1f) "1× (Normal)" else rate(x), on = abs(v - x) < 0.01f) { model.engine.value?.setSpeed(x) } } }))
        add(Entry("Aspect Ratio", now.name, R.drawable.ic_aspect_ratio, next = { listOf(Entry("Aspect Ratio", head = true)) + listOf(Picture.Fit to R.drawable.ic_fit, Picture.Fill to R.drawable.ic_fill, Picture.Stretch to R.drawable.ic_stretch).map { (x, i) -> Entry(x.name, icon = i, on = x == now) { model.picture(x) } } }))
        add(Entry(if (rotation) "Unlock Rotation" else "Lock Rotation", icon = if (rotation) R.drawable.ic_rotation_free else R.drawable.ic_rotation_lock, on = rotation) {
            rotation = !rotation; activity.requestedOrientation = if (rotation) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        })
        add(Entry("Lock Controls", icon = R.drawable.ic_lock) { locked = true })
        add(Entry("", line = true)); add(Entry("Playback Info", icon = R.drawable.ic_info, on = info) { info = !info })
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth > maxHeight
        val tall = maxHeight; val narrow = maxWidth < 380.dp
        engine?.let { e -> androidx.compose.runtime.key(e) { AndroidView({ (e.view.parent as? ViewGroup)?.removeView(e.view); e.view }, Modifier.fillMaxSize()) } }
        if (pip) return@BoxWithConstraints
        TouchLayer(
            locked,
            tap = {
                touched++
                if (menus.isNotEmpty()) menus = emptyList()
                // Putting the controls away puts the skip button and the panel away with them.
                else { controls = !controls; if (!controls) { segment?.let { rested = it.id }; panel = null } }
            },
            double = { side ->
                when (side) {
                    -1 -> { model.jump(-model.back.toDouble()); hud = -model.back to touched++ }
                    1 -> { model.jump(model.forward.toDouble()); hud = model.forward to touched++ }
                    else -> model.picture(if (picture == Picture.Fit) Picture.Fill else Picture.Fit)
                }
            },
            pinch = { scale, done -> if (!done) model.pinch(scale) else model.picture(if (if (picture == Picture.Fill) scale > 0.92f else scale > 1.08f) Picture.Fill else Picture.Fit) },
            swipeDown = { activity.finish() },
        )

        // Room for the camera hole and the gesture bar.
        val cut = WindowInsets.displayCutout.union(WindowInsets.navigationBars).asPaddingValues(); val direction = LocalLayoutDirection.current
        val side = if (landscape) maxOf(38.dp, cut.calculateLeftPadding(direction), cut.calculateRightPadding(direction)) else 16.dp
        val top = if (landscape) 24.dp else cut.calculateTopPadding() + 8.dp
        val bottom = if (landscape) 32.dp else cut.calculateBottomPadding() + 8.dp

        AnimatedVisibility(up, enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = side).padding(top = top), Arrangement.spacedBy(12.dp)) {
                    Circle(R.drawable.ic_close, "Close") { activity.finish() }
                    Circle(R.drawable.ic_picture_in_picture, "Picture in Picture") { activity.enterPip() }
                    Spacer(Modifier.weight(1f))
                    VolumeCapsule(volume) { touched++ }
                    // Android's own list of speakers and headphones, where the iPhone has AirPlay.
                    Circle(R.drawable.ic_media_output, "Where the sound plays") { MediaRouter2.getInstance(activity).showSystemOutputSwitcher(); touched++ }
                }
                if (panel == null) Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(if (narrow) 40.dp else 64.dp), Alignment.CenterVertically) {
                    Jump(-model.back, 64.dp, 34.dp) { model.jump(-model.back.toDouble()); touched++ }
                    if (loading) Box(Modifier.size(92.dp), Alignment.Center) { Spinner(size = 37.dp, color = Color.White) }
                    else if (st.paused || st.ended) Circle(R.drawable.ic_play_arrow, "Play", 92.dp, 56.dp) { model.toggle(); touched++ }
                    else Circle(R.drawable.ic_pause, "Pause", 92.dp, 56.dp) { model.toggle(); touched++ }
                    Jump(model.forward, 64.dp, 34.dp) { model.jump(model.forward.toDouble()); touched++ }
                }
                Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = side).padding(bottom = bottom), Arrangement.spacedBy(5.dp)) {
                    if (panel == Panel.Chapters) ChapterStrip(model, chapters, st) { panel = null }
                    Row(Modifier.padding(top = if (panel == Panel.Chapters) 7.dp else 0.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                            model.above.collectAsStateWithLifecycle().value?.let { Txt(it, size = 15.sp, color = Color.White.copy(alpha = 0.7f), lines = 1) }
                            Txt(model.title.collectAsStateWithLifecycle().value, size = 17.sp, weight = 600, color = Color.White, lines = 1)
                        }
                        Row(Modifier.height(44.dp).videoGlass().padding(horizontal = 2.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            if (item?.type == "Episode") {
                                if (previous != null) InCapsule(R.drawable.ic_skip_previous, "Previous episode") { model.playPrevious(); touched++ }
                                if (next != null) InCapsule(R.drawable.ic_skip_next, "Next episode") { model.playNext(false); touched++ }
                            }
                            InCapsule(R.drawable.ic_graphic_eq, "Audio") { open(::audioRows) }
                            InCapsule(R.drawable.ic_subtitles, "Subtitles") { open(::subtitleRows) }
                            InCapsule(R.drawable.ic_more_horiz, "More") { open(::moreRows) }
                        }
                    }
                    Timeline(model, st, scrub, chapters.map { it.start }) { at, done -> touched++; if (done) { model.seek(at); scrub = null } else scrub = at }
                }
            }
        }
        if (loading && !shown && !locked) Spinner(Modifier.align(Alignment.Center), 37.dp, Color.White)
        AnimatedVisibility(volumeAlone && !shown, Modifier.align(Alignment.TopEnd), enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) { VolumeCapsule(volume, Modifier.padding(end = side + 56.dp, top = top)) {} }

        // The skip button and the next episode's card, just above the buttons, or in the corner without them.
        if (!locked) Column(Modifier.align(Alignment.BottomEnd).padding(end = if (up) side else cut.calculateRightPadding(direction) + 24.dp, bottom = if (up) bottom + 89.dp else cut.calculateBottomPadding() + 36.dp), Arrangement.spacedBy(12.dp), Alignment.End) {
            segment?.takeIf { countdown == null && (controls || rested != it.id) }?.let { s -> Box(Modifier.press { model.skip(s) }.videoGlass().padding(horizontal = 18.dp, vertical = 12.dp)) { Txt(model.skipLabel(s), size = 17.sp, weight = 600, color = Color.White, lines = 1) } }
            val n = next; val c = countdown; if (n != null && c != null) NextCard(model, n, c)
        }
        AnimatedVisibility(panel == Panel.Episodes && !locked, Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).padding(vertical = 16.dp), enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut()) { Episodes(model) { panel = null } }

        if (menus.isNotEmpty() && !locked) Box(Modifier.align(Alignment.BottomEnd).padding(end = side, bottom = bottom + 85.dp)) { MenuCard(menus.last(), tall - bottom - 101.dp, menus.size > 1, back = { menus = menus.dropLast(1) }) { r -> touched++; if (r.next != null) menus = menus + r.next else { if (!r.stays) menus = emptyList(); r.tap() } } }
        if (info && !locked) InfoCard(activity, model, engine, Modifier.align(Alignment.TopEnd).padding(horizontal = 24.dp).padding(top = if (landscape) (if (up) 72.dp else 16.dp) else top + if (up) 56.dp else 0.dp)) { info = false }
        hud?.let { (by, _) -> Box(Modifier.align(Alignment.Center).size(72.dp).videoGlass(), Alignment.Center) { JumpGlyph(by, 34.dp) } }
        if (locked && controls) Row(Modifier.align(Alignment.TopCenter).padding(top = maxOf(24.dp, cut.calculateTopPadding() + 8.dp)).press { locked = false; controls = true; touched++ }.videoGlass().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(R.drawable.ic_unlock_fill, size = 18.dp, color = Color.White); Txt("Unlock", size = 15.sp, weight = 600, color = Color.White)
        }
        problem?.let { why ->
            Card(Modifier.align(Alignment.Center)) {
                Icon(R.drawable.ic_warning, size = 40.dp, color = Color(0xFFFFD60A)); Txt("Couldn't play this", size = 20.sp, weight = 700, color = Color.White)
                Txt(why, size = 15.sp, color = Color.White.copy(alpha = 0.8f), align = TextAlign.Center)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button("Close") { activity.finish() }; Button("Try again") { model.retry() }
                    if (item != null && !model.converted.value) Button("Convert on server", true) { model.retry(true) }
                }
            }
        }
        if (asking) Card(Modifier.align(Alignment.Center)) {
            Txt("Are you still watching?", size = 22.sp, weight = 700, color = Color.White, align = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Button("Stop") { activity.finish() }; Button("Keep watching", true) { model.keepWatching() } }
        }
    }
}

/** A card in the middle: a problem or a question. */
@Composable
private fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.padding(16.dp).widthIn(max = 460.dp).pointerInput(Unit) { detectTapGestures { } }.videoGlass(28.dp).background(Color.Black.copy(alpha = 0.35f)).padding(26.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally, content)

/** Apple's gestures only: tap, double-tap the sides or the middle, pinch, swipe down to close. */
@Composable
private fun TouchLayer(locked: Boolean, tap: () -> Unit, double: (Int) -> Unit, pinch: (Float, Boolean) -> Unit, swipeDown: () -> Unit) {
    val lock by rememberUpdatedState(locked)
    val onTap by rememberUpdatedState(tap)
    val onDouble by rememberUpdatedState(double)
    val onPinch by rememberUpdatedState(pinch)
    val onDown by rememberUpdatedState(swipeDown)
    Box(
        Modifier.fillMaxSize().semantics { contentDescription = "Video" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    var zoom = 1f
                    var pinching = false
                    var last = first.position
                    var moved = false
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val down = e.changes.filter { it.pressed }
                        if (down.isEmpty()) break
                        if (!lock && down.size > 1) { pinching = true; zoom *= e.calculateZoom(); onPinch(zoom, false) }
                        last = down[0].position
                        if ((last - first.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (pinching || moved) e.changes.forEach { it.consume() }
                    }
                    val d = last - first.position
                    if (pinching) onPinch(zoom, true)
                    else if (!lock && d.y > size.height * 0.22f && d.y > abs(d.x)) onDown()
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { at ->
                    val x = at.x / size.width
                    if (lock) onTap() else onDouble(if (x < 0.35f) -1 else if (x > 0.65f) 1 else 0)
                }, onTap = { onTap() })
            },
    )
}

@Composable
private fun Circle(icon: Int, label: String, size: Dp = 44.dp, glyph: Dp = 24.dp, onClick: () -> Unit) =
    Box(Modifier.size(size).press(onClick = onClick).videoGlass(), Alignment.Center) { Icon(icon, size = glyph, color = Color.White, label = label) }

@Composable
private fun InCapsule(icon: Int, label: String, onClick: () -> Unit) =
    Box(Modifier.size(44.dp).press(onClick = onClick), Alignment.Center) { Icon(icon, size = 23.dp, color = Color.White, label = label) }

@Composable
private fun Jump(by: Int, size: Dp, glyph: Dp, onClick: () -> Unit) =
    Box(Modifier.size(size).semantics { contentDescription = if (by < 0) "Back ${-by} seconds" else "Forward $by seconds" }.press(onClick = onClick).videoGlass(), Alignment.Center) { JumpGlyph(by, glyph) }

/** Google drew these for 5, 10 and 30 seconds; the other steps get their number in the empty arrow. */
@Composable
private fun JumpGlyph(by: Int, size: Dp) {
    val ready = when (by) { -5 -> R.drawable.ic_replay_5; -10 -> R.drawable.ic_replay_10; -30 -> R.drawable.ic_replay_30; 5 -> R.drawable.ic_forward_5; 10 -> R.drawable.ic_forward_10; 30 -> R.drawable.ic_forward_30; else -> null }
    if (ready != null) return Icon(ready, size = size, color = Color.White)
    Box(contentAlignment = Alignment.Center) {
        Icon(R.drawable.ic_replay, Modifier.graphicsLayer { if (by > 0) scaleX = -1f }, size, Color.White)
        BasicText("${abs(by)}", Modifier.offset(y = size * 0.045f), TextStyle(Color.White, with(LocalDensity.current) { (size * 0.27f).toSp() }, FontWeight(700), fontFamily = Inter))
    }
}

/** The seek bar: no glass, the times either side of it, thicker while dragging. */
@Composable
private fun Timeline(model: PlayerModel, st: EngineState, scrub: Double?, chapters: List<Double>, seek: (Double, Boolean) -> Unit) {
    val length = maxOf(st.duration, 0.001); val settings = App.model.settings
    val at = scrub ?: st.position
    val thick by animateDpAsState(if (scrub != null) 12.dp else 7.5.dp, label = "bar")
    val onSeek by rememberUpdatedState(seek)
    val total by rememberUpdatedState(length)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Txt(clock(at), size = 12.sp, weight = 500, color = Color.White.copy(alpha = 0.6f), lines = 1, tabular = true, exact = true)
        BoxWithConstraints(
            Modifier.weight(1f).height(28.dp).semantics {
                contentDescription = "Position"
                progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat(), 0f..length.toFloat())
                setProgress { onSeek(it.toDouble(), true); true }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    val d = awaitFirstDown()
                    d.consume()
                    var x = d.position.x
                    fun value() = (x / size.width).coerceIn(0f, 1f) * total
                    onSeek(value(), false)
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull { it.id == d.id } ?: break
                        x = c.position.x
                        c.consume()
                        if (!c.pressed) break
                        onSeek(value(), false)
                    }
                    onSeek(value(), true)
                }
            },
            Alignment.CenterStart,
        ) {
            val w = maxWidth
            Box(Modifier.fillMaxWidth().height(thick).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.35f))) {
                Box(Modifier.fillMaxHeight().width(w * (st.buffered / length).coerceIn(0.0, 1.0).toFloat()).background(Color.White.copy(alpha = 0.48f)))
                Box(Modifier.fillMaxHeight().width(w * (at / length).coerceIn(0.0, 1.0).toFloat()).clip(RoundedCornerShape(50)).background(Color.White))
                if (settings.showChaptersOnSlider) chapters.filter { it > 1 && it < length - 1 }.forEach { Box(Modifier.offset(x = w * (it / length).toFloat() - 1.dp).fillMaxHeight().width(2.dp).background(Color.Black.copy(alpha = 0.7f))) }
            }
            if (scrub != null) Box(Modifier.layout { m, _ -> val c = m.measure(Constraints(maxWidth = 180.dp.roundToPx())); layout(0, 0) { c.place((w * (scrub / length).toFloat() - 90.dp).coerceIn(0.dp, maxOf(0.dp, w - 180.dp)).roundToPx(), -c.height - 16.dp.roundToPx()) } }.width(180.dp)) { ScrubPreview(model, scrub) }
        }
        Txt(if (settings.timestampStyle == "total") clock(length) else "−" + clock(length - at), size = 12.sp, weight = 500, color = Color.White.copy(alpha = 0.6f), lines = 1, tabular = true, exact = true)
    }
}

@Composable
private fun ScrubPreview(model: PlayerModel, at: Double) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
    model.sheets.collectAsStateWithLifecycle().value?.let { s -> Thumbnail(s, at, Modifier.width(180.dp).height(180.dp / s.aspect).clip(RoundedCornerShape(12.dp))) }
    Box(Modifier.videoGlass().padding(horizontal = 10.dp, vertical = 4.dp)) { Txt(clock(at), size = 15.sp, weight = 700, color = Color.White, lines = 1, tabular = true) }
}

@Composable
private fun Thumbnail(s: Sheets, at: Double, modifier: Modifier) {
    val turn by s.arrived.collectAsStateWithLifecycle()
    Canvas(modifier.background(Color.Black.copy(alpha = 0.5f))) {
        turn; val (sheet, r) = s.at(at) ?: return@Canvas; val f = maxOf(size.width / r.width(), size.height / r.height()); val w = (size.width / f).toInt(); val h = (size.height / f).toInt()
        drawImage(sheet.asImageBitmap(), IntOffset(r.left + (r.width() - w) / 2, r.top + (r.height() - h) / 2), IntSize(w, h), dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium)
    }
}

/** `accent`: the button that's meant to be tapped. */
@Composable
private fun Button(text: String, accent: Boolean = false, small: Boolean = false, onClick: () -> Unit) =
    Box(Modifier.press(onClick = onClick).videoGlass().background(if (accent) LocalPalette.current.accent.copy(alpha = 0.8f) else Color.Transparent).padding(horizontal = if (accent) (if (small) 12.dp else 18.dp) else if (small) 10.dp else 12.dp, vertical = if (small) 5.dp else if (accent) 10.dp else 6.dp), Alignment.Center) {
        Txt(text, size = if (small) 15.sp else 17.sp, weight = if (accent) 600 else 400, color = Color.White, lines = 1)
    }

@Composable
private fun NextCard(m: PlayerModel, next: Item, left: Int) = Row(Modifier.widthIn(max = 380.dp).pointerInput(Unit) { detectTapGestures { } }.videoGlass(22.dp).background(Color.Black.copy(alpha = 0.25f)).padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    RemotePicture(App.model.client?.landscape(next, 400), Modifier.width(128.dp).height(72.dp).clip(RoundedCornerShape(10.dp)))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt("Next episode in $left", size = 12.sp, weight = 600, color = Color.White.copy(alpha = 0.7f), lines = 1, tabular = true)
        Txt(listOfNotNull(next.episodeLabel, next.name).joinToString(" · "), size = 15.sp, weight = 600, color = Color.White, lines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button("Play now", true, true) { m.playNext(false) }; Button("Cancel", small = true) { m.cancelCountdown() } }
    }
}

/** Chapters in a row above the seek bar. */
@Composable
private fun ChapterStrip(m: PlayerModel, all: List<PlayerModel.ChapterAt>, st: EngineState, close: () -> Unit) {
    val now = all.indexOfLast { it.start <= st.position }; val list = rememberLazyListState(maxOf(0, now - 1)); val sheets by m.sheets.collectAsStateWithLifecycle()
    LazyRow(Modifier.fillMaxWidth().height(130.dp), list, PaddingValues(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(all) { i, c ->
            Column(Modifier.width(160.dp).press { m.seek(c.start); close() }, Arrangement.spacedBy(5.dp)) {
                val shape = RoundedCornerShape(12.dp); val size = Modifier.width(160.dp).height(90.dp).clip(shape).then(if (i == now) Modifier.border(2.dp, Color.White, shape) else Modifier); val s = sheets
                if (c.image != null) RemotePicture(c.image, size) else if (s != null) Thumbnail(s, c.start + 2, size) else Box(size.background(Color.White.copy(alpha = 0.1f)), Alignment.Center) { Txt("${i + 1}", weight = 600, color = Color.White) }
                Txt(c.name, size = 12.sp, weight = 600, color = Color.White, lines = 1); Txt(clock(c.start), size = 11.sp, color = Color.White.copy(alpha = 0.7f), lines = 1, tabular = true)
            }
        }
    }
}

/** Episodes, on the right of the screen: the playing one marked and in sight, and the show's other seasons. */
@Composable
private fun Episodes(m: PlayerModel, close: () -> Unit) {
    val playing by m.item.collectAsStateWithLifecycle(); val series = playing?.seriesId; val app = App.model
    var seasons by remember { mutableStateOf<List<Item>>(emptyList()) }; var season by remember { mutableStateOf(playing?.seasonId) }; var episodes by remember { mutableStateOf<List<Item>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }; var choosing by remember { mutableStateOf(false) }; val list = rememberLazyListState()
    LaunchedEffect(series) { seasons = try { series?.let { app.client?.seasons(it) }.orEmpty().filter { it.location != "Virtual" }.sortedBy { it.isSpecialsSeason } } catch (_: ServerProblem) { emptyList() } }
    LaunchedEffect(season) {
        loading = true; episodes = try { series?.let { app.client?.episodes(it, season) }.orEmpty().filter { it.location != "Virtual" } } catch (_: ServerProblem) { emptyList() }; loading = false
        episodes.indexOfFirst { it.id == playing?.id }.takeIf { it >= 0 }?.let { i -> val h = list.layoutInfo.viewportSize.height; list.scrollToItem(i, -maxOf(0, h / 2 - 100)) }
    }
    Column(Modifier.widthIn(max = 360.dp).fillMaxHeight().pointerInput(Unit) { detectTapGestures { } }.videoGlass(26.dp).background(Color.Black.copy(alpha = 0.35f)).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) { Txt("Episodes", weight = 600, color = Color.White, lines = 1); playing?.seriesName?.let { Txt(it, size = 12.sp, color = Color.White.copy(alpha = 0.7f), lines = 1) } }
            if (seasons.size > 1) Row(Modifier.press { choosing = !choosing }.height(30.dp).videoGlass().padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Txt(seasons.firstOrNull { it.id == season }?.name ?: "Season", Modifier.widthIn(max = 150.dp), 15.sp, 600, Color.White, 1); Icon(R.drawable.ic_expand_more, size = 16.dp, color = Color.White)
            }
            Box(Modifier.size(30.dp).press(onClick = close).videoGlass(), Alignment.Center) { Icon(R.drawable.ic_close, size = 16.dp, color = Color.White, label = "Close episodes") }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { items(episodes, { it.id }) { e -> EpisodeRow(e, e.id == playing?.id) { close(); m.switchTo(e) } } }
            if (loading && episodes.isEmpty()) Spinner(Modifier.align(Alignment.Center), 28.dp, Color.White)
            if (choosing) Column(Modifier.align(Alignment.TopEnd).width(250.dp).heightIn(max = 320.dp).videoGlass(24.dp).background(Color(0xF21C1C1E)).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                seasons.forEach { s -> MenuRow(Entry(s.name, on = s.id == season)) { choosing = false; season = s.id } }
            }
        }
    }
}

@Composable
private fun EpisodeRow(e: Item, current: Boolean, go: () -> Unit) = Row(Modifier.press(!current, go).fillMaxWidth().background(if (current) Color.White.copy(alpha = 0.16f) else Color.Transparent, RoundedCornerShape(14.dp)).padding(6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    val app = App.model; val dim = Color.White.copy(alpha = 0.65f)
    Box(Modifier.width(112.dp).height(63.dp).clip(RoundedCornerShape(10.dp))) {
        RemotePicture(app.client?.landscape(e, 300), Modifier.fillMaxSize())
        app.data(e)?.percent?.takeIf { it > 0 && it < 100 }?.let { ProgressBar(it / 100, Modifier.align(Alignment.BottomCenter).padding(5.dp)) }
        if (app.played(e)) Icon(R.drawable.ic_check_circle_fill, Modifier.align(Alignment.TopEnd).padding(4.dp), 14.dp, Color.White, "Watched")
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Txt(e.number?.let { "Episode $it" } ?: e.episodeLabel ?: "", size = 11.sp, weight = 600, color = if (current) Color.White else dim, lines = 1); Txt(e.name, size = 15.sp, weight = 600, color = Color.White, lines = 2)
        e.seconds?.let { Txt(if (current) "Now playing" else Fmt.runtime(it), size = 11.sp, color = dim, lines = 1) }
    }
}

@Composable
private fun MenuCard(rows: () -> List<Entry>, max: Dp, inside: Boolean, back: () -> Unit, tap: (Entry) -> Unit) = Column(
    Modifier.width(250.dp).heightIn(max = maxOf(max, 160.dp)).pointerInput(Unit) { detectTapGestures { } }.videoGlass(if (max < 220.dp) 26.dp else 34.dp).background(Color(0xD91C1C1E)).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
) {
    rows().forEach { r ->
        when {
            r.line -> Box(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 6.dp).height(0.5.dp).background(Color.White.copy(alpha = 0.2f)))
            r.head -> Row(if (inside) Modifier.press(onClick = back).fillMaxWidth().padding(horizontal = 26.dp, vertical = 6.dp) else Modifier.padding(horizontal = 26.dp, vertical = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                if (inside) Icon(R.drawable.ic_chevron_left, size = 16.dp, color = Color.White.copy(alpha = 0.6f), label = "Back"); Txt(r.text, Modifier.weight(1f, false), 13.sp, 600, Color.White.copy(alpha = 0.6f), 1); if (r.detail.isNotEmpty()) Txt(r.detail, size = 13.sp, weight = 600, color = Color.White, lines = 1, tabular = true)
            }
            else -> MenuRow(r) { tap(r) }
        }
    }
}

@Composable
private fun MenuRow(r: Entry, tap: () -> Unit) = Row(
    Modifier.press(r.enabled, tap).fillMaxWidth().alpha(if (r.enabled) 1f else 0.4f).defaultMinSize(minHeight = 40.dp).padding(start = 22.dp, end = 18.dp, top = 4.dp, bottom = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    // The check or the picture is on the left, as in every iPhone menu.
    Box(Modifier.size(24.dp), Alignment.Center) { if (r.on) Icon(R.drawable.ic_check, size = 20.dp, color = Color.White, label = "Chosen") else r.icon?.let { Icon(it, size = 20.dp, color = Color.White) } }
    Column(Modifier.weight(1f)) { Txt(r.text, size = 17.sp, color = Color.White, lines = 2); if (r.detail.isNotEmpty()) Txt(r.detail, size = 12.sp, color = Color.White.copy(alpha = 0.6f), lines = 2) }
    if (r.next != null) Icon(R.drawable.ic_chevron_right, size = 18.dp, color = Color.White.copy(alpha = 0.6f))
}

class Volume(private val audio: AudioManager) {
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat()
    private fun read() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max
    var shown by mutableFloatStateOf(read()); private set
    var changes by mutableIntStateOf(0); private set
    fun changed() { val v = read(); if (abs(v - shown) > 0.5f / max) { shown = v; changes++ } }
    fun set(v: Float) { shown = v.coerceIn(0f, 1f); audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(shown * max), 0) }
}

@Composable
private fun rememberVolume(): Volume {
    val context = LocalContext.current
    val volume = remember { Volume(context.getSystemService(AudioManager::class.java)) }
    DisposableEffect(Unit) {
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) = volume.changed() }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, o)
        onDispose { context.contentResolver.unregisterContentObserver(o) }
    }
    return volume
}

@Composable
private fun VolumeCapsule(volume: Volume, modifier: Modifier = Modifier, touched: () -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    val thick by animateDpAsState(if (dragging) 12.5.dp else 9.dp, label = "volume")
    Row(modifier.height(44.dp).videoGlass().padding(start = 13.dp, end = 10.dp).semantics { contentDescription = "Volume" }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.width(140.dp).fillMaxHeight().pointerInput(Unit) {
            var from = 0f; var x = 0f
            detectDragGestures({ dragging = true; from = volume.shown; x = 0f }, { dragging = false }, { dragging = false }) { c, d -> c.consume(); x += d.x; volume.set(from + x / size.width); touched() }
        }, Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(thick).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.42f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(volume.shown).clip(RoundedCornerShape(50)).background(Color.White)) }
        }
        Box(Modifier.width(28.dp), Alignment.CenterEnd) { Icon(when { volume.shown == 0f -> R.drawable.ic_volume_off; volume.shown < 0.34f -> R.drawable.ic_volume_mute; volume.shown < 0.67f -> R.drawable.ic_volume_down; else -> R.drawable.ic_volume_up }, color = Color.White) }
    }
}

/** Stays until its X is tapped, also when the controls hide. */
@Composable
private fun InfoCard(activity: PlayerActivity, model: PlayerModel, engine: Engine?, modifier: Modifier, close: () -> Unit) {
    var lines by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    val messages by model.messages.collectAsStateWithLifecycle()
    LaunchedEffect(engine) {
        while (true) {
            val d = activity.display; val s = model.source.value; val st = engine?.state?.value; val sub = st?.subtitles?.firstOrNull { it.id == st.subtitleId }?.stream
            lines = listOf("Method" to if (model.converted.value) "Converted by server" else "Direct play (original file)") + engine?.info().orEmpty() + listOfNotNull(
                s?.container?.let { "Container" to it.uppercase() },
                // The only honest answer to "is this really HDR": how much brighter than white the screen goes right now.
                d?.takeIf { it.isHdrSdrRatioAvailable }?.let { "HDR on screen" to if (it.hdrSdrRatio > 1.01f) "on, up to %.1f× white".format(Locale.ROOT, it.hdrSdrRatio) else "off" },
                "Subtitle" to (sub?.let { "${it.codec?.uppercase() ?: "?"} ${it.language ?: ""}" } ?: "Off"), s?.bitrate?.let { "Bitrate" to Fmt.bitrate(it) },
                st?.let { "Buffered" to "%.0f s ahead".format(Locale.ROOT, maxOf(0.0, it.buffered - it.position)) },
                d?.let { "Screen" to "%.0f Hz".format(Locale.ROOT, it.refreshRate) }, "Battery" to battery(activity),
            )
            delay(1_000)
        }
    }
    Column(modifier.widthIn(max = 520.dp).pointerInput(Unit) { detectTapGestures { } }.videoGlass(24.dp).background(Color(0x991C1C1E)).padding(16.dp), Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Playback info", Modifier.weight(1f), 17.sp, 600, Color.White, 1)
            Box(Modifier.size(28.dp).press(onClick = close).videoGlass(), Alignment.Center) { Icon(R.drawable.ic_close, size = 16.dp, color = Color.White, label = "Close Playback Info") }
        }
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(5.dp)) {
            lines.forEach { (a, b) -> if (b.isNotBlank()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { Txt(a, Modifier.width(90.dp), 12.sp, color = Color.White.copy(alpha = 0.6f)); Txt(b, Modifier.weight(1f), 12.sp, color = Color.White, tabular = true) } }
            if (messages.isNotEmpty()) Txt("Engine messages", Modifier.padding(top = 6.dp), 12.sp, 700, Color.White)
            messages.takeLast(12).forEach { Txt(it, size = 11.sp, color = Color.White.copy(alpha = 0.75f)) }
        }
    }
}

private fun battery(c: Context): String {
    val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = i?.let { it.getIntExtra("level", 0) * 100 / it.getIntExtra("scale", 100) } ?: return ""
    return batteryText(level, i.getIntExtra("temperature", 0))
}

/** `tenths`: Android gives the temperature in tenths of a degree. */
fun batteryText(level: Int, tenths: Int) = "$level %, ${Math.round(tenths / 10.0)} °C"
