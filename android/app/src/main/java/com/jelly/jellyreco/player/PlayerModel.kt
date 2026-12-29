package com.jelly.jellyreco.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.res.ResourcesCompat
import com.jelly.jellyreco.App
import com.jelly.jellyreco.R
import com.jelly.jellyreco.anilist.AnimeLibrary
import com.jelly.jellyreco.data.AppSettings
import com.jelly.jellyreco.data.Http
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Report
import com.jelly.jellyreco.data.ServerProblem
import com.jelly.jellyreco.data.Source
import com.jelly.jellyreco.data.Trickplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException

fun AppSettings.subtitleStyle() = SubtitleStyle(subtitleSize, subtitleBold, subtitleColor, subtitleBackground, subtitleOutlineSize, subtitlePosition, subtitleASSMode)

/**
 * One playback session (the iPhone's PlaybackController): opens the file, picks its tracks, tells the server, skips, goes on to the next
 * episode, and changes players when it has to: Media3, then mpv, then converted by the server if that's allowed.
 */
class PlayerModel(private val context: Context, private val scope: CoroutineScope, private val request: Request, private val settings: AppSettings = App.model.settings) {
    sealed interface Request
    class OnServer(val item: String, val from: Double? = null, val audio: Int? = null, val subtitle: Int? = null, val source: String? = null) : Request
    class OnPhone(val uri: Uri, val backup: Boolean) : Request
    class ChapterAt(val start: Double, val name: String, val image: String?)

    val engine = MutableStateFlow<Engine?>(null)
    val item = MutableStateFlow<Item?>(null)
    val title = MutableStateFlow("")
    val above = MutableStateFlow<String?>(null)
    val chapters = MutableStateFlow<List<ChapterAt>>(emptyList())
    val problem = MutableStateFlow<String?>(null)
    val picture = MutableStateFlow(when (settings.defaultAspect) { "fill" -> Picture.Fill; "stretch" -> Picture.Stretch; else -> Picture.Fit })
    /** The episode before this one, across seasons; null on the very first. */
    val previous = MutableStateFlow<Item?>(null)
    val next = MutableStateFlow<Item?>(null)
    val segment = MutableStateFlow<Segment?>(null)
    val countdown = MutableStateFlow<Int?>(null)
    val asking = MutableStateFlow(false)
    val audioDelay = MutableStateFlow(0.0)
    val subtitleDelay = MutableStateFlow(0.0)
    val converted = MutableStateFlow(false)
    /** While the server converts, its tracks: the stream itself carries only the one it was asked for. */
    val serverAudio = MutableStateFlow<Pair<List<MediaStream>, Int?>?>(null)
    val sheets = MutableStateFlow<Sheets?>(null)
    /** What went wrong on the way, for Playback info. */
    val messages = MutableStateFlow<List<String>>(emptyList())
    val source = MutableStateFlow<Source?>(null)

    private val memory = TrackMemory(context.getSharedPreferences("tracks", Context.MODE_PRIVATE))
    private val skipper = Skipper(object : Skipper.Setting {
        override fun action(type: String) = settings.segmentAction(type)
        override val autoPlay get() = settings.autoPlayNext; override val countdown get() = settings.creditsCountdown; override val stillWatchingAfter get() = settings.stillWatchingAfter
    })
    private val client: Jellyfin? = App.model.client
    private var queue = emptyList<Item>()
    private var session: String? = null
    private var jobs: Job? = null; private var opening: Job? = null; private var extras: Job? = null
    private var turn = 0
    private var stopped = false
    // What was asked for on the title's page; gone with the next episode.
    private var audioAsked = (request as? OnServer)?.audio; private var subtitleAsked = (request as? OnServer)?.subtitle; private var sourceAsked = (request as? OnServer)?.source; private var askedOnPage = audioAsked != null || subtitleAsked != null
    private var start = TrackChoice.Tracks()
    private var openedAt = 0.0; private var hasPlayed = false; private var tracksSet = false; private var triedConverting = false
    private val watched = LinkedHashSet<String>()
    private var fast = true
    /** Goes up when the position jumps, for the lock screen. */
    val jumped = MutableStateFlow(0)
    private val user get() = client?.userId
    private val config get() = App.model.user?.config
    private val show get() = item.value?.let { it.seriesId ?: it.id } ?: (request as? OnPhone)?.let { "${it.uri}" } ?: ""

