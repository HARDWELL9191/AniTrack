package com.jelly.jellyreco.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.R

/** The iPhone app's colours. */
class Palette(val dark: Boolean, sheet: Boolean = false, grouped: Boolean = false) {
    val accent = if (dark) Color(0xFFAA5CC3) else Color(0xFF8E3EA8)
    val pink = Color(0.98f, 0.45f, 0.62f)
    val pinkGlass = Color(0.86f, 0.33f, 0.50f)
    // A sheet lies higher, so it's lighter in the dark. A page of settings is grey with white cards in the light.
    val page = if (dark) (if (sheet) Color(0xFF1C1C1E) else Color.Black) else if (grouped) Color(0xFFF2F2F7) else Color.White
    val card = if (dark) (if (sheet) Color(0xFF2C2C2E) else Color(0xFF1C1C1E)) else if (grouped) Color.White else Color(0xFFF2F2F7)
    /** Behind a picture that isn't there yet: shows on a page and on a card. */
    val empty = if (dark) (if (sheet) Color(0xFF3A3A3C) else Color(0xFF2C2C2E)) else Color(0xFFE5E5EA)
    val text = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val line = if (dark) Color(0x33FFFFFF) else Color(0x1F000000)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
    val orange = if (dark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
}

val LocalPalette = staticCompositionLocalOf { Palette(true) }

/** The colours of a page of settings. */
@Composable
fun Grouped(content: @Composable () -> Unit) { val dark = LocalPalette.current.dark; androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides androidx.compose.runtime.remember(dark) { Palette(dark, grouped = true) }) { androidx.compose.foundation.layout.Box(Modifier.background(LocalPalette.current.page)) { content() } } }

/** Inter has a cut for small, middle and large text, as Apple's font does. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun cut(optical: Float) = FontFamily(listOf(400, 500, 600, 700).map { w ->
    Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.Setting("opsz", optical)))
})
val Inter = cut(14f); private val InterMiddle = cut(20f); private val InterLarge = cut(32f)

/**
 * iOS' text sizes with their line heights: `size` everywhere in the app is the iPhone's usual one (17 = body, 15 = subheadline…).
 * On a screen narrower than 440 the iPhone app goes one or two steps down, never below 15 for body text; so does this.
 * The phone's own text size counts on top.
 */
private val SIZES = mapOf(   // usual, one step down, two steps down: size to line height
    34 to listOf(34 to 41, 33 to 40, 32 to 39), 28 to listOf(28 to 34, 27 to 33, 26 to 32), 22 to listOf(22 to 28, 21 to 26, 20 to 25), 20 to listOf(20 to 25, 19 to 24, 18 to 23),
    17 to listOf(17 to 22, 16 to 21, 15 to 20), 16 to listOf(16 to 21, 15 to 20, 14 to 19), 15 to listOf(15 to 20, 14 to 19, 13 to 18), 13 to listOf(13 to 18, 12 to 16, 12 to 16), 12 to listOf(12 to 16, 11 to 13, 11 to 13), 11 to listOf(11 to 13, 11 to 13, 11 to 13),
)
/** Two steps down from 414 on, one from 427 (the iPhone's ScreenFit.steps). */
fun textSteps(width: Float): Int { val points = 17 * (1 - minOf(1f, width / 440f)); return if (points < 0.5f) 0 else kotlin.math.ceil(points).toInt().coerceAtMost(2) }
fun textSize(usual: Int, steps: Int): Pair<Int, Int> = SIZES[usual]?.get(steps) ?: (usual to (usual * 1.3f).toInt())
/** Inter's letters set as wide as the iPhone's, measured on its screenshots; in parts of the size. */
fun tracking(size: Float): Float = when { size <= 11f -> 0.005f; size <= 13f -> 0.005f - (size - 11) * 0.0075f; size <= 15f -> -0.010f - (size - 13) * 0.0055f; size <= 20f -> -0.021f + (size - 15) * 0.0017f; size < 32f -> -0.0125f + (size - 20) * 0.001f; else -> 0f }

@Composable
fun screenWidth(): Float = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { minOf(it.width, it.height) }.toDp() }.value

@Composable
fun JellyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPalette provides Palette(dark), content = content)

/** Made for 440 dp like the iPhone app, slightly smaller on narrow phones, never larger or below 85 %. */
@Composable
fun fit(size: Int): Dp {
    val scale = (screenWidth() / 440f).coerceIn(0.85f, 1f)
    return if (scale == 1f) size.dp else Math.round(size * scale).dp
}

/** `size`: the iPhone's usual size of this text. `exact`: that size on every screen (the big page titles). `tight`: lines as close as in the iPhone's bold titles. */
@Composable
fun textStyle(size: TextUnit = 17.sp, weight: Int = 400, color: Color = LocalPalette.current.text, align: TextAlign = TextAlign.Start, tabular: Boolean = false, exact: Boolean = false, tight: Boolean = false, scale: Float = 1f): TextStyle {
    val (points, line) = textSize(size.value.toInt(), if (exact) 0 else textSteps(screenWidth())); val real = points * scale
    return TextStyle(
        color, real.sp, FontWeight(weight), fontFamily = if (real < 16.5f) Inter else if (real < 26f) InterMiddle else InterLarge, textAlign = align, letterSpacing = tracking(real).em,
        lineHeight = (if (tight) points * 1.193f else line * scale).sp, lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None), fontFeatureSettings = if (tabular) "tnum" else null,
    )
}

@Composable
fun Txt(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 17.sp, weight: Int = 400, color: Color = LocalPalette.current.text,
    lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, tabular: Boolean = false, exact: Boolean = false, tight: Boolean = false, scale: Float = 1f,
) = BasicText(text, modifier, textStyle(size, weight, color, align, tabular, exact, tight, scale), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Icon(id: Int, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = LocalPalette.current.text, label: String? = null) =
    Image(painterResource(id), label, modifier.size(size), colorFilter = ColorFilter.tint(color))
