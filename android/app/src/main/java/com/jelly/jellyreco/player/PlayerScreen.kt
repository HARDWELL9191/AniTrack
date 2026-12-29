package com.jelly.jellyreco.player

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.database.ContentObserver
import android.media.AudioManager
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
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jelly.jellyreco.R
import com.jelly.jellyreco.ui.Icon
import com.jelly.jellyreco.ui.Spinner
import com.jelly.jellyreco.ui.Txt
import com.jelly.jellyreco.ui.press
import com.jelly.jellyreco.ui.videoGlass
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
}

private enum class Menu { Audio, Subtitles, More, Speed, Aspect, Chapters }

/** The iPhone player's screen: same places, sizes and menus, drawn over the video. */
@Composable
fun PlayerScreen(activity: PlayerActivity) {
    val model = activity.model
    val engine by model.engine.collectAsStateWithLifecycle()
    val pip by activity.inPip.collectAsStateWithLifecycle()
    val problem by model.problem.collectAsStateWithLifecycle()
    val st = engine?.state?.collectAsStateWithLifecycle()?.value ?: EngineState()

    var controls by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf<Menu?>(null) }
    var locked by remember { mutableStateOf(false) }
    var unlock by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var rotation by remember { mutableStateOf(false) }
    var scrub by remember { mutableStateOf<Double?>(null) }
    var hud by remember { mutableStateOf<Any?>(null) }
    var touched by remember { mutableIntStateOf(0) }
    val volume = rememberVolume()
    var volumeAlone by remember { mutableStateOf(false) }

    val up = (controls || menu != null) && !locked && !pip
    fun jump(by: Double) {
        val e = engine ?: return
        val now = e.state.value
        e.seek((now.position + by).coerceIn(0.0, maxOf(0.0, now.duration - 0.5)))
    }

    LaunchedEffect(engine, up, info) { engine?.setTicking(up || info) }
    // Gone 4 seconds after the last touch; they stay while paused, in a menu or while seeking.
    LaunchedEffect(controls, touched, st.paused, menu, scrub != null) {
        if (controls && !st.paused && menu == null && scrub == null) { delay(4_000); controls = false }
    }
    LaunchedEffect(hud) { if (hud != null) { delay(700); hud = null } }
    LaunchedEffect(unlock, touched) { if (unlock) { delay(3_000); unlock = false } }
    LaunchedEffect(volume.changes) { if (volume.changes > 0) { volumeAlone = true; delay(1_500); volumeAlone = false } }
    LaunchedEffect(st.ended) { if (st.ended) controls = true }
    BackHandler(menu != null || locked) { if (menu != null) menu = if (menu in setOf(Menu.Speed, Menu.Aspect, Menu.Chapters)) Menu.More else null else unlock = true }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val landscape = maxWidth > maxHeight
        val tall = maxHeight
        engine?.let { e ->
            androidx.compose.runtime.key(e) { AndroidView({ (e.view.parent as? ViewGroup)?.removeView(e.view); e.view }, Modifier.fillMaxSize()) }
        }
        if (!pip) TouchLayer(
            locked,
            tap = {
                touched++
                if (locked) unlock = true else if (menu != null) menu = null else controls = !controls
            },
            double = { side ->
                when (side) {
                    -1 -> { jump(-10.0); hud = -10 to touched++ }
                    1 -> { jump(10.0); hud = 10 to touched++ }
                    else -> { val m = if (model.picture.value == Picture.Fill) Picture.Fit else Picture.Fill; model.picture(m); hud = m.name }
                }
            },
            pinch = { scale, done ->
                if (!done) model.pinch(scale)
                else {
                    val m = if (scale > 1.08f) Picture.Fill else if (scale < 0.92f) Picture.Fit else model.picture.value
                    if (m != model.picture.value) hud = m.name
                    model.picture(m)
                }
            },
            swipeDown = { activity.finish() },
        )

        if (pip) return@BoxWithConstraints
        val cut = WindowInsets.displayCutout.asPaddingValues()
        val side = if (landscape) 38.dp else 16.dp
        val top = if (landscape) 24.dp else cut.calculateTopPadding() + 24.dp

        AnimatedVisibility(up, enter = fadeIn(tween(250)), exit = fadeOut(tween(250))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = side).padding(top = top), Arrangement.spacedBy(12.dp)) {
                    Circle(R.drawable.ic_close, "Close") { activity.finish() }
                    Circle(R.drawable.ic_picture_in_picture, "Picture in Picture") { activity.enterPip() }
                    Spacer(Modifier.weight(1f))
                    VolumeCapsule(volume) { touched++ }
                }
                Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(if (landscape) 64.dp else 36.dp), Alignment.CenterVertically) {
                    Circle(R.drawable.ic_replay_10, "Back 10 seconds", 64.dp, 34.dp) { jump(-10.0); touched++ }
                    if (st.loading && problem == null) Box(Modifier.size(92.dp), Alignment.Center) { Spinner(size = 44.dp, color = Color.White) }
                    else if (st.paused || st.ended) Circle(R.drawable.ic_play_arrow, "Play", 92.dp, 56.dp) { engine?.play(); touched++ }
                    else Circle(R.drawable.ic_pause, "Pause", 92.dp, 56.dp) { engine?.pause(); touched++ }
                    Circle(R.drawable.ic_forward_10, "Forward 10 seconds", 64.dp, 34.dp) { jump(10.0); touched++ }
                }
                Column(Modifier.align(Alignment.BottomCenter).padding(horizontal = side).padding(bottom = if (landscape) 32.dp else 40.dp), Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                            model.above.collectAsStateWithLifecycle().value?.let { Txt(it, size = 15.sp, color = Color.White.copy(alpha = 0.7f), lines = 1) }
                            Txt(model.title.collectAsStateWithLifecycle().value, size = 17.sp, weight = 600, color = Color.White, lines = 1)
                        }
                        Row(Modifier.height(48.dp).videoGlass().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            InCapsule(R.drawable.ic_graphic_eq, "Audio") { menu = if (menu == Menu.Audio) null else Menu.Audio }
                            InCapsule(R.drawable.ic_subtitles, "Subtitles") { menu = if (menu == Menu.Subtitles) null else Menu.Subtitles }
                            InCapsule(R.drawable.ic_more_horiz, "More") { menu = if (menu == null) Menu.More else null }
                        }
                    }
                    Timeline(st, scrub, model.chapters.collectAsStateWithLifecycle().value.map { it.first }) { at, done ->
                        touched++
                        if (done) { engine?.seek(at); scrub = null } else scrub = at
                    }
                }
            }
        }
        if (st.loading && !up && problem == null) Spinner(Modifier.align(Alignment.Center), 44.dp, Color.White)
        if (volumeAlone && !up) VolumeCapsule(volume, Modifier.align(Alignment.TopEnd).padding(end = side, top = top)) {}

        menu?.let { m ->
            Box(Modifier.align(Alignment.BottomEnd).padding(end = side, bottom = if (landscape) 118.dp else 126.dp)) {
                MenuCard(tall - (if (landscape) 134.dp else 260.dp)) {
                    when (m) {
                        Menu.Audio -> { Head("Audio"); st.audio.forEach { t -> Choice(t.title, t.detail, t.id == st.audioId) { model.audio(t); menu = null } }; if (st.audio.isEmpty()) Choice("No sound in this video", "", false) {} }
                        Menu.Subtitles -> {
                            Head("Subtitles")
                            Choice("Off", "", st.subtitleId == null) { model.subtitle(null); menu = null }
                            st.subtitles.forEach { t -> Choice(t.title, t.detail, t.id == st.subtitleId) { model.subtitle(t); menu = null } }
                        }
                        Menu.More -> {
                            if (model.chapters.value.isNotEmpty()) Choice("Chapters", "", icon = R.drawable.ic_stacks, next = true) { menu = Menu.Chapters }
                            Choice("Playback Speed", speed(st.speed), icon = R.drawable.ic_speed, next = true) { menu = Menu.Speed }
                            Choice("Aspect Ratio", model.picture.value.name, icon = R.drawable.ic_aspect_ratio, next = true) { menu = Menu.Aspect }
                            Choice(if (rotation) "Unlock Rotation" else "Lock Rotation", "", icon = if (rotation) R.drawable.ic_lock_open else R.drawable.ic_lock) {
                                rotation = !rotation
                                activity.requestedOrientation = if (rotation) ActivityInfo.SCREEN_ORIENTATION_LOCKED else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                                menu = null
                            }
                            Choice("Lock Controls", "", icon = R.drawable.ic_lock) { locked = true; controls = false; menu = null }
                            Choice("Playback Info", "", icon = R.drawable.ic_info, on = info) { info = !info; menu = null }
                        }
                        Menu.Speed -> { Head("Playback Speed"); listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { v -> Choice(if (v == 1f) "1× (Normal)" else speed(v), "", abs(st.speed - v) < 0.01f) { engine?.setSpeed(v); menu = null } } }
                        Menu.Aspect -> { Head("Aspect Ratio"); Picture.entries.forEach { v -> Choice(v.name, "", model.picture.value == v) { model.picture(v); menu = null } } }
                        Menu.Chapters -> { Head("Chapters"); model.chapters.value.forEach { (at, name) -> Choice(name.ifEmpty { "Chapter" }, clock(at), false) { engine?.seek(at); menu = null } } }
                    }
                }
            }
        }
        if (info && !locked) InfoCard(activity, model, engine, Modifier.align(Alignment.TopEnd).padding(end = side, top = if (up) top + 60.dp else top), tall) { info = false }
        when (val h = hud) {
            is Pair<*, *> -> Box(Modifier.align(Alignment.Center).size(72.dp).videoGlass(), Alignment.Center) { Icon(if ((h.first as Int) < 0) R.drawable.ic_replay_10 else R.drawable.ic_forward_10, size = 34.dp, color = Color.White) }
            is String -> Box(Modifier.align(Alignment.Center).videoGlass().padding(horizontal = 18.dp, vertical = 12.dp)) { Txt(h, size = 17.sp, weight = 600, color = Color.White) }
        }
        if (locked && unlock) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp).videoGlass().press { locked = false; unlock = false; controls = true }.padding(horizontal = 20.dp, vertical = 14.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) { Icon(R.drawable.ic_lock_open, size = 20.dp, color = Color.White); Txt("Unlock Controls", size = 16.sp, weight = 600, color = Color.White) }
        problem?.let { why ->
            Column(Modifier.align(Alignment.Center).widthIn(max = 460.dp).padding(16.dp).videoGlass(28.dp).background(Color.Black.copy(alpha = 0.35f)).padding(26.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                Icon(R.drawable.ic_warning, size = 36.dp, color = Color(0xFFFFD60A))
                Txt("Couldn't play this", size = 20.sp, weight = 700, color = Color.White)
                Txt(why, size = 15.sp, color = Color.White.copy(alpha = 0.8f), align = androidx.compose.ui.text.style.TextAlign.Center)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("Close" to { activity.finish() }, "Try again" to { model.start() }).forEach { (t, a) ->
                        Box(Modifier.defaultMinSize(minHeight = 48.dp).videoGlass().press(onClick = a).padding(horizontal = 18.dp), Alignment.Center) { Txt(t, size = 16.sp, weight = 600, color = Color.White) }
                    }
                }
            }
        }
    }
}

