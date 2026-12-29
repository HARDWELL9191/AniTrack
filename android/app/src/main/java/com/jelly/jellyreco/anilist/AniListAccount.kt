package com.jelly.jellyreco.anilist

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jelly.jellyreco.AppModel
import com.jelly.jellyreco.lists.Title
import com.jelly.jellyreco.lists.Why
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.text.Collator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The libraries For You runs on AniList: the ones named exactly "Anime" or "Anime Movies". */
enum class AnimeLibrary(val noun: String) {
    Shows("anime"), Movies("anime movie");
    companion object { fun of(name: String?) = when (name.orEmpty().trim().lowercase().split(Regex("\\s+")).joinToString(" ")) { "anime" -> Shows; "anime movies" -> Movies; else -> null } }
}

/** A title finished on the server. `watched`: regular episodes, no specials. */
class FinishedQuery(val key: String, val ids: List<Int>, val movie: Boolean, val watched: Int)
/** A show (every season that is over) or movie finished on the server. */
class FinishedShow(val key: String, val main: Media, val seasons: List<Media>)
class ShowRow(val entry: ListEntry, val extraSeasons: Int, val foldedTitles: List<MediaTitle>)

/** Your AniList account (the iPhone's AniListService): lists, Not for me, ratings, what you finished, and anime picks. Every Jellyfin account has its own login, kept encrypted. */
class AniListAccount(private val m: AppModel) {
    val client = AniListClient()
    val roots = SeasonRoots(client); private val chain = SeasonChain(client, roots)
    val ages = AgeRatings(m.scope, m.cache)

    var signedIn by mutableStateOf(false); private set
    var signingIn by mutableStateOf(false); private set
    var viewer by mutableStateOf<Viewer?>(null); private set
    var entries by mutableStateOf<List<ListEntry>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var loadedOnce by mutableStateOf(false); private set
    var listError by mutableStateOf<String?>(null); private set
    var dismissed by mutableStateOf<Set<Int>>(emptySet()); private set
    private var dismissedMedia by mutableStateOf<Map<Int, Media>>(emptyMap())
    val feeds = mutableStateMapOf<String, Feed>(); val building = mutableStateMapOf<String, Boolean>(); val loadingMore = mutableStateMapOf<String, Boolean>(); val errors = mutableStateMapOf<String, String>()
    var categories by mutableStateOf<List<Category>>(emptyList()); private set
    /** "How did you like it?" after "Already seen", or after finishing something on the server. */
    var ratePrompt by mutableStateOf<Media?>(null)
    var finishedPrompt by mutableStateOf<Media?>(null)
    var finished by mutableStateOf<List<FinishedShow>>(emptyList()); private set
    var completing by mutableStateOf<Pair<Int, Int>?>(null); private set

    /** The descriptions compared on the phone, once that's there; null without AI. */
    var ai: (suspend (List<Pair<Media, Double>>, List<Media>) -> Map<Int, Double>?)? = { likes, others ->
        if (!describer.allowed) null else { val v = describer.vectors(likes.map { it.first } + others); Describer.closeness(likes.mapNotNull { (m, w) -> v[m.id]?.let { it to w } }, others.mapNotNull { m -> v[m.id]?.let { m.id to it } }.toMap()) }
    }
    val describer by lazy { Describer(m.app) }

    // Everything of one login runs here, and ends with it.
    private var scope = CoroutineScope(SupervisorJob(m.scope.coroutineContext[Job]) + Dispatchers.Main.immediate)
    private var key: String? = null; private var loadJob: Job? = null; private val generating = HashMap<String, Job>(); private val more = HashMap<String, Job>(); private val rebuild = HashSet<String>()
    private var last: Job? = null; private var taste = emptyList<ServerTaste>(); private var kept: HashMap<Int, Media>? = null; private val fresh = HashMap<Int, Pair<Long, Media>>()
    /** Kept, since Android may close the app while the browser is open. */
    private var loginAt: Long get() = m.prefs.getLong("anilist-login-started", 0); set(v) = m.prefs.edit().putLong("anilist-login-started", v).apply()

    // What's worked out from the list, once per change of it.
    private var seasonsVersion by mutableIntStateOf(0)
    private class Known(val list: List<ListEntry>, val out: Set<Int>, val outMedia: Map<Int, Media>, val version: Int) {
        val byId = list.associateBy { it.mediaId }; val franchises = ListFranchises(list.map { it.media })
        val groups by lazy { ShowGroups.group(list.map { it.media }) }
        val folded by lazy { groups.flatMap { it.drop(1) }.mapTo(HashSet()) { it.id } }
        val later by lazy { groups.filter { it.size > 1 }.associate { it[0].id to it.drop(1) } }
        val rated by lazy { val ids = list.filter { it.points > 0 }.mapTo(HashSet()) { it.mediaId }; for (g in groups) if (g.any { it.id in ids }) ids += g.map { it.id }; ids }
        /** The shows with a season on Not for me, each earliest season first: one season marks the whole show. */
        val downShows: List<List<Media>> by lazy {
            if (out.isEmpty()) return@lazy emptyList()
            val hidden = out.filter { it !in byId }.mapNotNull(outMedia::get)
            val shows = ShowGroups.group(list.map { it.media } + hidden).filter { s -> s.any { it.id in out } }; val inShow = shows.flatten().mapTo(HashSet()) { it.id }
            shows + out.filter { it !in inShow }.mapNotNull { id -> (outMedia[id] ?: byId[id]?.media)?.let(::listOf) }
        }
        val downIds by lazy { out + downShows.flatten().map { it.id } }
        val downFranchises by lazy { ListFranchises(downShows.flatten()) }
        /** Something you watched and marked Not for me isn't a show you liked. */
        val taste by lazy { if (downIds.isEmpty()) list else list.filter { it.mediaId !in downIds } }
        val matcher by lazy { Matcher(taste) }
        var closeness: Closeness? = null
    }
    private var worked: Known? = null
    private val known: Known get() { val l = entries; val d = dismissed; val dm = dismissedMedia; val v = seasonsVersion; return worked?.takeIf { it.list === l && it.out === d && it.outMedia === dm && it.version == v } ?: Known(l, d, dm, v).also { worked?.closeness?.stop(); worked = it } }