    private fun say(text: String) { Log.i("JellyReco", text); if (text !in messages.value.takeLast(4)) messages.value = (messages.value + text).takeLast(40) }

    // Opening

    fun start() {
        when (request) {
            is OnPhone -> { problem.value = null; opening?.cancel(); opening = scope.launch {
                title.value = runCatching { context.contentResolver.query(request.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0).substringBeforeLast('.') else null } }.getOrNull() ?: "Video"
                use(Media(request.uri.toString()), request.backup)
            } }
            is OnServer -> if (item.value == null) open(request.item, request.from) else retry()
        }
        ticker()
    }

    private fun open(id: String, from: Double?, convert: Boolean = false) {
        if (stopped) return
        val mine = ++turn; opening?.cancel(); extras?.cancel(); val same = item.value?.id == id
        problem.value = null; tracksSet = false; hasPlayed = false
        if (!same) { audioDelay.value = 0.0; subtitleDelay.value = 0.0; messages.value = emptyList(); previous.value = null; next.value = queue.firstOrNull(); sheets.value = null }
        skipper.newFile(); publish()
        opening = scope.launch {
            val c = client ?: return@launch run { problem.value = "You're signed out." }
            try {
                val i = c.item(id)
                // The language settings may have been changed somewhere else since the last video.
                App.model.refresh()
                val ticks = App.model.data(i)?.position ?: 0
                val at = from ?: if (ticks > 0) maxOf(0.0, ticks / 1e7 - settings.resumeOffset) else 0.0; openedAt = at
                val known = if (convert) (i.sources?.firstOrNull { it.id == sourceAsked } ?: i.sources?.firstOrNull())?.let(::chosen) else null
                val info = c.playback(id, sourceAsked, convert, at, known?.audio ?: audioAsked, known?.subtitle ?: subtitleAsked, settings.stereoDownmix)
                if (mine != turn) return@launch run { info.sources.mapNotNull { it.live }.forEach { c.closeLive(it) } }
                val s = info.sources.firstOrNull { it.id == sourceAsked } ?: info.sources.firstOrNull() ?: throw ServerProblem(info.error?.let { "The server can't play this ($it)." } ?: "No playable file found.")
                session = info.session ?: "${System.nanoTime()}"; item.value = i; source.value = s
                title.value = i.name; above.value = if (i.type == "Episode") listOfNotNull(i.seriesName, i.episodeLabel).joinToString(" · ").ifEmpty { null } else null
                chapters.value = i.chapters.orEmpty().mapIndexed { n, x -> ChapterAt(x.start / 1e7, x.name ?: "Chapter ${n + 1}", c.chapterImage(i, n)) }
                if (askedOnPage) { askedOnPage = false; remember(audioAsked, subtitleAsked) }
                start = known ?: chosen(s)
                val make = convert && s.converted != null; converted.value = make
                val url = if (make) c.absolute(s.converted!!) else c.fileUrl(id, s, session)
                serverAudio.value = if (make) s.streams.filter { it.isAudio && it.isExternal != true }.sortedBy { it.index }.let { l -> l to (start.audio ?: l.firstOrNull()?.index) } else null
                val apart = s.streams.filter { it.isSubtitle && if (make) it.deliveryMethod.equals("External", true) else it.isExternal == true }
                    .mapNotNull { x -> PlaybackRules.subtitleFormat(x.codec, make)?.let { f -> ExternalSubtitle(x.copy(isExternal = true), c.subtitleUrl(id, s, x, f)) } }
                // A stream made by the server has one sound track and no subtitles inside.
                val inside = if (make) s.streams.filter { it.type == "Video" || (it.isAudio && it.index == serverAudio.value?.second) } + apart.map { it.stream } else s.streams
                sheets.value = trickplay(i, s)?.takeIf { settings.trickplayPreviews }?.let { t -> Sheets(t, scope) { n -> c.trickplaySheet(id, s.id, t.width, n) to c.authorization } }
                watched += id
                use(Media(url, if (c.ours(url)) mapOf("Authorization" to c.authorization) else emptyMap(), if (at > 1) at else 0.0, inside, apart), false)
                extras = scope.launch { launch { skipTimes(c, i, mine) }; if (i.type == "Episode") launch { neighbours(c, i, mine) } }
                c.report("", report())
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // The previous episode stops with the error.
                if (mine == turn) { drop(); problem.value = e.message ?: "The title can't be opened." }
            }
        }
    }

    private fun trickplay(i: Item, s: Source): Trickplay? = (i.trickplay?.get(s.id) ?: i.trickplay?.values?.firstOrNull())?.values?.minByOrNull { kotlin.math.abs(it.width - 320) }?.takeIf { it.interval > 0 && it.columns > 0 && it.rows > 0 }
    private fun chosen(s: Source) = TrackChoice.choose(s.streams, TrackChoice.Tracks(s.audio, s.subtitle), TrackChoice.Tracks(audioAsked, subtitleAsked), config, memory.picks(user, show(s), config))
    private fun show(s: Source) = show.ifEmpty { s.id }

    private suspend fun skipTimes(c: Jellyfin, i: Item, mine: Int) {
        val server = c.segments(i.id); if (mine != turn) return; skipper.segments = server
        if (!settings.onlineSkipDatabase || i.type != "Episode" && i.type != "Movie") return
        val wanted = SkipDatabase.TYPES.filter { t -> server.none { it.type == t } && settings.segmentAction(t) != "none" }; val owner = if (i.type == "Episode") i.seriesId else i.id
        if (wanted.isEmpty() || owner == null) return
        val (series, anime) = owners.getOrPut(owner) { (if (i.type == "Episode") try { c.item(owner) } catch (_: ServerProblem) { return } else i) to c.ancestors(owner).any { AnimeLibrary.of(it.name) != null } }
        val found = skips(context).segments(SkipDatabase.lookup(i, if (i.type == "Episode") series else null, anime) ?: return, wanted)
        if (mine == turn && found.isNotEmpty()) skipper.segments = SkipDatabase.merge(server, found)
    }

    private suspend fun neighbours(c: Jellyfin, e: Item, mine: Int) {
        val series = e.seriesId ?: return; suspend fun list(around: String?) = try { c.episodes(series, around = around) } catch (_: ServerProblem) { emptyList() }
        var l = list(e.id); var at = l.indexOfFirst { it.id == e.id }
        // The neighbour is a missing episode: looked for further back in the whole list.
        if (at < 0 || (at > 0 && l[at - 1].location == "Virtual")) { l = list(null); at = l.indexOfFirst { it.id == e.id } }
        if (mine != turn || at < 0) return
        previous.value = l.take(at).lastOrNull { it.location != "Virtual" && it.id != e.id }
        if (queue.isEmpty()) { val more = App.model.episodesAfter(c, e); if (mine == turn && queue.isEmpty()) { queue = more; next.value = more.firstOrNull() } }
    }

    private fun drop() { jobs?.cancel(); engine.value?.release(); engine.value = null }

    private fun use(m: Media, backup: Boolean) {
        drop(); val options = EngineOptions(settings.hardwareDecoding, settings.stereoDownmix, settings.defaultSpeed, settings.subtitleStyle())
        val e = if (backup) MpvEngine(context, options, ::say) else Media3Engine(context, ResourcesCompat.getFont(context, R.font.inter)?.let { Typeface.create(it, 700, false) }, options)
        engine.value = e; e.setPicture(picture.value, null); e.setTicking(fast); e.setAudioDelay(audioDelay.value); e.setSubtitleDelay(subtitleDelay.value); e.open(m)
        jobs = scope.launch {
            launch {
                val why = e.state.first { it.failure != null }.failure; val at = e.state.value.position.takeIf { it > 1 } ?: m.start; say("${e.name} can't play this: $why")
                when {
                    // Only a file this player can't play goes to the other one, and only that file stays there.
                    !backup -> use(Media(m.url, m.headers, at, m.streams, m.external), true)
                    request is OnServer && settings.transcodeFallback && !triedConverting -> { triedConverting = true; end(true); open(item.value!!.id, at.takeIf { it > 1 } ?: openedAt, true) }
                    else -> { val s = source.value?.streams.orEmpty(); fun codec(t: String) = s.firstOrNull { it.type == t }?.codec?.uppercase()
                        problem.value = listOfNotNull(why, listOfNotNull(source.value?.container?.let { "Container: ${it.uppercase()}" }, codec("Video")?.let { "Video: $it" }, codec("Audio")?.let { "Audio: $it" }).joinToString(" · ").ifEmpty { null }).joinToString("\n\n") }
                }
            }
            launch {
                e.state.first { it.audio.isNotEmpty() || it.subtitles.isNotEmpty() }; tracks(e, m)
                // Subtitle files next to the film can turn up a moment later.
                val n = e.state.value.subtitles.size
                if (m.external.isNotEmpty() && n < m.external.size + m.streams.count { it.isSubtitle && it.isExternal != true }) { e.state.first { it.subtitles.size > n }; if (!changed) tracks(e, m) }
            }
            launch { e.state.first { !it.loading && it.duration > 0 }; hasPlayed = true }
            if (client != null && request is OnServer) launch {
                e.state.map { it.paused }.distinctUntilChanged().collect { paused -> if (hasPlayed) tell(); while (!paused) { delay(10_000); tell() } }
            }
            launch { e.state.map { it.ended }.distinctUntilChanged().collect { if (it) act(skipper.ended(now(e))) } }
        }
    }

    // Tracks

    private var changed = false
    /** The start tracks, by the rules all JellyReco apps share. */
    private fun tracks(e: Engine, m: Media) {
        changed = false; val st = e.state.value; val all = st.audio + st.subtitles; val local = source.value == null
        val streams = all.mapIndexed { i, t -> if (local) t.stream.copy(index = i) else t.stream }; val byIndex = all.mapIndexed { i, t -> streams[i].index to t }.toMap()
        val got = if (local) TrackChoice.choose(streams, TrackChoice.Tracks(TrackChoice.fileDefault(streams.filter { it.isAudio }, config), streams.firstOrNull { it.isSubtitle && it.isDefault == true }?.index ?: streams.firstOrNull { it.isSubtitle }?.index), TrackChoice.Tracks(), config, memory.picks(user, show, config)) else start
        got.audio?.let(byIndex::get)?.let { if (it.id != st.audioId) e.selectAudio(it.id) }
        val forced = settings.subtitleASSMode.startsWith("force") && subtitleAsked == null
        e.selectSubtitle(((if (forced) PlaybackRules.textInstead(got.subtitle, streams) else null) ?: got.subtitle)?.let(byIndex::get)?.id); tracksSet = true
    }
    private fun remember(audio: Int? = null, subtitle: Int? = null) {
        val s = source.value?.streams.orEmpty()
        remember(TrackChoice.Picks(s.firstOrNull { it.isAudio && it.index == audio }?.let { TrackChoice.Pick(it) }, if (subtitle == -1) TrackChoice.Pick(off = true) else s.firstOrNull { it.isSubtitle && it.index == subtitle }?.let { TrackChoice.Pick(it) }))
    }
    private fun remember(p: TrackChoice.Picks) = memory.remember(user, show, config, p)

    fun audio(t: Track) { changed = true; engine.value?.selectAudio(t.id); remember(TrackChoice.Picks(audio = TrackChoice.Pick(t.stream))); tellSoon() }
    fun subtitle(t: Track?) { changed = true; engine.value?.selectSubtitle(t?.id); remember(TrackChoice.Picks(subtitle = t?.let { TrackChoice.Pick(it.stream) } ?: TrackChoice.Pick(off = true))); tellSoon() }
    /** Another sound track while the server converts: converted again with that one, from the same spot. */
    fun serverAudio(s: MediaStream) {
        if (s.index == serverAudio.value?.second) return; remember(TrackChoice.Picks(audio = TrackChoice.Pick(s))); val at = at()
        subtitleAsked = subtitleNow() ?: -1; audioAsked = s.index; end(); open(item.value!!.id, at, true)
    }
    fun delayAudio(seconds: Double) { audioDelay.value = seconds; engine.value?.setAudioDelay(seconds) }
    fun delaySubtitles(seconds: Double) { subtitleDelay.value = seconds; engine.value?.setSubtitleDelay(seconds) }
    fun subtitleSize(size: Float) { settings.subtitleSize = size; engine.value?.setSubtitles(settings.subtitleStyle()) }
    fun picture(mode: Picture) { picture.value = mode; engine.value?.setPicture(mode, null) }
    fun pinch(scale: Float) = engine.value?.setPicture(picture.value, scale)

    // Controls

    fun toggle() { val e = engine.value ?: return; if (e.state.value.paused || e.state.value.ended) e.play() else e.pause(); skipper.streak = 0 }
    fun seek(to: Double) { engine.value?.seek(maxOf(0.0, to)); jumped.value++; tellSoon(); wake() }
    fun jump(by: Double) { val e = engine.value ?: return; val d = e.state.value.duration; e.seek((e.now + by).coerceIn(0.0, if (d > 0) maxOf(0.0, d - 0.5) else Double.MAX_VALUE)); jumped.value++; wake() }
    val back get() = settings.jumpBackward
    val forward get() = settings.jumpForward
    /** Controls, a menu or a panel are up. */
    fun visible(on: Boolean) { fast = on; engine.value?.setTicking(on); if (on) wake() }
    /** The screen stays on while something plays or the next episode counts down. */
    fun keepsScreenOn(s: EngineState) = problem.value == null && (countdown.value != null || !asking.value && !s.paused && !s.ended && s.failure == null)

    private fun at(): Double = engine.value?.now ?: 0.0
    private fun now(e: Engine): Skipper.Now { val s = e.state.value; return Skipper.Now(e.now, s.duration.takeIf { it > 0 } ?: item.value?.seconds ?: 0.0, s.speed.toDouble(), s.paused, next.value != null, SystemClock.elapsedRealtime()) }

    private var ticking: Job? = null
    private fun ticker() { ticking?.cancel(); ticking = scope.launch { while (true) { val e = engine.value; val s = e?.state?.value
        if (e != null && s != null && hasPlayed && !s.ended && problem.value == null) { act(skipper.tick(now(e))); publish() }
        // Battery: often only while something is on the screen or about to happen.
        delay(if (countdown.value != null) 250 else if (fast || e == null || !hasPlayed || (!s!!.paused && skipper.soon(now(e)))) 500 else 2_500)
    } } }
    private fun wake() { if (ticking != null && !stopped) ticker() }
    private fun publish() { segment.value = skipper.active; countdown.value = skipper.countdown; asking.value = skipper.asking }
    private fun act(a: Skipper.Action?) { when (a) { null -> {}; is Skipper.Seek -> seek(a.to); is Skipper.Next -> playNext(a.auto); Skipper.Ask -> engine.value?.pause() }; publish() }

    fun skipLabel(s: Segment) = engine.value?.let { skipper.label(s, now(it)) } ?: "Skip"
    fun skip(s: Segment) { engine.value?.let { act(skipper.skip(s, now(it))) } }
    fun cancelCountdown() { skipper.cancel(); publish() }
    fun keepWatching() { skipper.keepWatching(); playNext(false) }

    private fun another() { audioAsked = null; subtitleAsked = null; sourceAsked = null; triedConverting = false }
    fun playNext(auto: Boolean) { val n = queue.firstOrNull() ?: return; skipper.clear(); skipper.streak = if (auto) skipper.streak + 1 else 0; end(); queue = queue.drop(1); another(); open(n.id, 0.0) }
    fun playPrevious() { val p = previous.value ?: return; end(); queue = listOfNotNull(item.value) + queue; another(); open(p.id, 0.0) }
    fun switchTo(e: Item) { val c = client ?: return; scope.launch { val after = App.model.episodesAfter(c, e); if (stopped) return@launch; end(); queue = after; another(); skipper.streak = 0; open(e.id, null) } }
    fun retry(convert: Boolean = false) { val i = item.value; if (i == null) return (request as? OnServer)?.let { open(it.item, it.from) } ?: start(); val at = at(); triedConverting = convert; end(true); open(i.id, if (at > 1) at else openedAt, convert) }

    // The server hears about it

    private fun subtitleNow() = engine.value?.state?.value?.let { s -> s.subtitles.firstOrNull { it.id == s.subtitleId }?.stream?.index }
    private fun report(failed: Boolean = false): Report {
        val s = engine.value?.state?.value ?: EngineState()
        // Until the tracks are chosen, what will be chosen: the server remembers what it's told here.
        val audio = if (converted.value) serverAudio.value?.second else if (tracksSet) s.audio.firstOrNull { it.id == s.audioId }?.stream?.index else start.audio
        return Report(item.value!!.id, source.value?.id, session, ((if (!hasPlayed) openedAt else if (s.ended) s.duration else at()) * 1e7).toLong(), s.paused, if (converted.value) "Transcode" else "DirectPlay", audio, if (tracksSet) subtitleNow() ?: -1 else start.subtitle ?: -1, s.speed.toDouble(), source.value?.live, if (failed) true else null)
    }
    private suspend fun tell() { if (session != null && item.value != null) client?.report("/Progress", report()) }
    private fun tellSoon() { if (session != null && hasPlayed) scope.launch { tell() } }
    /** The server is told in the background, also when the player is already gone. */
    private fun end(failed: Boolean = false, then: () -> Unit = {}) {
        val c = client; val s = session; if (c == null || s == null || item.value == null) return then()
        val r = report(failed); val conversion = converted.value; session = null
        App.model.scope.launch { c.report("/Stopped", r); if (conversion) c.stopConverting(s); r.live?.let { c.closeLive(it) }; then() }
    }

    fun stop() {
        if (stopped) return; stopped = true; turn++; opening?.cancel(); extras?.cancel(); ticking?.cancel()
        val seen = buildList { addAll(watched); item.value?.let { addAll(listOfNotNull(it.seriesId, it.seasonId)) } }
        end { if (seen.isNotEmpty()) App.model.watched(seen) }   // the pages behind it show the new place
        drop()
    }

    companion object {
        private val owners = HashMap<String, Pair<Item, Boolean>>()
        private var database: SkipDatabase? = null
        fun skips(context: Context) = database ?: SkipDatabase(AniSkip(App.model.cache)).also { database = it }
    }
}

