package com.jelly.jellyreco.anilist

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

@Serializable data class MediaTitle(val romaji: String? = null, val english: String? = null, val native: String? = null, val userPreferred: String? = null)
@Serializable data class Cover(val large: String? = null, val extraLarge: String? = null, val color: String? = null)
@Serializable data class Airing(val episode: Int = 0, val airingAt: Long = 0)
@Serializable data class Tag(val name: String, val rank: Int? = null, val isMediaSpoiler: Boolean? = null, val category: String? = null)
@Serializable data class RelatedNode(val id: Int, val type: String? = null, val format: String? = null, val episodes: Int? = null, val title: MediaTitle? = null)
@Serializable data class RelatedEdge(val relationType: String? = null, val node: RelatedNode? = null)
@Serializable data class Related(val edges: List<RelatedEdge>? = null)

/** An anime as AniList has it: one entry per season. */
@Serializable
data class Media(
    val id: Int, val idMal: Int? = null, val title: MediaTitle = MediaTitle(), val coverImage: Cover? = null, val bannerImage: String? = null, val format: String? = null, val status: String? = null,
    val episodes: Int? = null, val duration: Int? = null, val season: String? = null, val seasonYear: Int? = null, val averageScore: Int? = null, val meanScore: Int? = null, val popularity: Int? = null,
    val genres: List<String>? = null, val countryOfOrigin: String? = null, val isAdult: Boolean? = null, val siteUrl: String? = null, val nextAiringEpisode: Airing? = null, val description: String? = null,
    val tags: List<Tag>? = null, val relations: Related? = null,
) {
    fun name(language: String): String = when (language) {
        "english" -> title.english ?: title.romaji ?: title.userPreferred ?: title.native
        "native" -> title.native ?: title.romaji ?: title.english ?: title.userPreferred
        else -> title.romaji ?: title.english ?: title.userPreferred ?: title.native
    } ?: "Untitled"
    val names get() = listOfNotNull(title.english, title.romaji, title.native, title.userPreferred).filter { it.isNotEmpty() }
    val cover get() = coverImage?.extraLarge ?: coverImage?.large
    val thumb get() = coverImage?.large ?: coverImage?.extraLarge
    val isMovie get() = format == "MOVIE"

    /** Episodes that can be watched now. */
    val available get() = nextAiringEpisode?.let { maxOf(0, it.episode - 1) } ?: episodes.takeIf { status == "FINISHED" }

    val formatLabel get() = when (format) { "TV", "OVA", "ONA" -> format; "TV_SHORT" -> "TV Short"; "MOVIE" -> "Movie"; "SPECIAL" -> "Special"; "MUSIC" -> "Music"; null -> "—"; else -> format.lowercase().replaceFirstChar(Char::uppercase) }
    val seasonLabel get() = if (season != null && seasonYear != null) "${season.lowercase().replaceFirstChar(Char::uppercase)} $seasonYear" else seasonYear?.toString()
    val facts get() = listOfNotNull(formatLabel, episodes?.let { "$it eps" }, seasonLabel).joinToString(" · ")
    val visibleTags get() = tags.orEmpty().filter { it.isMediaSpoiler != true }

    val plainDescription: String get() {
        if (description.isNullOrEmpty()) return "No synopsis available."
        var t = description.replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        for ((k, v) in ENTITIES) t = t.replace(k, v)
        return t.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun prequels() = relations?.edges.orEmpty().filter { e -> e.relationType == "PREQUEL" && e.node != null && (e.node.type == null || e.node.type == "ANIME") && Seasons.sameShow(title, e.node.title) }
    /** The entry right before this one in the same show (any format: AniList sometimes puts an OVA between seasons). */
    val prequelId: Int? get() = prequels().let { p -> (p.firstOrNull { Seasons.isSeries(it.node?.format) } ?: p.firstOrNull())?.node?.id }
    val isSeason get() = Seasons.isSeason(format, episodes)
    /** Continues an earlier entry of the same show: everywhere but in the season list, the first season stands for it. */
    val isLaterSeason: Boolean get() {
        if (!isSeason) return false
        val p = prequels()
        return p.any { Seasons.isSeason(it.node?.format, it.node?.episodes) } || (p.isNotEmpty() && (Seasons.hasMarker(title) || Seasons.endsWithNumber(title)))
    }

    companion object { private val ENTITIES = listOf("&quot;" to "\"", "&amp;" to "&", "&#039;" to "'", "&apos;" to "'", "&lt;" to "<", "&gt;" to ">", "&mdash;" to "—", "&ndash;" to "–", "&hellip;" to "…") }
}

@Serializable
data class ListEntry(
    val id: Int, val mediaId: Int, val status: String, val score: Double? = null, val progress: Int? = null, val updatedAt: Long? = null, val createdAt: Long? = null, val media: Media,
) { val points get() = score ?: 0.0 }

/** Seasons of one show against everything else (the iPhone's Seasons, word for word). When in doubt, a title is its own show. */
object Seasons {
    private val SERIES = setOf("TV", "TV_SHORT", "ONA")
    fun isSeries(format: String?) = format in SERIES
    /** At least 3 episodes, or not known yet: a one-episode prologue never stands for the show. */
    fun isSeason(format: String?, episodes: Int?) = isSeries(format) && (episodes ?: 3) >= 3

    private fun plain(s: String?) = s.orEmpty().lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
    fun sameShow(a: MediaTitle?, b: MediaTitle?): Boolean {
        for ((x, y) in listOf(a?.romaji to b?.romaji, a?.english to b?.english)) {
            val p = plain(x); val q = plain(y)
            if (p.isEmpty() || q.isEmpty()) continue
            val shorter = minOf(p.length, q.length)
            if (p.commonPrefixWith(q).length >= minOf(shorter, maxOf(8, shorter * 6 / 10))) return true
        }
        return false
    }

    private val WORD = Regex("[\\p{L}\\p{N}]+")
    fun words(s: String?) = WORD.findAll(s.orEmpty().lowercase(Locale.ROOT)).map { it.value }.toList()
    // "v" and "x" are left out on purpose: too many titles end in a letter that isn't a season.
    private val ROMAN = setOf("ii", "iii", "iv", "vi", "vii", "viii", "ix")
    private val UNITS = setOf("season", "part", "cour")
    private val ORDINAL = setOf("second", "third", "fourth", "fifth", "sixth", "final")
    private fun isCount(w: String, before: String) = w in ROMAN || (before in UNITS && w.toIntOrNull()?.let { it in 1..20 } == true)
    private fun isOrdinal(w: String) = w in ORDINAL || (w.length >= 3 && (w.dropLast(2).toIntOrNull() ?: 0) >= 1 && w.takeLast(2) in setOf("st", "nd", "rd", "th"))

    /** The title's words without its season marks, and whether there were any. */
    fun split(title: String?): Pair<List<String>, Boolean> {
        val w = words(title).toMutableList(); val n = w.size
        fun drop(k: Int) = repeat(k) { w.removeAt(w.lastIndex) }
        while (w.size > 1) {
            val last = w.last(); val before = if (w.size > 2) w[w.size - 2] else ""
            if (isCount(last, before)) drop(if (before in UNITS) 2 else 1)
            else if (last in UNITS && isOrdinal(before)) { drop(2); if (w.size > 1 && w.last() == "the") drop(1) }
            else break
        }
        return w to (w.size < n)
    }
    fun hasMarker(t: MediaTitle?) = split(t?.romaji).second || split(t?.english).second
    /** "KonoSuba 3": only counts together with an earlier season, since first seasons end in a number too. */
    fun endsWithNumber(t: MediaTitle?) = listOf(t?.romaji, t?.english).any { x -> words(x).let { it.size > 1 && it.last().toIntOrNull()?.let { n -> n in 2..20 } == true } }
}

/** Shows by their title without season marks, so other seasons of them aren't suggested. */
class ListFranchises(media: List<Media> = emptyList()) {
    private val plain = HashSet<String>(); private val seasons = HashSet<String>()
    init { for (m in media) if (Seasons.isSeries(m.format)) for (t in listOf(m.title.romaji, m.title.english)) { val (base, marked) = Seasons.split(t); if (base.isNotEmpty()) (if (marked) seasons else plain) += base.joinToString(" ") } }
    operator fun contains(m: Media): Boolean = Seasons.isSeries(m.format) && listOf(m.title.romaji, m.title.english).any { t ->
        val (base, marked) = Seasons.split(t); val key = base.joinToString(" "); base.isNotEmpty() && (key in seasons || (marked && key in plain))
    }
}

/** One row per show: seasons with one IMDb id are one show, whatever each is called; a sequel has its own id. */
object ShowGroups {
    private fun sameNumbered(a: MediaTitle, b: MediaTitle): Boolean {
        fun base(t: String) = Seasons.split(t).first.let { w -> if (w.size > 1 && w.last().toIntOrNull()?.let { it in 2..20 } == true) w.dropLast(1) else w }
        fun head(t: String) = t.lastIndexOf(" - ").takeIf { it >= 0 }?.let { t.take(it) }
        for ((x, y) in listOf(a.romaji to b.romaji, a.english to b.english)) {
            if (x == null || y == null) continue
            val p = base(x); if (p.isNotEmpty() && p == base(y)) return true
            val u = head(x); val v = head(y); if (u != null && v != null && base(u) == base(v)) return true
        }
        return false
    }
    private class Sets {
        private val parent = HashMap<Int, Int>()
        fun find(id: Int): Int { var r = id; while (true) { val p = parent[r] ?: break; if (p == r) break; r = p }; parent[id] = r; return r }
        fun join(a: Int, b: Int) { val x = find(a); val y = find(b); parent[x] = y }
    }
    private val SEASON = listOf("WINTER", "SPRING", "SUMMER", "FALL")
    fun aired(m: Media) = (m.seasonYear ?: 9999) * 10 + SEASON.indexOf(m.season).let { if (it < 0) 4 else it }

    /** These entries as shows, the earliest season first. */
    fun group(media: List<Media>, series: AnimeSeries = AnimeSeries.shared): List<List<Media>> {
        val linked = Sets(); val show = Sets()
        for (m in media) for (e in m.relations?.edges.orEmpty()) {
            val n = e.node ?: continue
            if ((e.relationType == "PREQUEL" || e.relationType == "SEQUEL") && (n.type == null || n.type == "ANIME")) linked.join(m.id, n.id)
        }
        val seasons = media.filter { it.isSeason }.distinctBy { it.id }.sortedWith(compareBy({ aired(it) }, { it.id }))
        val first = HashMap<String, Media>()
        for (m in seasons) { val s = series.entry(m.id) ?: continue; if (s.special) continue; first[s.series]?.let { show.join(m.id, it.id) } ?: run { first[s.series] = m } }
        seasons.forEachIndexed { i, m ->
            val chain = linked.find(m.id); val s = series.entry(m.id)
            if (s != null) {
                // A short series among the specials counts when it comes before or after the seasons.
                if (s.special) first[s.series]?.let { if (linked.find(it.id) == chain) show.join(m.id, it.id) }
            } else (seasons.take(i).reversed() + seasons.drop(i + 1).filter { series.entry(it.id) != null })
                .firstOrNull { linked.find(it.id) == chain && sameNumbered(m.title, it.title) }?.let { show.join(m.id, it.id) }
        }
        return seasons.groupBy { show.find(it.id) }.values.toList()
    }
}

/** A title without accents, case, signs and season marks, to compare names. */
object TitleKey {
    private val TAIL = Regex("\\b(\\d+(st|nd|rd|th)\\s+season|season\\s*\\d*|part\\s*\\d+|cour\\s*\\d+|final season|the movie)\\b.*$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    fun make(s: String) = TAIL.replace(Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFKD).replace(Regex("\\p{Mn}+"), ""), "").filter(Char::isLetterOrDigit)
}

@Serializable
data class Category(val name: String, val genre: Boolean) {
    val id get() = (if (genre) "genre:" else "tag:") + name
    /** Its shows only appear where this category is picked. */
    val adult get() = genre && name == "Hentai"
    fun matches(m: Media) = if (genre) name in m.genres.orEmpty() else m.tags.orEmpty().any { it.name == name && (it.rank ?: 0) >= 45 }
    companion object {
        private fun t(n: String) = Category(n, false); private fun g(n: String) = Category(n, true)
        val FEATURED = listOf(
            t("Isekai"), g("Romance"), g("Ecchi"), g("Action"), g("Fantasy"), t("Reincarnation"), t("Harem"), g("Comedy"), t("Magic"), t("Super Power"), g("Adventure"), g("Slice of Life"), t("School"),
            g("Drama"), t("Demons"), g("Mystery"), g("Psychological"), g("Sci-Fi"), t("Revenge"), g("Supernatural"), g("Horror"), g("Sports"), g("Mecha"), g("Thriller"), g("Hentai"),
        )
    }
}