    val language: String get() = m.settings.anilistTitleLanguage.ifEmpty { viewer?.options?.titleLanguage.orEmpty().uppercase().let { if (it.startsWith("ENGLISH")) "english" else if (it.startsWith("NATIVE")) "native" else "romaji" } }

    // Account

    /** The Jellyfin account in use has its own AniList login: the previous one's is put away. */
    fun sync() {
        val now = m.client?.userId?.let { "${m.store.saved.server}|$it" }
        if (now == key) return
        clear(); key = now
        val token = now?.let { m.store.secret("anilist-token|$it") }.orEmpty()
        if (token.isNotEmpty()) { use(token); load() }
    }
    private fun use(token: String?) { client.token = token; signedIn = !token.isNullOrEmpty() }
    private fun load() { if (signedIn && loadJob?.isActive != true) loadJob = scope.launch { reload() } }

    suspend fun reload() {
        val k = key ?: return
        if (viewer == null) viewer = m.cache.load("reco-anilist-viewer-$k", Viewer.serializer())
        if (entries.isEmpty() && viewer != null) m.cache.load(name("list"), LIST)?.let { if (entries.isEmpty()) entries = it }
        loadViewer(); refresh()
    }

    suspend fun logIn(token: String) {
        sync(); val k = key ?: return; val t = token.trim(); if (t.isEmpty()) return
        m.store.secret("anilist-token|$k", t); clear(); use(t); signingIn = true
        try { reload() } finally { signingIn = false }
    }
    fun logOut() { key?.let { m.store.secret("anilist-token|$it", null) }; clear() }

    /** The sign-in page, with your own AniList client ID; null when that's no number. */
    fun loginPage(clientId: String): Uri? {
        val id = clientId.trim(); if (id.isEmpty() || id.toIntOrNull() == null) return null
        loginAt = System.currentTimeMillis()
        return Uri.parse("https://anilist.co/api/v2/oauth/authorize?client_id=$id&response_type=token")
    }
    /** AniList sent you back. Only after a sign-in started here: any website can open this link, with someone else's login in it. */
    fun cameBack(link: Uri) {
        if (System.currentTimeMillis() - loginAt !in 0 until 15 * 60_000) return
        loginAt = 0
        val token = tokenIn(link.encodedFragment ?: link.encodedQuery)
        if (token == null) m.problem = "AniList login failed: AniList didn't send an access token back." else m.scope.launch { logIn(token) }
    }

    private fun clear() {
        scope.cancel(); scope = CoroutineScope(SupervisorJob(m.scope.coroutineContext[Job]) + Dispatchers.Main.immediate)
        use(null); viewer = null; entries = emptyList(); loadedOnce = false; loading = false; listError = null
        feeds.clear(); building.clear(); loadingMore.clear(); errors.clear(); rebuild.clear(); generating.clear(); more.clear()
        dismissed = emptySet(); dismissedMedia = emptyMap(); outEntries = emptyMap(); waiting = emptySet(); outFor = null; listReady = false; upload = null; loadJob = null; last = null
        ratePrompt = null; finishedPrompt = null; finished = emptyList(); completing = null; taste = emptyList(); fresh.clear()
    }

    private fun name(kind: String) = "reco-anilist-$kind-${viewer?.id ?: 0}"
    private fun expired() { m.problem = "Your AniList login expired. Log in again in Settings → For You."; logOut() }

    private suspend fun loadViewer() {
        if (!signedIn) return
        try {
            val new = client.run<ViewerData>(Ask.VIEWER, wait = viewer == null).viewer
            if (viewer?.id != new.id) outFor = null
            viewer = new; key?.let { m.cache.save("reco-anilist-viewer-$it", Viewer.serializer(), new) }
            loadOut()
        } catch (e: AniListProblem) { if (e.signIn) expired() else if (viewer == null) errors["login"] = e.message!! }
    }

    /** Which seasons belong together, checked online when it's due. */
    private suspend fun checkSeries() { if (AnimeSeries.shared.refresh()) seasonsVersion++ }

    suspend fun refresh() {
        scope.launch { checkSeries() }
        val user = viewer?.id; if (!signedIn || user == null) { loadedOnce = true; return }
        loading = true
        try {
            val lists = client.run<ListData>(Ask.LIST, "userId" to user).all?.lists.orEmpty()
            if (viewer?.id != user) return
            val out = HashMap<Int, Int>(); val outMedia = HashMap(dismissedMedia)
            for (e in lists.filter { it.isCustomList == true && it.name == NOT_FOR_ME }.flatMap { it.entries.orEmpty() }) { out[e.mediaId] = e.id; outMedia[e.mediaId] = e.media }
            loadOut(); dismissedMedia = dismissedMedia + outMedia
            // Not for me and watched: on both. Only Not for me (or just turned down, and AniList doesn't know yet): not on your lists.
            entries = lists.filter { it.isCustomList != true }.flatMap { it.entries.orEmpty() }.distinctBy { it.id }.filterNot { it.status == "PLANNING" && (out[it.mediaId] == it.id || it.mediaId in waiting) }
            listError = null; m.cache.save(name("list"), LIST, entries)
            waiting = waiting - out.keys; outEntries = out; dismissed = out.keys + waiting; saveOut(); sendOut()
            clean()
            m.animeListRead()
        } catch (e: AniListProblem) { if (e.signIn) expired() else listError = "Couldn't read your AniList list: ${e.message}"
        } finally { if (viewer?.id == user) { loading = false; loadedOnce = true } }
    }

