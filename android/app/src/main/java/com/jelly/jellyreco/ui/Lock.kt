package com.jelly.jellyreco.ui

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R

/** Fingerprint, face or the phone's own code. A phone without any lock has nothing to ask for, so it opens. */
private fun ask(a: Activity, done: (Boolean) -> Unit): CancellationSignal? {
    if (!a.getSystemService(KeyguardManager::class.java).isDeviceSecure) { done(true); return null }
    val stop = CancellationSignal()
    BiometricPrompt.Builder(a).setTitle("Unlock JellyReco").setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).setConfirmationRequired(false).build()
        .authenticate(stop, a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
            override fun onAuthenticationError(code: Int, message: CharSequence) = done(false)
        })
    return stop
}

/** The app's icon, with its own background as in ic_app_background: Android's painter can't draw that one. */
@Composable
fun AppMark(size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) = Box(modifier.size(size).clip(RoundedCornerShape(size * 0.2245f)).background(Brush.verticalGradient(listOf(Color(0xFF313133), Color(0xFF141416)))), Alignment.Center) { Image(painterResource(R.drawable.ic_app_foreground), "JellyReco", Modifier.requiredSize(size * 1.5f)) }

/** The iPhone's lock page. It asks by itself once the app is in front, and once more each time you come back. */
@Composable
fun Lock(locked: Boolean) = AnimatedVisibility(locked, enter = EnterTransition.None, exit = fadeOut(tween(250))) {
    val a = LocalActivity.current; val p = LocalPalette.current; var failed by remember { mutableStateOf(false) }; var asking by remember { mutableStateOf<CancellationSignal?>(null) }; var asked by remember { mutableStateOf(false) }; val keyboard = LocalSoftwareKeyboardController.current
    fun unlock() { if (a == null || asking != null) return; failed = false; asking = ask(a) { ok -> asking = null; if (ok) App.model.locked = false else failed = true } }
    LaunchedEffect(Unit) { keyboard?.hide() }
    BackHandler { a?.moveTaskToBack(true) }
    // The question itself can take the app out of the front for a moment; closing it mustn't ask again at once.
    LifecycleResumeEffect(Unit) { if (!asked) { asked = true; unlock() }; onPauseOrDispose { } }
    androidx.lifecycle.compose.LifecycleStartEffect(Unit) { onStopOrDispose { if (asking == null) asked = false } }
    Box(Modifier.fillMaxSize().background(p.page).pointerInput(Unit) { detectTapGestures { } }, Alignment.Center) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AppMark(84.dp)
            Txt("JellyReco is locked", size = 20.sp, weight = 700)
            TextButton("Unlock", ::unlock, Modifier.width(260.dp), ButtonKind.Accent, icon = R.drawable.ic_fingerprint, large = true)
            if (failed) Txt("Couldn't verify. Try again.", size = 13.sp, color = p.secondary)
        }
    }
}
