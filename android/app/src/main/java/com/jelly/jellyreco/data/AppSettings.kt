package com.jelly.jellyreco.data

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Every setting under the iPhone app's own names and with its defaults (AppSettings.swift). */
class AppSettings(private val store: SharedPreferences) {
    private inner class Saved<T>(val default: T, val read: (String) -> T?, val write: SharedPreferences.Editor.(String, T) -> Unit) {
        operator fun provideDelegate(self: AppSettings, p: KProperty<*>): ReadWriteProperty<AppSettings, T> {
            // A value of another type (from an older version) counts as not set.
            fun saved(): T = if (store.contains(p.name)) runCatching { read(p.name) }.getOrNull() ?: default else default
            var state by mutableStateOf(saved())
            reload[p.name] = { state = saved() }; kinds[p.name] = default
            return object : ReadWriteProperty<AppSettings, T> {
                override fun getValue(thisRef: AppSettings, property: KProperty<*>) = state
                override fun setValue(thisRef: AppSettings, property: KProperty<*>, value: T) {
                    state = value
                    store.edit { write(property.name, value) }
                    if (property.name !in LOCAL) onChange?.invoke(property.name)
                }
            }
        }
    }

    private val reload = HashMap<String, () -> Unit>()
    private val kinds = HashMap<String, Any?>()

    // Sync with the server

    /** After a synced setting was changed here; not for what came from the server. */
    var onChange: ((String) -> Unit)? = null

    /** Everything set on this phone, for this app's own record on the server. */
    fun export(): JsonObject = JsonObject(store.all.filterKeys { it in kinds && it !in LOCAL }.mapNotNull { (k, v) -> when (v) { is Boolean -> k to JsonPrimitive(v); is Number -> k to JsonPrimitive(v); is String -> k to JsonPrimitive(v); else -> null } }.toMap())

    /** The few that count on every device, in the iPhone's own form. An unset one, and an empty client ID, is never sent. */
    fun shared(): Map<String, JsonElement> = buildMap {
        for (k in SHARED) if (store.contains(k)) when (val v = store.all[k]) { is Boolean -> put(k, JsonPrimitive(v)); is String -> if (v.isNotEmpty() || k != "anilistClientId") put(k, JsonPrimitive(v)) }
        if (learnFromLibrary.isNotEmpty()) put("learnFromLibrary", JsonPrimitive(learnFromLibrary == "yes"))
    }

    /** From the server: this app's own record, then the shared ones from the iPhone's. A value of the wrong kind is left out. */
    fun import(own: JsonObject?, phone: JsonObject?) {
        val all = own.orEmpty().filterKeys { it in kinds && it !in LOCAL } + phone.orEmpty().filterKeys { it in SHARED } +
            ((phone?.get("learnFromLibrary") as? JsonPrimitive)?.booleanOrNull?.let { mapOf("learnFromLibrary" to JsonPrimitive(if (it) "yes" else "no")) }.orEmpty())
        store.edit {
            for ((k, x) in all) {
                val v = x as? JsonPrimitive ?: continue
                when (kinds[k]) {
                    is Boolean -> v.booleanOrNull?.takeIf { !v.isString }?.let { putBoolean(k, it) }; is Int -> v.intOrNull?.let { putInt(k, it) }; is Float -> v.floatOrNull?.let { putFloat(k, it) }
                    else -> if (v.isString && !(k == "anilistClientId" && v.content.isEmpty())) putString(k, v.content)
                }
            }
        }
        all.keys.forEach { reload[it]?.invoke() }
    }
    /** Jellyfin's own account setting; not a change made here. */
    fun fromAccount(autoPlay: Boolean) { if (autoPlay != autoPlayNext) { store.edit { putBoolean("autoPlayNext", autoPlay) }; reload["autoPlayNext"]?.invoke() } }

    private fun flag(d: Boolean) = Saved(d, { store.getBoolean(it, d) }, { k, v -> putBoolean(k, v) })
    private fun number(d: Int) = Saved(d, { store.getInt(it, d) }, { k, v -> putInt(k, v) })
    private fun decimal(d: Float) = Saved(d, { store.getFloat(it, d) }, { k, v -> putFloat(k, v) })
    private fun text(d: String) = Saved(d, { store.getString(it, d) }, { k, v -> putString(k, v) })
    private fun choice(d: String, vararg allowed: String) = Saved(d, { store.getString(it, d)?.takeIf(allowed::contains) }, { k, v -> putString(k, v) })
    private fun <T> json(d: T, s: KSerializer<T>) = Saved(d, { k -> store.getString(k, null)?.let { AppJson.decodeFromString(s, it) } }, { k, v -> putString(k, AppJson.encodeToString(s, v)) })

    // Display
    var appearance by choice("system", "system", "light", "dark")
    var showPosterLabels by flag(true)
    var showRatingBadges by flag(true)
    var hideSpoilers by flag(false)
    var showProgressIndicator by flag(true)
    var showUnplayedIndicator by flag(true)
    var showPlayedIndicator by flag(true)
    var showFavoriteIndicator by flag(true)

