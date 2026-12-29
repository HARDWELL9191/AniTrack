package com.jelly.jellyreco.ui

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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jelly.jellyreco.R

/** The iPhone app's colours. */
class Palette(val dark: Boolean) {
    val accent = if (dark) Color(0xFFAA5CC3) else Color(0xFF8E3EA8)
    val pink = Color(0.98f, 0.45f, 0.62f)
    val pinkGlass = Color(0.86f, 0.33f, 0.50f)
    val page = if (dark) Color.Black else Color.White
    val card = if (dark) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)
    val text = if (dark) Color.White else Color.Black
    val secondary = if (dark) Color(0x99EBEBF5) else Color(0x993C3C43)
    val line = if (dark) Color(0x33FFFFFF) else Color(0x1F000000)
    val red = if (dark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val green = if (dark) Color(0xFF30D158) else Color(0xFF34C759)
    val orange = if (dark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
}

val LocalPalette = staticCompositionLocalOf { Palette(true) }

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val Inter = FontFamily(listOf(400, 500, 600, 700).map { w ->
    Font(R.font.inter, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
})

@Composable
fun JellyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalPalette provides Palette(dark), content = content)

/** Made for 440 dp like the iPhone app, slightly smaller on narrow phones, never larger or below 85 %. */
@Composable
fun fit(size: Int): Dp {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { minOf(it.width, it.height) }.toDp() }
    return (size * (width.value / 440f).coerceIn(0.85f, 1f)).dp
}

@Composable
fun Txt(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 17.sp, weight: Int = 400, color: Color = LocalPalette.current.text,
    lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, tabular: Boolean = false,
) = BasicText(
    text, modifier,
    TextStyle(color, size, FontWeight(weight), fontFamily = Inter, textAlign = align, lineHeight = size * 1.3f, fontFeatureSettings = if (tabular) "tnum" else null),
    maxLines = lines, overflow = TextOverflow.Ellipsis,
)

@Composable
fun Icon(id: Int, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = LocalPalette.current.text, label: String? = null) =
    Image(painterResource(id), label, modifier.size(size), colorFilter = ColorFilter.tint(color))
