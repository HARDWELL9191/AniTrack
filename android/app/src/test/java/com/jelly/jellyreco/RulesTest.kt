package com.jelly.jellyreco

import com.jelly.jellyreco.anilist.AgeRatings
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Rules
import com.jelly.jellyreco.data.Saved
import com.jelly.jellyreco.data.SavedUser
import com.jelly.jellyreco.data.UserData
import com.jelly.jellyreco.player.HdrSubtitleColors
import com.jelly.jellyreco.player.MediaStream
import com.jelly.jellyreco.player.PgsParser
import com.jelly.jellyreco.player.TrackChoice
import com.jelly.jellyreco.player.UserConfiguration
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Serializable data class Pair2(val audio: Int? = null, val sub: Int? = null)
    @Serializable data class HandPick(val language: String? = null, val title: String? = null, val off: Boolean = false)
    @Serializable data class Hand(val audio: HandPick? = null, val sub: HandPick? = null)
    @Serializable data class Case(
        val name: String, val streams: List<MediaStream>, val server: Pair2, val picked: Pair2, val config: UserConfiguration? = null, val hand: Hand = Hand(), val want: Pair2,
    )

    /** The same cases the iPhone and PC apps are checked with. */
    @Test fun trackCases() {
        val cases = AppJson.decodeFromString<List<Case>>(javaClass.getResource("/track_cases.json")!!.readText())
        assertTrue(cases.size >= 46)
        val failed = cases.filter { c ->
            fun pick(h: HandPick?) = h?.let { TrackChoice.Pick(it.language, it.title, off = it.off) }
            val got = TrackChoice.choose(
                c.streams, TrackChoice.Tracks(c.server.audio, c.server.sub), TrackChoice.Tracks(c.picked.audio, c.picked.sub), c.config,
                TrackChoice.Picks(pick(c.hand.audio), pick(c.hand.sub)),
            )
            got.audio != c.want.audio || (got.subtitle ?: -1) != (c.want.sub ?: -1)
        }
        println("${cases.size} track cases, ${failed.size} failed")
        assertEquals(emptyList<String>(), failed.map { it.name })
    }

    @Test fun pictureSubtitleWhiteIsWhite() {
        assertEquals(0xFFFFFFFF.toInt(), PgsParser.color(235, 128, 128, 255))   // normal films
        assertEquals(0xFF000000.toInt(), PgsParser.color(16, 128, 128, 255))
        // HDR films: white is stored at 58 % (203 nits), about 143 in video range.
        val stored = PgsParser.color(143, 128, 128, 255)
        assertTrue("stored as ${stored and 0xFF}", (stored and 0xFF) in 140..155)
        val shown = HdrSubtitleColors.convert(stored)
        for (shift in listOf(0, 8, 16)) assertTrue("shown as ${shown shr shift and 0xFF}", (shown shr shift and 0xFF) >= 250)
        assertEquals(0, HdrSubtitleColors.convert(0))
        assertEquals(203.0, HdrSubtitleColors.pqToNits(0.5807), 1.0)
    }

    @Test fun ages() {
        assertEquals("13+", AgeRatings.label("PG", "Teens 13 or older"))
        assertEquals("PG", AgeRatings.label("PG", "Children"))
        assertEquals("17+", AgeRatings.label("R", null))
        assertEquals("18+", AgeRatings.label("R18", null))
        assertEquals(null, AgeRatings.label(null, null))
    }

    @Test fun addresses() {
        assertEquals(listOf("http://a.b/", "https://a.b/"), Jellyfin.addresses("a.b").map { "$it" })
        assertEquals(listOf("http://10.0.0.2:8096/", "https://10.0.0.2:8096/"), Jellyfin.addresses("10.0.0.2:8096").map { "$it" })
        assertEquals(listOf("https://x.y/jf"), Jellyfin.addresses(" https://x.y/jf/web/index.html ").map { "$it" })
    }

    private fun ep(season: Int, n: Int, played: Boolean = false, at: Long = 0, last: String? = null) =
        Item("s${season}e$n", type = "Episode", season = season, number = n, seasonId = "s$season", userData = UserData(at, played, lastPlayed = last))

    /** Rewatch first, then Next Up, then season 1; specials only when nothing else is left. */
    @Test fun wherePlayStartsAShow() {
        val special = ep(0, 1)
        assertEquals("s1e1", Rules.startEpisode(listOf(special, ep(1, 1), ep(1, 2)), null)?.id)
        assertEquals("s1e1", Rules.startEpisode(listOf(special, ep(1, 1), ep(1, 2)), special)?.id)
        assertEquals("s0e1", Rules.startEpisode(listOf(ep(0, 1, at = 5), ep(1, 1)), ep(0, 1, at = 5))?.id)
        assertEquals("s1e2", Rules.startEpisode(listOf(ep(1, 1, true), ep(1, 2), ep(1, 3)), ep(1, 2))?.id)
        assertEquals("s1e4", Rules.startEpisode(listOf(ep(1, 1), ep(1, 2), ep(1, 3, true), ep(1, 4)), null)?.id)
        val again = listOf(ep(1, 1, true, 9, "2026-12-28T10:00:00Z"), ep(1, 2, true, last = "2026-12-01T10:00:00Z"), ep(1, 3))
        assertEquals("s1e1", Rules.startEpisode(again, ep(1, 3))?.id)
        assertEquals("s0e1", Rules.startEpisode(listOf(special, ep(1, 1, true)), null)?.id)
        assertEquals("s1e1", Rules.startEpisode(listOf(ep(0, 1, true), ep(1, 1, true)), null)?.id)
        assertEquals(null, Rules.startEpisode(emptyList(), null))
    }

    @Test fun showOpensOnTheRightSeason() {
        fun season(n: Int, played: Boolean = false) = Item("s$n", type = "Season", number = n, userData = UserData(played = played))
        val all = Rules.specialsLast(listOf(season(0), season(1, true), season(2), season(3)))
        assertEquals(listOf("s1", "s2", "s3", "s0"), all.map { it.id })
        assertEquals("s2", Rules.openingSeason(all, null))
        assertEquals("s3", Rules.openingSeason(all, ep(3, 1)))
        assertEquals("s2", Rules.openingSeason(all, ep(0, 1)))
        assertEquals("s0", Rules.openingSeason(listOf(season(1, true), season(0)), null))
    }

    @Test fun homeFollowsTheServer() {
        assertEquals(listOf("smalllibrarytiles", "resume", "resumeaudio", "resumebook", "livetv", "nextup", "latestmedia", "none", "none", "none"), Rules.homeSections(emptyMap()))
        val own = Rules.homeSections(mapOf("homesection0" to "NextUp", "homesection1" to "folders", "homesection6" to ""))
        assertEquals(listOf("nextup", "smalllibrarytiles"), own.take(2)); assertEquals("latestmedia", own[6])
        val libs = listOf(Item("AB-1", collectionType = "tvshows"), Item("c", collectionType = "movies"), Item("d", collectionType = "boxsets"))
        assertEquals(listOf("c"), Rules.latestLibraries(libs, listOf("ab1")).map { it.id })
        val raw = listOf(Item("e1", type = "Episode", seriesId = "show"), Item("film", type = "Movie"), Item("s", type = "Season", seriesId = "show"))
        assertEquals(listOf("show", "film"), Rules.latestIds(raw))
    }

    @Test fun ageBubbles() {
        val want = mapOf("PG-13" to "13+", "TV-14" to "13+", "TV-MA" to "17+", "DE-16" to "13+", "FSK 16" to "13+", "GB-15" to "13+", "AU-M" to "13+", "NC-17" to "18+", "12" to "PG", "DE-18" to "18+", "NR" to null)
        for ((k, v) in want) assertEquals(k, v, Rules.age(k))
    }

    @Test fun linesUnderTitles() {
        assertEquals("S1E2-3 · Show · 24m", ep(1, 2).copy(numberEnd = 3, seriesName = "Show", ticks = 14_400_000_000).subtitle)
        assertEquals("2013–2023", Item("a", type = "Series", year = 2013, status = "Ended", ended = "2023-11-05T00:00:00Z").subtitle)
        assertEquals("2020–present", Item("a", type = "Series", year = 2020, status = "Continuing").subtitle)
        assertEquals("2026 · 1h 30m", Item("a", type = "Movie", year = 2026, ticks = 54_000_000_000).subtitle)
    }

    /** Several servers and accounts: switching, signing out and a second address never lose another account. */
    @Test fun accountsStayApart() {
        val two = Saved().withServer("A", "Home", "http://10.0.0.2:8096", "10.11").signedIn("A", SavedUser("u1", "One", "t1")).signedIn("A", SavedUser("u2", "Two", "t2"))
        assertEquals("u2", two.currentUser?.id); assertEquals(2, two.currentServer!!.users.size)
        val away = two.withServer("A", "Home", "https://jf.example.com", "10.11")
        assertEquals(listOf("https://jf.example.com", "http://10.0.0.2:8096"), away.currentServer!!.urls); assertEquals(2, away.currentServer!!.users.size)
        val again = two.signedIn("A", SavedUser("u1", "One", "new"))
        assertEquals("new", again.currentUser?.token); assertEquals(2, again.currentServer!!.users.size)
        val out = two.withoutUser("A", "u2"); assertEquals(null, out.currentUser); assertEquals("u1", out.next().currentUser?.id)
        assertEquals("u2", two.withoutUser("A", "u1").currentUser?.id)
        assertEquals(null, two.withoutServer("A").next().currentUser)
    }
}
