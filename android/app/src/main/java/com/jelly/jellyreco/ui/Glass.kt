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
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.ui.graphics.Color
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
    val clear = if (p.dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.45f)
    val edge = Color.White.copy(alpha = if (p.dark) 0.18f else 0.55f)
    if (backdrop == null) {
        val plain = if (tint == Color.Unspecified) (if (p.dark) Color(0xFF3A3A3D) else Color(0xFFFFFFFF)) else tint.copy(alpha = 1f)
        return this.clip(shape).background(plain, shape).border(0.5.dp, edge, shape)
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

enum class ButtonKind { Glass, Accent }

@Composable
fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Glass, enabled: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPalette.current
    Box(
        modifier.defaultMinSize(minHeight = 48.dp).press(enabled, onClick).alpha(if (enabled) 1f else 0.55f)
            .glass(tint = if (kind == ButtonKind.Accent) p.accent.copy(alpha = 0.65f) else Color.Unspecified),
        Alignment.Center, content = content,
    )
}

@Composable
fun TextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Glass, enabled: Boolean = true) =
    GlassButton(onClick, modifier, kind, enabled) {
        Txt(text, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), 16.sp, 600, if (kind == ButtonKind.Accent) Color.White else LocalPalette.current.text, 1)
    }

/** Bubbles on covers are plain tinted surfaces: there are many of them on pages that scroll. */
@Composable
fun Bubble(text: String, tint: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(modifier.clip(shape).background(tint, shape).border(0.5.dp, Color.White.copy(alpha = 0.22f), shape).defaultMinSize(minHeight = 22.dp).padding(horizontal = 7.dp), Alignment.Center) {
        Txt(text, size = 11.sp, weight = 700, color = Color.White, lines = 1, tabular = true)
    }
}
@Composable fun MatchBubble(value: Int, modifier: Modifier = Modifier) = Bubble("$value%", LocalPalette.current.pinkGlass.copy(alpha = 0.72f), modifier)
@Composable fun AgeBubble(label: String, modifier: Modifier = Modifier) = Bubble(label, Color.Black.copy(alpha = 0.58f), modifier)
