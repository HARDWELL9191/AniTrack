package com.jelly.jellyreco.ui

import androidx.activity.compose.BackHandler
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.drawBackdrop
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlinx.coroutines.delay
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/** The row of buttons at the top (44 high) with its space below, and a page's big title under it. */
val BAR = 54.dp
private val BIG = 52.dp

/** How far a page is scrolled, for its big title. */
private val LocalHead = staticCompositionLocalOf<androidx.compose.runtime.MutableFloatState?> { null }
/** A page can move without a finger: its list got shorter, or the keyboard closed. The title has to follow then too. */
@Composable
private fun Follow(at: () -> Pair<Int, Int>) { val head = LocalHead.current ?: return; LaunchedEffect(head) { androidx.compose.runtime.snapshotFlow(at).collect { (item, offset) -> if (item == 0) head.floatValue = offset.toFloat() } } }
@Composable fun headed(state: androidx.compose.foundation.ScrollState) = state.also { Follow { 0 to it.value } }
@Composable fun headed(state: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState()) = state.also { Follow { it.firstVisibleItemIndex to it.firstVisibleItemScrollOffset } }
@Composable fun headed(state: androidx.compose.foundation.lazy.grid.LazyGridState) = state.also { Follow { it.firstVisibleItemIndex to it.firstVisibleItemScrollOffset } }

/** Room for the status bar and the tab bar. */
@Composable
fun safe(): PaddingValues {
    val s = WindowInsets.safeDrawing.asPaddingValues(); val dir = LocalLayoutDirection.current
    return PaddingValues(s.calculateStartPadding(dir), s.calculateTopPadding(), s.calculateEndPadding(dir), s.calculateBottomPadding())
}

/**
 * A page: its glass buttons stay on top while the content goes under them. A tab's first page has its title beside the buttons; other pages
 * a big one below them that goes away as you scroll and shows small in the bar then. `small`: only that small one. `over`: the content starts at the very top (details).
 */
@Composable
fun Frame(title: String, over: Boolean = false, small: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, back: (() -> Unit)? = null, content: @Composable (PaddingValues) -> Unit) {
    val p = LocalPalette.current; val nav = LocalNavigator.current; val s = safe(); val top = s.calculateTopPadding(); val dir = LocalLayoutDirection.current
    val behind = rememberLayerBackdrop(onDraw = { drawRect(p.page); drawContent() })
    val root = LocalEntry.current.page == Page.Root; val big = !root && !over && !small
    val scrolled = LocalEntry.current.keep("scrolled") { mutableFloatStateOf(0f) }; val room = with(LocalDensity.current) { BIG.toPx() }
    val follow = remember { object : NestedScrollConnection { override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset { scrolled.floatValue = (scrolled.floatValue - consumed.y).coerceAtLeast(0f); return Offset.Zero } } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(behind).nestedScroll(follow)) {
            CompositionLocalProvider(LocalHead provides scrolled) { content(PaddingValues(s.calculateStartPadding(dir), if (over) 0.dp else top + BAR + if (big) BIG + 2.4.dp else 0.dp, s.calculateEndPadding(dir), s.calculateBottomPadding() + 86.dp)) }
            if (big) Box(Modifier.fillMaxWidth().padding(top = top + BAR, start = s.calculateStartPadding(dir) + 16.dp, end = s.calculateEndPadding(dir) + 16.dp).height(BIG).graphicsLayer { translationY = -scrolled.floatValue; alpha = (1 - scrolled.floatValue / room).coerceIn(0f, 1f) }, Alignment.CenterStart) {
                Txt(title, size = 34.sp, weight = 700, lines = 1)
            }
        }
        if (!over) Spacer(Modifier.fillMaxWidth().height(top + BAR).background(Brush.verticalGradient(0f to p.page, 0.7f to p.page.copy(alpha = 0.9f), 1f to p.page.copy(alpha = 0f))))
        CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) behind else null) {
            Box(Modifier.fillMaxWidth().padding(top = top, start = s.calculateStartPadding(dir) + 16.dp, end = s.calculateEndPadding(dir) + 16.dp).height(44.dp)) {
                if (!root) Txt(title, Modifier.align(Alignment.Center).padding(horizontal = 104.dp).graphicsLayer { alpha = if (small) 1f else if (over) 0f else ((scrolled.floatValue - room * 0.6f) / (room * 0.4f)).coerceIn(0f, 1f) }, 19.sp, 600, lines = 1)
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    if (root) Txt(title, Modifier.weight(1f), 34.sp, 700, lines = 1, exact = true) else { RoundButton(R.drawable.ic_chevron_left, "Back", p.text) { back?.invoke() ?: nav.back() }; Spacer(Modifier.weight(1f)) }
                    actions()
                }
            }
        }
    }
}

