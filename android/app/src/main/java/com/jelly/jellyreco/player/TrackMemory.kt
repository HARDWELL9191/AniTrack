package com.jelly.jellyreco.player

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What you picked by hand, per account and show (or film), kept on this phone. A pick stops counting once
 * you change the language settings it was made under. (Same as the iPhone's TrackMemory.)
 */
class TrackMemory(private val store: SharedPreferences) {
    @Serializable
    private data class Entry(
        val title: String, val audio: TrackChoice.Pick? = null, val audioUnder: String? = null,
        val subtitle: TrackChoice.Pick? = null, val subtitleUnder: String? = null,
    )

    private fun key(user: String) = "trackPicks.$user"
    private fun read(user: String): List<Entry> =
        store.getString(key(user), null)?.let { runCatching { Json.decodeFromString<List<Entry>>(it) }.getOrNull() } ?: emptyList()

    private fun audioUnder(c: UserConfiguration?) = "${c?.audioLanguagePreference ?: ""}|${c?.playDefaultAudioTrack ?: true}"
    private fun subtitleUnder(c: UserConfiguration?) = "${c?.subtitleLanguagePreference ?: ""}|${c?.subtitleMode ?: ""}"

    fun picks(user: String?, title: String, config: UserConfiguration?): TrackChoice.Picks {
        val entry = user?.let(::read)?.firstOrNull { it.title == title } ?: return TrackChoice.Picks()
        return TrackChoice.Picks(
            entry.audio.takeIf { config?.rememberAudioSelections != false && entry.audioUnder == audioUnder(config) },
            entry.subtitle.takeIf { config?.rememberSubtitleSelections != false && entry.subtitleUnder == subtitleUnder(config) },
        )
    }

    fun remember(user: String?, title: String, config: UserConfiguration?, picks: TrackChoice.Picks) {
        if (user == null || picks == TrackChoice.Picks()) return
        val all = read(user)
        var entry = all.firstOrNull { it.title == title } ?: Entry(title)
        picks.audio?.let { entry = entry.copy(audio = it, audioUnder = audioUnder(config)) }
        picks.subtitle?.let { entry = entry.copy(subtitle = it, subtitleUnder = subtitleUnder(config)) }
        store.edit { putString(key(user), Json.encodeToString((listOf(entry) + all.filter { it.title != title }).take(300))) }
    }
}
