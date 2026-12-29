package com.jelly.jellyreco.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.R
import kotlinx.coroutines.flow.drop
import kotlin.math.roundToInt

// Settings pages. Every size here was measured on the iPhone app's own Settings pages.

/** A page of groups. */
@Composable
fun Form(padding: PaddingValues, refresh: (suspend () -> Unit)? = null, content: @Composable () -> Unit) {
    LocalSheetBar.current?.let { androidx.compose.runtime.SideEffect { it.grouped = true } }
    val rows = @Composable { Column(Modifier.fillMaxSize().verticalScroll(headed(rememberScrollState())).padding(padding).padding(horizontal = 16.dp)) { if (LocalSheetBar.current == null) Pulled(content) else Column { content() } } }
    if (refresh == null) rows() else Refreshable(refresh, padding.calculateTopPadding()) { rows() }
}

/** Under a page's big title the first card sits closer than the cards to each other: 19 less above its title, 23 less without one. */
private data class Pull(val by: Dp) : androidx.compose.ui.layout.ParentDataModifier { override fun androidx.compose.ui.unit.Density.modifyParentData(parentData: Any?) = this@Pull }
@Composable
private fun Pulled(content: @Composable () -> Unit) = Layout(content, Modifier.fillMaxWidth()) { parts, limits ->
    val placed = parts.map { it.measure(limits.copy(minHeight = 0)) }; val first = placed.indexOfFirst { it.height > 0 }
    val up = (parts.getOrNull(first)?.parentData as? Pull)?.by?.roundToPx() ?: 0
    layout(limits.maxWidth, (placed.sumOf { it.height } - up).coerceAtLeast(0)) { var y = -up; placed.forEach { it.placeRelative(0, y); y += it.height } }
}

/** Where the card is that a row is on. */
private class Card(val first: Boolean? = null) { var at: androidx.compose.ui.layout.LayoutCoordinates? = null }
private val LocalCard = androidx.compose.runtime.staticCompositionLocalOf { Card() }

/** Rows on one card, with a line between them that starts where their text starts. `space`: above the card when it has no title. */
@Composable
fun Section(title: String? = null, footer: String? = null, space: Dp = 35.dp, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Pull(if (title != null) 19.4.dp else if (space == 35.dp) 23.dp else 0.dp).fillMaxWidth()) {
        if (title != null) Txt(title, Modifier.padding(start = 16.dp, end = 16.dp, top = 27.dp, bottom = 9.dp), 17.sp, 600, p.secondary) else Spacer(Modifier.height(space))
        // Rows may be left out by a condition: only what's really there gets a line.
        val card = remember { Card() }
        Layout({ androidx.compose.runtime.CompositionLocalProvider(LocalCard provides card, content = content) }, Modifier.onPlaced { card.at = it }.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(p.card)) { rows, limits ->
            val placed = rows.map { it.measure(limits.copy(minWidth = limits.maxWidth, minHeight = 0)) }
            layout(limits.maxWidth, placed.sumOf { it.height }) { var y = 0; placed.forEach { it.place(0, y); y += it.height } }
        }
        footer?.let { Txt(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp), 13.sp, color = p.secondary, tight = true) }
    }
}

/** One row of a card in a long list, where the rows are made one by one. */
@Composable
fun CardPart(first: Boolean, last: Boolean, content: @Composable () -> Unit) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(if (first) 26.dp else 0.dp, if (first) 26.dp else 0.dp, if (last) 26.dp else 0.dp, if (last) 26.dp else 0.dp)).background(LocalPalette.current.card)) {
    androidx.compose.runtime.CompositionLocalProvider(LocalCard provides remember(first) { Card(first) }, content = content)
}

/** One row, 50 high or more. The line above it is drawn by the row itself, so it's never there on the first one. */
@Composable
private fun Line(from: Dp = 16.dp): Modifier {
    val c = LocalPalette.current.line; val card = LocalCard.current; var top by remember { mutableStateOf(true) }
    card.first?.let { return if (it) Modifier else Modifier.drawBehind { drawLine(c, Offset(from.toPx(), 0f), Offset(size.width - 16.dp.toPx(), 0f), 0.5.dp.toPx()) } }
    return Modifier.onGloballyPositioned { top = (card.at?.takeIf { c -> c.isAttached } ?: it.parentLayoutCoordinates)?.let { parent -> parent.localPositionOf(it, Offset.Zero).y < 1f } ?: true }
        .drawBehind { if (!top) drawLine(c, Offset(from.toPx(), 0f), Offset(size.width - 16.dp.toPx(), 0f), 0.5.dp.toPx()) }
}