    /** Tests only: a made-up list, as if signed in. Without a login nothing can be written to AniList. */
    internal fun pretend(list: List<ListEntry>) { signedIn = true; viewer = Viewer(0, "Test"); entries = list; loadedOnce = true }

    // Your list

    fun entry(id: Int): ListEntry? = known.byId[id]
    fun planned(id: Int) = entry(id)?.status == "PLANNING"
    fun turnedDown(id: Int) = id in known.downIds
    /** Genres and tags at once; the description joins in once the phone has read it. */
    fun match(media: Media): Int? {
        closer; val k = known; if (!m.settings.useOnDeviceAI) return k.matcher.match(media)
        val c = k.closeness ?: Closeness(describer, k.taste, k.matcher, scope) { closer++ }.also { k.closeness = it }
        return c.match(media)
    }
    private var closer by mutableIntStateOf(0)
    /** One row per show: later seasons are folded into the earliest one on your list, whichever list each is on. */
    fun shows(vararg status: String): List<ShowRow> = known.let { k -> k.list.filter { it.status in status && it.mediaId !in k.folded }.map { e -> val l = k.later[e.mediaId].orEmpty(); ShowRow(e, l.size, l.map { it.title }) } }
    /** A score on any season counts. */
    fun rated(id: Int) = id in known.rated
    val planning get() = entries.filter { it.status == "PLANNING" }.sortedByDescending { it.createdAt ?: it.updatedAt ?: 0 }
    val notForMe get() = known.downShows.mapNotNull { it.firstOrNull() }.sortedByDescending { it.id }
    fun topLiked(n: Int = 8) = entries.filter { it.status in setOf("COMPLETED", "REPEATING", "CURRENT") }.sortedWith(compareByDescending<ListEntry> { it.points }.thenByDescending { it.updatedAt ?: 0 }).take(n).map { it.media.name(language) }

    private val titles = HashMap<Int, Triple<String, Title, Media>>()
    fun title(media: Media): Title { val l = language; return (titles[media.id]?.takeIf { it.first == l } ?: Triple(l, Title.of(media, l), media).also { if (titles.size > 2000) titles.clear(); titles[media.id] = it }).second }

    /** The show's seasons that are on Not for me themselves. */
    private fun outSeasons(id: Int, media: Media? = null): List<Int> {
        val k = known; var show = k.downShows.firstOrNull { s -> s.any { it.id == id } }
        if (show == null && id !in k.downIds) (media ?: entry(id)?.media ?: titles[id]?.third)?.let { x -> show = ShowGroups.group(k.downShows.flatten() + x).firstOrNull { s -> s.any { it.id == id } } }
        return show?.map { it.id }?.filter { it in dismissed } ?: listOf(id).filter { it in dismissed }
    }

    // Picks

    private fun feedKey(l: AnimeLibrary, c: Category?) = "${l.name.lowercase()}|${c?.id ?: "any"}"
    fun feed(l: AnimeLibrary, c: Category?) = feeds[feedKey(l, c)]
    fun picks(l: AnimeLibrary, c: Category?): List<Pick> { val own = owned(); return feed(l, c)?.picks.orEmpty().filter { wanted(it.media, l, own) } }
    fun building(l: AnimeLibrary, c: Category?) = feedKey(l, c) in building
    fun loadingMore(l: AnimeLibrary, c: Category?) = feedKey(l, c) in loadingMore
    fun error(l: AnimeLibrary, c: Category?) = errors[feedKey(l, c)]

    private var ownedNow = -1 to Owned()
    /** Everything on your server, for "already yours". */
    fun owned(): Owned {
        val at = m.library.revision
        if (ownedNow.first != at) ownedNow = at to Owned(m.library.items.filter { it.type == "Series" || it.type == "Movie" }.map { Owned.Title(it.type == "Movie", listOfNotNull(it.name, it.original), it.year, it.ids.orEmpty()) })
        return ownedNow.second
    }
    private fun wanted(x: Media, l: AnimeLibrary, own: Owned): Boolean {
        val k = known
        return x.id !in k.byId && x !in k.franchises && x.id !in k.downIds && x !in k.downFranchises && !(m.settings.anilistHideChinese && x.countryOfOrigin == "CN") &&
            (if (l == AnimeLibrary.Movies) x.isMovie else !x.isMovie && !x.isLaterSeason) && (m.settings.anilistIncludeUnreleased || x.status != "NOT_YET_RELEASED") && x !in own
    }
    private fun options(l: AnimeLibrary, c: Category?) = Recommender.Options(m.settings.anilistHideChinese, m.settings.anilistIncludeUnreleased, known.downIds, language, c, l == AnimeLibrary.Movies, owned(), taste, ai.takeIf { m.settings.useOnDeviceAI })
    private val recommender = Recommender(client, roots)

