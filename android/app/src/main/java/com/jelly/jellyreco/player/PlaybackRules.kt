package com.jelly.jellyreco.player

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

object PlaybackRules {
    private val PICTURES = setOf("hdmv_pgs_subtitle", "pgssub", "pgs", "sup", "dvd_subtitle", "dvdsub", "vobsub", "dvb_subtitle", "dvbsub", "xsub")
    private val TEXT = setOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "tx3g", "text", "microdvd", "sami", "smi", "mpl2", "subviewer", "realtext", "jacosub", "vplayer")
    fun pictures(codec: String?) = codec?.lowercase() in PICTURES

    /** With Force my style a picture subtitle gives way to a text one in the same language, so every film looks the same. Only for the automatic choice. */
    fun textInstead(index: Int?, streams: List<MediaStream>): Int? {
        val p = streams.firstOrNull { it.isSubtitle && it.index == index && pictures(it.codec) } ?: return null
        val c = streams.filter { it.isSubtitle && it.index != index && it.language?.lowercase() == p.language?.lowercase() && it.codec?.lowercase() in TEXT }
        fun forced(s: MediaStream) = s.isForced == true
        fun impaired(s: MediaStream) = s.isHearingImpaired == true
        return (c.firstOrNull { forced(it) == forced(p) && impaired(it) == impaired(p) } ?: c.firstOrNull { forced(it) == forced(p) })?.index
    }

    /** How a subtitle that comes on its own is asked for; null: the server can't hand it over in a form that can be read. */
    fun subtitleFormat(codec: String?, converted: Boolean): String? = when (val c = codec?.lowercase()) {
        "pgssub", "hdmv_pgs_subtitle", "pgs", "sup" -> "pgssub"
        "dvdsub", "dvd_subtitle", "vobsub", "dvbsub", "dvb_subtitle" -> if (converted) "mks" else null
        "ass", "ssa" -> c; "webvtt", "vtt" -> "vtt"; else -> "srt"
    }
}

/** Skip buttons, the "Next episode" card and "Are you still watching?" (the iPhone's rules). Times in seconds, `clock` in milliseconds. */
class Skipper(private val setting: Setting) {
    interface Setting { fun action(type: String): String; val autoPlay: Boolean; val countdown: Int; val stillWatchingAfter: Int }
    sealed interface Action
    data class Seek(val to: Double) : Action
    data class Next(val auto: Boolean) : Action
    /** Asks "Are you still watching?" and waits. */
    data object Ask : Action

    class Now(val at: Double, val length: Double, val speed: Double = 1.0, val paused: Boolean = false, val hasNext: Boolean = false, val clock: Long = 0) { val left get() = max(0, ceil((length - at) / max(0.25, speed)).toInt()) }

    var segments: List<Segment> = emptyList()
    var active: Segment? = null; private set
    var countdown: Int? = null; private set
    var asking = false; private set
    var streak = 0
    private val skipped = HashSet<String>()
    private var dismissed = false; private var untilEnd = false; private var from: Double? = null; private var second = 0L

    fun newFile() { segments = emptyList(); active = null; asking = false; skipped.clear(); dismissed = false; clear() }
    fun clear() { countdown = null; untilEnd = false; from = null }
    /** "Cancel": the credits play on, and the next episode starts at the end. */
    fun cancel() { clear(); dismissed = true }
    fun keepWatching() { asking = false; streak = 0 }
    private fun ask(): Action { asking = true; return Ask }
    private val enough get() = setting.stillWatchingAfter > 0 && streak >= setting.stillWatchingAfter

    fun toEnd(s: Segment, n: Now) = n.length <= 0 || n.length - s.end <= 5
    fun label(s: Segment, n: Now) = when (s.type) { "Intro" -> "Skip intro"; "Recap" -> "Skip recap"; "Outro" -> if (n.hasNext && toEnd(s, n)) "Next episode" else "Skip credits"; "Preview" -> "Skip preview"; else -> "Skip" }

    fun skip(s: Segment, n: Now, auto: Boolean = false): Action {
        skipped += s.id; active = null
        if (s.type == "Outro" && n.hasNext && toEnd(s, n) && (!auto || setting.autoPlay)) return if (auto && enough) ask() else Next(auto)
        return Seek(s.end)
    }

