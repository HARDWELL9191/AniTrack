package com.jelly.jellyreco.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** The backup: mpv, only for files Media3 can't play. HDR films are shown in normal colours here. */
class MpvEngine(private val context: Context) : Engine, SurfaceHolder.Callback, MPVLib.EventObserver, MPVLib.LogObserver {
    override val name = "mpv"
    override val state = MutableStateFlow(EngineState())
    override val view = SurfaceView(context)

    private val main = Handler(Looper.getMainLooper())
    private var waiting: Media? = null
    private var media: Media? = null
    private var surfaceThere = false
    private var released = false
    private var audioManager = context.getSystemService(android.media.AudioManager::class.java)
    private val focus = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                android.media.AudioManager.AUDIOFOCUS_GAIN -> if (resumeAfterCall) { resumeAfterCall = false; play() }
                android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (!state.value.paused) { resumeAfterCall = true; paused(true) }
                android.media.AudioManager.AUDIOFOCUS_LOSS -> paused(true)
            }
        }.build()
    private var resumeAfterCall = false
    private val unplugged = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) = pause()
    }

    init {
        val config = File(context.filesDir, "mpv").apply { mkdirs() }
        MPVLib.create(context.applicationContext)
        for ((k, v) in listOf(
            "config" to "no", "config-dir" to config.path, "gpu-shader-cache-dir" to context.cacheDir.path, "icc-cache-dir" to context.cacheDir.path,
            "vo" to "gpu-next", "gpu-context" to "android", "opengl-es" to "yes",
            // The video chip where it can, software for the rest (10-bit H.264 for example).
            "hwdec" to "mediacodec,mediacodec-copy", "hwdec-codecs" to "all",
            "ao" to "audiotrack,opensles", "audio-client-name" to "JellyReco",
            "tls-verify" to "yes", "cache" to "yes", "demuxer-max-bytes" to "96MiB", "demuxer-max-back-bytes" to "32MiB",
            "keep-open" to "yes", "idle" to "yes", "force-window" to "no", "save-position-on-quit" to "no", "ytdl" to "no",
            "sub-bold" to "yes", "sub-color" to "#FFFFFF", "sub-outline-size" to "3", "sub-use-margins" to "yes",
            "sub-shadow-offset" to "1", "sub-font-size" to "52", "demuxer-readahead-secs" to "30", "network-timeout" to "30",
            // As on the iPhone: subtitles on HDR video are white, not grey.
            "sub-hdr-peak" to "sdr", "image-subs-hdr-peak" to "sdr",
            "audio-file-auto" to "no", "sub-auto" to "no", "sid" to "no", "input-default-bindings" to "no", "osc" to "no",
        )) MPVLib.setOptionString(k, v)
        cacert()?.let { MPVLib.setOptionString("tls-ca-file", it) }
        // Test builds only: everything the player does, to find out why something got stuck.
        if (com.jelly.jellyreco.BuildConfig.DEBUG) MPVLib.setOptionString("msg-level", "all=info,cplayer=v,vo=v,ao=v,vd=v")
        MPVLib.init()
        MPVLib.addObserver(this); MPVLib.addLogObserver(this)
        for (p in listOf("time-pos", "duration", "demuxer-cache-time", "speed")) MPVLib.observeProperty(p, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
        for (p in listOf("pause", "paused-for-cache", "eof-reached", "seeking")) MPVLib.observeProperty(p, MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        for (p in listOf("track-list/count", "video-params/dw", "video-params/dh")) MPVLib.observeProperty(p, MPVLib.MpvFormat.MPV_FORMAT_INT64)
        for (p in listOf("aid", "sid")) MPVLib.observeProperty(p, MPVLib.MpvFormat.MPV_FORMAT_STRING)
        view.holder.addCallback(this)
        context.registerReceiver(unplugged, android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    /** The certificates this phone trusts (the system's and your own), as the one file mpv can read. */
    private fun cacert(): String? = runCatching {
        val file = File(context.cacheDir, "trusted.pem")
        val store = java.security.KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        file.bufferedWriter().use { out ->
            for (alias in store.aliases()) {
                val c = store.getCertificate(alias) ?: continue
                out.write("-----BEGIN CERTIFICATE-----\n" + android.util.Base64.encodeToString(c.encoded, android.util.Base64.DEFAULT) + "-----END CERTIFICATE-----\n")
            }
        }
        file.path
    }.getOrNull()

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (released) return
        surfaceThere = true
        MPVLib.attachSurface(holder.surface)
        MPVLib.setOptionString("force-window", "yes")
        waiting?.let { waiting = null; load(it) } ?: MPVLib.setPropertyString("vo", "gpu-next")
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!released) MPVLib.setPropertyString("android-surface-size", "${width}x$height")
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceThere = false
        if (released) return
        MPVLib.setPropertyString("vo", "null")
        MPVLib.setPropertyString("force-window", "no")
        MPVLib.detachSurface()
    }

    override fun open(media: Media) { this.media = media; if (surfaceThere) load(media) else waiting = media }

    private fun load(m: Media) {
        // One entry per header, whatever characters are in it.
        MPVLib.command(arrayOf("change-list", "http-header-fields", "clr", ""))
        m.headers.forEach { (k, v) -> MPVLib.command(arrayOf("change-list", "http-header-fields", "append", "$k: $v")) }
        MPVLib.setPropertyString("start", if (m.start > 0) "+${m.start}" else "none")
        val url = if (m.url.startsWith("content://")) {
            val fd = context.contentResolver.openFileDescriptor(android.net.Uri.parse(m.url), "r")?.detachFd()
                ?: return state.update { it.copy(loading = false, failure = "The file can't be opened") }
            "fdclose://$fd"
        } else m.url
        MPVLib.command(arrayOf("loadfile", url))
        audioManager.requestAudioFocus(focus)
    }

    /** Its warnings and errors, without sign-in tokens from addresses. */
    override fun logMessage(prefix: String, level: Int, text: String) {
        if (level <= 30 || com.jelly.jellyreco.BuildConfig.DEBUG) android.util.Log.println(if (level <= 30) android.util.Log.WARN else android.util.Log.INFO, "JellyReco", "mpv $prefix: " + text.trim().replace(Regex("(?i)(api_?key|token)=[^&\\s]+"), "$1=…"))
    }
    override fun event(eventId: Int) {
        main.post {
            if (released) return@post
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    media?.external?.forEach { MPVLib.command(arrayOf("sub-add", it.url, "auto", it.stream.title ?: "", it.stream.language ?: "")) }
                    started = true
                    tracks()
                }
                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> if (!started) state.update { it.copy(loading = false, failure = "This file can't be played") }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> state.update { it.copy(loading = false) }
            }
        }
    }
    private var started = false

    override fun eventProperty(property: String) {}
    override fun eventProperty(property: String, value: Double) = change(property) {
        when (property) { "time-pos" -> it.copy(position = value); "duration" -> it.copy(duration = value); "speed" -> it.copy(speed = value.toFloat()); else -> it.copy(buffered = value) }
    }
    override fun eventProperty(property: String, value: Boolean) = change(property) {
        when (property) { "pause" -> it.copy(paused = value); "eof-reached" -> it.copy(ended = value); else -> it.copy(loading = value) }
    }
    override fun eventProperty(property: String, value: Long) {
        if (property == "track-list/count") main.post { if (!released) tracks() }
        else change(property) { if (property.endsWith("dw")) it.copy(width = value.toInt()) else it.copy(height = value.toInt()) }
    }
    override fun eventProperty(property: String, value: String) = change(property) {
        val v = value.takeIf { it != "no" && it != "auto" }
        if (property == "aid") it.copy(audioId = v) else it.copy(subtitleId = v)
    }
    private var lastTime = 0L
    private fun change(property: String, how: (EngineState) -> EngineState) {
        // mpv reports the time with every frame; the controls need it four times a second, hidden ones once.
        if (property == "time-pos" || property == "demuxer-cache-time") {
            val now = android.os.SystemClock.elapsedRealtime()
            if (property == "time-pos") { if (now - lastTime < if (fast) 240 else 990) return; lastTime = now }
        }
        state.update(how)
    }

    private fun tracks() {
        val n = MPVLib.getPropertyInt("track-list/count") ?: 0
        val audio = ArrayList<Track>(); val subs = ArrayList<Track>()
        val external = media?.external.orEmpty().iterator()
        for (i in 0 until n) {
            fun p(k: String) = MPVLib.getPropertyString("track-list/$i/$k")
            val kind = when (p("type")) { "audio" -> "Audio"; "sub" -> "Subtitle"; else -> continue }
            val index = p("ff-index")?.toIntOrNull()
            val known = if (p("external") == "yes") { if (external.hasNext()) external.next().stream else null }
            else media?.streams?.firstOrNull { it.type == kind && it.isExternal != true && it.index == index }
            val list = if (kind == "Audio") audio else subs
            val s = known ?: MediaStream(kind, index ?: i, p("codec"), p("lang"), p("title"), isDefault = p("default") == "yes", isForced = p("forced") == "yes")
            val (title, detail) = describe(s, list.size + 1)
            list += Track(p("id") ?: continue, s, title, detail)
        }
        state.update { it.copy(audio = audio, subtitles = subs) }
    }

    private fun paused(on: Boolean) = MPVLib.setPropertyBoolean("pause", on)
    override fun play() { audioManager.requestAudioFocus(focus); if (state.value.ended) seek(0.0); paused(false) }
    override fun pause() { resumeAfterCall = false; paused(true) }
    override fun seek(seconds: Double) { MPVLib.command(arrayOf("seek", "$seconds", "absolute+exact")); state.update { it.copy(position = seconds) } }
    override fun setSpeed(speed: Float) = MPVLib.setPropertyDouble("speed", speed.toDouble())
    override fun selectAudio(id: String) = MPVLib.setPropertyString("aid", id)
    override fun selectSubtitle(id: String?) = MPVLib.setPropertyString("sid", id ?: "no")
    override fun setPicture(mode: Picture, pinch: Float?) {
        MPVLib.setPropertyString("keepaspect", if (mode == Picture.Stretch && pinch == null) "no" else "yes")
        MPVLib.setPropertyDouble("panscan", if (mode == Picture.Fill) 1.0 else 0.0)
        MPVLib.setPropertyDouble("video-zoom", pinch?.let { kotlin.math.log2(it.coerceIn(0.8f, 1.6f)).toDouble() } ?: 0.0)
    }
    private var fast = true
    override fun setTicking(fast: Boolean) { this.fast = fast }

    override fun info() = buildList {
        fun p(k: String) = MPVLib.getPropertyString(k)
        add("Player" to (p("mpv-version") ?: "mpv") + " (backup)")
        add("Video" to listOfNotNull(p("video-codec"), "${state.value.width}×${state.value.height}", p("container-fps")?.toDoubleOrNull()?.let { "%.3f fps".format(it) }).joinToString(" · "))
        add("Colours" to when (p("video-params/gamma")) { "pq" -> "HDR10 (PQ), shown as SDR"; "hlg" -> "HLG, shown as SDR"; else -> "SDR" })
        add("Video decoder" to when (val h = p("hwdec-current")) { null, "", "no" -> "FFmpeg (software)"; else -> h })
        add("Sound" to listOfNotNull(p("audio-codec-name")?.uppercase(), p("audio-params/channel-count")?.let { "$it channels" }).joinToString(" · "))
        add("Dropped frames" to (p("frame-drop-count") ?: "0"))
    }

    override fun release() {
        if (released) return
        released = true
        main.removeCallbacksAndMessages(null)
        MPVLib.removeObserver(this); MPVLib.removeLogObserver(this)
        context.unregisterReceiver(unplugged)
        audioManager.abandonAudioFocusRequest(focus)
        view.holder.removeCallback(this)
        // Shutting mpv down waits for its decoders: not on the screen's thread.
        MPVLib.setPropertyString("vo", "null")
        if (surfaceThere) MPVLib.detachSurface()
        MPVLib.destroy()
    }
}