    /** Saved picks are used unless your list changed (over a day old) or they're over 3 days old. */
    suspend fun generate(l: AnimeLibrary, c: Category?, force: Boolean = false) {
        val k = feedKey(l, c)
        generating[k]?.takeIf { it.isActive }?.let { it.join(); if (!force || generating[k]?.isActive == true) return }
        scope.launch { build(l, c, force) }.also { generating[k] = it }.join()
    }
    suspend fun loadMore(l: AnimeLibrary, c: Category?) { val k = feedKey(l, c); (more[k]?.takeIf { it.isActive } ?: scope.launch { deeper(l, c) }.also { more[k] = it }).join() }

    private suspend fun build(l: AnimeLibrary, c: Category?, force: Boolean) {
        val k = feedKey(l, c); if (!signedIn) return
        if (viewer == null || !loadedOnce) { val j = loadJob; if (j?.isActive == true) j.join() else if (viewer == null) reload() }
        if (viewer == null) { errors[k] = errors["login"] ?: "Couldn't reach AniList. Pull down to try again."; return }
        // What's on your server is never picked, but part of your taste.
        if (m.library.items.isEmpty()) m.library.ready()
        try { readTaste() } catch (_: AniListProblem) {}
        if (entries.isEmpty() && taste.isEmpty()) { errors[k] = listError ?: if (loadedOnce) "Your AniList list is empty. Add and rate a few shows on AniList first." else return; return }
        val o = options(l, c); val print = Recommender.fingerprint(known.taste, o, o.ai != null); val must = rebuild.remove(k) || force
        if (!must) {
            if (k !in feeds) m.cache.load(name("feed-$k"), Feed.serializer())?.let { feeds[k] = it }
            feeds[k]?.takeIf { it.picks.isNotEmpty() }?.let { val age = System.currentTimeMillis() - it.at; if (age < DAY || (it.fingerprint == print && age < 3 * DAY)) return }
        }
        building[k] = true; errors -= k
        val found = try { val (picks, usedAI) = recommender.run(known.taste, o); val own = owned(); feeds[k] = Feed(picks.filter { wanted(it.media, l, own) }, System.currentTimeMillis(), print, usedAI); keep(k); feeds[k]!!.picks.size
        } catch (e: AniListProblem) { errors[k] = e.message!!; return } finally { building -= k }
        if (found < 10) loadMore(l, c)   // small list, narrow category, or much of it already yours
    }

    private suspend fun deeper(l: AnimeLibrary, c: Category?) {
        val k = feedKey(l, c); val start = feeds[k] ?: return; if (start.exhausted || k in building) return
        loadingMore[k] = true
        try {
            val o = options(l, c); val shown = start.picks.mapTo(HashSet()) { it.media.id }; var round = start.round; var empty = 0; var added = emptyList<Pick>(); var usedAI = false; var failed = false
            // Up to 3 deeper rounds without anything new before that's the end.
            while (empty < 3) try {
                round++; val (picks, ai) = recommender.run(known.taste, o, round, shown); added = picks.filter { it.media.id !in shown }
                if (added.isEmpty()) empty++ else { usedAI = ai; break }
            } catch (e: AniListProblem) { errors[k] = e.message!!; failed = true; break }
            val now = feeds[k]?.takeIf { it.at == start.at } ?: return; val here = now.picks.mapTo(HashSet()) { it.media.id }; val own = owned()
            feeds[k] = now.copy(picks = now.picks + added.filter { it.media.id !in here && wanted(it.media, l, own) }, round = max(now.round, round), ai = now.ai || usedAI, exhausted = now.exhausted || (!failed && empty >= 3)); keep(k)
        } finally { loadingMore -= k }
    }
    private fun keep(k: String) { val f = feeds[k] ?: return; val n = name("feed-$k"); m.scope.launch { m.cache.save(n, Feed.serializer(), f) } }
    private fun drop(gone: (Pick) -> Boolean) { for ((k, f) in feeds.toMap()) if (f.picks.any(gone)) { feeds[k] = f.copy(picks = f.picks.filterNot(gone)); keep(k) } }
    private fun clean() { val k = known; drop { it.media.id in k.byId || it.media in k.franchises || it.media.id in k.downIds || it.media in k.downFranchises } }
    /** Pick settings changed: every feed is built again when it's opened. */
    fun invalidate() { rebuild += feeds.keys; AnimeLibrary.entries.forEach { rebuild += feedKey(it, null) }; feeds.clear() }

    suspend fun loadCategories() {
        if (categories.isNotEmpty()) return
        m.cache.load("anilist-categories", Categories.serializer())?.takeIf { it.all.isNotEmpty() && System.currentTimeMillis() - it.at < 7 * DAY }?.let { categories = it.all; return }
        categories = try {
            val d = client.run<CategoryData>(Ask.CATEGORIES, wait = false); val all = d.genres.orEmpty().map { Category(it, true) } + d.tags.orEmpty().filter { it.isAdult != true && it.isGeneralSpoiler != true }.map { Category(it.name, false) }
            val top = Category.FEATURED.filter { it in all }; (top + (all - top.toSet()).sortedWith(compareBy(Collator.getInstance()) { it.name })).also { m.cache.save("anilist-categories", Categories.serializer(), Categories(it, System.currentTimeMillis())) }
        } catch (_: AniListProblem) { Category.FEATURED }
    }

    // Writing to your AniList: about 2 seconds apart, which is what AniList allows.

