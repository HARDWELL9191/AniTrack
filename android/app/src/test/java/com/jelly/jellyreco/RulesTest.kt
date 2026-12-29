package com.jelly.jellyreco

import com.jelly.jellyreco.data.AniList
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Jellyfin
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
        assertEquals("13+", AniList.ageLabel("PG", "Teens 13 or older"))
        assertEquals("PG", AniList.ageLabel("PG", "Children"))
        assertEquals("17+", AniList.ageLabel("R", null))
        assertEquals("18+", AniList.ageLabel("R18", null))
        assertEquals(null, AniList.ageLabel(null, null))
    }

    @Test fun addresses() {
        assertEquals(listOf("https://a.b/", "http://a.b/", "http://a.b:8096/"), Jellyfin.addresses("a.b").map { "$it" })
        assertEquals(listOf("https://10.0.0.2:8096/", "http://10.0.0.2:8096/"), Jellyfin.addresses("10.0.0.2:8096").map { "$it" })
        assertEquals(listOf("https://x.y/jf"), Jellyfin.addresses(" https://x.y/jf/web/index.html ").map { "$it" })
    }
}