private fun speed(v: Float) = if (abs(v - 1) < 0.01f) "Normal" else (if (v % 1f == 0f) "${v.toInt()}" else "$v") + "×"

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
private fun Circle(icon: Int, label: String, size: Dp = 48.dp, glyph: Dp = 24.dp, onClick: () -> Unit) =
    Box(Modifier.size(size).press(onClick = onClick).videoGlass(), Alignment.Center) { Icon(icon, size = glyph, color = Color.White, label = label) }

@Composable
private fun InCapsule(icon: Int, label: String, onClick: () -> Unit) =
    Box(Modifier.size(48.dp).press(onClick = onClick), Alignment.Center) { Icon(icon, size = 23.dp, color = Color.White, label = label) }

/** The seek bar: no glass, the times either side of it, thicker while dragging. */
@Composable
private fun Timeline(st: EngineState, scrub: Double?, chapters: List<Double>, seek: (Double, Boolean) -> Unit) {
    val length = maxOf(st.duration, 0.001)
    val at = scrub ?: st.position
    val thick by animateDpAsState(if (scrub != null) 12.dp else 7.5.dp, label = "bar")
    val onSeek by rememberUpdatedState(seek)
    val total by rememberUpdatedState(length)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Txt(clock(at), size = 12.sp, weight = 500, color = Color.White.copy(alpha = 0.6f), lines = 1, tabular = true)
        BoxWithConstraints(
            Modifier.weight(1f).height(32.dp).semantics {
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
                Box(Modifier.fillMaxHeight().width(w * (st.buffered / length).coerceIn(0.0, 1.0).toFloat()).background(Color.White.copy(alpha = 0.25f)))
                Box(Modifier.fillMaxHeight().width(w * (at / length).coerceIn(0.0, 1.0).toFloat()).background(Color.White))
                chapters.filter { it > 1 && it < length - 1 }.forEach { Box(Modifier.offset(x = w * (it / length).toFloat() - 1.dp).fillMaxHeight().width(2.dp).background(Color.Black.copy(alpha = 0.7f))) }
            }
            if (scrub != null) {
                val x = (w * (scrub / length).toFloat() - 40.dp).coerceIn(0.dp, maxOf(0.dp, w - 80.dp))
                Box(Modifier.offset(x = x, y = (-36).dp).width(80.dp), Alignment.Center) { Box(Modifier.videoGlass().padding(horizontal = 10.dp, vertical = 4.dp)) { Txt(clock(scrub), size = 15.sp, weight = 700, color = Color.White, lines = 1, tabular = true) } }
            }
        }
        Txt("−" + clock(length - at), size = 12.sp, weight = 500, color = Color.White.copy(alpha = 0.6f), lines = 1, tabular = true)
    }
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
    Row(modifier.height(48.dp).videoGlass().padding(start = 14.dp, end = 12.dp).semantics { contentDescription = "Volume" }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.width(120.dp).fillMaxHeight().pointerInput(Unit) {
            var from = 0f; var x = 0f
            detectDragGestures({ dragging = true; from = volume.shown; x = 0f }, { dragging = false }, { dragging = false }) { c, d -> c.consume(); x += d.x; volume.set(from + x / size.width); touched() }
        }, Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(thick).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.42f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(volume.shown).background(Color.White)) }
        }
        Icon(when { volume.shown == 0f -> R.drawable.ic_volume_off; volume.shown < 0.34f -> R.drawable.ic_volume_mute; volume.shown < 0.67f -> R.drawable.ic_volume_down; else -> R.drawable.ic_volume_up }, color = Color.White)
    }
}