    private suspend fun write(x: Media, status: String, progress: Int?, score: Int?): Saved {
        val v = hashMapOf<String, Any?>("mediaId" to x.id, "status" to status); progress?.let { v["progress"] = max(0, it) }; score?.let { v["scoreRaw"] = it.coerceIn(0, 100) }
        loadOut()
        // Not for me until now, the same AniList entry: planned moves it to Planning; watched puts it on that list as well.
        val plan = status == "PLANNING"
        outEntries[x.id]?.let { e -> if (entry(x.id) == null) { v["private"] = false; v["hiddenFromStatusLists"] = false }; if (plan) v["customLists"] = state(e).first }
        val saved = client.run<SavedData>(Ask.SAVE, *v.toList().toTypedArray()).entry
        if (plan && x.id in dismissed) { forget(listOf(x.id)) }
        return saved
    }
    private fun List<ListEntry>.with(s: Saved, x: Media, status: String): List<ListEntry> {
        val now = System.currentTimeMillis() / 1000
        return if (any { it.mediaId == x.id }) map { if (it.mediaId == x.id) it.copy(status = s.status ?: status, progress = s.progress, score = s.score, updatedAt = s.updatedAt ?: now) else it }
        else this + ListEntry(s.id, x.id, s.status ?: status, s.score, s.progress, s.updatedAt ?: now, now, x)
    }
    private suspend fun save(x: Media, status: String, progress: Int? = null, score: Int? = null) { val s = write(x, status, progress, score); entries = entries.with(s, x, status); clean() }
    /** Runs to its end also when the page that asked is closed; false with a message when AniList said no. */
    private suspend fun attempt(problem: String, what: suspend () -> Unit): Boolean {
        var ok = false
        scope.launch { try { what(); ok = true } catch (e: AniListProblem) { if (e.signIn) expired() else m.problem = "$problem: ${e.message}" } }.join()
        return ok
    }

    /** "Add to My List": every season goes on your Planning list. */
    suspend fun plan(x: Media): Boolean {
        val watched = outSeasons(x.id, x).filter { it != x.id && entry(it) != null }
        return attempt("Couldn't add it to your AniList") { save(x, "PLANNING"); for (id in watched) undoSeason(id); drop { it.media.id == x.id }; others(x, Change.Planned) }
    }
    /** "Watched": Completed (your score stays), then "How did you like it?". */
    suspend fun complete(x: Media, ask: Boolean = true): Boolean {
        val old = entry(x.id)
        return attempt("Couldn't update your AniList") { save(x, "COMPLETED", x.episodes ?: x.available ?: old?.progress); if (ask && (old?.points ?: 0.0) == 0.0) ratePrompt = x; drop { it.media.id == x.id }; others(x, Change.Watched) }
    }
    /** 1 to 10, for this one and its seasons without a score. */
    suspend fun rate(x: Media, value: Int) = attempt("Couldn't save the score on AniList") { save(x, entry(x.id)?.status ?: "COMPLETED", score = value * 10); others(x, Change.Scored(value * 10)) }
    /** Off your list with every season, watched ones and their scores too. */
    suspend fun remove(id: Int) {
        val e = entry(id) ?: return; val only = outSeasons(id).filter { entry(it) == null }
        entries = entries.filter { it.id != e.id }
        if (!attempt("Couldn't update your AniList") { client.run<DeletedData>(Ask.DELETE, "id" to e.id); gone(listOf(id)); others(e.media, Change.Removed(true)); for (x in only) undoSeason(x) } && signedIn && entry(id) == null) entries = entries + e
    }

    // AniList has one entry per season; here a show is one thing.
    private sealed interface Change { object Planned : Change; object Watched : Change; class Removed(val whole: Boolean) : Change; class Scored(val score: Int) : Change }

    /** One show after the other. */
    private fun queue(what: suspend () -> Unit) { val before = last; last = scope.launch { before?.join(); what() } }

    private fun others(of: Media, change: Change) = queue {
        val seasons = if (!of.isSeason) emptyList() else { checkSeries(); val c = chain.seasons(of); val show = ShowGroups.group(c).firstOrNull { s -> s.any { it.id == of.id } }.orEmpty().mapTo(HashSet()) { it.id }; c.filter { it.id != of.id && it.isSeason && it.id in show } }
        var failed = false; val written = ArrayList<Triple<Saved, Media, String>>(); val off = HashSet<Int>()
        val removing = if (change is Change.Removed) seasons.mapNotNull { s -> entry(s.id)?.takeIf { change.whole || it.status == "PLANNING" } }.associateBy { it.mediaId } else emptyMap()
        if (removing.isNotEmpty()) { val ids = removing.values.mapTo(HashSet()) { it.id }; entries = entries.filter { it.id !in ids } }
        suspend fun put(s: Media, status: String, progress: Int? = null, score: Int? = null) { written += Triple(write(s, status, progress, score), s, status) }
        for (s in seasons) {
            val now = entry(s.id); val before = written.size + off.size
            try {
                when (change) {
                    Change.Planned -> if (now == null) put(s, "PLANNING")
                    Change.Watched -> if (now?.status != "COMPLETED") when (s.status) {
                        "NOT_YET_RELEASED" -> if (now == null) put(s, "PLANNING")
                        "RELEASING" -> put(s, "CURRENT", max(s.available ?: now?.progress ?: 0, now?.progress ?: 0))
                        else -> put(s, "COMPLETED", s.episodes ?: now?.progress)
                    }
                    is Change.Removed -> removing[s.id]?.let { client.run<DeletedData>(Ask.DELETE, "id" to it.id); off += s.id }
                    is Change.Scored -> if (now != null && now.points == 0.0 && change.score > 0) put(s, now.status, score = change.score)
                }
                if (written.size + off.size > before) delay(SPACING)
            } catch (_: AniListProblem) { failed = true }
        }
        if (written.isNotEmpty() || off.isNotEmpty()) { entries = written.fold(entries) { l, (s, x, status) -> l.with(s, x, status) }.filter { it.mediaId !in off }; gone(off); clean() }
        if (failed) { if (change is Change.Removed) refresh(); m.problem = "Couldn't update every season of ${of.name(language)} on AniList. Try again in a moment." }
    }

