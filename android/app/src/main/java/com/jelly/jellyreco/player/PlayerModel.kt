package com.jelly.jellyreco.player

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.res.ResourcesCompat
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One playback session: opens the title, picks its tracks, tells the server, and changes engines when it has to. */
class PlayerModel(private val context: Context, private val scope: CoroutineScope, private val request: Request) {
    sealed interface Request
    class OnServer(val item: String, val from: Double? = null, val audio: Int? = null, val subtitle: Int? = null, val source: String? = null) : Request
    class OnPhone(val uri: Uri, val backup: Boolean) : Request

    val engine = MutableStateFlow<Engine?>(null)
    val title = MutableStateFlow("")
    val above = MutableStateFlow<String?>(null)
    val chapters = MutableStateFlow<List<Pair<Double, String>>>(emptyList())
    val problem = MutableStateFlow<String?>(null)
    val picture = MutableStateFlow(Picture.Fit)
    /** Why the backup player is on, for Playback Info. */
    var reason: String? = null; private set

    private val memory = TrackMemory(context.getSharedPreferences("tracks", Context.MODE_PRIVATE))
    private var client: Jellyfin? = null
    private var item: Item? = null
    private var source: Source? = null
    private var media: Media? = null
    private var jobs: Job? = null
    private var opening: Job? = null
    private val user get() = App.model.client?.userId
    private val show: String get() = item?.let { it.seriesId ?: it.id } ?: (request as? OnPhone)?.let { "${it.uri}" } ?: ""

    fun start() {
        opening?.cancel()
        problem.value = null
        opening = scope.launch {
            try { media = prepare() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem.value = e.message ?: "The title can't be opened."; return@launch }
            use((request as? OnPhone)?.backup == true, media!!.start)
        }
    }

    private suspend fun prepare(): Media = when (val request = request) {
        is OnPhone -> {
            title.value = runCatching {
                context.contentResolver.query(request.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0).substringBeforeLast('.') else null }
            }.getOrNull() ?: "Video"
            Media(request.uri.toString())
        }
        is OnServer -> {
            val c = App.model.client ?: throw IllegalStateException("You're signed out.")
            client = c
            val i = c.item(request.item)
            val all = c.sources(request.item)
            val s = all.firstOrNull { it.id == request.source } ?: all.firstOrNull() ?: throw IllegalStateException("The server has no file for this title.")
            // The language settings may have been changed since signing in.
            App.model.refresh()
            item = i; source = s
            title.value = i.name
            above.value = listOfNotNull(i.seriesName, i.episodeLabel).joinToString(" · ").ifEmpty { null }
            chapters.value = i.chapters.orEmpty().map { it.start / 1e7 to (it.name ?: "") }
            val at = (i.userData?.position ?: 0) / 1e7
            val start = request.from ?: if (at > 0) maxOf(0.0, at - App.model.settings.resumeOffset) else 0.0
            Media(
                c.fileUrl(i.id, s), mapOf("Authorization" to c.authorization), start, s.streams,
                s.streams.filter { it.isSubtitle && it.isExternal == true && it.isTextSubtitleStream == true }.map { ExternalSubtitle(it, c.subtitleUrl(i.id, s, it)) },
            )
        }
    }

    private fun use(backup: Boolean, at: Double) {
        jobs?.cancel()
        engine.value?.release()
        val e = if (backup) MpvEngine(context) else Media3Engine(context, ResourcesCompat.getFont(context, R.font.inter)?.let { Typeface.create(it, 700, false) })
        engine.value = e
        e.setPicture(picture.value, null)
        val m = media!!
        e.open(Media(m.url, m.headers, at, m.streams, m.external))
        jobs = scope.launch {
            launch {
                // Only a file this engine can't play goes to the other one, and only that file stays there.
                val why = e.state.first { it.failure != null }.failure
                android.util.Log.w("JellyReco", "${e.name} can't play this: $why")
                if (!backup) { reason = why; use(true, e.state.value.position.takeIf { it > 0 } ?: at) } else problem.value = why
            }
            launch {
                e.state.first { it.audio.isNotEmpty() || it.subtitles.isNotEmpty() }
                tracks(e)
                // Subtitle files next to the film can turn up a moment later.
                val n = e.state.value.subtitles.size
                if (m.external.isNotEmpty() && n < m.external.size + m.streams.count { it.isSubtitle && it.isExternal != true }) {
                    e.state.first { it.subtitles.size > n }
                    if (!changed) tracks(e)
                }
            }
            if (client != null) launch { report(e) }
        }
    }

    private var changed = false

    /** The start tracks, by the rules all JellyReco apps share. */
    private fun tracks(e: Engine) {
        val st = e.state.value
        val streams = (st.audio + st.subtitles).mapIndexed { i, t -> if (source == null) t.stream.copy(index = i) else t.stream }
        val byIndex = (st.audio + st.subtitles).mapIndexed { i, t -> streams[i].index to t }.toMap()
        val config = App.model.user?.config
        val server = source?.let { TrackChoice.Tracks(it.audio, it.subtitle) } ?: TrackChoice.Tracks(
            TrackChoice.fileDefault(streams.filter { it.isAudio }, config),
            streams.firstOrNull { it.isSubtitle && it.isDefault == true }?.index ?: streams.firstOrNull { it.isSubtitle }?.index,
        )
        val got = TrackChoice.choose(streams, server, (request as? OnServer)?.let { TrackChoice.Tracks(it.audio, it.subtitle) } ?: TrackChoice.Tracks(), config, memory.picks(user, show, config))
        got.audio?.let(byIndex::get)?.let { if (it.id != st.audioId) e.selectAudio(it.id) }
        e.selectSubtitle(got.subtitle?.let(byIndex::get)?.id)
    }

    fun audio(t: Track) {
        changed = true
        engine.value?.selectAudio(t.id)
        memory.remember(user, show, App.model.user?.config, TrackChoice.Picks(audio = TrackChoice.Pick(t.stream)))
    }

    fun subtitle(t: Track?) {
        changed = true
        engine.value?.selectSubtitle(t?.id)
        memory.remember(user, show, App.model.user?.config, TrackChoice.Picks(subtitle = t?.let { TrackChoice.Pick(it.stream) } ?: TrackChoice.Pick(off = true)))
    }

    fun picture(mode: Picture) { picture.value = mode; engine.value?.setPicture(mode, null) }
    fun pinch(scale: Float) = engine.value?.setPicture(picture.value, scale)

    private suspend fun report(e: Engine) {
        val c = client ?: return
        val i = item ?: return
        val s = source ?: return
        val first = e.state.first { !it.loading && it.duration > 0 }
        c.report("", i.id, s.id, first.position, first.paused)
        while (true) {
            val paused = e.state.value.paused
            // Every 10 seconds, and at once when paused or resumed.
            kotlinx.coroutines.withTimeoutOrNull(10_000) { e.state.first { it.paused != paused } }
            e.state.value.let { c.report("/Progress", i.id, s.id, it.position, it.paused) }
            if (e.state.value.paused) e.state.first { !it.paused }
            delay(200)
        }
    }

    fun stop() {
        opening?.cancel(); jobs?.cancel()
        val e = engine.value ?: return
        val at = e.state.value
        engine.value = null
        e.release()
        val c = client; val i = item; val s = source
        // Told in the background, also when the player is already gone.
        if (c != null && i != null && s != null && at.duration > 0) App.model.scope.launch {
            c.report("/Stopped", i.id, s.id, if (at.ended) at.duration else at.position, false)
            // The pages behind it show the new place.
            App.model.watched(listOfNotNull(i.id, i.seriesId, i.seasonId))
        }
    }
}
