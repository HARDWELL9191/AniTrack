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
import com.jelly.jellyreco.R
import com.jelly.jellyreco.ui.JellyTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PlayerActivity : ComponentActivity() {
    lateinit var model: PlayerModel; private set
    val inPip = MutableStateFlow(false)
    private var session: MediaSession? = null

    private val pipButton = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { model.engine.value?.let { if (it.state.value.paused) it.play() else it.pause() } }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE   // "Start in landscape" is on, as on the iPhone
        registerReceiver(pipButton, IntentFilter(ACTION_PIP), RECEIVER_NOT_EXPORTED)
        open(intent)
        setContent { JellyTheme(dark = true) { PlayerScreen(this) } }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun open(i: Intent) {
        val request = i.getStringExtra("item")?.let { PlayerModel.OnServer(it, i.getDoubleExtra("from", -1.0).takeIf { s -> s >= 0 }, i.number("audio"), i.number("subtitle"), i.getStringExtra("source")) }
            ?: i.data?.let { PlayerModel.OnPhone(it, i.getBooleanExtra("backup", false)) } ?: return finish()
        model = PlayerModel(this, lifecycleScope, request)
        lifecycleScope.launch {
            model.engine.collect { e ->
                session?.release()
                // Headset and lock screen buttons.
                session = (e as? Media3Engine)?.let { MediaSession.Builder(this@PlayerActivity, it.player).setId("player${System.nanoTime()}").build() }
            }
        }
        lifecycleScope.launch {
            model.engine.flatMapLatest { it?.state ?: emptyFlow() }.map { Triple(it.paused || it.ended, it.width, it.height) }.distinctUntilChanged().collect { (still, _, _) ->
                // Paused: the screen may sleep as usual.
                if (still) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setPictureInPictureParams(pip())
            }
        }
        model.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        model.stop()
        recreate()
    }

    private fun pip(): PictureInPictureParams {
        val e = model.engine.value
        val s = e?.state?.value
        val paused = s?.paused != false
        val ratio = if (s != null && s.width > 0 && s.height > 0) (s.width.toFloat() / s.height).coerceIn(0.42f, 2.38f) else 16 / 9f
        val button = RemoteAction(
            Icon.createWithResource(this, if (paused) R.drawable.ic_play_arrow else R.drawable.ic_pause), if (paused) "Play" else "Pause", if (paused) "Play" else "Pause",
            PendingIntent.getBroadcast(this, 1, Intent(ACTION_PIP).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE),
        )
        return PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 10_000).toInt(), 10_000)).setActions(listOf(button))
            // Leaving the app while a film plays goes on in the little window by itself.
            .setAutoEnterEnabled(s != null && !paused && !s.ended).setSeamlessResizeEnabled(true)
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
        // "Background audio" is off, as on the iPhone.
        if (!isChangingConfigurations && !isInPictureInPictureMode) model.engine.value?.pause()
    }

    override fun onDestroy() {
        unregisterReceiver(pipButton)
        session?.release()
        if (::model.isInitialized) model.stop()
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
