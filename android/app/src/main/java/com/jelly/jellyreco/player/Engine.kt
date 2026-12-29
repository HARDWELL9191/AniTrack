package com.jelly.jellyreco.player

import android.view.View
import kotlinx.coroutines.flow.StateFlow

/** A track in the menus. `id` belongs to the engine; `stream` is what the track rules see. */
data class Track(val id: String, val stream: MediaStream, val title: String, val detail: String)

enum class Picture { Fit, Fill, Stretch }

data class EngineState(
    val loading: Boolean = true,
    val paused: Boolean = false,
    val ended: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val buffered: Double = 0.0,
    val speed: Float = 1f,
    val audio: List<Track> = emptyList(),
    val subtitles: List<Track> = emptyList(),
    val audioId: String? = null,
    val subtitleId: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    /** Set when this engine can't play the file: the next one gets it. */
    val failure: String? = null,
)

class ExternalSubtitle(val stream: MediaStream, val url: String)

/** What to play. Server titles bring the tracks as Jellyfin knows them. */
class Media(
    val url: String, val headers: Map<String, String> = emptyMap(), val start: Double = 0.0,
    val streams: List<MediaStream> = emptyList(), val external: List<ExternalSubtitle> = emptyList(),
)

/** Settings that count from the start of a file. */
class EngineOptions(val hardware: Boolean = true, val stereo: Boolean = false, val speed: Float = 1f, val subtitles: SubtitleStyle = SubtitleStyle(), val muted: Boolean = false)

/** One way to play a file. Media3 comes first, mpv only for files Media3 can't play. */
interface Engine {
    val name: String
    val view: View
    val state: StateFlow<EngineState>
    /** Where it is right now; the state only follows every so often. */
    val now: Double get() = state.value.position
    fun open(media: Media)
    fun play()
    fun pause()
    fun seek(seconds: Double)
    fun setSpeed(speed: Float)
    fun selectAudio(id: String)
    fun selectSubtitle(id: String?)
    fun setPicture(mode: Picture, pinch: Float?)
    fun setSubtitles(style: SubtitleStyle)
    /** Seconds; later is more than 0. */
    fun setAudioDelay(seconds: Double)
    fun setSubtitleDelay(seconds: Double)
    /** How often the position is read: quickly only while the controls are up. */
    fun setTicking(fast: Boolean)
    /** Lines for Playback Info. */
    fun info(): List<Pair<String, String>>
    fun release()
}

internal fun describe(s: MediaStream, n: Int): Pair<String, String> {
    val language = s.language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
        java.util.Locale.forLanguageTag(code.take(3)).getDisplayLanguage(java.util.Locale.ENGLISH).takeIf { it.isNotBlank() } ?: code
    }
    val title = language ?: s.title ?: "Track $n"
    val detail = listOfNotNull(s.title?.takeIf { it != title }, s.codec?.uppercase(), "Forced".takeIf { s.isForced == true && "forced" !in (s.title ?: "").lowercase() })
    return title to detail.joinToString(" · ")
}
