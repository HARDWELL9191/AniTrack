package com.jelly.jellyreco.data

import java.util.Locale

/** The iPhone app's rules that need neither a screen nor a server, so tests can check them. */
object Rules {
    /** The episode played last, when it's one you're partway through watching again (Jellyfin 12 keeps its watched mark). */
    fun rewatching(eps: List<Item>): Item? =
        eps.filter { it.userData?.lastPlayed != null }.maxByOrNull { it.userData!!.lastPlayed!! }?.takeIf { it.played && it.resumeTicks > 0 }

    /** Where Play starts a show (episodes in Jellyfin's order). Never a special while regular episodes are left. */
    fun startEpisode(eps: List<Item>, nextUp: Item?, played: (Item) -> Boolean = Item::played, special: (Item) -> Boolean = Item::isSpecialEpisode): Item? {
        rewatching(eps)?.let { return it }
        if (nextUp != null && !special(nextUp)) return nextUp
        if (nextUp != null && nextUp.resumeTicks > 0 && !played(nextUp)) return nextUp
        val regular = eps.filterNot(special)
        regular.firstOrNull { it.resumeTicks > 0 && !played(it) }?.let { return it }
        val last = regular.indexOfLast(played)
        if (last >= 0) regular.drop(last + 1).firstOrNull { !played(it) }?.let { return it }
        regular.firstOrNull { !played(it) }?.let { return it }
        // Every regular episode watched: now the specials.
        return nextUp ?: eps.firstOrNull { !played(it) } ?: regular.firstOrNull() ?: eps.firstOrNull()
    }

    fun specialsLast(seasons: List<Item>) = seasons.sortedBy { it.isSpecialsSeason }

    /** The season a show's page opens on: the one being watched, else the first unfinished one; Specials only at the end. */
    fun openingSeason(seasons: List<Item>, up: Item?, played: (Item) -> Boolean = Item::played): String? {
        val now = seasons.firstOrNull { it.id == up?.seasonId }
        return now?.takeIf { !it.isSpecialsSeason }?.id ?: seasons.firstOrNull { !it.isSpecialsSeason && !played(it) }?.id
            ?: seasons.firstOrNull { !played(it) }?.id ?: seasons.firstOrNull()?.id
    }

    private val HOME = listOf("smalllibrarytiles", "resume", "resumeaudio", "resumebook", "livetv", "nextup", "latestmedia", "none", "none", "none")

    /** Home's sections 0-9 as set on the server, else Jellyfin's own defaults. */
    fun homeSections(prefs: Map<String, String>): List<String> = HOME.mapIndexed { i, default ->
        val raw = prefs["homesection$i"].orEmpty().ifEmpty { default }
        (if (raw == "folders") HOME[0] else raw).lowercase(Locale.ROOT)
    }

    fun sameId(id: String) = id.lowercase(Locale.ROOT).replace("-", "")
    private val NOT_IN_LATEST = setOf("playlists", "livetv", "boxsets", "channels", "folders")
    fun latestLibraries(all: List<Item>, excluded: List<String>): List<Item> {
        val out = excluded.map(::sameId).toSet()
        return all.filter { it.collectionType !in NOT_IN_LATEST && sameId(it.id) !in out }
    }

    /** "Recently added" as shows and films: an episode or season stands for its show, each show once. */
    fun latestIds(raw: List<Item>): List<String> = raw.map { it.seriesId?.takeIf { _ -> it.type == "Season" || it.type == "Episode" } ?: it.id }.distinct()

    private val AGES = buildMap {
        for (k in listOf("G", "PG", "U", "L", "E", "TP", "AL", "ALL", "A", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG", "12A", "PG12")) put(k, "PG")
        for (k in listOf("PG-13", "TV-14", "M", "14A", "MA15+", "R15+")) put(k, "13+")
        for (k in listOf("R", "TV-MA")) put(k, "17+")
        for (k in listOf("NC-17", "R18", "R18+", "X", "X18+", "18A", "R-18")) put(k, "18+")
    }

    /** The four age bubbles: PG (under 13), 13+ (13-16), 17+, 18+. */
    fun age(certification: String?): String? {
        val c = certification?.trim()?.uppercase(Locale.ROOT) ?: return null
        AGES[c]?.let { return it }
        // Jellyfin stores many ratings with a country in front ("DE-16", "AU-M").
        if (c.length > 2 && c[2] == '-' && c.take(2).all(Char::isLetter) && c.take(2) !in setOf("TV", "PG", "NC")) return age(c.drop(3))
        val n = Regex("\\d+").find(c)?.value?.toIntOrNull() ?: return null
        return when { n < 13 -> "PG"; n <= 16 -> "13+"; n == 17 -> "17+"; else -> "18+" }
    }
}

/** Times and sizes in the iPhone app's words. */
object Fmt {
    fun runtime(seconds: Double): String {
        val t = Math.round(seconds); val h = t / 3600; val m = t % 3600 / 60
        return if (h > 0) (if (m > 0) "${h}h ${m}m" else "${h}h") else "${maxOf(m, 1)}m"
    }
    fun bitrate(bits: Long) = if (bits >= 1_000_000) "%.1f Mbps".format(Locale.ROOT, bits / 1e6) else "${bits / 1000} kbps"
    fun clock(seconds: Double): String {
        if (!seconds.isFinite() || seconds < 0) return "--:--"
        val t = seconds.toLong(); val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s) else "%d:%02d".format(Locale.ROOT, m, s)
    }
}