    // Not for me: a private entry, hidden from your lists, in a custom list called "Not for me"; shared with AniReco and every device.

    private var outEntries = emptyMap<Int, Int>(); private var waiting = emptySet<Int>(); private var outFor: Int? = null; private var listReady = false; private var upload: Job? = null

    /** For the whole show: planned seasons leave Planning, watched ones keep their place and score. Its first season carries it. */
    fun turnDown(x: Media) {
        val show = ShowGroups.group(entries.map { it.media }.filter { it.id != x.id } + x).firstOrNull { s -> s.any { it.id == x.id } } ?: listOf(x); val first = show.first()
        val plan = show.any { planned(it.id) }
        entries = entries.filterNot { it.mediaId == first.id && it.status == "PLANNING" }
        if (plan) others(first, Change.Removed(false))
        loadOut(); dismissedMedia = mapOf(first.id to first) + dismissedMedia; dismissed = dismissed + first.id
        if (first.id !in outEntries) waiting = waiting + first.id
        saveOut(); sendOut(); drop { it.media.id == x.id || it.media.id == first.id }
    }
    suspend fun undoNotForMe(id: Int) { loadOut(); val ids = outSeasons(id); scope.launch { for (x in ids) undoSeason(x) }.join() }

    private suspend fun undoSeason(id: Int) {
        loadOut(); dismissed = dismissed - id; waiting = waiting - id; saveOut()
        val e = outEntries[id] ?: return
        try {
            val (lists, only) = state(e)
            if (only) client.run<DeletedData>(Ask.DELETE, "id" to e)
            else client.run<SavedData>(Ask.SAVE, "mediaId" to id, "customLists" to lists)   // watched too: it stays on your list, with its score
            outEntries = outEntries - id; saveOut()
        } catch (_: AniListProblem) { dismissed = dismissed + id; saveOut(); m.problem = "Couldn't update AniList. Try again in a moment." }
    }
    /** An entry as AniList has it now: its other custom lists, and whether it's there for Not for me alone. */
    private suspend fun state(entry: Int): Pair<List<String>, Boolean> { val s = client.run<StateData>(Ask.STATE, "id" to entry).state ?: throw AniListProblem("AniList returned no data."); return s.customLists.orEmpty().filter { it.enabled && it.name != NOT_FOR_ME }.map { it.name } to (s.status == "PLANNING" && s.hiddenFromStatusLists == true) }
    private fun forget(ids: Collection<Int>) { dismissed = dismissed - ids.toSet(); outEntries = outEntries - ids.toSet(); waiting = waiting - ids.toSet(); saveOut() }
    private fun gone(ids: Collection<Int>) { if (ids.any { it in dismissed }) forget(ids) }

