package com.jelly.jellyreco.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.jelly.jellyreco.App

/** What's playing, for the lock screen, headsets and Android's own controls: the same for both players. */
@OptIn(UnstableApi::class)
class SessionPlayer(private val m: PlayerModel) : SimpleBasePlayer(Looper.getMainLooper()) {
    fun changed() = invalidateState()

    override fun getState(): State {
        val e = m.engine.value; val s = e?.state?.value ?: EngineState(); val i = m.item.value
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
        ).addIf(Player.COMMAND_SEEK_TO_NEXT, m.next.value != null).addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, m.next.value != null).build()
        val about = MediaMetadata.Builder().setTitle(m.title.value).setArtist(i?.seriesName).setAlbumTitle(i?.episodeLabel).setArtworkUri(i?.let { App.model.client?.landscape(it, 600) }?.toUri()).build()
        val item = MediaItemData.Builder(i?.id ?: "video").setMediaItem(MediaItem.Builder().setMediaId(i?.id ?: "video").setMediaMetadata(about).build()).setMediaMetadata(about)
            .setDurationUs(if (s.duration > 0) (s.duration * 1e6).toLong() else C.TIME_UNSET).setIsSeekable(true).build()
        return State.Builder().setAvailableCommands(commands).setPlaylist(listOf(item)).setCurrentMediaItemIndex(0)
            .setPlayWhenReady(e != null && !s.paused, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (e == null) Player.STATE_IDLE else if (s.ended) Player.STATE_ENDED else if (s.loading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setContentPositionMs(((e?.now ?: 0.0) * 1000).toLong().let { if (e != null && !s.paused && !s.ended && !s.loading) PositionSupplier.getExtrapolating(it, s.speed) else PositionSupplier.getConstant(it) }).setPlaybackParameters(PlaybackParameters(s.speed))
            .setSeekBackIncrementMs(m.back * 1000L).setSeekForwardIncrementMs(m.forward * 1000L).build()
    }

    private fun done(what: () -> Unit): ListenableFuture<*> { what(); return Futures.immediateVoidFuture() }
    override fun handleSetPlayWhenReady(play: Boolean) = done { m.engine.value?.let { if (play) it.play() else it.pause() } }
    override fun handleSetPlaybackParameters(p: PlaybackParameters) = done { m.engine.value?.setSpeed(p.speed) }
    override fun handleSeek(index: Int, positionMs: Long, command: Int) = done {
        when (command) { Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> m.playNext(false); Player.COMMAND_SEEK_BACK -> m.jump(-m.back.toDouble()); Player.COMMAND_SEEK_FORWARD -> m.jump(m.forward.toDouble()); else -> m.seek(positionMs / 1000.0) }
    }
}

/** Keeps the sound playing when you leave the app with "Background audio" on, and shows Android's player notification. */
class PlaybackService : MediaSessionService() {
    override fun onCreate() { super.onCreate(); session?.let(::addSession) }
    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int { session?.let { if (!isSessionAdded(it)) addSession(it) }; return super.onStartCommand(intent, flags, startId) }
    override fun onGetSession(controller: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: android.content.Intent?) = stopSelf()
    companion object { var session: MediaSession? = null }
}