/** The open menu, the message box and what else lies over everything. */
@Composable
fun OverlayHost(backdrop: com.kyant.backdrop.Backdrop?) {
    val o = LocalOverlays.current; val p = LocalPalette.current; val m = App.model; val nav = LocalNavigator.current
    for (x in nav.sheets.toList()) key(x) {
        LaunchedEffect(Unit) { x.open = true; x.shown = true }
        LaunchedEffect(x.open) { if (!x.open && x.shown) { delay(400); nav.sheets.remove(x) } }
        val close = { x.open = false }
        Sheet(x.title, x.open, close, x.left, x.done, x.rise, backdrop) { x.content(it, close) }
    }
    // "How did you like it?", also after finishing something in the player.
    m.anilist.finishedPrompt?.let { x -> LaunchedEffect(x.id) { m.anilist.finishedPrompt = null; nav.sheet("", "", Rise.Fixed(400.dp)) { _, close -> RatePrompt(m, x, true, close) } } }
    m.anilist.ratePrompt?.let { x -> LaunchedEffect(x.id) { m.anilist.ratePrompt = null; nav.sheet("", "", Rise.Fixed(360.dp)) { _, close -> RatePrompt(m, x, false, close) } } }
    o.menu?.let { menu ->
        BackHandler { o.menu = null }
        val s = safe()
        Box(Modifier.fillMaxSize().pointerInput(menu) { detectTapGestures { o.menu = null } }) {
            // Held: the page behind goes dark and out of focus, and what was held stays sharp on top (the iPhone's long press).
            menu.lifted?.let { held ->
                val dim = Color.Black.copy(alpha = if (p.dark) 0.55f else 0.22f)
                Box(Modifier.fillMaxSize().then(if (backdrop == null) Modifier.background(dim) else Modifier.drawBackdrop(backdrop, { androidx.compose.ui.graphics.RectangleShape }, { blur(14.dp.toPx()) }, highlight = null, shadow = null, onDrawSurface = { drawRect(dim) })))
                Spacer(Modifier.fillMaxSize().drawBehind { translate(menu.anchor.left, menu.anchor.top) { drawLayer(held) } })
            }
            CompositionLocalProvider(LocalBackdrop provides backdrop) {
                // Under what opened it, or above when there's more room there; always whole on the screen.
                Column(
                    Modifier.layout { measurable, limits ->
                        val gap = 8.dp.roundToPx(); val top = s.calculateTopPadding().roundToPx() + gap; val bottom = limits.maxHeight - s.calculateBottomPadding().roundToPx() - gap
                        val below = bottom - menu.anchor.bottom.toInt() - gap; val above = menu.anchor.top.toInt() - gap - top
                        val wanted = measurable.maxIntrinsicHeight(minOf(280.dp.roundToPx(), limits.maxWidth - 2 * gap))
                        val under = below >= minOf(wanted, 220.dp.roundToPx()) || below >= above
                        val room = maxOf(if (under) below else above, 160.dp.roundToPx())
                        val c = measurable.measure(Constraints(maxWidth = minOf(300.dp.roundToPx(), limits.maxWidth - 2 * gap), maxHeight = minOf(room, 520.dp.roundToPx())))
                        val left = if (menu.anchor.center.x > limits.maxWidth / 2f) menu.anchor.right.toInt() - c.width else menu.anchor.left.toInt()
                        val y = if (under) menu.anchor.bottom.toInt() + gap else menu.anchor.top.toInt() - gap - c.height
                        layout(limits.maxWidth, limits.maxHeight) { c.place(left.coerceIn(gap, maxOf(gap, limits.maxWidth - c.width - gap)), y.coerceIn(top, maxOf(top, bottom - c.height))) }
                    }.widthIn(min = 250.dp).glass(34.dp, p.card.copy(alpha = 0.78f)).clip(RoundedCornerShape(34.dp)).verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
                ) {
                    menu.parts.forEach { part ->
                        when (part) {
                            is MenuLine -> Spacer(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(0.5.dp).background(p.line))
                            is MenuTitle -> Txt(part.text, Modifier.padding(horizontal = 26.dp, vertical = 6.dp), 13.sp, 600, p.secondary)
                            is MenuItem -> Row(
                                Modifier.press { o.menu = null; part.onClick() }.fillMaxWidth().defaultMinSize(minHeight = 38.dp).padding(start = 26.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                            ) {
                                val color = if (part.red) p.red else p.text
                                // The check or the picture is on the left, as in every iPhone menu.
                                Box(Modifier.size(24.dp), Alignment.Center) { if (part.checked) Icon(R.drawable.ic_check, size = 20.dp, color = p.accent, label = "Chosen") else part.icon?.let { Icon(it, size = 20.dp, color = if (part.red) p.red else p.accent) } }
                                Column(Modifier.weight(1f, false).fillMaxWidth()) { Txt(part.text, size = 17.sp, color = color); part.detail?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = p.secondary) } }
                            }
                        }
                    }
                }
            }
        }
    }
    m.problem?.let { Ask("Something went wrong", it, "OK", cancel = false, close = { m.problem = null }) {} }
}