@Composable
fun FormRow(modifier: Modifier = Modifier, icon: Int? = null, tint: Color? = null, minHeight: Dp = 50.dp, enabled: Boolean = true, onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    val p = LocalPalette.current
    Row(
        Line(if (icon != null) 54.dp else 16.dp).then(if (onClick != null) Modifier.press(enabled, onClick) else Modifier).fillMaxWidth().alpha(if (enabled) 1f else 0.4f).defaultMinSize(minHeight = minHeight)
            .padding(start = if (icon != null) 14.dp else 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).then(modifier),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) { icon?.let { Box(Modifier.width(28.dp), Alignment.Center) { Icon(it, size = 24.dp, color = tint ?: p.accent) } }; content() }
}

@Composable
private fun RowScope.Words(title: String, detail: String?, color: Color = Color.Unspecified) = Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
    val p = LocalPalette.current; Txt(title, size = 17.sp, color = if (color == Color.Unspecified) p.text else color); detail?.let { Txt(it, size = 12.sp, color = p.secondary) }
}

/** Leads to another page. */
@Composable
fun LinkRow(title: String, icon: Int? = null, detail: String? = null, onClick: () -> Unit) = FormRow(icon = icon, onClick = onClick) { Words(title, detail); Chevron() }
@Composable
fun Chevron() = Icon(R.drawable.ic_chevron_right, size = 18.dp, color = LocalPalette.current.secondary.copy(alpha = 0.35f))

/** Does something. */
@Composable
fun ActionRow(title: String, icon: Int? = null, red: Boolean = false, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) = FormRow(icon = icon, tint = if (red) LocalPalette.current.red else null, enabled = enabled, onClick = onClick) {
    Words(title, null, if (red) LocalPalette.current.red else LocalPalette.current.accent); if (busy) Spinner(size = 20.dp)
}

/** A name and its value. A long value goes on the next line. */
@Composable
fun ValueRow(title: String, value: String, icon: Int? = null, onClick: (() -> Unit)? = null) = FormRow(icon = icon, onClick = onClick) { TwoSides({ Txt(title, size = 17.sp) }) { Txt(value, size = 17.sp, color = LocalPalette.current.secondary, align = androidx.compose.ui.text.style.TextAlign.End) } }

@Composable
fun TextRow(text: String, small: Boolean = false, color: Color = LocalPalette.current.secondary, icon: Int? = null) = FormRow(minHeight = if (small) 40.dp else 50.dp) {
    icon?.let { Box(Modifier.width(22.dp), Alignment.Center) { Icon(it, size = 20.dp, color = color) } }
    Txt(text, Modifier.weight(1f), if (small) 13.sp else 17.sp, color = color) }

/** The value keeps its width while both fit; else the title keeps at least 40 % (the iPhone's LabelValueRowLayout). */
@Composable
private fun RowScope.TwoSides(title: @Composable () -> Unit, value: @Composable () -> Unit) = Layout({ Box { title() }; Box { value() } }, Modifier.weight(1f)) { m, limits ->
    val gap = 12.dp.roundToPx(); val free = limits.maxWidth - gap; val a = m[0].maxIntrinsicWidth(limits.maxHeight); val b = m[1].maxIntrinsicWidth(limits.maxHeight)
    val w = minOf(b, maxOf(free - a, (free * 0.6f).toInt())); val right = m[1].measure(limits.copy(minWidth = 0, minHeight = 0, maxWidth = w)); val left = m[0].measure(limits.copy(minWidth = 0, minHeight = 0, maxWidth = maxOf(0, free - w)))
    val h = maxOf(left.height, right.height); layout(limits.maxWidth, h) { left.place(0, (h - left.height) / 2); right.place(limits.maxWidth - right.width, (h - right.height) / 2) }
}

/** The iPhone has two kinds of menu rows: its own tall one, and the system's, which is lower and mostly purple. */
enum class Pick { Tall, Low, Purple }

/** A dropdown: the grey value on the right, with its arrows. */
@Composable
fun <T> PickRow(title: String, value: T, options: List<Pair<T, String>>, help: String? = null, enabled: Boolean = true, look: Pick = Pick.Tall, change: (T) -> Unit) {
    val overlays = LocalOverlays.current; val p = LocalPalette.current; val c = if (look == Pick.Purple) p.accent else p.secondary; var at by remember { mutableStateOf(Rect.Zero) }
    // A saved value the list doesn't have still shows.
    val shown = options.firstOrNull { it.first == value }?.second ?: "$value"
    FormRow(Modifier.onGloballyPositioned { at = it.boundsInRoot() }, minHeight = if (look == Pick.Tall) 62.dp else 50.dp, enabled = enabled, onClick = { overlays.menu = Menu(at, options.map { (v, t) -> MenuItem(t, checked = v == value) { if (v != value) change(v) } }) }) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Row { TwoSides({ Txt(title, size = 17.sp) }) { Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) { Txt(shown, Modifier.weight(1f, false), 17.sp, color = c, lines = 1); Icon(R.drawable.ic_unfold, size = 17.dp, color = c) } } }
            help?.let { Txt(it, size = 12.sp, color = p.secondary) }
        }
    }
}