    // Home. 0 days = no limit.
    var nextUpRewatching by flag(false)
    var nextUpMaxDays by number(365)

    // Libraries
    var libraryLayout by choice("grid", "grid", "list")
    var libraryPosterStyle by choice("portrait", "portrait", "landscape")
    var gridColumns by number(3)
    var rememberLayoutPerLibrary by flag(false)
    var showLetterPicker by flag(true)
    var showRandomButton by flag(true)
    var layoutOverrides by json(emptyMap(), MapSerializer(String.serializer(), String.serializer()))

    // Player
    var hardwareDecoding by flag(true)
    var resumeOffset by number(3)
    var jumpBackward by number(10)
    var jumpForward by number(10)
    var defaultSpeed by decimal(1f)
    var autoPlayNext by flag(true)
    var creditsCountdown by number(30)
    /** Episodes, 0 = off. */
    var stillWatchingAfter by number(0)
    var segmentActions by json(SEGMENTS, MapSerializer(String.serializer(), String.serializer()))
    var onlineSkipDatabase by flag(true)
    var defaultAspect by choice("fit", "fit", "fill", "stretch")
    var timestampStyle by choice("remaining", "remaining", "total")
    var showChaptersOnSlider by flag(true)
    var trickplayPreviews by flag(true)
    var startInLandscape by flag(true)
    var pipAutomatically by flag(true)
    var backgroundAudio by flag(false)
    var stereoDownmix by flag(false)
    var transcodeFallback by flag(true)

    // Subtitles
    var subtitleSize by decimal(1f)
    var subtitleColor by choice("white", "white", "yellow", "cyan", "green")
    var subtitleBackground by choice("outline", "outline", "shadow", "box")
    var subtitleBold by flag(true)
    var subtitlePosition by number(100)
    var subtitleASSMode by choice("scale", "no", "scale", "force", "forcefonts", "strip")
    var subtitleOutlineSize by decimal(3f)

    // For You
    var useOnDeviceAI by flag(true)
    var recoSource by text("")
    var dismissedPicks by json(emptyList(), ListSerializer(String.serializer()))
    var includeWatchingAsLiked by flag(true)
    /** "" = not chosen: then only for the server's administrator. */
    var learnFromLibrary by choice("", "", "yes", "no")
    var anilistMarkFinished by flag(true)
    var anilistClientId by text("")
    var anilistHideChinese by flag(true)
    var anilistIncludeUnreleased by flag(false)
    var anilistTitleLanguage by choice("", "", "english", "romaji", "native")

    /** The iPhone's "Lock with Face ID". */
    var requireUnlock by flag(false)

    fun segmentAction(type: String) = (SEGMENTS + segmentActions)[type]?.takeIf { it in ACTIONS } ?: "none"

    fun layout(library: String) = layoutOverrides[library]?.takeIf { rememberLayoutPerLibrary && it in setOf("grid", "list") } ?: libraryLayout
    fun setLayout(layout: String, library: String) {
        if (rememberLayoutPerLibrary) layoutOverrides = layoutOverrides + (library to layout) else libraryLayout = layout
    }

    fun resetPlayer() {
        store.edit { PLAYER.forEach(::remove) }
        PLAYER.forEach { reload[it]?.invoke() }
        onChange?.invoke("player")
    }

    companion object {
        /** Belong to this phone or this account, not to the synced settings. */
        private val LOCAL = setOf("dismissedPicks", "requireUnlock")
        /** Written into the iPhone's record too, as the PC app does. */
        private val SHARED = setOf("useOnDeviceAI", "recoSource", "includeWatchingAsLiked", "anilistMarkFinished", "anilistClientId", "anilistHideChinese", "anilistIncludeUnreleased", "anilistTitleLanguage")
        val ACTIONS = setOf("ask", "skip", "skipOnce", "none")
        val SEGMENTS = mapOf("Intro" to "ask", "Recap" to "ask", "Outro" to "ask", "Preview" to "ask", "Commercial" to "skip")
        val SEGMENT_NAMES = listOf("Intro" to "Intro", "Recap" to "Recap", "Outro" to "Credits", "Preview" to "Preview", "Commercial" to "Ads")
        /** What "Reset player settings" resets on the iPhone. */
        private val PLAYER = listOf(
            "hardwareDecoding", "resumeOffset", "jumpBackward", "jumpForward", "defaultSpeed", "autoPlayNext", "creditsCountdown", "stillWatchingAfter",
            "timestampStyle", "showChaptersOnSlider", "trickplayPreviews", "startInLandscape", "pipAutomatically", "backgroundAudio", "subtitleSize",
            "subtitleColor", "subtitleBackground", "subtitleBold", "subtitlePosition", "stereoDownmix", "segmentActions", "defaultAspect",
            "subtitleASSMode", "subtitleOutlineSize", "onlineSkipDatabase",
        )
    }
}
