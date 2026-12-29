package com.jelly.jellyreco

import com.jelly.jellyreco.anilist.AniListClient
import com.jelly.jellyreco.anilist.AnimeSeries
import com.jelly.jellyreco.anilist.Ask
import com.jelly.jellyreco.anilist.Cover
import com.jelly.jellyreco.anilist.ListEntry
import com.jelly.jellyreco.anilist.Matcher
import com.jelly.jellyreco.anilist.Media
import com.jelly.jellyreco.anilist.MediaTitle
import com.jelly.jellyreco.anilist.Owned
import com.jelly.jellyreco.anilist.PageData
import com.jelly.jellyreco.anilist.Recommender
import com.jelly.jellyreco.anilist.SeasonRoots
import com.jelly.jellyreco.anilist.Seasons
import com.jelly.jellyreco.anilist.ShowGroups
import com.jelly.jellyreco.anilist.TasteProfile
import com.jelly.jellyreco.anilist.TitleKey
import com.jelly.jellyreco.player.batteryText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AnimeTest {
    private val builtIn = File("src/main/assets/data/anime_series.txt").readText().substringAfter('\n').trim()
    private val series = AnimeSeries(builtIn)

    /** Opening Playback Info crashed on this line. */
    @Test fun batteryLine() = assertEquals("80 %, 31 °C", batteryText(80, 312))

    @Test fun seasonMarks() {
        assertEquals(listOf("tensei", "shitara", "slime", "datta", "ken") to true, Seasons.split("Tensei Shitara Slime Datta Ken 2nd Season Part 2"))
        assertEquals(listOf("overlord") to true, Seasons.split("Overlord IV"))
        assertEquals(false, Seasons.split("Mob Psycho 100").second); assertEquals(false, Seasons.split("Kaiju No. 8").second)
        assertEquals(TitleKey.make("KonoSuba"), TitleKey.make("Konosuba Season 2")); assertEquals("pokemon", TitleKey.make("Pokémon"))
    }

    /** The same shows the iPhone app is checked with, on live AniList data: every season one row, sequels their own. */
    @Test fun oneShowOneRow() {
        val shows = mapOf(
            "The Seven Deadly Sins" to listOf(20789, 21385, 99539, 108928, 116752), "Four Knights" to listOf(148862, 176292), "To Love Ru" to listOf(3455, 9181, 13663, 20995), "Naruto" to listOf(20),
            "Naruto Shippuden" to listOf(1735), "Boruto" to listOf(97938), "Dragon Ball" to listOf(223), "Dragon Ball Z" to listOf(813), "Dragon Ball GT" to listOf(225), "Dragon Ball Super" to listOf(21175),
            "Fairy Tail" to listOf(6702, 20626, 99749), "100 Years Quest" to listOf(139095), "Sword Art Online" to listOf(11757, 20594, 100182, 108759, 114308), "Gun Gale Online" to listOf(100183, 167141),
            "Mushoku Tensei" to listOf(108465, 127720, 146065, 166873, 178789), "KonoSuba" to listOf(21202, 21699, 136804, 187924),
        )
        val ids = shows.values.flatten()
        val media = runBlocking { AniListClient().run<PageData>(Ask.BY_IDS, "ids" to ids, "perPage" to 50) }.page.media
        assertEquals(ids.size, media.size)
        val groups = ShowGroups.group(media, series)
        for ((name, want) in shows) { val g = groups.first { x -> x.any { it.id == want[0] } }; assertEquals(name, want.toSet(), g.map { it.id }.toSet()); assertEquals("$name starts with season 1", want[0], g[0].id) }
    }

    /** The online list reads into the same short form as the built-in copy. */
    @Test fun seasonListFromTheInternet() {
        val text = AnimeSeries.build(java.net.URL("https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json").readText())!!
        val new = AnimeSeries(text); assertTrue("${new.size} against ${series.size}", new.size > series.size * 0.97)
        val same = Regex("(\\d+)[,;]").findAll(builtIn).map { it.groupValues[1].toInt() }.distinct().take(3000).count { new.entry(it) == series.entry(it) }
        assertTrue("$same of 3000 the same", same > 2900)
        assertEquals(20789, series.ids(mapOf("Imdb" to "tt3909224"), false).first())
    }

    private fun show(id: Int, name: String, vararg genres: String) = Media(id, title = MediaTitle(romaji = name), coverImage = Cover(), format = "TV", episodes = 12, status = "FINISHED", genres = genres.toList(), averageScore = 80)
    private fun entry(m: Media, status: String, score: Double = 0.0) = ListEntry(m.id, m.id, status, score, media = m)

    @Test fun taste() {
        val e = { s: String, p: Double -> TasteProfile.weight(entry(show(1, "a"), s, p), 70.0, 10.0) }
        assertEquals(2.0, e("COMPLETED", 100.0), 0.001); assertEquals(1.388, e("COMPLETED", 80.0), 0.001); assertEquals(0.7, e("COMPLETED", 0.0), 0.001); assertEquals(-1.0, e("DROPPED", 0.0), 0.001)
        val list = listOf(entry(show(1, "One", "Fantasy", "Romance"), "COMPLETED", 100.0), entry(show(2, "Two", "Fantasy"), "COMPLETED", 90.0), entry(show(3, "Three", "Sports"), "DROPPED"), entry(show(4, "Four", "Horror"), "COMPLETED", 40.0))
        val m = Matcher(list, series)
        assertTrue(m.match(show(10, "x", "Fantasy", "Romance"))!! > 80); assertTrue(m.match(show(11, "y", "Sports"))!! < 50)
        assertTrue("a 10 stays on top", m.match(list[0].media)!! >= 94); assertEquals(null, Matcher(emptyList(), series).match(show(1, "a", "Fantasy")))
    }

    @Test fun ownedByNameAndId() {
        val o = Owned(listOf(Owned.Title(false, listOf("KonoSuba"), 2016, emptyMap()), Owned.Title(true, listOf("Your Name."), 2016, emptyMap()), Owned.Title(false, listOf("abc"), null, mapOf("AniList" to "77"))))
        assertTrue(show(5, "Konosuba 2nd Season") in o); assertTrue(show(77, "Else") in o); assertFalse(show(6, "Overlord") in o)
        val film = show(8, "Your Name").copy(format = "MOVIE", seasonYear = 2016); assertTrue(film in o); assertFalse(film.copy(seasonYear = 1990) in o)
    }

    /** Real picks from AniList for a small made-up list: nothing you know, have, or turned down; shows for Anime, films for Anime Movies. */
    @Test fun picks() = runBlocking {
        val client = AniListClient()
        val media = client.run<PageData>(Ask.BY_IDS, "ids" to listOf(108465, 101922, 21202), "perPage" to 3).page.media
        val list = media.map { entry(it, "COMPLETED", 90.0) }
        AnimeSeries.shared.use(builtIn)
        val r = Recommender(client, SeasonRoots(client)); val owned = Owned(listOf(Owned.Title(false, listOf("Overlord"), null, emptyMap())))
        for (movies in listOf(false, true)) {
            val (all, _) = r.run(list, Recommender.Options(true, false, setOf(101280), "english", null, movies, owned, emptyList()))
            println("${if (movies) "films" else "shows"}: " + all.take(8).joinToString { "${it.media.name("english")} ${it.match}% (${it.because.firstOrNull()})" })
            assertTrue("${all.size}", all.size >= 10); assertTrue(all.all { it.media.isMovie == movies && !it.media.isLaterSeason && it.match in 50..99 })
            assertTrue(all.none { it.media.id == 101280 || it.media in owned || it.media.id in media.map(Media::id) }); assertEquals(all.size, all.distinctBy { it.media.id }.size)
        }
    }
}
