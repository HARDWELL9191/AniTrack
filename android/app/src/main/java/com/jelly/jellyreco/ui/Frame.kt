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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

val BAR = 56.dp

/** Room for the status bar and the tab bar. */
@Composable
fun safe(): PaddingValues {
    val s = WindowInsets.safeDrawing.asPaddingValues(); val dir = LocalLayoutDirection.current
    return PaddingValues(s.calculateStartPadding(dir), s.calculateTopPadding(), s.calculateEndPadding(dir), s.calculateBottomPadding())
}

/** A page: its title and glass buttons stay on top while the content goes under them. `over`: the content starts at the very top (details). */
@Composable
fun Frame(title: String, over: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val p = LocalPalette.current; val nav = LocalNavigator.current; val s = safe(); val top = s.calculateTopPadding(); val dir = LocalLayoutDirection.current
    val behind = rememberLayerBackdrop(onDraw = { drawRect(p.page); drawContent() })
    val root = LocalEntry.current.page == Page.Root
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(behind)) {
            content(PaddingValues(s.calculateStartPadding(dir), if (over) 0.dp else top + BAR + 8.dp, s.calculateEndPadding(dir), s.calculateBottomPadding() + 96.dp))
        }
        if (!over) Spacer(Modifier.fillMaxWidth().height(top + BAR + 8.dp).background(Brush.verticalGradient(0f to p.page, 0.7f to p.page.copy(alpha = 0.9f), 1f to p.page.copy(alpha = 0f))))
        CompositionLocalProvider(LocalBackdrop provides if (liveGlass()) behind else null) {
            Row(
                Modifier.fillMaxWidth().padding(top = top, start = s.calculateStartPadding(dir) + 16.dp, end = s.calculateEndPadding(dir) + 16.dp).height(BAR),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                if (!root) RoundButton(R.drawable.ic_arrow_back, "Back") { nav.back() }
                Txt(title, Modifier.weight(1f), if (root) 32.sp else 18.sp, if (root) 700 else 600, lines = 1)
                actions()
            }
        }
    }
}

/** The open menu, the message box and what else lies over everything. */
@Composable
fun OverlayHost(backdrop: com.kyant.backdrop.Backdrop?) {
    val o = LocalOverlays.current; val p = LocalPalette.current; val m = App.model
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
                    }.widthIn(min = 220.dp).glass(24.dp, p.card.copy(alpha = 0.78f)).clip(RoundedCornerShape(24.dp)).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                ) {
                    menu.parts.forEach { part ->
                        when (part) {
                            is MenuLine -> Spacer(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(0.5.dp).background(p.line))
                            is MenuTitle -> Txt(part.text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), 13.sp, 600, p.secondary)
                            is MenuItem -> Row(
                                Modifier.press { o.menu = null; part.onClick() }.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 18.dp, vertical = 8.dp),
                                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                            ) {
                                val color = if (part.red) p.red else p.text
                                Column(Modifier.weight(1f, false).fillMaxWidth()) { Txt(part.text, size = 16.sp, color = color); part.detail?.takeIf { it.isNotEmpty() }?.let { Txt(it, size = 12.sp, color = p.secondary) } }
                                if (part.checked) Icon(R.drawable.ic_check, size = 20.dp, color = p.accent, label = "Chosen") else part.icon?.let { Icon(it, size = 20.dp, color = color) }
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
            Txt(title, size = 18.sp, weight = 700)
            if (text.isNotEmpty()) Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Txt(text, size = 15.sp, color = p.secondary) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                if (cancel) TextButton("Cancel", close, Modifier.weight(1f))
                TextButton(yes, { close(); go() }, Modifier.weight(1f), if (red) ButtonKind.Glass else ButtonKind.Accent)
            }
        }
    }
}

/** A page that slides up over the others, with Done at the top (the iPhone's sheets). */
@Composable
fun Sheet(title: String, open: Boolean, close: () -> Unit, left: @Composable () -> Unit = {}, done: String = "Done", content: @Composable (PaddingValues) -> Unit) {
    val p = LocalPalette.current; val s = safe()
    if (open) BackHandler { close() }
    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) { Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).pointerInput(Unit) { detectTapGestures { close() } }) }
    AnimatedVisibility(open, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        Box(Modifier.fillMaxSize().padding(top = s.calculateTopPadding() + 24.dp).clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).background(p.page).pointerInput(Unit) { detectTapGestures { } }.imePadding()) {
            CompositionLocalProvider(LocalBackdrop provides null) {
                content(PaddingValues(top = 68.dp, bottom = s.calculateBottomPadding() + 24.dp))
                Row(Modifier.fillMaxWidth().background(p.page.copy(alpha = 0.94f)).padding(horizontal = 16.dp).height(64.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    left(); Txt(title, Modifier.weight(1f), 18.sp, 700, lines = 1); TextButton(done, close)
                }
            }
        }
    }
}

@Composable
fun <T> rememberState(first: T) = remember { mutableStateOf(first) }