    /** Whether something is due soon: then it's looked at twice a second, else every 2.5. */
    fun soon(n: Now): Boolean {
        if (active != null || countdown != null || asking) return true
        val ahead = 2.5 * max(1.0, n.speed) + 1
        return segments.any { n.at >= it.start - ahead && n.at < it.end } || (n.length > 0 && n.length - n.at < ahead) || (n.length > 0 && n.hasNext && n.length - n.at in 30.0 - ahead..30.0 + ahead)
    }

    fun tick(n: Now): Action? {
        val s = segments.firstOrNull { n.at >= it.start && n.at < it.end - 1 && it.type in KINDS }
        if (s != null && s.id !in skipped) {
            val a = setting.action(s.type)
            if (a == "skip" || (a == "skipOnce" && "type:${s.type}" !in skipped)) { skipped += "type:${s.type}"; return skip(s, n, true) }
        }
        // Credits up to the end get the card, once, and no button; Skip credits is for credits with more of the episode after them.
        val credits = s?.takeIf { it.type == "Outro" && n.length > 0 && toEnd(it, n) && n.hasNext && setting.autoPlay }
        active = s?.takeUnless { credits != null || it.id in skipped || setting.action(it.type) == "none" }
        if (credits != null && countdown == null && !asking && !dismissed) {
            if (enough) return ask()
            untilEnd = false; from = credits.start; countdown = min(setting.countdown, n.left); second = n.clock + 1000
        } else from?.let { if (n.at < it - 1) clear() }   // back before the credits: it comes again when they do
        beforeEnd(n)
        val c = countdown ?: return null
        if (untilEnd) { countdown = n.left; return null }
        if (n.paused) { second = n.clock + 1000; return null }
        if (c > 0 && n.clock >= second) { second = maxOf(second + 1000, n.clock + 1); countdown = max(0, min(c - 1, n.left)) }
        // With a second or less left the end of the file starts it.
        return if (countdown == 0 && n.left > 1) { clear(); Next(true) } else null
    }

    private fun showsAt(n: Now): Double? {
        if (n.length <= 0) return null
        val outros = segments.filter { it.type == "Outro" && it.end > it.start }; if (outros.any { toEnd(it, n) }) return null
        return max(if (setting.action("Outro") != "none") outros.maxOfOrNull { it.end } ?: 0.0 else 0.0, n.length - LEAD)
    }
    private fun beforeEnd(n: Now) {
        val at = showsAt(n).takeIf { n.hasNext && setting.autoPlay && !asking } ?: return run { if (untilEnd) clear() }
        if (untilEnd) { if (n.at < at - 1) clear(); return }
        // "Are you still watching?" waits for the end of the file.
        if (countdown != null || dismissed || n.at < at || n.at >= n.length - 0.5 || enough) return
        from = null; untilEnd = true; countdown = n.left
    }

    fun ended(n: Now): Action? = if (!n.hasNext || !setting.autoPlay || asking) null else if (countdown == null && enough) ask() else Next(true)

    companion object { const val LEAD = 30.0; private val KINDS = setOf("Intro", "Recap", "Outro", "Preview", "Commercial") }
}

/** Says when a player hangs: the film is there, it should play, and for 12 seconds nothing moves. A slow server isn't that: then there's nothing to play. */
class HangWatch(private val limit: Double = 12.0) {
    private var at = -1.0; private var since = 0.0
    fun hangs(now: Double, s: EngineState): Boolean {
        val enough = s.buffered - s.position >= 5 || s.duration > 0 && s.buffered >= s.duration - 0.5
        if (s.paused || s.ended || s.failure != null || !enough || s.position != at) { at = s.position; since = now; return false }
        return now - since >= limit
    }
}

/** For 12 seconds after another track was chosen: says when nothing moved for 1.5 seconds although it should play. At most three times. */
class SwitchWatch(private val start: Double) {
    private var at = -1.0; private var since = start; private var told = 0
    fun stands(now: Double, position: Double, waits: Boolean): Boolean {
        if (waits || position != at) { at = position; since = now; return false }
        if (now - since < 1.5 || told >= 3) return false
        told++; since = now; return true
    }
    fun over(now: Double) = now - start > 12
}
