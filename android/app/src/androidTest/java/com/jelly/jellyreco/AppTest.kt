package com.jelly.jellyreco

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.jelly.jellyreco.anilist.AniListClient
import com.jelly.jellyreco.anilist.Ask
import com.jelly.jellyreco.anilist.ListEntry
import com.jelly.jellyreco.anilist.PageData
import com.jelly.jellyreco.data.AppJson
import com.jelly.jellyreco.admin.ConfigEditor
import com.jelly.jellyreco.admin.LibraryOptions
import com.jelly.jellyreco.admin.Store
import com.jelly.jellyreco.admin.ask
import com.jelly.jellyreco.admin.at
import com.jelly.jellyreco.admin.bool
import com.jelly.jellyreco.admin.json
import com.jelly.jellyreco.admin.num
import com.jelly.jellyreco.admin.obj
import com.jelly.jellyreco.admin.objects
import com.jelly.jellyreco.admin.str
import com.jelly.jellyreco.admin.texts
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.lists.Title
import com.jelly.jellyreco.player.EngineState
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/** The real app on an emulator, with real files (served by the computer it runs on) and a real Jellyfin server. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AppTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val device = UiDevice.getInstance(inst)
    private val host = "http://10.0.2.2:8100"

    private fun shot(name: String): Bitmap {
        val b = inst.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return b
    }

    private fun player(): PlayerActivity? {
        var a: PlayerActivity? = null
        inst.runOnMainSync { a = Stage.entries.filter { it != Stage.DESTROYED }.flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.filterIsInstance<PlayerActivity>().firstOrNull() }
        return a
    }

    private fun play(intent: Intent, seconds: Double = 2.0): Pair<PlayerActivity, EngineState> {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val end = SystemClock.elapsedRealtime() + 60_000
        var last: EngineState? = null; var told = false
        while (SystemClock.elapsedRealtime() < end) {
            val a = player()
            last = a?.model?.engine?.value?.state?.value
            val problem = a?.model?.problem?.value
            assertEquals("the player said", null, problem)
            if (last != null && last.position >= seconds && last.failure == null) return a!! to last
            // The script writes down what each thread is doing then.
            if (!told && SystemClock.elapsedRealtime() > end - 25_000) { told = true; File(context.getExternalFilesDir(null), "stuck.txt").writeText("$last") }
            Thread.sleep(200)
        }
        shot("stuck"); throw AssertionError("not playing after a minute: $last, engine ${player()?.model?.engine?.value?.name}")
    }
    private fun file(name: String, seconds: Double = 2.0, backup: Boolean = false) = play(PlayerActivity.file(context, Uri.parse("$host/$name"), backup), seconds)

    @After fun close() { player()?.let { a -> inst.runOnMainSync { a.finish() } }; val end = SystemClock.elapsedRealtime() + 10_000; while (player() != null && SystemClock.elapsedRealtime() < end) Thread.sleep(100) }

    /** How much of the lower part of the screen is really white, and how bright its brightest spot is. */
    private fun brightest(b: Bitmap): Int {
        val s = b.copy(Bitmap.Config.ARGB_8888, false); var best = 0
        for (y in s.height * 6 / 10 until s.height step 2) for (x in s.width / 5 until s.width * 4 / 5 step 2) { val c = s.getPixel(x, y); best = maxOf(best, minOf(c shr 16 and 255, c shr 8 and 255, c and 255)) }
        return best
    }

    /** Finds and taps in one go: the player redraws several times a second, and hides its controls by itself. */
    private fun tap(what: androidx.test.uiautomator.BySelector) {
        for (i in 0 until 20) {
            val o = device.findObject(what)
            if (o != null) try { o.click(); return } catch (_: androidx.test.uiautomator.StaleObjectException) {}
            else if (i % 6 == 5) device.click(device.displayWidth / 2, device.displayHeight / 3)
            Thread.sleep(250)
        }
        shot("not-found"); throw AssertionError("can't tap $what")
    }

    /** Its HEVC decoder can't do 10 bits ("Decoder failed: c2.goldfish.hevc.decoder"): the backup player is right to take over there. */
    private val emulator = android.os.Build.HARDWARE.let { "ranchu" in it || "goldfish" in it }

    /** The first start, as a person does it: the server's address, who's watching, the password, and Home. */
    @Test fun a0_firstStart() {
        if (App.model.client != null) return
        open(0); assertNotNull(device.wait(Until.findObject(By.text("Server address")), 20_000)); Thread.sleep(1_500); shot("start")
        device.findObject(By.clazz("android.widget.EditText")).click(); Thread.sleep(1_500); device.executeShellCommand("input text 10.0.2.2:8096"); Thread.sleep(800); shot("start-typed"); device.findObject(By.text("Connect")).click()
        assertNotNull("who's watching", device.wait(Until.findObject(By.text("Who's watching?")), 30_000)); Thread.sleep(1_500); shot("start-users")
        val name = App.model.let { runBlocking { Jellyfin.find(it.store.device, "10.0.2.2:8096") }.second.name }!!
        fun bigTitle() = device.findObjects(By.text(name)).maxBy { it.visibleBounds.height() }.visibleBounds.top
        val titleAt = bigTitle(); val versionAt = device.findObject(By.text("Version"))!!.visibleBounds.top
        // A wrong password says so and nothing else happens.
        device.findObject(By.text("tester")).click(); Thread.sleep(1_500); device.executeShellCommand("input text wrong"); Thread.sleep(800); shot("start-password"); device.executeShellCommand("input keyevent 66")
        val wrong = device.wait(Until.findObject(By.text("Wrong username or password.")), 20_000); Thread.sleep(600); shot("start-wrong"); assertNotNull("a wrong password", wrong)
        // The keyboard closed, so the page moved back by itself: its title has to move with it.
        val moved = device.findObject(By.text("Version"))!!.visibleBounds.top - versionAt; assertTrue("the title is where the page is: ${bigTitle() - titleAt}, $moved", kotlin.math.abs(bigTitle() - titleAt - moved) <= 3)
        device.findObject(By.text("tester")).click(); Thread.sleep(1_000); device.executeShellCommand("input text test1234"); device.executeShellCommand("input keyevent 66")
        assertNotNull("Home", device.wait(Until.findObject(By.text("My Media")), 40_000)); assertEquals("tester", com.jelly.jellyreco.data.AccountStore(context).saved.currentUser?.name); Thread.sleep(2_000); shot("start-home")
    }

    @Test fun a1_plainFilePlaysOnMedia3WithTheRightTracks() {
        val (a, s) = file("plain.mkv")
        assertEquals("Media3", a.model.engine.value!!.name)
        assertEquals(2, s.audio.size); assertEquals(2, s.subtitles.size)
        // Signs only is marked as default, the dialogue plays.
        val end = SystemClock.elapsedRealtime() + 8_000
        while (a.model.engine.value!!.state.value.subtitleId == null && SystemClock.elapsedRealtime() < end) Thread.sleep(100)
        val now = a.model.engine.value!!.state.value
        assertEquals("Full dialogue", now.subtitles.first { it.id == now.subtitleId }.stream.title)
        device.waitForIdle(); Thread.sleep(4_500); shot("player-video")
        // At the end of the video the controls are up already: a tap there would hide them.
        if (device.findObject(By.desc("Subtitles")) == null) { device.click(device.displayWidth / 2, device.displayHeight / 3); device.wait(Until.findObject(By.desc("Subtitles")), 5_000) }; shot("player-controls")
        tap(By.desc("Subtitles")); assertNotNull(device.wait(Until.findObject(By.text("Off")), 5_000)); shot("player-subtitles")
        tap(By.text("Off")); Thread.sleep(600)
        assertEquals(null, a.model.engine.value!!.state.value.subtitleId)
    }

    @Test fun a2_moreMenuAndInfo() {
        file("plain.mkv", 1.0)
        fun more() { for (i in 0 until 5) { if (device.wait(Until.findObject(By.desc("More")), 2_000) != null) break; device.click(device.displayWidth / 2, device.displayHeight / 3) }; tap(By.desc("More")) }
        player()!!.let { a -> inst.runOnMainSync { a.model.engine.value?.let { if (!it.state.value.paused) it.pause() } } }   // paused, the buttons stay
        more(); for (t in listOf("Playback Speed", "Aspect Ratio", "Lock Rotation", "Lock Controls", "Playback Info")) assertNotNull(t, device.wait(Until.findObject(By.text(t)), 5_000))
        shot("player-more")
        device.findObject(By.text("Aspect Ratio")).click(); device.wait(Until.findObject(By.text("Fill")), 5_000)!!.click(); Thread.sleep(700); shot("player-fill")
        more(); device.wait(Until.findObject(By.text("Playback Info")), 5_000)!!.click(); assertNotNull(device.wait(Until.findObject(By.textContains("Media3 ")), 5_000)); shot("player-info")
        tap(By.desc("Close Playback Info")); Thread.sleep(400)   // it lies over the More button
        more(); device.wait(Until.findObject(By.text("Lock Controls")), 5_000)!!.click()
        assertTrue("the buttons go when it's locked", device.wait(Until.gone(By.desc("More")), 5_000))
        Thread.sleep(500); if (device.findObject(By.text("Unlock")) == null) device.click(device.displayWidth / 2, device.displayHeight / 3)
        device.wait(Until.findObject(By.text("Unlock")), 5_000)!!.click()
        assertNotNull(device.wait(Until.findObject(By.desc("More")), 5_000))
    }

    @Test fun a3_seekPauseSpeed() {
        val (a, _) = file("plain.mkv", 1.0)
        val e = a.model.engine.value!!
        inst.runOnMainSync { e.seek(20.0) }; Thread.sleep(2_500); assertTrue("${e.state.value.position}", e.state.value.position in 19.5..27.0)
        inst.runOnMainSync { e.pause() }; Thread.sleep(800); val p = e.state.value.position; Thread.sleep(1_200); assertEquals(p, e.state.value.position, 0.3)
        inst.runOnMainSync { e.setSpeed(2f); e.play() }; Thread.sleep(800); assertEquals(2f, e.state.value.speed)
    }

    @Test fun b1_styledSubtitles() {
        val (a, s) = file("styled.mkv", 3.0)
        assertEquals("Media3", a.model.engine.value!!.name); assertEquals(1, s.subtitles.size)
        Thread.sleep(3_500)
        val b = shot("subtitles-styled").copy(Bitmap.Config.ARGB_8888, false)
        // The test line is pure green at the top; the picture itself is grey.
        var green = 0; var from = b.width; var to = 0
        for (y in 0 until b.height / 2 step 2) for (x in 0 until b.width step 2) { val c = b.getPixel(x, y); if ((c shr 8 and 255) > 180 && (c shr 16 and 255) < 90 && (c and 255) < 90) { green++; from = minOf(from, x); to = maxOf(to, x) } }
        // Its font isn't in the file: Inter's letters are wider than those of the phone's Roboto (35 % of a 16:9 picture, not 30 %).
        val wide = (to - from) / (minOf(b.height, b.width) * 16f / 9); assertTrue("drawn with Inter: $wide", wide > 0.325f)
        assertTrue("styled line drawn: $green green points", green > 150)
    }

    @Test fun b2_pictureSubtitlesAreWhite() {
        val (a, s) = file("pgs.mkv", 3.0)
        assertEquals("Media3", a.model.engine.value!!.name); assertEquals(1, s.subtitles.size)
        Thread.sleep(3_500); val white = brightest(shot("subtitles-pgs")); assertTrue("brightest $white", white >= 250)
    }

    @Test fun b3_pictureSubtitlesOnHdrAreWhite() {
        val (a, s) = file("hdr10_pgs.mkv", 3.0)
        assertEquals(1, s.subtitles.size); println("HDR10 file on ${a.model.engine.value!!.name}")
        Thread.sleep(3_500); val white = brightest(shot("subtitles-pgs-hdr")); assertTrue("brightest $white", white >= 245)
    }

    @Test fun c1_soundThePhoneCantDecode() {
        for (f in listOf("truehd.mkv", "dts.mkv")) {
            val (a, s) = file(f)
            assertEquals(f, "Media3", a.model.engine.value!!.name); assertEquals(f, 1, s.audio.size); assertNotNull(f, s.audioId)
            var info = emptyList<Pair<String, String>>(); inst.runOnMainSync { info = a.model.engine.value!!.info() }
            assertTrue("$f: $info", info.any { it.first == "Sound decoder" && "ffmpeg" in it.second.lowercase() })
            close()
        }
    }

    @Test fun c2_backupPlayerTakesOverByItself() {
        for (f in listOf("hi10p_ass.mkv", "more/wmv.wmv")) {
            val (a, _) = file(f)
            if (f == "more/wmv.wmv") assertEquals(f, "mpv", a.model.engine.value!!.name) else println("$f on ${a.model.engine.value!!.name}")
            Thread.sleep(3_500); shot("backup-" + f.substringAfter('/').substringBefore('.'))
            close()
        }
    }

    @Test fun c3_backAndForthBetweenEngines() {
        file("plain.mkv", 1.0); close(); file("plain.mkv", 1.0, backup = true); close(); file("old.avi", 1.0); close()
        assertEquals("Media3", file("plain.mkv", 1.0).first.model.engine.value!!.name)
    }

    /** The backup player starts every time, also while its picture area is still finding its size. */
    @Test fun c5_backupStartsEveryTime() { repeat(12) { file(if (it % 4 == 0) "plain.mkv" else "pgs.mkv", 1.5, backup = true); close() } }

    @Test fun c4_everyOtherFormatPlays() {
        val list = java.net.URL("$host/list.txt").readText().trim().lines(); val bad = ArrayList<String>()
        for (f in list) {
            runCatching { file("more/$f", 1.5) }.onSuccess { (a, s) -> println("$f: ${a.model.engine.value!!.name}")
                if ("dolbyvision_8" in f && a.model.engine.value!!.name != "Media3" && !emulator) bad += "$f isn't on Media3"
                if (s.width == 0) bad += "$f has no picture" }.onFailure { bad += "$f: ${it.message}" }
            close()
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun d1_pictureInPictureByItself() {
        for (f in listOf("plain.mkv", "old.avi")) {
            val (a, _) = file(f)
            device.pressHome()
            val end = SystemClock.elapsedRealtime() + 8_000
            while (!a.inPip.value && SystemClock.elapsedRealtime() < end) Thread.sleep(100)
            assertTrue("$f: little window", a.inPip.value)
            val p = a.model.engine.value!!.state.value.position; Thread.sleep(2_500)
            assertTrue("$f: goes on playing", a.model.engine.value!!.state.value.position > p + 1)
            shot("pip-" + f.substringBefore('.')); close()
        }
    }

    @Test fun e1_realServer() {
        signIn()
        val c = App.model.client!!
        val film = runBlocking { c.items(Query(types = listOf("Movie"))) }.items.first()
        val (a, st) = play(PlayerActivity.item(context, film.id), 6.0)
        assertEquals("Media3", a.model.engine.value!!.name); assertEquals(2, st.audio.size)
        assertEquals("the server's own title", "Full dialogue", st.subtitles.first { it.stream.title == "Full dialogue" }.stream.title)
        inst.runOnMainSync { a.model.engine.value!!.seek(100.0) }; Thread.sleep(4_000); close(); Thread.sleep(2_500)
        val at = runBlocking { c.item(film.id) }.userData!!.position / 1e7
        assertTrue("the server knows where I stopped: $at", at in 98.0..115.0)
        val (_, again) = play(PlayerActivity.item(context, film.id), 90.0)
        assertTrue("goes on 3 seconds earlier: ${again.position}", again.position in 94.0..113.0)
    }

    private fun until(what: String, seconds: Int = 20, ok: () -> Boolean) { val end = SystemClock.elapsedRealtime() + seconds * 1000; while (SystemClock.elapsedRealtime() < end) { var y = false; inst.runOnMainSync { y = ok() }; if (y) return; Thread.sleep(150) }; shot("late"); throw AssertionError(what) }

    /** The end of an episode: the next one is offered, counted down to, and starts; the server knows the first is watched. */
    @Test fun e3_nextEpisode() {
        signIn(); val c = App.model.client!!; val s = App.model.settings; val show = runBlocking { c.items(Query(types = listOf("Series"))) }.items.first(); val all = runBlocking { c.episodes(show.id) }; assertEquals(3, all.size)
        val before = s.creditsCountdown; inst.runOnMainSync { s.creditsCountdown = 10; s.autoPlayNext = true }
        try {
            val (a, _) = play(PlayerActivity.item(context, all[0].id, 0.0), 2.0); until("the next one is known") { a.model.next.value?.id == all[1].id }
            inst.runOnMainSync { a.model.engine.value!!.seek(a.model.engine.value!!.state.value.duration - 9) }; until("counts down") { a.model.countdown.value != null }; Thread.sleep(600); shot("next-episode"); assertNotNull(device.findObject(By.textContains("Test Show")) ?: device.findObject(By.textContains("Episode 2")))
            until("the next one plays", 40) { a.model.item.value?.id == all[1].id && a.model.engine.value?.state?.value?.let { it.position > 1 && it.position < 20 } == true }
            until("watched on the server", 20) { false.or(runCatching { runBlocking { c.item(all[0].id) }.played }.getOrDefault(false)) }
        } finally { inst.runOnMainSync { s.creditsCountdown = before }; close(); runBlocking { try { c.send("DELETE", c.url("UserPlayedItems/${all[0].id}", "userId" to c.userId)) } catch (e: java.io.IOException) { println("left watched: $e") } } }
    }

    /** What the server converts plays too: the last resort when both players can't read a file. */
    @Test fun e4_convertedByTheServer() {
        signIn(); val c = App.model.client!!; val film = runBlocking { c.items(Query(types = listOf("Movie"))) }.items.first(); val info = runBlocking { c.playback(film.id, null, true, 0.0, null, null, false) }; val url = info.sources.first().converted
        assertNotNull("the server offers a converted stream", url); val (a, _) = play(PlayerActivity.file(context, Uri.parse(c.absolute(url!!))), 3.0); assertEquals("Media3", a.model.engine.value!!.name)
    }

    /** Android's own player notification, headset buttons and lock screen. */
    @Test fun e5_mediaButtons() {
        signIn(); val c = App.model.client!!; val film = runBlocking { c.items(Query(types = listOf("Movie"))) }.items.first(); val (a, _) = play(PlayerActivity.item(context, film.id, 0.0), 2.0)
        val told = device.executeShellCommand("dumpsys media_session"); assertTrue("the film's name", "Test Film" in told)
        device.executeShellCommand("input keyevent 127"); until("paused by the button") { a.model.engine.value!!.state.value.paused }; device.executeShellCommand("input keyevent 126"); until("goes on") { !a.model.engine.value!!.state.value.paused }
    }

    private fun signIn() {
        if (App.model.client != null) return
        val (c, info) = runBlocking { Jellyfin.find(App.model.store.device, "10.0.2.2:8096") }
        val r = runBlocking { c.signIn("tester", "test1234") }
        inst.runOnMainSync { App.model.signedIn(c, info, r) }
        // Kept, encrypted, for the next start.
        assertEquals("tester", com.jelly.jellyreco.data.AccountStore(context).saved.currentUser?.name)
    }

    private fun open(tab: Int) { context.startActivity(Intent(context, MainActivity::class.java).putExtra("tab", tab).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }

    /** Every tab opens, Home follows the server, and the details page has its parts. */
    @Test fun f1_libraryPages() {
        signIn(); open(0)
        for (t in listOf("Home", "For You", "Library", "Search", "Settings")) assertNotNull(t, device.wait(Until.findObject(By.text(t)), 20_000))
        assertNotNull(device.wait(Until.findObject(By.text("My Media")), 20_000)); assertNotNull(device.wait(Until.findObject(By.text("Recently Added in Movies")), 10_000)); Thread.sleep(1_500); shot("home")
        // (The one in Continue Watching plays at once; the last one is under Recently Added.)
        film(); assertNotNull(device.wait(Until.findObject(By.text("Information")), 10_000) ?: device.wait(Until.findObject(By.desc("Watched")), 5_000)); Thread.sleep(1_500); shot("details"); device.pressBack()
        open(3); assertNotNull(device.wait(Until.findObject(By.text("Search your server")), 10_000)); Thread.sleep(1_000); shot("search")
        open(2); assertNotNull(device.wait(Until.findObject(By.text("Movies")), 20_000)); Thread.sleep(1_500); shot("library")
        device.findObject(By.text("Movies")).click(); assertNotNull(device.wait(Until.findObject(By.textContains("Test Film")), 10_000)); Thread.sleep(1_500); shot("library-movies")
    }

    /** Scrolls down to a row, a bit at a time. */
    private fun row(text: String, icon: Boolean = true): UiObject2 {
        fun there() = device.findObjects(By.text(text)).lastOrNull { it.visibleBounds.bottom < device.displayHeight * 0.9 && it.visibleBounds.top > device.displayHeight * 0.09 && (!icon || it.visibleBounds.left > device.displayWidth * 0.13) }   // not under the bars
        device.wait(Until.findObject(By.text(text)), 3_000); Thread.sleep(300)
        for (down in listOf(true, false)) repeat(10) {
            there()?.let { return it }
            device.swipe(device.displayWidth / 2, device.displayHeight * (if (down) 6 else 4) / 10, device.displayWidth / 2, device.displayHeight * (if (down) 4 else 6) / 10, 25); Thread.sleep(500)
        }
        shot("missing-" + text.replace(' ', '-')); throw AssertionError("no \"$text\" on the page")
    }
    /** Opens the film under Recently Added, which may be further down. */
    private fun film() {
        for (i in 0 until 5) {
            val o = device.findObjects(By.textContains("Test Film")).filter { it.visibleBounds.bottom < device.displayHeight * 88 / 100 }.maxByOrNull { it.visibleBounds.top }
            if (o != null) { o.click(); return }
            device.swipe(device.displayWidth / 2, device.displayHeight * 6 / 10, device.displayWidth / 2, device.displayHeight * 3 / 10, 30); Thread.sleep(1_200)
        }
        shot("not-found"); throw AssertionError("no Test Film")
    }
    private fun fine(where: String) = device.findObject(By.text("Something went wrong"))?.let { shot("wrong-$where"); throw AssertionError("$where: something went wrong") }

    /** A half sheet pulls up to the whole screen, and swiping a sheet down closes it. */
    @Test fun f4_sheetsFollowTheFinger() {
        signIn(); open(0); assertNotNull(wait("Recently Added in Movies")); film(); device.wait(Until.findObject(By.desc("More")), 10_000)!!.click(); device.wait(Until.findObject(By.text("Media info")), 5_000)!!.click()
        assertNotNull(wait("Container")); Thread.sleep(1_200); shot("sheet-half"); val x = device.displayWidth / 2; val h = device.displayHeight
        fun title() = device.findObject(By.text("Media info"))?.visibleBounds?.centerY() ?: h
        val low = title(); assertTrue("half way up: $low of $h", low > h * 4 / 10); device.swipe(x, low, x, h / 6, 25); Thread.sleep(1_200); shot("sheet-full"); val high = title(); assertTrue("all the way up: $high of $h", high < h * 2 / 10)
        device.swipe(x, high, x, high + h * 4 / 10, 60); Thread.sleep(1_200); assertTrue("back to half", title() in low - 40..low + 40)
        device.swipe(x, low, x, h - 60, 12); assertTrue("closed", device.wait(Until.gone(By.text("Container")), 5_000)); device.pressBack()
    }

    /** After a key press Android puts the cursor in the first box by itself: the keyboard only opens when it's tapped. */
    @Test fun f3_keyboardOnlyWhenTapped() {
        fun shown() = "mInputShown=true" in device.executeShellCommand("dumpsys input_method")
        signIn(); inst.setInTouchMode(false)
        try { open(3); assertNotNull(device.wait(Until.findObject(By.text("Search your server")), 10_000)); Thread.sleep(2_500); shot("search-keys"); assertFalse("the keyboard opened by itself", shown()) } finally { inst.setInTouchMode(true) }
        device.findObject(By.clazz("android.widget.EditText"))!!.click(); val end = SystemClock.elapsedRealtime() + 8_000; while (!shown() && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
        assertTrue("a tap opens it", shown()); device.pressBack(); Thread.sleep(500)
    }

    @Test fun f2_licencesOpen() {
        signIn(); open(4); row("About").click(); assertNotNull(device.wait(Until.findObject(By.textContains("not endorsed, certified")), 10_000)); Thread.sleep(800); shot("about")
        row("Licences", false).click(); row("AndroidX and Jetpack Compose", false).click()
        assertNotNull(device.wait(Until.findObject(By.textContains("Apache License")), 10_000)); shot("licence")
    }

    /** Every page of settings opens. */
    @Test fun h1_settingsPages() {
        signIn(); open(4); assertNotNull(wait("Display")); Thread.sleep(800); shot("settings")
        for ((page, inside) in listOf("Display" to "Posters", "Home" to "Section 1", "Playback" to "Playback test", "Player" to "Skip", "Subtitles" to "Size", "For You" to "AniList", "Devices & servers" to "This phone")) {
            row(page).click(); Thread.sleep(1_500); shot("settings-" + page.replace(" & ", "-").replace(' ', '-')); fine(page); println("$page: ${wait(inside, 3) != null}"); device.pressBack(); Thread.sleep(500)
        }
    }

    /** Every page of the dashboard opens on a real server and shows what's on it. */
    @Test fun h2_dashboardPages() {
        signIn(); open(4); row("Dashboard").click(); assertNotNull(wait("Branding")); Thread.sleep(500); shot("dashboard")
        for ((page, inside) in listOf("General" to "Server name", "Branding" to "Splash", "Users" to "tester", "Libraries" to "Movies", "Display" to "", "Metadata" to "", "NFO settings" to "", "Transcoding" to "Hardware acceleration", "Resume" to "Minimum", "Streaming" to "bitrate",
            "Trickplay" to "", "Devices" to "Last used", "Activity" to "User activity", "Live TV" to "Add tuner", "My plugins" to "Version", "Catalog" to "Search plugins", "Repositories" to "", "Networking" to "HTTP", "API keys" to "", "Backups" to "Create backup", "Logs" to "log_", "Scheduled tasks" to "Library")) {
            row(page).click()
            Thread.sleep(2_500); shot("dashboard-" + page.replace(' ', '-')); fine(page); if (inside.isNotEmpty()) assertNotNull("$page: $inside", wait(inside, 8)); device.pressBack(); Thread.sleep(600)
        }
    }

    /** What's saved in the dashboard is what the server then has, and nothing else changes. */
    @Test fun h3_dashboardSaves() {
        signIn(); val c = App.model.client!!
        runBlocking {
            val before = c.ask("GET", "System/Configuration") as JsonObject; val e = ConfigEditor(); e.load(listOf(Store.system), c); assertEquals(null, e.problem); assertTrue(!e.dirty)
            e.set(Store.system, "ServerName", JsonPrimitive("Changed")); e.set(Store.system, "TrickplayOptions.Interval", JsonPrimitive(12000)); assertTrue(e.dirty); e.save(c); assertEquals(null, e.problem); assertTrue(!e.dirty)
            val after = c.ask("GET", "System/Configuration") as JsonObject; assertEquals("Changed", after.str("ServerName")); assertEquals(12000.0, after.obj("TrickplayOptions")!!.num("Interval")!!, 0.0)
            assertEquals("everything else is as it was", before - setOf("ServerName", "TrickplayOptions"), after - setOf("ServerName", "TrickplayOptions")); assertEquals(before.obj("TrickplayOptions")!! - "Interval", after.obj("TrickplayOptions")!! - "Interval")
            e.set(Store.system, "ServerName", before.at("ServerName")!!); e.set(Store.system, "TrickplayOptions.Interval", before.obj("TrickplayOptions")!!.at("Interval")!!); e.save(c); assertEquals(before, c.ask("GET", "System/Configuration"))

            // A library's options: read, completed, changed, saved.
            val lib = c.json("Library/VirtualFolders").objects().first { it.str("CollectionType") == "movies" }; val o = LibraryOptions(); o.load("movies", false, lib.obj("LibraryOptions")!!); assertEquals(null, o.problem); assertTrue(o.ready && !o.dirty)
            val was = o.flag("EnableRealtimeMonitor"); o.set("EnableRealtimeMonitor", !was); o.save(lib.str("ItemId")!!); assertEquals(null, o.problem)
            val now = c.json("Library/VirtualFolders").objects().first { it.str("ItemId") == lib.str("ItemId") }; assertEquals(!was, now.obj("LibraryOptions")!!.bool("EnableRealtimeMonitor")); assertEquals("its folders stay", lib.texts("Locations"), now.texts("Locations"))
            o.set("EnableRealtimeMonitor", was); o.save(lib.str("ItemId")!!)
        }
    }

    /** Locked when it comes back, and opened with the phone's own code. */
    @Test fun h4_appLock() {
        signIn(); device.executeShellCommand("locksettings set-pin 1234")
        try {
            inst.runOnMainSync { App.model.settings.requireUnlock = true; App.model.locked = false }; open(0); assertNotNull(wait("Home")); device.pressHome(); Thread.sleep(1_500); assertTrue("locked in the background", App.model.locked)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); assertTrue("asks by itself", device.wait(Until.hasObject(By.textContains("Unlock JellyReco")), 10_000)); Thread.sleep(700); shot("lock-asking")
            device.executeShellCommand("input text 1234"); device.executeShellCommand("input keyevent 66"); val end = SystemClock.elapsedRealtime() + 10_000; while (App.model.locked && SystemClock.elapsedRealtime() < end) Thread.sleep(100); assertTrue("open again", !App.model.locked)
            // Not while a video is open.
            file("plain.mkv", 1.0); device.pressHome(); Thread.sleep(1_500); assertTrue("a video goes on", !App.model.locked); close()
            // Turned down: the page stays, with its button.
            open(0); Thread.sleep(1_000); device.pressHome(); Thread.sleep(1_500); context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); device.wait(Until.hasObject(By.textContains("Unlock JellyReco")), 10_000); device.pressBack()
            assertNotNull(device.wait(Until.findObject(By.text("Couldn't verify. Try again.")), 8_000)); shot("lock"); assertTrue(App.model.locked)
        } finally { inst.runOnMainSync { App.model.settings.requireUnlock = false; App.model.locked = false }; device.executeShellCommand("locksettings clear --old 1234") }
    }

    @Test fun h5_identify() {
        signIn(); open(0); assertNotNull(wait("Recently Added in Movies")); Thread.sleep(1_500); film(); (device.wait(Until.findObject(By.desc("More")), 10_000))!!.click()
        device.wait(Until.findObject(By.text("Identify")), 5_000)!!.click(); assertNotNull(wait("Provider IDs")); assertNotNull(wait("On the server:")); Thread.sleep(800); shot("identify"); fine("identify")
    }

    /** Saved on a real server, merged with what another device wrote meanwhile, and what this app doesn't know stays. */
    @Test fun e2_listsOnTheServer() {
        signIn(); val m = App.model; val c = m.client!!; val path = "DisplayPreferences/jellyreco-lists"

        fun prefs() = runBlocking { AppJson.parseToJsonElement(c.send("GET", c.url(path, "userId" to c.userId, "client" to "jellyreco"))).jsonObject }
        fun saved(key: String) = prefs()["CustomPrefs"]!!.jsonObject[key]?.jsonPrimitive?.contentOrNull.orEmpty()
        inst.runOnMainSync { m.scope.launch { m.storage!!.load() } }; until("lists read") { m.storage!!.loaded }
        inst.runOnMainSync { m.storage!!.toggle(Title("tmdbMovie", 1, "One")) }; until("saved") { "\"sourceId\":1," in saved("mylist") }
        // Another device: its own title, an entry of a newer app, and the iPhone's settings.
        val now = prefs(); val other = """[{"addedAt":9,"external":{"source":"tmdbTV","sourceId":2,"title":"Two","overview":"","genres":[],"tags":[],"isAdult":false}},{"addedAt":8,"external":{"source":"newThing","sourceId":3}},""" + saved("mylist").drop(1)
        val custom = JsonObject(now["CustomPrefs"]!!.jsonObject + mapOf("mylist" to JsonPrimitive(other), "settings" to JsonPrimitive("""{"gridColumns":5,"anilistHideChinese":false,"iPhoneOnly":"stays"}"""), "windowssettings" to JsonPrimitive("""{"pc":1}""")))
        runBlocking { c.send("POST", c.url(path, "userId" to c.userId, "client" to "jellyreco"), JsonObject(now + ("CustomPrefs" to custom)).toString()) }
        inst.runOnMainSync { m.storage!!.toggle(Title("tmdbMovie", 4, "Four")); m.settings.anilistIncludeUnreleased = true }
        until("both devices' titles") { m.storage!!.myList.mapNotNull { it.external?.sourceId } == listOf(4, 2, 1) }
        until("a shared setting reaches the iPhone's record") { "\"anilistIncludeUnreleased\":true" in saved("settings") }
        assertTrue("a newer app's entry stays", "newThing" in saved("mylist")); assertTrue("the iPhone's own settings stay", "\"iPhoneOnly\":\"stays\"" in saved("settings") && "\"gridColumns\":5" in saved("settings")); assertEquals("""{"pc":1}""", saved("windowssettings"))
        inst.runOnMainSync { m.storage!!.toggle(Title("tmdbMovie", 1, "One")); m.settings.anilistIncludeUnreleased = false }; until("taken off") { "\"sourceId\":1," !in saved("mylist") && "\"sourceId\":2," in saved("mylist") }
        inst.runOnMainSync { m.storage!!.myList.toList().forEach(m.storage!!::remove) }; until("empty again") { "\"sourceId\":4" !in saved("mylist") }
    }

    /** The AI model runs on the phone and gives the same numbers as on the build machine; a second time it isn't needed. */
    @Test fun g0_descriptionsAreRead() {
        val one = AppJson.parseToJsonElement(inst.context.assets.open("samples.json").bufferedReader().readText()).let { it as kotlinx.serialization.json.JsonArray }.first().jsonObject; val text = one["text"]!!.jsonPrimitive.content
        val (name, genres, tags, about) = text.split(". ", limit = 4)
        val m = com.jelly.jellyreco.anilist.Media(id = 1, title = com.jelly.jellyreco.anilist.MediaTitle(english = name), genres = genres.split(", "), tags = tags.split(", ").map { com.jelly.jellyreco.anilist.Tag(it) }, description = about); assertEquals(text, com.jelly.jellyreco.anilist.Describer.text(m))
        val d = App.model.anilist.describer; val t = SystemClock.elapsedRealtime(); val v = runBlocking { d.vectors(listOf(m)) }.getValue(1); println("AI: first text after ${SystemClock.elapsedRealtime() - t} ms")
        (one["first"] as kotlinx.serialization.json.JsonArray).forEachIndexed { n, x -> assertEquals("number $n", x.jsonPrimitive.content.toFloat(), v[n], 0.03f) }
        assertEquals("kept", 1, runBlocking { d.known(listOf(m)) }.size)
        val many = (2..21).map { m.copy(id = it, description = "$about $it") }; val t2 = SystemClock.elapsedRealtime(); assertEquals(20, runBlocking { d.vectors(many) }.size); println("AI: ${(SystemClock.elapsedRealtime() - t2) / 20} ms each")
    }

    /** A made-up AniList list with real shows: nothing can be written without a login. */
    private fun pretendList() {
        val ids = listOf(108465, 154587, 151807, 21355, 1535, 20, 101759, 16498, 113415)
        val media = runBlocking { AniListClient().run<PageData>(Ask.BY_IDS, "ids" to ids, "perPage" to 50) }.page.media.associateBy { it.id }
        val list = ids.mapNotNull(media::get).mapIndexed { n, x -> ListEntry(-1 - n, x.id, if (n in 4..6) "CURRENT" else if (n == 8) "PLANNING" else "COMPLETED", if (n < 4) 90.0 - n * 5 else 0.0, null, 1_760_000_000L - n, null, x) }
        inst.runOnMainSync { App.model.anilist.pretend(list) }
    }
    private fun wait(text: String, seconds: Long = 20) = device.wait(Until.findObject(By.textContains(text)), seconds * 1000)

    /** For You on a made-up list with real picks from AniList. */
    @Test fun g1_forYou() {
        signIn(); pretendList(); open(1); val there = wait("% match", 90)
        val name = InstrumentationRegistry.getArguments().getString("look", "normal")
        Thread.sleep(5_000); shot("foryou-$name"); assertNotNull("picks", there)
        for (t in listOf("Plan to watch", "Details", "Not for me", "Watched", "More like this", "Another pick")) assertNotNull(t, device.findObject(By.text(t)) ?: (0 until 6).firstNotNullOfOrNull { device.swipe(device.displayWidth / 2, device.displayHeight * 6 / 10, device.displayWidth / 2, device.displayHeight * 3 / 10, 30); device.wait(Until.findObject(By.text(t)), 2_000) })
        shot("foryou-$name-buttons")
    }

    /** The lists and what opens from For You; also what's laid over the iPhone's own screenshots. */
    @Test fun g2_lists() {
        signIn(); pretendList(); open(2); assertNotNull(wait("Anime lists", 40)); Thread.sleep(2_000); val look = InstrumentationRegistry.getArguments().getString("look", "normal")
        fun page(tile: String, title: String, check: String) { assertNotNull(tile, wait(tile)); device.findObject(By.text(tile)).click(); assertNotNull("$title: $check", wait(check)); Thread.sleep(3_000); shot("$look-$title") }
        shot("$look-library"); page("Anime lists", "anime-lists", "Watching ("); assertNotNull(wait("DEATH NOTE"))
        device.findObject(By.textContains("Watching (")).click(); assertNotNull(wait("Rewatching (")); Thread.sleep(800); shot("$look-anime-lists-menu"); device.findObject(By.textContains("Completed (")).click(); assertNotNull(wait("Not rated (")); Thread.sleep(1_500); shot("$look-anime-lists-completed"); device.pressBack()
        page("Movie list", "movie-list", "No movies on My List yet"); device.pressBack(); page("Not for me", "not-for-me", "Nothing here."); device.pressBack()
        open(1); assertNotNull(wait("% match", 60)); (device.findObject(By.text("Details")) ?: run { device.swipe(device.displayWidth / 2, device.displayHeight * 6 / 10, device.displayWidth / 2, device.displayHeight / 4, 20); wait("Details") }).click(); assertNotNull(wait("Not on your server")); Thread.sleep(3_000); shot("$look-title-details")
        device.pressBack(); open(4); Thread.sleep(2_500); shot("$look-settings"); open(0); Thread.sleep(3_500); shot("$look-home"); film(); Thread.sleep(3_000); shot("$look-details")
    }

    /** What you finished on the server: the list to rate it, the small pop-up, and a poster's menu. (Nothing is saved: there's no login.) */
    @Test fun g3_ratingAndPosterMenu() {
        signIn(); pretendList(); val a = App.model.anilist; val look = InstrumentationRegistry.getArguments().getString("look", "normal")
        inst.runOnMainSync { a.found(listOf(113415, 101759, 16498).mapNotNull { a.entry(it)?.media }.map { com.jelly.jellyreco.anilist.FinishedShow("t${it.id}", it, listOf(it)) }) }
        val asked = a.toRate; assertTrue("something to rate: ${asked.size}", asked.isNotEmpty())
        open(2); assertNotNull(wait("Anime lists")); device.findObject(By.text("Anime lists")).click(); val star = device.wait(Until.findObject(By.descContains("Rate finished")), 10_000); assertNotNull("the star", star); star.click()
        assertNotNull(wait("You watched every season")); Thread.sleep(2_500); shot("$look-rate-finished"); device.findObject(By.text("Later")).click(); Thread.sleep(1_000)
        inst.runOnMainSync { a.ratePrompt = asked.first().main }; assertNotNull(wait("How did you like it?")); Thread.sleep(2_000); shot("$look-rate-popup"); device.findObject(By.text("Skip")).click(); assertTrue(device.wait(Until.gone(By.text("How did you like it?")), 5_000))
        inst.runOnMainSync { a.found(emptyList()) }
        open(0); assertNotNull(wait("Next Up")); Thread.sleep(2_000); val card = (wait("Test Show") ?: run { shot("not-found"); throw AssertionError("no Test Show in Next Up") }).visibleBounds; device.swipe(card.centerX(), card.top - 150, card.centerX(), card.top - 150, 200); assertNotNull("the menu", wait("Mark as watched", 5)); Thread.sleep(800); shot("$look-poster-menu"); device.pressBack()
    }
}
