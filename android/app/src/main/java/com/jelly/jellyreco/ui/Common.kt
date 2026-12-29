package com.jelly.jellyreco.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.jelly.jellyreco.R

/** Opens a page in the browser; a phone without one just does nothing. */
fun openLink(context: Context, url: String) {
    try { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } catch (_: ActivityNotFoundException) {}
}

@Composable
fun Title(text: String, onBack: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        onBack?.let { Box(Modifier.size(48.dp).press(onClick = it), Alignment.Center) { Icon(R.drawable.ic_arrow_back, label = "Back") } }
        Txt(text, Modifier.weight(1f), if (onBack == null) 32.sp else 22.sp, 700, lines = 1)
        trailing()
    }

@Composable
fun Note(text: String) {
    val p = LocalPalette.current
    Txt(text, Modifier.fillMaxWidth().background(p.accent.copy(alpha = 0.10f), RoundedCornerShape(14.dp)).padding(12.dp), 13.sp, color = p.secondary)
}

@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 36.dp, color: Color = LocalPalette.current.secondary) {
    val turn by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Canvas(modifier.size(size).semantics { contentDescription = "Loading" }) {
        val w = this.size.width * 0.1f
        drawArc(color, turn, 270f, false, Offset(w, w), Size(this.size.width - 2 * w, this.size.height - 2 * w), style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** A text box; what's typed is in `state`. */
@Composable
fun Field(state: TextFieldState, hint: String, secret: Boolean = false, type: KeyboardType = KeyboardType.Text, action: ImeAction = ImeAction.Next, plain: Boolean = false, end: Boolean = false, search: Boolean = false, onDone: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val style = textStyle(17.sp, align = if (end) TextAlign.End else TextAlign.Start)
    val modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint }
    // Go, Search and Done close the keyboard, as on the iPhone; without anything to do they're Android's own.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val done = onDone?.let { go -> KeyboardActionHandler { if (action != ImeAction.Next) focus.clearFocus(); go() } }
    val box = TextFieldDecorator { inner ->
        Box(if (plain) Modifier.fillMaxWidth() else Modifier.defaultMinSize(minHeight = 44.dp).padding(horizontal = 12.dp), if (end) Alignment.CenterEnd else Alignment.CenterStart) { if (state.text.isEmpty()) Txt(hint, size = 17.sp, color = if (search) p.secondary else p.text.copy(alpha = 0.3f)); inner() }
    }
    if (secret) BasicSecureTextField(
        state, modifier, textStyle = style, cursorBrush = SolidColor(p.accent), decorator = box, onKeyboardAction = done,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = action),
    ) else BasicTextField(
        state, modifier, textStyle = style, cursorBrush = SolidColor(p.accent), decorator = box, onKeyboardAction = done, lineLimits = TextFieldLineLimits.SingleLine,
        // Only a tap opens the keyboard: after a key press (a remote, a keyboard) Android puts the cursor in the first box of a page by itself.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = action, showKeyboardOnFocus = false),
    )
}