@Composable
private fun MenuCard(max: Dp, content: @Composable () -> Unit) = Column(
    Modifier.width(300.dp).heightIn(max = maxOf(max, 160.dp)).videoGlass(24.dp).background(Color(0xB31C1C1E)).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
) { content() }

@Composable private fun Head(text: String) = Txt(text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), 13.sp, 600, Color.White.copy(alpha = 0.6f))

@Composable
private fun Choice(text: String, detail: String, on: Boolean = false, icon: Int? = null, next: Boolean = false, onClick: () -> Unit) = Row(
    Modifier.press(onClick = onClick).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    icon?.let { Icon(it, size = 21.dp, color = Color.White) }
    Column(Modifier.weight(1f)) {
        Txt(text, size = 16.sp, color = Color.White, lines = 2)
        if (detail.isNotEmpty()) Txt(detail, size = 13.sp, color = Color.White.copy(alpha = 0.6f), lines = 2)
    }
    if (on) Icon(R.drawable.ic_check, size = 20.dp, color = Color.White, label = "Chosen")
    if (next) Icon(R.drawable.ic_chevron_right, size = 20.dp, color = Color.White.copy(alpha = 0.6f))
}

/** Stays until its X is tapped, also when the controls hide. */
@Composable
private fun InfoCard(activity: PlayerActivity, model: PlayerModel, engine: Engine?, modifier: Modifier, tall: Dp, close: () -> Unit) {
    var lines by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(engine) {
        while (true) {
            val d = activity.display
            lines = engine?.info().orEmpty() + listOfNotNull(
                model.reason?.let { "Why the backup player" to it },
                // The only honest answer to "is this really HDR": how much brighter than white the screen goes right now.
                d?.takeIf { it.isHdrSdrRatioAvailable }?.let { "HDR on the screen" to if (it.hdrSdrRatio > 1.01f) "on, up to %.1f× white".format(Locale.ROOT, it.hdrSdrRatio) else "off" },
                d?.let { "Screen" to "%.0f Hz".format(Locale.ROOT, it.refreshRate) },
                "Battery" to battery(activity),
            )
            delay(1_000)
        }
    }
    Column(modifier.width(320.dp).heightIn(max = tall - 100.dp).videoGlass(22.dp).background(Color(0xB31C1C1E)).padding(14.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Playback Info", Modifier.weight(1f), 16.sp, 600, Color.White)
            Box(Modifier.size(48.dp).press(onClick = close), Alignment.Center) { Icon(R.drawable.ic_close, size = 20.dp, color = Color.White, label = "Close Playback Info") }
        }
        lines.forEach { (a, b) -> if (b.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Txt(a, Modifier.width(110.dp), 12.sp, color = Color.White.copy(alpha = 0.6f)); Txt(b, Modifier.weight(1f), 12.sp, color = Color.White, tabular = true) } }
    }
}

private fun battery(c: Context): String {
    val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = i?.let { it.getIntExtra("level", 0) * 100 / it.getIntExtra("scale", 100) } ?: return ""
    return batteryText(level, i.getIntExtra("temperature", 0))
}

/** `tenths`: Android gives the temperature in tenths of a degree. */
fun batteryText(level: Int, tenths: Int) = "$level %, ${Math.round(tenths / 10.0)} °C"
