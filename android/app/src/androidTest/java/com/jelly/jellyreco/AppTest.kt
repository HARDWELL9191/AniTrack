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
import androidx.test.uiautomator.Until
import com.jelly.jellyreco.data.Jellyfin
import com.jelly.jellyreco.data.Query
import com.jelly.jellyreco.player.EngineState
import com.jelly.jellyreco.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
        var last: EngineState? = null
        while (SystemClock.elapsedRealtime() < end) {
            val a = player()
            last = a?.model?.engine?.value?.state?.value
            val problem = a?.model?.problem?.value
            assertEquals("the player said", null, problem)
            if (last != null && last.position >= seconds && last.failure == null) return a!! to last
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
        fun more() { if (device.findObject(By.desc("More")) == null) device.click(device.displayWidth / 2, device.displayHeight / 3); tap(By.desc("More")) }
        more(); for (t in listOf("Playback Speed", "Aspect Ratio", "Lock Rotation", "Lock Controls", "Playback Info")) assertNotNull(t, device.wait(Until.findObject(By.text(t)), 5_000))
        shot("player-more")
        device.findObject(By.text("Aspect Ratio")).click(); device.wait(Until.findObject(By.text("Fill")), 5_000)!!.click(); Thread.sleep(700); shot("player-fill")
        more(); device.wait(Until.findObject(By.text("Playback Info")), 5_000)!!.click(); assertNotNull(device.wait(Until.findObject(By.textContains("Media3 ")), 5_000)); shot("player-info")
        tap(By.desc("Close Playback Info")); Thread.sleep(400)   // it lies over the More button
        more(); device.wait(Until.findObject(By.text("Lock Controls")), 5_000)!!.click(); Thread.sleep(600)
        assertEquals(null, device.findObject(By.desc("More")))
        device.click(device.displayWidth / 2, device.displayHeight / 3); device.wait(Until.findObject(By.text("Unlock Controls")), 5_000)!!.click()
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
        var green = 0
        for (y in 0 until b.height / 2 step 2) for (x in 0 until b.width step 2) { val c = b.getPixel(x, y); if ((c shr 8 and 255) > 180 && (c shr 16 and 255) < 90 && (c and 255) < 90) green++ }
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
        device.findObjects(By.textContains("Test Film")).maxBy { it.visibleBounds.top }.click(); assertNotNull(device.wait(Until.findObject(By.text("Information")), 10_000) ?: device.wait(Until.findObject(By.desc("Watched")), 5_000)); Thread.sleep(1_500); shot("details"); device.pressBack()
        open(3); assertNotNull(device.wait(Until.findObject(By.text("Search your server")), 10_000)); Thread.sleep(1_000); shot("search")
        open(2); assertNotNull(device.wait(Until.findObject(By.text("Movies")), 20_000)); Thread.sleep(1_500); shot("library")
        device.findObject(By.text("Movies")).click(); assertNotNull(device.wait(Until.findObject(By.textContains("Test Film")), 10_000)); Thread.sleep(1_500); shot("library-movies")
    }

    @Test fun f2_licencesOpen() {
        signIn(); open(4); device.wait(Until.findObject(By.text("Licences and credits")), 20_000).let { if (it == null) device.swipe(500, 1500, 500, 500, 20) }
        shot("settings")
        (device.findObject(By.text("Licences and credits")) ?: device.wait(Until.findObject(By.text("Licences and credits")), 5_000)).click()
        device.wait(Until.findObject(By.text("AndroidX and Jetpack Compose")), 10_000)!!.click()
        assertNotNull(device.wait(Until.findObject(By.textContains("Apache License")), 10_000)); shot("licence")
    }

    @Test fun g1_forYou() {
        signIn(); open(1); val there = device.wait(Until.findObject(By.text("Pick 1")), 40_000)
        val name = InstrumentationRegistry.getArguments().getString("look", "normal")
        Thread.sleep(5_000); shot("foryou-$name"); assertNotNull("AniList answered", there)
        for (t in listOf("Plan to watch", "Details", "Not for me", "Watched", "More like this", "Another pick")) assertNotNull(t, device.findObject(By.text(t)) ?: run { device.swipe(device.displayWidth / 2, device.displayHeight * 6 / 10, device.displayWidth / 2, device.displayHeight / 4, 20); device.wait(Until.findObject(By.text(t)), 3_000) })
        shot("foryou-$name-buttons")
    }
}
