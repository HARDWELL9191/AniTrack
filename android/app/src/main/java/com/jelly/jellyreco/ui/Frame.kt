package com.jelly.jellyreco.ui

import androidx.activity.compose.BackHandler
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
fun Frame(title: String, over: Boolean = false, small: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val p = LocalPalette.current; val nav = LocalNavigator.current; val s = safe(); val top = s.calculateTopPadding(); val dir = LocalLayoutDirection.current
    val behind = rememberLayerBackdrop(onDraw = { drawRect(p.page); drawContent() })
    val root = LocalEntry.current.page == Page.Root; val big = !root && !over && !small
    val scrolled = LocalEntry.current.keep("scrolled") { mutableFloatStateOf(0f) }; val room = with(LocalDensity.current) { BIG.toPx() }
    val follow = remember { object : NestedScrollConnection { override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset { scrolled.floatValue = (scrolled.floatValue - consumed.y).coerceAtLeast(0f); return Offset.Zero } } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(behind).nestedScroll(follow)) {
            content(PaddingValues(s.calculateStartPadding(dir), if (over) 0.dp else top + BAR + if (big) BIG else 0.dp, s.calculateEndPadding(dir), s.calculateBottomPadding() + 86.dp))
            if (big) Box(Modifier.fillMaxWidth().padding(top = top + BAR, start = s.calculateStartPadding(dir) + 16.dp, end = s.calculateEndPadding(dir) + 16.dp).height(BIG).graphicsLayer { translationY = -scrolled.floatValue; alpha = (1 - scrolled.floatValue / room).coerceIn(0f, 1f) }, Alignment.CenterStart) {
                Txt(title, size = 34.sp, weight = 700, lines = 1)
            }
        }
        if (!over) Spacer(Modifier.fillMaxWidth().height(top + BAR).background(Brush.verticalGradient(0f to p.page, 0.7f to p.page.copy(alpha = 0.9f), 1f to p.page.copy(alpha = 0f))))
        CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) behind else null) {
            Box(Modifier.fillMaxWidth().padding(top = top, start = s.calculateStartPadding(dir) + 16.dp, end = s.calculateEndPadding(dir) + 16.dp).height(44.dp)) {
                if (!root) Txt(title, Modifier.align(Alignment.Center).padding(horizontal = 104.dp).graphicsLayer { alpha = if (small) 1f else if (over) 0f else ((scrolled.floatValue - room * 0.6f) / (room * 0.4f)).coerceIn(0f, 1f) }, 17.sp, 600, lines = 1)
                Row(Modifier.fillMaxSize(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    if (root) Txt(title, Modifier.weight(1f), 34.sp, 700, lines = 1, exact = true) else { RoundButton(R.drawable.ic_chevron_left, "Back", p.text) { nav.back() }; Spacer(Modifier.weight(1f)) }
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
        Sheet(x.title, x.open, close, done = x.done) { x.content(it, close) }
    }
    // "How did you like it?", also after finishing something in the player.
    m.anilist.finishedPrompt?.let { x -> LaunchedEffect(x.id) { m.anilist.finishedPrompt = null; nav.sheet("", "Skip") { padding, close -> Box(Modifier.padding(padding)) { RatePrompt(m, x, true, close) } } } }
    m.anilist.ratePrompt?.let { x -> LaunchedEffect(x.id) { m.anilist.ratePrompt = null; nav.sheet("", "Skip") { padding, close -> Box(Modifier.padding(padding)) { RatePrompt(m, x, false, close) } } } }
    o.menu?.let { menu ->
        BackHandler { o.menu = null }
        val s = safe()
        Box(Modifier.fillMaxSize().pointerInput(menu) { detectTapGestures { o.menu = null } }) {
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

/** What a page on a sheet puts into the bar at its top. */
class SheetBar { var button by mutableStateOf<SheetButton?>(null); var go: () -> Unit = {}; var sub by mutableStateOf<String?>(null); var back: () -> Unit = {}; var grouped by mutableStateOf(false) }
data class SheetButton(val text: String, val enabled: Boolean, val busy: Boolean)
val LocalSheetBar = staticCompositionLocalOf<SheetBar?> { null }

/** The button on the right of the sheet this page is on ("Save"). */
@Composable
fun SheetAction(text: String, enabled: Boolean = true, busy: Boolean = false, go: () -> Unit) { val bar = LocalSheetBar.current ?: return; SideEffect { bar.go = go; bar.button = SheetButton(text, enabled, busy) }; DisposableEffect(bar) { onDispose { bar.button = null } } }
/** This page came after another one on the same sheet: its name, and an arrow back. */
@Composable
fun SheetBack(title: String, back: () -> Unit) { val bar = LocalSheetBar.current ?: return; BackHandler { back() }; SideEffect { bar.back = back; bar.sub = title }; DisposableEffect(bar) { onDispose { bar.sub = null } } }

/** A page that slides up over the others. Cancel is on the left, Done on the right (the iPhone's sheets). */
@Composable
fun Sheet(title: String?, open: Boolean, close: () -> Unit, left: @Composable () -> Unit = {}, done: String = "Done", content: @Composable (PaddingValues) -> Unit) {
    val dark = LocalPalette.current.dark; val s = safe(); val bar = remember { SheetBar() }
    if (open) BackHandler { close() }
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).pointerInput(Unit) { detectTapGestures { close() } }) }
    AnimatedVisibility(open, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        CompositionLocalProvider(LocalBackdrop provides null, LocalSheetBar provides bar, LocalPalette provides remember(dark, bar.grouped) { Palette(dark, true, bar.grouped) }) {
            val p = LocalPalette.current
            Box(Modifier.fillMaxSize().padding(top = s.calculateTopPadding() + 24.dp).clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(p.page).pointerInput(Unit) { detectTapGestures { } }.imePadding()) {
                content(PaddingValues(top = if (title == null) 0.dp else 68.dp, bottom = s.calculateBottomPadding() + 24.dp))
                // The title in the middle, the buttons 44 high at the sides.
                Box((if (title == null) Modifier else Modifier.background(p.page.copy(alpha = 0.94f))).fillMaxWidth().padding(horizontal = 16.dp).height(68.dp)) {
                    title?.let { Txt(bar.sub ?: it, Modifier.align(Alignment.Center).padding(horizontal = 88.dp), 17.sp, 600, lines = 1) }
                    @Composable fun word(at: Alignment, weight: Int) = GlassButton(close, Modifier.align(at).then(if (title == null) Modifier.background(Color.White.copy(alpha = 0.9f), RoundedCornerShape(50)) else Modifier).height(44.dp)) { Txt(done, Modifier.padding(horizontal = 16.dp), 17.sp, weight, if (title == null) Color(0xFF8E3EA8) else p.accent, 1) }   // over a picture the iPhone's glass turns white
                    Box(Modifier.align(Alignment.CenterStart)) { left() }
                    if (bar.sub != null) Box(Modifier.align(Alignment.CenterStart)) { RoundButton(R.drawable.ic_chevron_left, "Back", p.text) { bar.back() } }
                    else if (done == "Cancel") word(Alignment.CenterStart, 400) else word(Alignment.CenterEnd, 600)
                    bar.button?.let { b -> GlassButton({ bar.go() }, Modifier.align(Alignment.CenterEnd).height(44.dp), if (b.enabled) ButtonKind.Accent else ButtonKind.Glass, b.enabled && !b.busy) { if (b.busy) Spinner(Modifier.padding(horizontal = 16.dp), 20.dp) else Txt(b.text, Modifier.padding(horizontal = 16.dp), 17.sp, 600, if (b.enabled) Color.White else p.secondary, 1) } }
                }
            }
        }
    }
}

@Composable
fun <T> rememberState(first: T) = remember { mutableStateOf(first) }