@Composable
fun ToggleRow(title: String, on: Boolean, detail: String? = null, icon: Int? = null, enabled: Boolean = true, change: (Boolean) -> Unit) =
    FormRow(Modifier.semantics { toggleableState = ToggleableState(on) }, icon, enabled = enabled, onClick = { change(!on) }) { Words(title, detail); Switch(on) }

/** Green when on, as in every JellyReco app. */
@Composable
fun Switch(on: Boolean) {
    val p = LocalPalette.current; val at by animateFloatAsState(if (on) 1f else 0f, label = "switch"); val off = if (p.dark) Color(0xFF55555A) else Color(0xFFDDDDE0)
    Canvas(Modifier.size(64.dp, 28.dp)) {
        drawRoundRect(lerp(off, p.green, at), cornerRadius = CornerRadius(size.height / 2))
        val gap = 2.dp.toPx(); val w = 39.dp.toPx(); val h = size.height - 2 * gap; drawRoundRect(Color.White, Offset(gap + (size.width - 2 * gap - w) * at, gap), Size(w, h), CornerRadius(h / 2))
    }
}

/** − and +. */
@Composable
fun StepRow(title: String, value: Int, range: IntRange, step: Int = 1, change: (Int) -> Unit) = FormRow {
    val p = LocalPalette.current; Txt(title, Modifier.weight(1f), 17.sp, tabular = true)
    Row(Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(p.text.copy(alpha = 0.12f)), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun part(icon: Int, name: String, to: Int) { val can = to in range; Box(Modifier.size(46.dp, 32.dp).press(can) { change(to) }, Alignment.Center) { Icon(icon, size = 20.dp, color = p.text.copy(alpha = if (can) 1f else 0.3f), label = name) } }
        part(R.drawable.ic_minus, "Less", value - step); Spacer(Modifier.size(1.dp, 18.dp).background(p.text.copy(alpha = 0.2f))); part(R.drawable.ic_add, "More", value + step)
    }
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, change: (Float) -> Unit) = Column(Line().fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 18.dp), Arrangement.spacedBy(10.dp)) {
    Txt(title, size = 17.sp, tabular = true); FormSlider(title, value, range, step, change)
}

@Composable
fun FormSlider(name: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, change: (Float) -> Unit) {
    val p = LocalPalette.current; val now by rememberUpdatedState(value); val go by rememberUpdatedState(change); val length = range.endInclusive - range.start
    fun near(v: Float) = (((v - range.start) / step).roundToInt() * step + range.start).coerceIn(range.start, range.endInclusive)
    Canvas(Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = name; progressBarRangeInfo = ProgressBarRangeInfo(value, range, 0); setProgress { go(near(it)); true } }.pointerInput(Unit) {
        // Only a sideways movement moves it: scrolling the page over it doesn't.
        awaitEachGesture {
            val d = awaitFirstDown(); val from = now; var moved = 0f; val track = size.width - 38.dp.toPx()
            fun to(x: Float) { val v = near(from + x / track * length); if (v != now) go(v) }
            awaitHorizontalTouchSlopOrCancellation(d.id) { c, over -> c.consume(); moved += over }?.let { c -> to(moved); horizontalDrag(c.id) { moved += it.position.x - it.previousPosition.x; it.consume(); to(moved) } }
        }
    }) {
        val y = size.height / 2; val h = 5.dp.toPx(); val w = 38.dp.toPx(); val at = ((value - range.start) / length).coerceIn(0f, 1f); val x = (size.width - w) * at
        drawRoundRect(p.text.copy(alpha = 0.12f), Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2)); drawRoundRect(p.accent, Offset(0f, y - h / 2), Size(x + w / 2, h), CornerRadius(h / 2))
        val t = 25.dp.toPx(); if (!p.dark) drawRoundRect(Color.Black.copy(alpha = 0.12f), Offset(x - 1, y - t / 2 + 1), Size(w + 2, t + 2), CornerRadius(t / 2)); drawRoundRect(Color.White, Offset(x, y - t / 2), Size(w, t), CornerRadius(t / 2)); if (!p.dark) drawRoundRect(Color.Black.copy(alpha = 0.08f), Offset(x, y - t / 2), Size(w, t), CornerRadius(t / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
    }
}