/** Preview pictures while seeking, cut out of the server's sheets. Only the last few sheets stay in memory. */
class Sheets(val info: Trickplay, private val scope: CoroutineScope, private val address: (Int) -> Pair<String, String>) {
    /** Goes up when a sheet has arrived. */
    val arrived = MutableStateFlow(0)
    private val sheets = LinkedHashMap<Int, Bitmap>(8, 0.75f, true); private val asked = HashSet<Int>()
    val aspect get() = if (info.height > 0) info.width.toFloat() / info.height else 16f / 9

    /** The sheet and the picture's place on it; null while it's on its way. */
    fun at(seconds: Double): Pair<Bitmap, android.graphics.Rect>? {
        val (sheet, col, row) = place(info, seconds); val b = sheets[sheet] ?: return null.also { load(sheet) }
        val s = b.width.toFloat() / (info.columns * info.width); val x = (col * info.width * s).toInt(); val y = (row * info.height * s).toInt()
        return b to android.graphics.Rect(x, y, minOf(b.width, (x + info.width * s).toInt()), minOf(b.height, (y + info.height * s).toInt()))
    }
    private fun load(n: Int) {
        if (!asked.add(n)) return   // one that failed isn't asked for with every redraw
        scope.launch {
            val (url, auth) = address(n)
            val b = withContext(Dispatchers.IO) { try { Http.newCall(Request.Builder().url(url).header("Authorization", auth).build()).execute().use { r -> if (r.isSuccessful) r.body.bytes().let { BitmapFactory.decodeByteArray(it, 0, it.size) } else null } } catch (_: IOException) { null } }
            if (b != null) { sheets[n] = b; while (sheets.size > 4) sheets.keys.first().let { sheets.remove(it); asked.remove(it) }; arrived.value++ }
        }
    }
    companion object {
        /** Sheet, column and row. */
        fun place(i: Trickplay, seconds: Double): Triple<Int, Int, Int> {
            val per = maxOf(1, i.columns * i.rows); val n = (seconds * 1000 / i.interval).toInt().coerceIn(0, maxOf(0, i.count - 1)); val w = n % per
            return Triple(n / per, w % i.columns, w / i.columns)
        }
    }
}
