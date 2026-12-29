package com.jelly.jellyreco.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight

/** What's behind the glass; null where nothing can be read back (over video) or live glass is off. */
val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Live glass rests in battery saver: the plain version has the same shapes and colours. */
@Composable
fun liveGlass(): Boolean {
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    var saving by remember { mutableStateOf(power.isPowerSaveMode) }
    DisposableEffect(Unit) {
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { saving = power.isPowerSaveMode } }
        context.registerReceiver(r, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        onDispose { context.unregisterReceiver(r) }
    }
    return !saving
}

/** Liquid glass: bends and blurs what's behind it, with a tint and a bright edge. */
@Composable
fun Modifier.glass(radius: Dp = 100.dp, tint: Color = Color.Unspecified): Modifier {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(radius)
    val backdrop = LocalBackdrop.current
    // In the dark it dims a bright picture behind it, so what's on it stays readable; over black it's as light as the iPhone's.
    val clear = if (p.dark) Color(0xFF2C2C2E).copy(alpha = 0.62f) else Color.White.copy(alpha = 0.45f)
    val edge = Color.White.copy(alpha = if (p.dark) 0.18f else 0.55f)
    if (backdrop == null) {
        // Nothing to bend: the same surface as the iPhone's glass has over a plain page. On white it only shows by its soft shadow.
        // Tinted glass in the dark is the iPhone's darker purple (measured: 115, 66, 132).
        val plain = if (tint != Color.Unspecified) (if (p.dark) tint.compositeOver(Color(0xFF0E0E10)) else if (tint.alpha < 0.5f) tint.compositeOver(Color.White) else tint.copy(alpha = 1f)) else if (p.dark) Color.White.copy(alpha = 0.08f) else Color.White
        return (if (p.dark) this else this.shadow(5.dp, shape, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))).clip(shape).background(plain, shape).border(0.5.dp, if (p.dark) edge else Color.Black.copy(alpha = 0.06f), shape)
    }
    return this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(4.dp.toPx())
            lens(12.dp.toPx(), 22.dp.toPx())
        },
        highlight = { Highlight.Default },
        // On a white page glass has no edge of its own: a soft shadow shows where it is, as on the iPhone.
        shadow = { com.kyant.backdrop.shadow.Shadow(radius = 14.dp, color = Color.Black.copy(alpha = if (p.dark) 0.25f else 0.12f)) },
        onDrawSurface = {
            drawRect(clear)
            if (tint != Color.Unspecified) drawRect(tint)
        },
    )
}

/** Over the video, which is on a layer of its own that nothing can read back: see-through dark tint. */
fun Modifier.videoGlass(radius: Dp = 100.dp): Modifier {
    val shape = RoundedCornerShape(radius)
    return clip(shape).background(Color(0x8C2A2A2E), shape).border(0.5.dp, Color(0x38FFFFFF), shape)
}

@Composable
fun Modifier.press(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (down) 0.97f else 1f, label = "press")
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(source, null, enabled, role = Role.Button, onClick = onClick)
}

/** Vivid: the iPhone's brighter main button (its glassProminent), only on the anime pick. */
enum class ButtonKind { Glass, Accent, Vivid }

/** Sizes are the iPhone's; what can be tapped is at least 48 wide and high around it (Compose adds that by itself). */
@Composable
fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Glass, enabled: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPalette.current
    // Only what's on it fades: fading the glass too would cut its soft shadow off in a square.
    Box(modifier.press(enabled, onClick).glass(tint = when (kind) { ButtonKind.Accent -> p.accent.copy(alpha = if (enabled) 0.65f else 0.25f); ButtonKind.Vivid -> if (enabled) p.accent else p.accent.copy(alpha = 0.25f); else -> Color.Unspecified }), Alignment.Center) { Box(Modifier.alpha(if (enabled) 1f else 0.55f), Alignment.Center, content = content) }
}

/** `large`: the iPhone's big buttons (Save, Sign in…). */
@Composable
fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Glass, enabled: Boolean = true, icon: Int? = null, red: Boolean = false, large: Boolean = false, busy: Boolean = false) =
    GlassButton(onClick, modifier, kind, enabled) {
        val p = LocalPalette.current; val accent = kind == ButtonKind.Accent; val color = if (accent) Color.White else if (red) p.red else p.accent
        Row(Modifier.padding(horizontal = if (accent) 18.dp else 12.dp, vertical = if (accent) (if (large) 14.dp else 10.dp) else if (large) 15.dp else 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (busy) Spinner(size = 18.dp, color = color) else icon?.let { Icon(it, size = 20.dp, color = color) }
            Txt(text, size = 17.sp, weight = if (accent) 600 else 400, color = color, lines = 1)
        }
    }

/** Bubbles on covers are plain tinted surfaces: there are many of them on pages that scroll. */
@Composable
fun Bubble(text: String, tint: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(modifier.clip(shape).background(tint, shape).border(0.5.dp, Color.White.copy(alpha = 0.22f), shape).height(22.dp).padding(horizontal = 7.dp), Alignment.Center) {
        Txt(text, size = 11.sp, weight = 700, color = Color.White, lines = 1, tabular = true)
    }
}
@Composable fun MatchBubble(value: Int, modifier: Modifier = Modifier) = Bubble("$value%", LocalPalette.current.pinkGlass.copy(alpha = 0.72f), modifier)
@Composable fun AgeBubble(label: String, modifier: Modifier = Modifier) = Bubble(label, Color.Black.copy(alpha = 0.58f), modifier)
