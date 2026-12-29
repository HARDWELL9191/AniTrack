package com.jelly.jellyreco.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class GridButton(
    val text: String, val icon: Int, val color: Color = Color.Unspecified, val kind: ButtonKind = ButtonKind.Glass, val enabled: Boolean = true, val strong: Boolean = false, val onClick: () -> Unit,
)

private class Fit(val tight: Boolean = false, val scale: Float = 1f, val icons: Boolean = true, val columns: Int = 2)

/** The order things give way in: empty space, then text size (down to 85 %), then icons, then one per row. */
private val fits = listOf(
    Fit(), Fit(true), Fit(true, 0.92f), Fit(true, 0.85f), Fit(true, 0.92f, false), Fit(true, 0.85f, false), Fit(columns = 1),
)

/**
 * Buttons side by side, all the same size, every text on one line and never cut off (the iPhone's ButtonGrid).
 * When a text doesn't fit, the whole group changes together, never one button by itself.
 */
@Composable
fun ButtonGrid(buttons: List<GridButton>, modifier: Modifier = Modifier) = SubcomposeLayout(modifier) { limits ->
    val gap = 10.dp.roundToPx()
    val width = limits.maxWidth
    var chosen = fits.last()
    var height = 0
    for ((n, fit) in fits.withIndex()) {
        val labels = subcompose("measure$n") { buttons.forEach { GridLabel(it, fit) } }.map { it.measure(Constraints()) }
        height = maxOf(50.dp.roundToPx(), labels.maxOf { it.height })
        if (labels.maxOf { it.width } <= (width - gap * (fit.columns - 1)) / fit.columns) { chosen = fit; break }
    }
    val rows = buttons.indices.chunked(chosen.columns)
    val column = (width - gap * (chosen.columns - 1)) / chosen.columns
    val placed = subcompose("buttons") {
        buttons.forEach { b -> GlassButton(b.onClick, kind = b.kind, enabled = b.enabled) { GridLabel(b, chosen) } }
    }.mapIndexed { i, m ->
        val alone = rows[i / chosen.columns].size == 1
        m.measure(Constraints.fixed(if (alone) width else column, height))
    }
    layout(width, rows.size * height + (rows.size - 1) * gap) {
        placed.forEachIndexed { i, p -> p.placeRelative((i % chosen.columns) * (column + gap), (i / chosen.columns) * (height + gap)) }
    }
}

@Composable
private fun GridLabel(b: GridButton, fit: Fit) {
    val color = if (b.color != Color.Unspecified) b.color else if (b.kind == ButtonKind.Accent) Color.White else LocalPalette.current.accent
    Row(
        Modifier.padding(horizontal = if (fit.tight) 8.dp else 16.dp, vertical = 13.dp),
        Arrangement.spacedBy(if (fit.tight) 6.dp else 10.dp), Alignment.CenterVertically,
    ) {
        if (fit.icons) Icon(b.icon, size = (20 * fit.scale).dp, color = color)
        Txt(b.text, size = 17.sp, weight = if (b.kind == ButtonKind.Accent && b.strong) 600 else 400, color = color, lines = 1, scale = fit.scale)
    }
}