/** A small question in the middle of the screen. */
@Composable
fun Ask(title: String, text: String, yes: String, red: Boolean = false, cancel: Boolean = true, close: () -> Unit, go: () -> Unit) {
    val p = LocalPalette.current
    BackHandler { close() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).pointerInput(Unit) { detectTapGestures { } }, Alignment.Center) {
        Column(Modifier.padding(32.dp).widthIn(max = 340.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(p.card).padding(22.dp), Arrangement.spacedBy(12.dp)) {
            Txt(title, size = 17.sp, weight = 700)
            if (text.isNotEmpty()) Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Txt(text, size = 15.sp, color = p.secondary) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                if (cancel) TextButton("Cancel", close, Modifier.weight(1f))
                TextButton(yes, { close(); go() }, Modifier.weight(1f), if (red) ButtonKind.Glass else ButtonKind.Accent)
            }
        }
    }
}

/** What a page on a sheet puts into the bar at its top. `fixed`: it can't be closed right now. */
class SheetBar { var button by mutableStateOf<SheetButton?>(null); var go: () -> Unit = {}; var sub by mutableStateOf<String?>(null); var back: () -> Unit = {}; var grouped by mutableStateOf(false); var fixed by mutableStateOf(false) }
data class SheetButton(val text: String, val enabled: Boolean, val busy: Boolean)
val LocalSheetBar = staticCompositionLocalOf<SheetBar?> { null }

/** The button on the right of the sheet this page is on ("Save"). */
@Composable
fun SheetAction(text: String, enabled: Boolean = true, busy: Boolean = false, go: () -> Unit) { val bar = LocalSheetBar.current ?: return; SideEffect { bar.go = go; bar.button = SheetButton(text, enabled, busy) }; DisposableEffect(bar) { onDispose { bar.button = null } } }
/** This page came after another one on the same sheet: its name, and an arrow back. */
@Composable
fun SheetBack(title: String, back: () -> Unit) { val bar = LocalSheetBar.current ?: return; BackHandler { back() }; SideEffect { bar.back = back; bar.sub = title }; DisposableEffect(bar) { onDispose { bar.sub = null } } }

/** How high a sheet comes up, as on the iPhone: all the way; to the middle as a floating card, which can be pulled up to all of it; only to the middle; or just this high. */
sealed interface Rise { data object Full : Rise; data object Half : Rise; data object Middle : Rise; data class Fixed(val height: Dp) : Rise }

/** Where a sheet is while a finger moves it: 0 where it came up to, 1 all the way up, -1 gone. */
class Pulling(private val scope: CoroutineScope, private val grows: Boolean, private val may: () -> Boolean, private val close: () -> Unit) : NestedScrollConnection {
    var at by mutableFloatStateOf(0f); private set
    var low = 1f; var top = 1f; private var job: Job? = null
    private fun height(x: Float) = if (x > 0) low + (top - low) * x else low * (1 + x)
    /** Moves it down by `dy`, or up; what of that it took. */
    fun by(dy: Float): Float {
        job?.cancel(); val before = height(at); val to = (before - dy).coerceIn(0f, if (grows) top else low)
        at = if (to > low) (to - low) / (top - low) else to / low - 1; return before - to
    }
    /** Let go: on to where it was heading. `speed`: down, in pixels a second. */
    fun letGo(speed: Float) {
        val aim = height(at) - speed * 0.2f
        if (aim < low * 0.6f && at <= 0 && may()) { close(); return }
        val end = if (grows && aim > (low + top) / 2) 1f else 0f
        job?.cancel(); job = scope.launch { animate(at, end, animationSpec = spring(0.9f, 500f)) { v, _ -> at = v } }
    }
    private val resting get() = at == 0f || at == 1f
    // Pulling up makes a half one bigger before anything on it scrolls; pulling down moves it once what's on it is at its top.
    override fun onPreScroll(available: Offset, source: NestedScrollSource) = if (source == NestedScrollSource.UserInput && available.y < 0 && (if (grows) at < 1 else at < 0)) Offset(0f, by(available.y)) else Offset.Zero
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = if (source == NestedScrollSource.UserInput && available.y > 0) Offset(0f, by(available.y)) else Offset.Zero
    override suspend fun onPreFling(available: Velocity): Velocity { if (resting) return Velocity.Zero; letGo(available.y); return available }
}

