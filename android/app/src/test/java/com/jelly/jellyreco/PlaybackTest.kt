package com.jelly.jellyreco

import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.data.Item
import com.jelly.jellyreco.data.Trickplay
import com.jelly.jellyreco.player.AniSkip
import com.jelly.jellyreco.player.Fitted
import com.jelly.jellyreco.player.MediaStream
import com.jelly.jellyreco.player.Picture
import com.jelly.jellyreco.player.PicturePlaces
import com.jelly.jellyreco.player.PlaybackRules
import com.jelly.jellyreco.player.Segment
import com.jelly.jellyreco.player.Sheets
import com.jelly.jellyreco.player.SkipDatabase
import com.jelly.jellyreco.player.Skipper
import com.jelly.jellyreco.player.SubtitleStyle
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTest {
    private var actions = mapOf("Intro" to "ask", "Recap" to "ask", "Outro" to "ask", "Preview" to "ask", "Commercial" to "skip")
    private var auto = true; private var ask = 0
    private val s = Skipper(object : Skipper.Setting { override fun action(type: String) = actions[type] ?: "none"; override val autoPlay get() = auto; override val countdown = 10; override val stillWatchingAfter get() = ask })
    private fun now(at: Double, clock: Long = 0, next: Boolean = true, paused: Boolean = false) = Skipper.Now(at, 1400.0, 1.0, paused, next, clock)
    private val intro = Segment("i", "Intro", 60.0, 150.0); private val credits = Segment("c", "Outro", 1300.0, 1400.0)

    @Test fun introGetsAButton() {
        s.segments = listOf(intro); assertNull(s.tick(now(30.0))); assertNull(s.active); s.tick(now(61.0)); assertEquals("Skip intro", s.label(s.active!!, now(61.0)))
        assertEquals(Skipper.Seek(150.0), s.skip(s.active!!, now(61.0))); s.tick(now(62.0)); assertNull(s.active)   // not again
    }
    @Test fun skipsByItself() {
        actions = actions + ("Intro" to "skipOnce"); s.segments = listOf(intro, Segment("i2", "Intro", 300.0, 350.0))
        assertEquals(Skipper.Seek(150.0), s.tick(now(61.0))); assertNull(s.tick(now(301.0))); assertEquals("i2", s.active?.id)
        actions = actions + ("Intro" to "none"); s.tick(now(302.0)); assertNull(s.active)
    }
    @Test fun creditsToTheEndCountDownToTheNextEpisode() {
        s.segments = listOf(credits); assertNull(s.tick(now(1300.0, 0))); assertEquals(10, s.countdown); assertNull(s.active)
        assertNull(s.tick(now(1300.5, 500))); assertEquals(10, s.countdown); s.tick(now(1301.0, 1000)); assertEquals(9, s.countdown)
        s.tick(now(1301.0, 60_000, paused = true)); assertEquals(9, s.countdown)   // waits with you
        var a: Skipper.Action? = null; var t = 60_000L; while (a == null) { t += 250; a = s.tick(now(1301.0 + (t - 60_000) / 1000.0, t)) }
        assertEquals(Skipper.Next(true), a); assertEquals(69_000L, t)
    }
    @Test fun cancelLetsTheCreditsPlayAndTheEndGoesOn() {
        s.segments = listOf(credits); s.tick(now(1300.0)); s.cancel(); s.tick(now(1310.0, 5000)); assertNull(s.countdown); assertEquals(Skipper.Next(true), s.ended(now(1400.0)))
    }
    @Test fun goingBackTakesTheCardAway() { s.segments = listOf(credits); s.tick(now(1300.0)); s.tick(now(1200.0)); assertNull(s.countdown); s.tick(now(1301.0)); assertEquals(10, s.countdown) }
    @Test fun withoutCreditsItComesThirtySecondsBeforeTheEnd() {
        s.tick(now(1369.0)); assertNull(s.countdown); s.tick(now(1370.0)); assertEquals(30, s.countdown); assertNull(s.tick(now(1390.0, 99_000))); assertEquals(10, s.countdown); assertNull(s.tick(now(1399.8, 100_000)))
        s.newFile(); s.tick(now(1390.0, next = false)); assertNull(s.countdown)
    }
    @Test fun aSceneAfterTheEndingKeepsItsSkipButton() {
        s.segments = listOf(Segment("e", "Outro", 1200.0, 1290.0)); s.tick(now(1201.0)); assertEquals("Skip credits", s.label(s.active!!, now(1201.0))); assertNull(s.countdown); assertEquals(Skipper.Seek(1290.0), s.skip(s.active!!, now(1201.0)))
    }
    @Test fun asksWhetherYouAreStillWatching() {
        ask = 2; s.streak = 2; s.segments = listOf(credits); assertEquals(Skipper.Ask, s.tick(now(1300.0))); assertTrue(s.asking); assertNull(s.ended(now(1400.0))); s.keepWatching(); assertFalse(s.asking); assertEquals(0, s.streak)
    }
    @Test fun noAutoplayNoCard() { auto = false; s.segments = listOf(credits); s.tick(now(1300.0)); assertNull(s.countdown); assertEquals("Next episode", s.label(s.active!!, now(1300.0))); assertEquals(Skipper.Next(false), s.skip(s.active!!, now(1300.0))); assertNull(s.ended(now(1400.0))) }
    @Test fun looksOftenOnlyWhenSomethingIsNear() { s.segments = listOf(intro); assertFalse(s.soon(now(20.0))); assertTrue(s.soon(now(57.0))); assertFalse(s.soon(now(700.0))); assertTrue(s.soon(now(1367.5))) }

    private fun item(json: String) = AppJson.decodeFromString<Item>(json)
    private val series = item("""{"Id":"s","Type":"Series","ProviderIds":{"Tvdb":"81797","Imdb":"tt0388629"}}""")
    private val episode = item("""{"Id":"e","Type":"Episode","IndexNumber":3,"ParentIndexNumber":1,"RunTimeTicks":14400000000,"ProviderIds":{"tvdb":"361889"}}""")
    @Test fun asksTheSkipDatabasesTheRightWay() {
        val d = SkipDatabase(AniSkip(null)); val l = SkipDatabase.lookup(episode, series, false)!!
        assertEquals("https://api.theintrodb.org/v4/media?tvdb_id=81797&tvdb_episode_id=361889&season=1&episode=3&duration_ms=1440000", d.theIntroDB(l)); assertEquals("https://api.introdb.app/segments?imdb_id=tt0388629&season=1&episode=3", d.introDB(l))
        assertNull(SkipDatabase.lookup(episode.copy(numberEnd = 4), series, false))
        val f = SkipDatabase.parseTheIntroDB(AppJson.parseToJsonElement("""{"season":9,"episode":9,"intro":[{"start_ms":null,"end_ms":90000},{"start_ms":800000,"end_ms":900000}],"credits":[{"start_ms":1300000,"end_ms":null}],"preview":null}""").jsonObject, l)
        assertEquals(listOf("Intro" to 90.0, "Outro" to 1440.0), f.map { it.type to it.end })   // an intro in the second half can't be right
        assertEquals(listOf("Intro", "Outro"), SkipDatabase.merge(listOf(Segment("x", "Intro", 5.0, 50.0)), f).map { it.type }); assertEquals("x", SkipDatabase.merge(listOf(Segment("x", "Intro", 5.0, 50.0)), f)[0].id)
        assertEquals(1, SkipDatabase.parseIntroDB(AppJson.parseToJsonElement("""{"intro":{"start_sec":10,"end_sec":100},"recap":null}""").jsonObject, l).size)
    }
    @Test fun findsAnimeSeasonsOnMyAnimeList() {
        val index = AniSkip.Index(0, listOf(listOf(21, 81797, 1, 0, 0, -1, 0, 0), listOf(22, 81797, 1, 12, 0, -1, 0, 0), listOf(23, 81797, 1, 12, 0, -1, 0, 2)), mapOf("5" to 0, "6" to 77), emptyMap(), mapOf("9" to 99), emptyMap())
        fun q(e: Int) = AniSkip.Query(tvdb = 81797, season = 1, episode = e)
        assertEquals(true to listOf(AniSkip.Target(21, 12)), AniSkip.targets(q(12), index)); assertEquals(AniSkip.Target(22, 3), AniSkip.targets(q(15), index).second[0])
        assertEquals(true to emptyList<AniSkip.Target>(), AniSkip.targets(AniSkip.Query(movie = true, tmdb = 5), index)); assertEquals(listOf(AniSkip.Target(77, 1)), AniSkip.targets(AniSkip.Query(movie = true, tmdb = 6), index).second)
        assertFalse(AniSkip.targets(AniSkip.Query(tvdb = 1, season = 1, episode = 1), index).first); assertEquals(AniSkip.Target(99, 4), AniSkip.targets(AniSkip.Query(anilist = 9, season = 1, episode = 4), index).second[0])
        val o = AppJson.parseToJsonElement("""{"found":true,"results":[{"skipType":"mixed-op","interval":{"startTime":1,"endTime":9}},{"skipType":"op","interval":{"startTime":10.5,"endTime":100}},{"skipType":"mixed-ed","interval":{"startTime":200,"endTime":290}}]}""").jsonObject
        assertEquals(listOf("Intro" to 10500.0, "Outro" to 200000.0), AniSkip.parse(o) { t, a, b -> Segment(t, t, a, b) }.map { it.type to it.start }); assertNull(AniSkip.build("[]", 0))
    }
    @Test fun previewPicturesAreCutFromTheRightPlace() {
        val t = Trickplay(320, 180, 10, 10, 250, 10_000); assertEquals(Triple(0, 0, 0), Sheets.place(t, 5.0)); assertEquals(Triple(1, 3, 2), Sheets.place(t, 1235.0)); assertEquals(Triple(2, 9, 4), Sheets.place(t, 99_999.0))
    }
    @Test fun blurayLinesEndWherePlainTextEnds() {
        val f = Fitted(1920f, 1080f, 1920f, 1080f, Picture.Fit); val p = PicturePlaces.Part(700f, 850f, 500f, 100f, 10f, 90f); val top = PicturePlaces.Part(700f, 40f, 500f, 100f, 10f, 90f)
        fun at(s: SubtitleStyle, f: Fitted, vararg x: PicturePlaces.Part) = PicturePlaces.places(x.toList(), 1920f, 1080f, f.width * f.fill.let { if (f.mode == Picture.Fill) it else 1f }, f.height * f.fill.let { if (f.mode == Picture.Fill) it else 1f }, s, f)
        at(SubtitleStyle(), f, p, top).let { assertEquals(1080 - 33f, it[0].top + 90, 0.5f); assertEquals(40f, it[1].top, 0.01f) }
        assertEquals(850f, at(SubtitleStyle(mode = "no"), f, p)[0].top, 0.01f)   // where the disc has it
        val fill = Fitted(2400f, 1080f, 1920f, 1080f, Picture.Fill); at(SubtitleStyle(), fill, p, top).let { assertTrue(it[1].top + 8 >= 135); assertTrue(it[0].top + it[0].height * 0.9f < 1350 - 135) ; assertEquals(500f, it[0].width, 0.5f) }
    }
    @Test fun forcedStyleTakesTheTextOne() {
        fun sub(i: Int, codec: String, lang: String, forced: Boolean = false) = MediaStream("Subtitle", i, codec, lang, isForced = forced)
        val l = listOf(sub(2, "PGSSUB", "eng"), sub(3, "subrip", "eng", true), sub(4, "subrip", "eng"), sub(5, "ass", "ger"))
        assertEquals(4, PlaybackRules.textInstead(2, l)); assertNull(PlaybackRules.textInstead(5, l)); assertEquals("pgssub", PlaybackRules.subtitleFormat("PGSSUB", false)); assertNull(PlaybackRules.subtitleFormat("dvdsub", false)); assertEquals("srt", PlaybackRules.subtitleFormat("mov_text", true)); assertNotNull(l)
    }

    @Test fun aHangingPlayerIsNoticed() {
        val s = com.jelly.jellyreco.player.EngineState(loading = true, position = 0.04, buffered = 59.9, duration = 60.0); fun after(x: com.jelly.jellyreco.player.EngineState, seconds: Int) = com.jelly.jellyreco.player.HangWatch().let { w -> (0..seconds step 2).any { w.hangs(it.toDouble(), x) } }
        assertTrue(after(s, 14)); assertTrue("not at once", !after(s, 10)); assertTrue("a slow server", !after(s.copy(buffered = 1.0), 60)); assertTrue("paused", !after(s.copy(paused = true), 60)); assertTrue("the end", !after(s.copy(ended = true), 60))
        val w = com.jelly.jellyreco.player.HangWatch(); assertTrue("it moves", (0..60 step 2).none { w.hangs(it.toDouble(), s.copy(position = it / 1.0, buffered = 100.0, duration = 200.0)) })
        assertTrue("stuck close to the end", after(s.copy(position = 58.0, buffered = 60.0), 14))
    }

    /** A film that doesn't bring its font gets Inter on both players: the library looks for "sans-serif" then. */
    @Test fun interUnderTheFallbackName() {
        for (style in listOf("Regular", "Bold")) {
            val font = java.io.File("src/main/assets/fonts/Inter-$style.ttf").readBytes(); fun read(b: ByteArray) = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, b.inputStream())
            val new = read(com.jelly.jellyreco.player.FontName.renamed(font, "sans-serif", style)); assertEquals("sans-serif", new.family); assertEquals(read(font).numGlyphs, new.numGlyphs)
        }
    }

    /** mpv can stop reading after a track switch, at once or after playing what it still had. */
    @Test fun aFilmThatStandsStillAfterASwitch() {
        fun told(paused: Boolean = false, position: (Double) -> Double): List<Double> { val w = com.jelly.jellyreco.player.SwitchWatch(100.0); return (1..50).map { 100 + it * 0.3 }.filter { !w.over(it) && w.stands(it, position(it - 100), paused) } }
        assertEquals("plays on", 0, told { it }.size)
        assertEquals("paused", 0, told(paused = true) { 0.0 }.size)
        assertTrue("stands still from the start", told { 0.0 }.first() < 102.2); assertTrue("not for ever", told { 0.0 }.size == 3)
        assertTrue("after a moment", told { minOf(it, 0.167) }.first() < 102.5)
    }
}
