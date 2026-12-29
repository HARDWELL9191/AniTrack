package com.jelly.jellyreco.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.type.AssRenderType
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Google's Media3: the phone's video chip decodes, and the picture goes straight to the screen. Subtitles
 * are on their own see-through layers above the video, never drawn into it (that would turn HDR off).
 */
@OptIn(UnstableApi::class)
class Media3Engine(private val context: Context, font: Typeface?, private val options: EngineOptions = EngineOptions()) : Engine {
    override val name = "Media3"
    override val state = MutableStateFlow(EngineState())

    private val surface = SurfaceView(context)
    private val ass = AssHandler(AssRenderType.OVERLAY_OPEN_GL, AssHandlerConfig())
    private val styled = AssSubtitleView(context, ass)
    private val pictures = PictureSubtitles(context)
    private val subtitles = Subtitles(context, ass)
    @Volatile private var audioDelay = 0L
    @Volatile private var subtitleDelay = 0L
    /** Only for what libass can't show: closed captions and teletext. */
    private val text = SubtitleView(context).apply {
        setStyle(CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, font))
        setFractionalTextSize(0.058f)
        setBottomPaddingFraction(0.06f)
    }
    override val view = FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        clipChildren = true
        addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        addView(pictures, FrameLayout.LayoutParams(-1, -1))
        addView(styled, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        addView(text, FrameLayout.LayoutParams(-1, -1))
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) post(::fit) }
    }

    private val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false).setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
    val player: ExoPlayer = run {
        val parsers = PgsParser.Factory(subtitles.parsers)
        val standard = DefaultExtractorsFactory().setSubtitleParserFactory(parsers)
        val extractors = ExtractorsFactory {
            standard.createExtractors().map { e -> DolbyVision7Extractor(if (e is MatroskaExtractor) subtitles.matroska(parsers) else if (e is Mp4Extractor || e is FragmentedMp4Extractor) subtitles.Mp4Text(e) else e) }.toTypedArray()
        }
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
                val b = DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                if (options.stereo) b.setAudioProcessors(arrayOf(ChannelMixingAudioProcessor().apply { for (n in 1..8) putChannelMixingMatrix(stereo(n)) }))
                return object : ForwardingAudioSink(b.build()) {
                    // The picture follows the sound's clock: a clock that runs ahead makes the sound come later.
                    override fun getCurrentPositionUs(sourceEnded: Boolean) = super.getCurrentPositionUs(sourceEnded).let { if (it == AudioSink.CURRENT_POSITION_NOT_SET) it else it + audioDelay }
                }
            }
        }
            // The phone's own decoders first, FFmpeg only for sound the phone can't decode (TrueHD, DTS-HD…).
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // "Hardware decoding" off: Android's own software decoders before the chip's.
        if (!options.hardware) renderers.setMediaCodecSelector(MediaCodecSelector.PREFER_SOFTWARE)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http), extractors).setSubtitleParserFactory(parsers))
            .setRenderersFactory(TimedRenderers(ass, renderers) { subtitleDelay })
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1_000, 2_000).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekParameters(SeekParameters.EXACT)
            .build()
            .also { ass.init(it) }
    }

    private var media: Media? = null
    private var mode = Picture.Fit
    private var pinch: Float? = null
    private var videoFormat: Format? = null
    private var audioFormat: Format? = null
    private var videoDecoder = ""
    private var audioDecoder = ""
    private var dropped = 0
    private val main = Handler(Looper.getMainLooper())
    private var fast = true
    private val tick = object : Runnable {
        override fun run() {
            position()
            if (player.isPlaying) main.postDelayed(this, if (fast) 250 else 1_000)
        }
    }
    // Some decoders hang without ever saying so: the backup player gets its turn then.
    private val hang = HangWatch()
    private val watch = object : Runnable {
        override fun run() {
            position(); if (hang.hangs(android.os.SystemClock.elapsedRealtime() / 1000.0, state.value)) state.update { it.copy(loading = false, failure = "The decoder hangs") } else main.postDelayed(this, 2_000)
        }
    }

    init {
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) = position()
            override fun onIsPlayingChanged(playing: Boolean) { main.removeCallbacks(tick); if (playing) main.post(tick) }
            override fun onVideoSizeChanged(size: VideoSize) {
                state.update { it.copy(width = (size.width * size.pixelWidthHeightRatio).toInt(), height = size.height) }
                fit()
            }
            override fun onTracksChanged(tracks: Tracks) = tracksChanged(tracks)
            override fun onCues(group: CueGroup) {
                pictures.show(group.cues.filter { it.bitmap != null }, isHdr10())
                text.setCues(group.cues.filter { it.bitmap == null })
            }
            override fun onPlayerError(error: PlaybackException) {
                state.update { it.copy(loading = false, failure = error.cause?.message ?: error.errorCodeName) }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, a: Long, b: Long) { videoDecoder = name }
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, a: Long, b: Long) { audioDecoder = name }
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, r: DecoderReuseEvaluation?) { videoFormat = f }
            override fun onAudioInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, r: DecoderReuseEvaluation?) { audioFormat = f }
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, count: Int, elapsed: Long) { dropped += count }
        })
    }

    private fun position() {
        state.update {
            it.copy(
                loading = player.playbackState == Player.STATE_BUFFERING, paused = !player.playWhenReady, ended = player.playbackState == Player.STATE_ENDED,
                position = player.currentPosition / 1000.0, buffered = player.bufferedPosition / 1000.0,
                duration = player.duration.takeIf { d -> d != C.TIME_UNSET }?.let { d -> d / 1000.0 } ?: it.duration, speed = player.playbackParameters.speed,
            )
        }
    }

    private fun isHdr10() = videoFormat?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ||
        media?.streams?.firstOrNull { it.type == "Video" }?.videoRangeType?.let { it.startsWith("HDR10") || it.startsWith("DOVI") } == true

    override fun open(media: Media) {
        this.media = media
        http.setDefaultRequestProperties(media.headers)
        val subtitles = media.external.map { s ->
            MediaItem.SubtitleConfiguration.Builder(s.url.toUri())
                // What it really is gets read from the file itself.
                .setMimeType(if (PlaybackRules.pictures(s.stream.codec)) MimeTypes.APPLICATION_PGS else MimeTypes.TEXT_SSA)
                .setLanguage(s.stream.language).setLabel(s.stream.title).setId("${EXTERNAL + s.stream.index}").build()
        }
        player.setMediaItem(MediaItem.Builder().setUri(media.url).setSubtitleConfigurations(subtitles).build(), (media.start * 1000).toLong())
        // Nothing gets picked before the rules have seen the tracks.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        player.setPlaybackSpeed(options.speed); if (options.muted) player.volume = 0f
        player.prepare()
        player.play()
        main.removeCallbacks(watch); main.postDelayed(watch, 2_000)
    }

    private fun Format.key() = (id ?: "").substringAfter(':')

    private fun tracksChanged(tracks: Tracks) {
        if (tracks.isEmpty) return
        if (tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, true)) {
            return state.update { it.copy(loading = false, failure = "This phone can't decode the video") }
        }
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isNotEmpty() && audioGroups.none { it.isTrackSupported(0) }) {
            return state.update { it.copy(loading = false, failure = "This phone can't decode the sound") }
        }
        fun list(type: Int, kind: String): Pair<List<Track>, String?> {
            val groups = tracks.groups.filter { it.type == type && it.isTrackSupported(0, true) }
            var selected: String? = null
            val list = groups.mapIndexed { n, g ->
                val f = g.getTrackFormat(0)
                if (g.isSelected) selected = f.key()
                val s = stream(f, kind, n)
                val (title, detail) = describe(s, n + 1)
                Track(f.key(), s, title, detail)
            }
            return list to selected
        }
        val (audio, a) = list(C.TRACK_TYPE_AUDIO, "Audio")
        val (subs, s) = list(C.TRACK_TYPE_TEXT, "Subtitle")
        state.update { it.copy(audio = audio, subtitles = subs, audioId = a, subtitleId = s) }
    }

    /** The server's own entry for this track (Matroska numbers its tracks from 1, the server from 0). */
    private fun stream(f: Format, kind: String, n: Int): MediaStream {
        val number = f.key().toIntOrNull()
        val known = media?.streams?.filter { it.type == kind }.orEmpty()
        val match = if (number != null && number >= EXTERNAL) known.firstOrNull { it.index == number - EXTERNAL }
        else known.filter { it.isExternal != true }.let { own ->
            own.firstOrNull { it.index + 1 == number && TrackChoice.same(it.language, f.language) } ?: own.getOrNull(n)
        }
        return match ?: MediaStream(
            type = kind, index = number ?: n, language = f.language, title = f.label ?: f.labels.firstOrNull()?.value,
            codec = subtitles.codec(f.key())?.takeIf { it.isNotEmpty() } ?: (f.codecs ?: f.sampleMimeType)?.substringAfter('/')?.removePrefix("x-"),
            isDefault = f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, isForced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
        )
    }

    private fun select(type: Int, id: String?) {
        val b = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, id == null)
        player.currentTracks.groups.firstOrNull { it.type == type && it.getTrackFormat(0).key() == id }?.let { b.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0)) }
        player.trackSelectionParameters = b.build()
    }

    override fun selectAudio(id: String) = select(C.TRACK_TYPE_AUDIO, id)
    override fun selectSubtitle(id: String?) {
        // The old track's last picture goes at once.
        pictures.show(emptyList(), false)
        text.setCues(null)
        select(C.TRACK_TYPE_TEXT, id)
    }

    override val now get() = player.currentPosition / 1000.0
    override fun play() { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() }
    override fun pause() = player.pause()
    override fun seek(seconds: Double) = player.seekTo((seconds * 1000).toLong().coerceAtLeast(0))
    override fun setSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    override fun setTicking(fast: Boolean) { this.fast = fast; if (fast) position() }
    override fun setPicture(mode: Picture, pinch: Float?) { this.mode = mode; this.pinch = pinch; fit() }

    private var style = options.subtitles
    override fun setSubtitles(style: SubtitleStyle) { this.style = style; fit() }
    override fun setAudioDelay(seconds: Double) { audioDelay = (seconds * 1_000_000).toLong() }
    override fun setSubtitleDelay(seconds: Double) { subtitleDelay = (seconds * 1_000_000).toLong() }

    /**
     * The surface keeps the size it has in Fit and is scaled from there, so Fill and pinching cost nothing.
     * Subtitles are scaled with it, so signs stay on their place in the picture; dialogue is made smaller by as much (SubtitleScript).
     */
    private fun fit() {
        val w = view.width.toFloat(); val h = view.height.toFloat()
        val vw = state.value.width.toFloat(); val vh = state.value.height.toFloat()
        if (w <= 0 || h <= 0 || vw <= 0 || vh <= 0) return
        val f = Fitted(w, h, vw, vh, mode); val p = pinch
        val base = if (mode == Picture.Fill) f.fill else 1f; val scale = (base * (p ?: 1f)).coerceIn(1f, f.fill * 1.25f)
        val stretch = mode == Picture.Stretch && p == null; val x = if (stretch) w / f.width else scale; val y = if (stretch) h / f.height else scale
        fun size(v: View, width: Float, height: Float) { val l = v.layoutParams as FrameLayout.LayoutParams; val a = Math.round(width); val b = Math.round(height); if (l.width != a || l.height != b) { l.width = a; l.height = b; v.layoutParams = l } }
        size(surface, f.width, f.height); surface.scaleX = x; surface.scaleY = y
        size(styled, f.width, f.height); styled.scaleX = x; styled.scaleY = y
        subtitles.look(style, f); pictures.look(style, f, x, y)
    }

    override fun info() = buildList {
        add("Renderer" to "Media3 ${androidx.media3.common.MediaLibraryInfo.VERSION}")
        videoFormat?.let { f ->
            add("Video" to listOfNotNull(f.sampleMimeType?.substringAfter('/')?.uppercase(), "${f.width}×${f.height}", f.frameRate.takeIf { it > 0 }?.let { "%.3f fps".format(it) }).joinToString(" · "))
            add("Colours" to when (f.colorInfo?.colorTransfer) { C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"; C.COLOR_TRANSFER_HLG -> "HLG"; else -> "SDR" })
        }
        add("Video decoder" to videoDecoder)
        audioFormat?.let { f -> add("Sound" to listOfNotNull(f.sampleMimeType?.substringAfter('/')?.uppercase(), f.channelCount.takeIf { it > 0 }?.let { "$it channels" }).joinToString(" · ")) }
        add("Sound decoder" to audioDecoder.ifEmpty { "FFmpeg" })
        add("Dropped frames" to "$dropped")
    }

    override fun release() {
        main.removeCallbacksAndMessages(null)
        player.release()
        ass.release()
    }

    private companion object {
        const val EXTERNAL = 1000
        /** Front left and right as they are, the middle on both sides, the back ones on their own side; no bass channel, as in the usual downmix. */
        fun stereo(n: Int): ChannelMixingMatrix {
            val m = 0.7071f
            val left = when (n) { 1 -> listOf(1f); 2 -> listOf(1f, 0f); 3 -> listOf(1f, 0f, m); 4 -> listOf(1f, 0f, m, 0f); 5 -> listOf(1f, 0f, m, m, 0f); 6 -> listOf(1f, 0f, m, 0f, m, 0f); 7 -> listOf(1f, 0f, m, 0f, m, 0f, 0.5f); else -> listOf(1f, 0f, m, 0f, m, 0f, m, 0f) }
            val right = when (n) { 1 -> listOf(1f); 2 -> listOf(0f, 1f); 3 -> listOf(0f, 1f, m); 4 -> listOf(0f, 1f, 0f, m); 5 -> listOf(0f, 1f, m, 0f, m); 6 -> listOf(0f, 1f, m, 0f, 0f, m); 7 -> listOf(0f, 1f, m, 0f, 0f, m, 0.5f); else -> listOf(0f, 1f, m, 0f, 0f, m, 0f, m) }
            val loud = maxOf(1f, left.sum(), right.sum())   // never clips
            return ChannelMixingMatrix(n, 2, FloatArray(n * 2) { (if (it % 2 == 0) left else right)[it / 2] / loud })
        }
    }
}