    private val prefs get() = m.prefs
    private fun loadOut() {
        val id = viewer?.id ?: return; if (outFor == id) return; outFor = id
        outEntries = prefs.getStringSet("anilist-notForMe-$id-entries", null).orEmpty().mapNotNull { e -> e.split(':').mapNotNull(String::toIntOrNull).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        waiting = prefs.getStringSet("anilist-notForMe-$id-pending", null).orEmpty().mapNotNullTo(HashSet()) { it.toIntOrNull() }
        dismissed = outEntries.keys + waiting; val n = name("notforme")
        scope.launch { m.cache.load(n, MEDIA)?.let { dismissedMedia = it + dismissedMedia } }
    }
    private fun saveOut() {
        val id = viewer?.id?.takeIf { it == outFor } ?: return
        prefs.edit().putStringSet("anilist-notForMe-$id-entries", outEntries.mapTo(HashSet()) { "${it.key}:${it.value}" }).putStringSet("anilist-notForMe-$id-pending", waiting.mapTo(HashSet()) { "$it" }).apply()
        val shown = dismissedMedia.filterKeys { it in dismissed }; val n = name("notforme"); if (shown.size == dismissed.size) m.scope.launch { m.cache.save(n, MEDIA, shown) }
    }

    private fun sendOut() {
        if (!signedIn || waiting.isEmpty() || upload?.isActive == true) return
        upload = scope.launch {
            try {
                if (!listExists()) return@launch
                var first = true
                while (true) {
                    val id = waiting.firstOrNull() ?: break
                    if (!first) delay(SPACING); first = false
                    if (id !in dismissed) { waiting = waiting - id; continue }   // undone meanwhile
                    val mine = entry(id)
                    // On your list (watched): it keeps its place, its score and its other custom lists.
                    val e = if (mine != null) client.run<SavedData>(Ask.SAVE, "mediaId" to id, "customLists" to state(mine.id).first + NOT_FOR_ME).entry.id else client.run<SavedData>(Ask.NOT_FOR_ME, "mediaId" to id, "lists" to listOf(NOT_FOR_ME)).entry.id
                    outEntries = outEntries + (id to e); waiting = waiting - id; saveOut()
                    if (id in dismissed) continue
                    delay(SPACING); val back = entry(id)   // undone or planned again while it went up: AniList gets that too
                    if (back?.status == "PLANNING") save(back.media, back.status, back.progress) else undoSeason(id)
                }
            } catch (_: AniListProblem) {}   // offline or busy: the rest goes up with the next refresh
            saveOut()
        }
    }
    /** Adds "Not for me" to your custom lists and keeps every one you have. If they can't be read, nothing is changed. */
    private suspend fun listExists(): Boolean {
        if (listReady) return true
        val now = client.run<OptionsData>(Ask.OPTIONS).viewer?.mediaListOptions?.animeList?.customLists ?: return false
        if (NOT_FOR_ME !in now) { if (client.run<UpdateData>(Ask.SET_LISTS, "lists" to now + NOT_FOR_ME).user?.mediaListOptions?.animeList?.customLists?.contains(NOT_FOR_ME) != true) return false; delay(SPACING) }
        listReady = true; return true
    }

    // Your server's anime: taste, and what you finished

    /** From your list, from this phone, else from AniList. */
    private suspend fun media(ids: Collection<Int>, current: Boolean = false): Map<Int, Media> {
        val saved = kept ?: HashMap(m.cache.load(SERVER_MEDIA, MEDIA_LIST).orEmpty().associateBy { it.id }).also { kept = it }
        val now = System.currentTimeMillis(); val out = HashMap<Int, Media>(); val missing = ArrayList<Int>()
        for (id in ids.toSet()) (entry(id)?.media ?: if (current) fresh[id]?.takeIf { now - it.first < 3_600_000 }?.second else saved[id])?.let { out[id] = it } ?: missing.add(id)
        missing.chunked(50).forEachIndexed { i, part -> if (i > 0) delay(700); for (x in client.run<PageData>(Ask.BY_IDS, "ids" to part, "perPage" to 50).page.media) { out[x.id] = x; saved[x.id] = x; fresh[x.id] = now to x } }
        return out
    }

    /** The anime on your server your AniList says nothing about yet, one vote per show. Your AniList always wins. */
    private suspend fun readTaste() {
        val wanted = ArrayList<Triple<Int, Double, Boolean>>()
        for (t in m.library.history("none")) {
            if (t.why == Why.Planned) continue
            val ids = AnimeSeries.shared.ids(t.item.ids, t.item.type == "Movie"); if (ids.isEmpty() || ids.any { it in dismissed }) continue
            val mine = ids.mapNotNull(::entry); val liked = t.why == Why.Liked
            if (mine.any { it.status != "PLANNING" || it.points > 0 } || (mine.isNotEmpty() && !liked)) continue
            wanted += Triple(mine.firstOrNull()?.mediaId ?: ids[0], if (liked) max(-1.0, t.weight * 0.7) else min(0.3, t.weight), liked)
        }
        val most = wanted.sortedWith(compareByDescending<Triple<Int, Double, Boolean>> { abs(it.second) }.thenBy { it.first }).take(400); val found = media(most.map { it.first })
        taste = most.distinctBy { it.first }.mapNotNull { (id, w, liked) -> found[id]?.let { ServerTaste(it, w, liked) } }
        m.cache.save(SERVER_MEDIA, MEDIA_LIST, taste.map { it.media }.filter { entry(it.id) == null })
    }

    /** Which of these are really finished: every season that is over, going by AniList. A show with a season you don't have isn't. */
    suspend fun checkFinished(all: List<FinishedQuery>): List<FinishedShow> {
        if (all.isEmpty()) return emptyList()
        checkSeries()
        val found = HashMap(media(all.flatMap { it.ids }, true))
        for (step in 0 until 6) { val next = found.values.flatMap(::links).toSet() - found.keys; if (next.isEmpty()) break; val new = media(next, true); if (new.isEmpty()) break; found += new }
        return finishedOf(all.filter { q -> q.ids.none { it in dismissed } }, found)
    }
    fun found(shows: List<FinishedShow>) { if (completing == null) finished = shows }
    fun openSeasons(f: FinishedShow) = f.seasons.filter { entry(it.id)?.status != "COMPLETED" }
    fun isRated(f: FinishedShow) = f.seasons.any { (entry(it.id)?.points ?: 0.0) > 0 }
    fun isListed(f: FinishedShow) = f.seasons.any { entry(it.id) != null }
    /** Finished on the server, but not Completed or not rated on AniList: what's on your lists first. */
    val toRate get() = finished.filter { openSeasons(it).isNotEmpty() || !isRated(it) }.partition(::isListed).let { it.first + it.second }

    /** You just finished this: Completed on AniList, then "How did you like it?". A show you rated keeps its rating. */
    suspend fun markFinished(f: FinishedShow) {
        if (finished.none { it.key == f.key }) finished = finished + f
        val open = openSeasons(f); val first = open.firstOrNull() ?: return; val ask = !isRated(f)
        save(first, "COMPLETED", first.episodes ?: 1); if (ask) finishedPrompt = first
        queue {
            var failed = false
            for (s in open.drop(1)) { delay(SPACING); try { save(s, "COMPLETED", s.episodes ?: 1) } catch (_: AniListProblem) { failed = true } }
            if (failed) m.problem = "Couldn't update every season of ${f.main.name(language)} on AniList. It's under Rate finished in Anime lists."
        }
    }
    /** "Rate what you finished": Completed, with your score where you gave one. */
    fun completeAll(choices: List<Pair<FinishedShow, Int?>>) {
        if (completing != null || choices.isEmpty()) return
        completing = 0 to choices.size
        scope.launch {
            val failed = HashSet<String>()
            choices.forEachIndexed { i, (f, score) ->
                for (s in f.seasons) {
                    val e = entry(s.id); val rate = if ((e?.points ?: 0.0) > 0) null else score?.let { it * 10 }; val done = e?.status == "COMPLETED"
                    if (done && rate == null) continue
                    try { save(s, "COMPLETED", if (done) null else s.episodes ?: 1, rate) } catch (_: AniListProblem) { failed += f.key }
                    delay(SPACING)
                }
                completing = i + 1 to choices.size
            }
            completing = null
            if (failed.isNotEmpty()) m.problem = "${failed.size} couldn't be saved on AniList. They're still on the list: try again."
        }
    }

    // Details and search

    /** What fans recommend with it, minus your list, Not for me and what's on your server; later seasons as their first. */
    suspend fun moreLike(id: Int): List<Media> {
        val recs = try { client.run<DetailData>(Ask.DETAIL, "id" to id).media.recommendations?.nodes.orEmpty().mapNotNull { it.mediaRecommendation } } catch (_: AniListProblem) { return emptyList() }
        val all = roots.collapse(recs); val k = known; val own = owned()
        return all.filter { it.id != id && it.id !in k.byId && it !in k.franchises && it.id !in k.downIds && it !in k.downFranchises && it.isAdult != true && !(m.settings.anilistHideChinese && it.countryOfOrigin == "CN") && it !in own }
    }
    suspend fun media(id: Int): Media? = entry(id)?.media ?: dismissedMedia[id] ?: titles[id]?.third ?: feeds.values.firstNotNullOfOrNull { f -> f.picks.firstOrNull { it.media.id == id }?.media }
        ?: try { client.run<PageData>(Ask.BY_IDS, "ids" to listOf(id), "perPage" to 1).page.media.firstOrNull() } catch (_: AniListProblem) { null }
    suspend fun search(text: String, movies: Boolean?): List<Media> = client.run<PageData>(Ask.SEARCH, "search" to text, "perPage" to 30).page.media.filter { it.format != "MUSIC" && (movies == null || it.isMovie == movies) }
    /** The AniList entry of a TMDB anime: the same name and year; unless `exact`, else the first one of the right kind and year. */
    suspend fun find(t: Title, exact: Boolean = false): Media? {
        val all = client.run<PageData>(Ask.SEARCH, "search" to t.title, "perPage" to 10).page.media.filter { it.isMovie == t.isMovie && it.format != "MUSIC" && (t.year == null || it.seasonYear == null || abs(t.year - it.seasonYear) <= 1) }
        val names = setOfNotNull(TitleKey.make(t.title), t.originalTitle?.let(TitleKey::make))
        return all.firstOrNull { x -> x.names.any { TitleKey.make(it) in names } } ?: if (exact) null else all.firstOrNull()
    }

    @Serializable private class Categories(val all: List<Category>, val at: Long)

    companion object {
        const val NOT_FOR_ME = "Not for me"; const val SPACING = 2_100L; private const val DAY = 86_400_000L; private const val SERVER_MEDIA = "reco-anilist-server-media"
        private val LIST = ListSerializer(ListEntry.serializer()); private val MEDIA_LIST = ListSerializer(Media.serializer()); private val MEDIA = MapSerializer(Int.serializer(), Media.serializer())

        fun tokenIn(part: String?): String? = part.orEmpty().split('&').map { it.split('=', limit = 2) }.firstOrNull { it.size == 2 && it[0] == "access_token" }?.let { java.net.URLDecoder.decode(it[1].replace("+", "%2B"), "UTF-8") }?.ifEmpty { null }

        private fun links(x: Media) = x.relations?.edges.orEmpty().filter { it.relationType == "PREQUEL" || it.relationType == "SEQUEL" }.mapNotNull { e -> e.node?.takeIf { it.type == null || it.type == "ANIME" }?.id }
        fun finishedOf(all: List<FinishedQuery>, found: Map<Int, Media>, series: AnimeSeries = AnimeSeries.shared): List<FinishedShow> {
            val groups = ShowGroups.group(found.values.toList(), series)
            return all.mapNotNull { q ->
                val mine = q.ids.mapNotNull(found::get)
                if (q.movie) return@mapNotNull mine.firstOrNull { it.isMovie }?.let { FinishedShow(q.key, it, listOf(it)) }
                val first = mine.firstOrNull { it.isSeason } ?: return@mapNotNull null
                // Specials don't count, nor a re-cut of the show, which has no prequel or sequel.
                val show = (groups.firstOrNull { g -> g.any { it.id == first.id } } ?: listOf(first)).filter { it.id == first.id || (links(it).isNotEmpty() && series.entry(it.id)?.special != true) }
                // A new season, airing or announced, is an entry of its own and doesn't hold up the show.
                val airing = show.filter { it.status == "RELEASING" || it.status == "HIATUS" }.sumOf { it.available ?: it.episodes ?: 0 }; val over = show.filter { it.status == "FINISHED" }
                if (over.isEmpty() || over.any { (it.episodes ?: 0) == 0 }) return@mapNotNull null
                // Counted over the whole show, since servers number seasons their own way; a few episodes may differ, never a whole season.
                val total = over.sumOf { it.episodes!! }; val slack = minOf(3, total * 4 / 100, over.minOf { it.episodes!! } - 1)
                if (q.watched < total - max(0, slack) || (airing > 0 && q.watched > total + airing + 3)) null else FinishedShow(q.key, over.first(), over)
            }
        }
    }
}
