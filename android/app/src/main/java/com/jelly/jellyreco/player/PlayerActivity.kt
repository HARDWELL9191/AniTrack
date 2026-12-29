package com.jelly.jellyreco.player

import android.app.PictureInPictureParams
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaSession
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.ui.JellyTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PlayerActivity : ComponentActivity() {
    lateinit var model: PlayerModel; private set
    val inPip = MutableStateFlow(false)
    private var session: MediaSession? = null

    private lateinit var controls: SessionPlayer
    private val settings get() = App.model.settings

    private val pipButton = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { when (i.getIntExtra("by", 0)) { 0 -> model.toggle(); -1 -> model.jump(-model.back.toDouble()); else -> model.jump(model.forward.toDouble()) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        requestedOrientation = if (settings.startInLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        registerReceiver(pipButton, IntentFilter(ACTION_PIP), RECEIVER_NOT_EXPORTED)
        open(intent)
        setContent { JellyTheme(dark = true) { PlayerScreen(this) } }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun open(i: Intent) {
        val request = i.getStringExtra("item")?.let { PlayerModel.OnServer(it, i.getDoubleExtra("from", -1.0).takeIf { s -> s >= 0 }, i.number("audio"), i.number("subtitle"), i.getStringExtra("source")) }
            ?: i.data?.let { PlayerModel.OnPhone(it, i.getBooleanExtra("backup", false)) } ?: return finish()
        model = PlayerModel(this, lifecycleScope, request); controls = SessionPlayer(model)
        // Lock screen, headset and Android's own player notification; also with the backup player.
        session = MediaSession.Builder(this, controls).setId("player${System.nanoTime()}").setSessionActivity(PendingIntent.getActivity(this, 2, Intent(this, PlayerActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        PlaybackService.session = session
        lifecycleScope.launch {
            combine(model.engine.flatMapLatest { it?.state ?: emptyFlow() }, model.next, model.item, model.countdown, model.asking) { s, _, _, _, _ -> s }.collect { s ->
                val on = model.keepsScreenOn(s)
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        lifecycleScope.launch {
            // The position is worked out in between: only real changes are told.
            combine(model.engine.flatMapLatest { it?.state ?: emptyFlow() }.map { listOf(it.paused, it.ended, it.loading, it.speed, it.duration, it.width, it.height) }.distinctUntilChanged(), model.next, model.item) { a, b, c -> Triple(a, b, c) }.collect { controls.changed(); setPictureInPictureParams(pip()) }
        }
        lifecycleScope.launch { model.jumped.collect { controls.changed() } }
        try { startService(Intent(this, PlaybackService::class.java)) } catch (_: IllegalStateException) {}   // only while the app is on the screen
        model.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Tapped the notification: back to what's playing.
        if (intent.getStringExtra("item") == null && intent.data == null) return
        setIntent(intent)
        model.stop()
        recreate()
    }

    private fun pip(): PictureInPictureParams {
        val e = model.engine.value
        val s = e?.state?.value
        val paused = s?.paused != false
        val ratio = if (s != null && s.width > 0 && s.height > 0) (s.width.toFloat() / s.height).coerceIn(0.42f, 2.38f) else 16 / 9f
        fun button(icon: Int, name: String, by: Int) = RemoteAction(Icon.createWithResource(this, icon), name, name, PendingIntent.getBroadcast(this, 10 + by, Intent(ACTION_PIP).setPackage(packageName).putExtra("by", by), PendingIntent.FLAG_IMMUTABLE))
        return PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 10_000).toInt(), 10_000))
            .setActions(listOf(button(R.drawable.ic_replay, "Back ${model.back} seconds", -1), if (paused) button(R.drawable.ic_play_arrow, "Play", 0) else button(R.drawable.ic_pause, "Pause", 0), button(R.drawable.ic_fast_forward, "Forward ${model.forward} seconds", 1)))
            // Leaving the app while a film plays goes on in the little window by itself.
            .setAutoEnterEnabled(settings.pipAutomatically && s != null && !paused && !s.ended).setSeamlessResizeEnabled(true)
            .apply { e?.view?.let { v -> Rect().also { if (v.getGlobalVisibleRect(it)) setSourceRectHint(it) } } }
            .build()
    }

    fun enterPip() {
        // Refused when it was turned off for the app in Android's settings.
        try { enterPictureInPictureMode(pip()) } catch (_: IllegalStateException) {}
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
        // The little window was closed (not opened again): stop.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) finish()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isInPictureInPictureMode && !settings.backgroundAudio) model.engine.value?.pause()
    }

    override fun onDestroy() {
        unregisterReceiver(pipButton)
        if (::model.isInitialized) model.stop()
        if (PlaybackService.session === session) { PlaybackService.session = null; stopService(Intent(this, PlaybackService::class.java)) }
        session?.release(); if (::controls.isInitialized) controls.release()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_PIP = "com.jelly.jellyreco.PIP"
        fun item(c: Context, id: String, from: Double? = null, audio: Int? = null, subtitle: Int? = null, source: String? = null) = Intent(c, PlayerActivity::class.java).putExtra("item", id)
            .putExtra("source", source).apply { from?.let { putExtra("from", it) }; audio?.let { putExtra("audio", it) }; subtitle?.let { putExtra("subtitle", it) } }
        private fun Intent.number(name: String) = if (hasExtra(name)) getIntExtra(name, 0) else null
        fun file(c: Context, uri: Uri, backup: Boolean = false) =
            Intent(c, PlayerActivity::class.java).setData(uri).putExtra("backup", backup).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