@Composable
fun FieldRow(state: TextFieldState, hint: String, secret: Boolean = false, type: KeyboardType = KeyboardType.Text, action: ImeAction = ImeAction.Done, onDone: (() -> Unit)? = null) =
    FormRow { Box(Modifier.weight(1f)) { Field(state, hint, secret, type, action, plain = true, onDone = onDone) } }

/** A name and a text you can change; it's handed on while you type. */
@Composable
fun TextFieldRow(title: String, value: String, hint: String = "", help: String? = null, number: Boolean = false, secret: Boolean = false, change: (String) -> Unit) = Column(Line().fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(6.dp)) {
    val p = LocalPalette.current; val state = rememberTextFieldState(value); val go by rememberUpdatedState(change)
    LaunchedEffect(value) { if ("${state.text}" != value) state.setTextAndPlaceCursorAtEnd(value) }
    LaunchedEffect(state) { snapshotFlow { "${state.text}" }.drop(1).collect { go(it) } }
    if (number) Row(Modifier.defaultMinSize(minHeight = 30.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Txt(title, Modifier.weight(1f), 17.sp); Box(Modifier.widthIn(max = 120.dp)) { Field(state, hint, type = KeyboardType.Number, action = ImeAction.Done, plain = true, end = true) } }
    else { Txt(title, size = 15.sp); Field(state, hint, secret, action = ImeAction.Done, plain = true) }
    help?.let { Txt(it, size = 12.sp, color = p.secondary) }
}

/** The old names, still used on the sign-in and filter pages. */
@Composable
fun Group(title: String? = null, footer: String? = null, content: @Composable () -> Unit) = Section(title, footer, 12.dp, content)
@Composable
fun RowItem(title: String, icon: Int? = null, detail: String? = null, color: Color = LocalPalette.current.text, chevron: Boolean = false, onClick: (() -> Unit)? = null) = FormRow(icon = icon, onClick = onClick) { Words(title, detail, color); if (chevron) Chevron() }
@Composable
fun SwitchRow(title: String, on: Boolean, detail: String? = null, change: (Boolean) -> Unit) = ToggleRow(title, on, detail, change = change)

// More rows, for the dashboard

/** A row on a card that shows buttons when it's swiped left. */
@Composable
fun SwipeRow(vararg buttons: Swipe?, content: @Composable () -> Unit) { val b = buttons.filterNotNull(); if (b.isEmpty()) content() else Swipeable(b.first(), more = b.drop(1), on = LocalPalette.current.card, content = content) }

@Composable
fun BusyRow() = FormRow { Box(Modifier.weight(1f), Alignment.Center) { Spinner(size = 24.dp) } }

/** Words in the bar at the top: 44 high like the round ones. */
@Composable
fun BarButton(text: String, enabled: Boolean = true, main: Boolean = false, busy: Boolean = false, onClick: () -> Unit) =
    GlassButton(onClick, Modifier.height(44.dp), enabled = enabled && !busy) { val p = LocalPalette.current; if (busy) Spinner(Modifier.padding(horizontal = 16.dp), 20.dp) else Txt(text, Modifier.padding(horizontal = 16.dp), 19.sp, if (main) 600 else 400, if (enabled) p.accent else p.secondary, 1) }

/** A question with boxes to fill in. */
@Composable
fun Prompt(title: String, fields: List<Pair<String, String>>, yes: String, close: () -> Unit, go: (List<String>) -> Unit) {
    val p = LocalPalette.current; val states = fields.map { rememberTextFieldState(it.second) }
    androidx.activity.compose.BackHandler { close() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).pointerInput(Unit) { detectTapGestures { } }.imePadding(), Alignment.Center) {
        Column(Modifier.padding(32.dp).widthIn(max = 340.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(p.card).padding(22.dp), Arrangement.spacedBy(12.dp)) {
            Txt(title, size = 17.sp, weight = 700)
            states.forEachIndexed { i, s -> Box(Modifier.fillMaxWidth().background(p.text.copy(alpha = 0.08f), RoundedCornerShape(12.dp)).padding(12.dp)) { Field(s, fields[i].first, action = if (i == states.lastIndex) ImeAction.Done else ImeAction.Next, plain = true) } }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) { TextButton("Cancel", close, Modifier.weight(1f)); TextButton(yes, { close(); go(states.map { "${it.text}" }) }, Modifier.weight(1f), ButtonKind.Accent) }
        }
    }
}
