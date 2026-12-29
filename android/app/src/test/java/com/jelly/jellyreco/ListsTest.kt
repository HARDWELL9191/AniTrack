package com.jelly.jellyreco

import com.jelly.jellyreco.anilist.*
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.UserData
import com.jelly.jellyreco.lists.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ListsTest {
    private fun t(n: Int) = Title("tmdbMovie", n, "Film $n")
    private fun json(l: List<Title>): List<JsonElement> = l.map { AppJson.encodeToJsonElement(Title.serializer(), it) }
    private fun merge(local: List<Title>, base: List<Title>, server: List<JsonElement>) = Merge.into(local, base, server, { it.id }, { Title.read(it) }, { AppJson.encodeToJsonElement(Title.serializer(), it) })
    private fun ids(l: List<JsonElement>) = l.mapNotNull { Title.read(it)?.sourceId }

    @Test fun changesFromSeveralDevicesAreMerged() {
        // Here: 9 added on top, 2 removed. Another device meanwhile: 5 added, 3 removed.
        assertEquals(listOf(9, 5, 1), ids(merge(listOf(t(9), t(1), t(3)), listOf(t(1), t(2), t(3)), json(listOf(t(5), t(1), t(2))))))
        // Added before the first load, and there already: once.
        assertEquals(listOf(1, 2), ids(merge(listOf(t(1)), emptyList(), json(listOf(t(2), t(1))))))
        // Old ones folded in at the end stay at the end.
        assertEquals(listOf(9, 1, 7), ids(merge(listOf(t(9), t(1), t(7)), listOf(t(1)), json(listOf(t(1))))))
    }

    @Test fun whatThisVersionCantReadStays() {
        val odd = (AppJson.parseToJsonElement("""[{"source":"somethingNew","sourceId":4,"title":"?"},{"source":"tmdbTV","sourceId":8,"title":"Show","seasons":"three"}]""") as JsonArray).toList()
        val out = merge(listOf(t(1)), emptyList(), odd)
        assertTrue(odd[0] in out); assertEquals(3, out.size)
        assertEquals("Show", Title.read(odd[1])!!.title)   // one bad field doesn't lose the title
        assertNull(Listed.read(AppJson.parseToJsonElement("""{"addedAt":1,"external":{"source":"somethingNew","sourceId":4}}""")))
    }

    /** The iPhone reads what's written here: its own names, and only fields that have a value. */
    @Test fun savedTheIPhonesWay() {
        val o = AppJson.encodeToJsonElement(Listed.serializer(), Listed(name = "Film 1", external = t(1), addedAt = 5.5)).jsonObject
        assertEquals(setOf("name", "external", "addedAt"), o.keys)
        // Swift can't read a title that lacks one of these.
        assertTrue(o["external"]!!.jsonObject.keys.containsAll(listOf("source", "sourceId", "title", "overview", "genres", "tags", "isAdult")))
        assertFalse("null" in o.toString())
    }

    @Test fun whatWatchingSays() {
        val now = Instant.parse("2026-12-29T00:00:00Z"); val film = Item("a", type = "Movie"); val show = Item("b", type = "Series", allCount = 10)
        fun s(i: Item, d: UserData?, planned: Double? = null) = Signal.of(i, d, planned, true, now)
        assertNull(s(film, null)); assertEquals(0.5, s(film, null, 0.5)!!, 1e-9); assertEquals(1.0, s(film, UserData(played = true, count = 1))!!, 1e-9); assertEquals(1.4, s(film, UserData(played = true, count = 9))!!, 1e-9)
        assertEquals(0.7, s(show, UserData(unplayed = 5, lastPlayed = "2026-12-20T00:00:00Z"))!!, 1e-9); assertEquals(-0.6, s(show, UserData(unplayed = 8, lastPlayed = "2026-08-01T00:00:00Z"))!!, 1e-9)
        assertEquals(-0.4, s(film, UserData(percent = 10.0, lastPlayed = "2026-10-01T00:00:00Z"))!!, 1e-9); assertEquals(1.9, s(film, UserData(played = true, count = 1, favourite = true))!!, 1e-9); assertEquals(-1.0, s(film, UserData(played = true, likes = false))!!, 1e-9)
    }

    private fun season(id: Int, eps: Int?, status: String = "FINISHED", before: Int? = null, after: Int? = null, airing: Int? = null) = Media(
        id, title = MediaTitle("Show"), format = "TV", status = status, episodes = eps, seasonYear = 2000 + id, nextAiringEpisode = airing?.let { Airing(it) },
        relations = Related(listOfNotNull(before?.let { RelatedEdge("PREQUEL", RelatedNode(it, "ANIME", "TV", 12, MediaTitle("Show"))) }, after?.let { RelatedEdge("SEQUEL", RelatedNode(it, "ANIME", "TV", 12, MediaTitle("Show"))) })),
    )
    @Test fun finishedMeansEverySeasonThatIsOver() {
        val series = AnimeSeries("tt1:1,2,3")
        fun done(watched: Int, vararg m: Media) = AniListAccount.finishedOf(listOf(FinishedQuery("k", listOf(1), false, watched)), m.associateBy { it.id }, series).firstOrNull()?.seasons?.map { it.id }
        val a = season(1, 12, after = 2); val b = season(2, 12, before = 1, after = 3)
        assertEquals(listOf(1, 2), done(24, a, b)); assertNull("a season is missing", done(12, a, b))
        assertEquals("an airing season doesn't hold it up", listOf(1, 2), done(24, a, b, season(3, 12, "RELEASING", 2, airing = 4)))
        assertNull("far more episodes than the show has", done(60, a, b, season(3, 12, "RELEASING", 2, airing = 4)))
        assertNull(done(24, a, season(2, null, before = 1)))
    }

    @Test fun aniListSendsTheTokenBack() {
        assertEquals("a.b-c", AniListAccount.tokenIn("access_token=a.b-c&token_type=Bearer&expires_in=31536000")); assertEquals("a+b", AniListAccount.tokenIn("x=1&access_token=a+b"))
        assertNull(AniListAccount.tokenIn("error=access_denied")); assertNull(AniListAccount.tokenIn(null)); assertNull(AniListAccount.tokenIn("access_token="))
    }
    @Test fun animeLibrariesByName() { assertEquals(AnimeLibrary.Shows, AnimeLibrary.of(" ANIME ")); assertEquals(AnimeLibrary.Movies, AnimeLibrary.of("Anime  Movies")); assertNull(AnimeLibrary.of("Anime Series")) }

    @Test fun foundOnYourServer() {
        val i = ServerIndex(listOf(Item("1", name = "Dune", type = "Movie", year = 1984), Item("2", name = "Dune", type = "Movie", year = 2021, ids = mapOf("Tmdb" to "438631")), Item("3", name = "Overlord", type = "Series", year = 2015)))
        assertEquals("2", i.find(Title("tmdbMovie", 438631))?.id); assertEquals("1", i.find(Title("tmdbMovie", 841, "Dune", year = 1984))?.id); assertNull(i.find(Title("tmdbMovie", 5, "Dune", year = 2000)))
        assertEquals("3", i.find(Media(9, title = MediaTitle("Overlord Season 2"), format = "TV", seasonYear = 2018))?.id)
    }
}