/** A page that slides up over the others; swiping it down closes it. Cancel is on the left, Done on the right. `done` empty: no bar at all. */
@Composable
fun Sheet(title: String?, open: Boolean, close: () -> Unit, left: @Composable () -> Unit = {}, done: String = "Done", rise: Rise = Rise.Full, backdrop: com.kyant.backdrop.Backdrop? = null, content: @Composable (PaddingValues) -> Unit) {
    val dark = LocalPalette.current.dark; val s = safe(); val bar = remember { SheetBar() }; val shut by rememberUpdatedState { if (!bar.fixed) close() }
    if (open) BackHandler { shut() }
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).pointerInput(Unit) { detectTapGestures { shut() } }) }
    AnimatedVisibility(open, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        BoxWithConstraints(Modifier.fillMaxSize().imePadding(), Alignment.BottomCenter) {
            val scope = rememberCoroutineScope(); val pull = remember { Pulling(scope, rise == Rise.Half, { !bar.fixed }) { shut() } }; val d = LocalDensity.current; val top = maxHeight - s.calculateTopPadding()
            val low = when (rise) { Rise.Full -> top; Rise.Half, Rise.Middle -> minOf(top, maxOf(maxHeight / 2, 320.dp)); is Rise.Fixed -> minOf(top, rise.height + s.calculateBottomPadding()) }
            with(d) { pull.low = low.toPx(); pull.top = top.toPx() }
            val grown by remember(rise) { derivedStateOf { if (rise == Rise.Full) 1f else pull.at.coerceIn(0f, 1f) } }; val high = low + (top - low) * grown; val gap = 8.dp * (1 - grown)
            val shape = RoundedCornerShape(38.dp + 6.dp * (1 - grown), 38.dp + 6.dp * (1 - grown), 44.dp * (1 - grown), 44.dp * (1 - grown))
            CompositionLocalProvider(LocalBackdrop provides null, LocalSheetBar provides bar, LocalPalette provides remember(dark, bar.grouped) { Palette(dark, true, bar.grouped) }) {
                val p = LocalPalette.current; val floats = grown == 0f && backdrop != null
                val under = if (floats) { var m: Modifier = Modifier; CompositionLocalProvider(LocalBackdrop provides backdrop) { m = Modifier.glass(44.dp, p.page.copy(alpha = 0.86f)) }; m } else Modifier.clip(shape).background(p.page)
                Box(Modifier.padding(start = gap, end = gap, bottom = gap).fillMaxWidth().height(high - gap).graphicsLayer { translationY = if (pull.at < 0) -pull.at * pull.low else 0f }.then(under).clip(shape).pointerInput(Unit) { detectTapGestures { } }
                    .nestedScroll(pull).draggable(rememberDraggableState { pull.by(it) }, Orientation.Vertical, onDragStopped = { pull.letGo(it) })) {
                    val bottom = (if (grown == 1f) s.calculateBottomPadding() else 0.dp) + 24.dp
                    content(PaddingValues(top = if (title == null || done.isEmpty()) 0.dp else 68.dp, bottom = bottom))
                    // The title in the middle, the buttons 44 high at the sides.
                    if (done.isNotEmpty()) Box((if (title == null || floats) Modifier else Modifier.background(p.page.copy(alpha = 0.94f))).fillMaxWidth().padding(horizontal = 16.dp).height(68.dp)) {
                        title?.let { Txt(bar.sub ?: it, Modifier.align(Alignment.Center).padding(horizontal = if (done == "Cancel") 96.dp else 78.dp), 19.sp, 600, lines = 1) }
                        @Composable fun word(at: Alignment, weight: Int) = GlassButton({ shut() }, Modifier.align(at).then(if (title == null) Modifier.background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(50)) else Modifier).height(44.dp), enabled = !bar.fixed) { Txt(done, Modifier.padding(horizontal = 16.dp), 19.sp, weight, if (title == null) Color(0xFF8E3EA8) else p.accent, 1) }   // over a picture the iPhone's glass turns white
                        Box(Modifier.align(Alignment.CenterStart)) { left() }
                        if (bar.sub != null) Box(Modifier.align(Alignment.CenterStart)) { RoundButton(R.drawable.ic_chevron_left, "Back", p.text) { bar.back() } }
                        else if (done == "Cancel" || done == "Close" || done == "Later") word(Alignment.CenterStart, 400) else word(Alignment.CenterEnd, 600)
                        bar.button?.let { b -> Box(Modifier.align(Alignment.CenterEnd)) { BarButton(b.text, b.enabled, true, b.busy) { bar.go() } } }
                    }
                    if (rise == Rise.Half) Spacer(Modifier.align(Alignment.TopCenter).padding(top = 5.dp).size(36.dp, 5.dp).background(p.secondary.copy(alpha = 0.6f), RoundedCornerShape(50)))
                }
            }
        }
    }
}

@Composable
fun <T> rememberState(first: T) = remember { mutableStateOf(first) }
