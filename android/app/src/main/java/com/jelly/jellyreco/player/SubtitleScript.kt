package com.jelly.jellyreco.player

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** How the picture lies on the screen, in pixels (the iPhone's VideoSurface). */
class Fitted(val screenW: Float, val screenH: Float, videoW: Float, videoH: Float, val mode: Picture) {
    val aspect = videoW / videoH
    val width: Float; val height: Float
    init { val s = min(screenW / videoW, screenH / videoH); width = videoW * s; height = videoH * s }
    val fill = max(screenW / width, screenH / height)
    /** The part of the picture's height that's off the screen at the top, and the same at the bottom, while filled. */
    val hidden = if (mode == Picture.Fill) max(0f, 1 - screenH / (height * fill)) / 2 else 0f
    /** The zoom that subtitles undo: only when something is cut off at the top and bottom. */
    val zoom = if (hidden > 0.001f) fill else 1f
    /** A wide film is less high than a 16:9 one: its subtitles still get the same size. */
    val text = (min(screenH, screenW * 9 / 16) / height).coerceIn(1f, 2f)
}

/** The subtitle settings. `mode`: no, scale, force, forcefonts or strip. */
data class SubtitleStyle(
    val size: Float = 1f, val bold: Boolean = true, val color: String = "white", val background: String = "outline",
    val outline: Float = 3f, val position: Int = 100, val mode: String = "scale",
) {
    /** RRGGBB, the iPhone's four. */
    val rgb get() = COLORS[color] ?: "FFFFFF"
    /** 100 is the normal place; lower goes no further than the edge. */
    val place get() = if (position > 100) 100 + min(position - 100.0, 2.5) else position.toDouble()
    val border get() = when (background) { "outline" -> outline; "shadow" -> 1f; else -> 1.65f }
    val shadow get() = when (background) { "outline" -> 1f; "shadow" -> 3f; else -> 0f }
    val box get() = background == "box"
    companion object { val COLORS = mapOf("white" to "FFFFFF", "yellow" to "FFEB3B", "cyan" to "4DD0E1", "green" to "81C784") }
}

/** One line. Times in milliseconds; `fields` are Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text. */
class ScriptLine(val start: Long, val duration: Long, val fields: List<String>)

/**
 * A subtitle as libass gets it. The same rules as on the iPhone, where mpv applies them: plain text takes your whole style, styled (ASS)
 * subtitles keep theirs and take only what the setting says. Lines with an exact place (signs) are never changed.
 */
class SubtitleScript private constructor(private val lines: List<String>, private val plain: Boolean) {
    private val resX: Double; private val resY: Double
    private val styleFormat: List<String>
    private val old: Boolean                       // SSA v4 counts its places differently
    private val styles = LinkedHashMap<String, Map<String, String>>()

    init {
        var x: Double? = null; var y: Double? = null; var inStyles = false; var v4 = false; var format = STYLE_FORMAT
        for (raw in lines) {
            val l = raw.trim()
            if (l.startsWith("[")) { inStyles = l.contains("styles", true); if (inStyles) v4 = !l.contains("+"); continue }
            when {
                l.startsWith("PlayResX:", true) -> x = l.substring(9).trim().toDoubleOrNull()?.takeIf { it > 0 }
                l.startsWith("PlayResY:", true) -> y = l.substring(9).trim().toDoubleOrNull()?.takeIf { it > 0 }
                inStyles && l.startsWith("Format:", true) -> format = l.substring(7).split(',').map { it.trim().lowercase() }
                inStyles && l.startsWith("Style:", true) -> { val f = l.substring(6).split(',').map { it.trim() }; if (f.size == format.size) f[max(0, format.indexOf("name"))].let { if (it.isNotEmpty()) styles[it] = format.zip(f).toMap() } }
            }
        }
        styleFormat = format; old = v4
        // libass: neither given is 384 × 288, only one given means 4:3 (and 1024 lines mean 1280 wide).
        resY = y ?: x?.let { it * 3 / 4 } ?: 288.0
        resX = x ?: if (y == 1024.0) 1280.0 else resY * 4 / 3
    }

    /** The finished header, and how each line has to be changed; null leaves a line out. */
    class Look(val header: String, val line: (ScriptLine) -> List<String>?)

    fun look(s: SubtitleStyle, f: Fitted): Look = if (plain || s.mode == "strip") plainLook(s, f) else styledLook(s, f)

    // Plain text: your style (mpv's own conversion, on its 288 lines)

    private fun plainLook(s: SubtitleStyle, f: Fitted): Look {
        val scale = s.size * f.text / f.zoom; val filled = f.hidden > 0.001f
        val gap = Math.round(22 * f.text / f.zoom + f.hidden * 720); val width = 720 * f.aspect
        val side = Math.round(if (filled) (width - (width - 50) / f.zoom) / 2 else 25f)
        val x = (288 * f.aspect).toInt(); val v = Math.rint((gap * 0.4).toInt() * scale.toDouble()).toInt(); val lr = Math.rint((side * 0.4).toInt() * (x / 384.0)).toInt()
        val raise = Math.rint((100 - s.place) / 100 * (1 - 2 * f.hidden) * 288).toInt()
        fun style(name: String, margin: Int) = "Style: $name,Inter,${n(52 * 0.4 * scale)},&H00${bgr(s.rgb)},&H00${bgr(s.rgb)},&H00000000,${if (s.box) "&H66000000" else SHADOW},${if (s.bold) -1 else 0},0,0,0,100,100,0,0," +
            "${if (s.box) 4 else 1},${n(s.border * 0.4 * scale)},${n(s.shadow * 0.4 * scale)},2,$lr,$lr,$margin,-1"
        val header = "[Script Info]\nScriptType: v4.00+\nPlayResX: $x\nPlayResY: 288\nScaledBorderAndShadow: yes\nWrapStyle: 0\n\n[V4+ Styles]\nFormat: $FORMAT\n${style("Default", v + raise)}\n${style("Top", v)}\n\n$EVENTS"
        return Look(header) { l ->
            val text = if (plain) l.fields[7] else stripped(l.fields[7])
            if (text.isBlank()) null else listOf("0", if (bottom(text, 2)) "Default" else "Top", "", "0", "0", "0", "", text)
        }
    }

    // Styled (ASS)

    /** Fill: the lines keep their width and breaks, and move into the part of the picture that's on the screen. */
    private fun margins(m: Map<String, String>, f: Fitted, forced: Boolean): Map<String, String> {
        val u = resY / 720; fun of(k: String, all: Double) = if (forced) all * u else m[k]?.toDoubleOrNull() ?: 0.0
        val left = of("marginl", 25.0); val right = of("marginr", 25.0); val width = max(0.0, resX - left - right); val extra = (width - width / f.zoom) / 2
        return mapOf("marginl" to i(left + extra), "marginr" to i(right + extra), "marginv" to i(f.hidden * resY + of("marginv", 22.0 * f.text) / f.zoom))
    }
    /** The same, in the words the backup player (mpv) takes. */
    fun overrides(s: SubtitleStyle, f: Fitted, forced: Boolean): String = ((if (forced) listOf("Bold=${if (s.bold) -1 else 0}", "ScaledBorderAndShadow=yes") else emptyList()) +
        styles.filterKeys { n -> n.none { it in ",=\\" } }.flatMap { (n, m) -> margins(m, f, forced).let { listOf("$n.MarginL=${it["marginl"]}", "$n.MarginR=${it["marginr"]}", "$n.MarginV=${it["marginv"]}") } }).joinToString(",")

    private fun styledLook(s: SubtitleStyle, f: Fitted): Look {
        val forced = s.mode == "force" || s.mode == "forcefonts"; val own = s.mode == "no"; val filled = f.hidden > 0.001f
        val scale = if (own) 1.0 / f.zoom else s.size.toDouble() * f.text / f.zoom
        val raise = (100 - s.place) / 100 * (1 - 2 * f.hidden) * resY; val u = resY / 720
        if (styles.isEmpty() || (!forced && !filled && Math.abs(scale - 1) < 0.001 && raise == 0.0)) return Look(lines.joinToString("\n")) { it.fields }

        fun line(m: Map<String, String>) = "Style: " + styleFormat.joinToString(",") { m[it] ?: "" }
        val all = styles.mapValues { (_, m) -> if (forced || filled) m + margins(m, f, forced) + (if (forced) mapOf("bold" to if (s.bold) "-1" else "0") else emptyMap()) else m }
        // Dialogue gets a copy of its style with the changes; signs keep the original one.
        val copies = all.map { (name, m) ->
            val c = HashMap(m); c["name"] = OWN + name
            if (forced) {
                if (s.mode == "force") c["fontname"] = "Inter"
                c["fontsize"] = n(52 * u); c["spacing"] = "0"; c["scalex"] = "100"; c["scaley"] = "100"
                val color = "&H00${bgr(s.rgb)}"; c["primarycolour"] = color; c["secondarycolour"] = color; c["outlinecolour"] = "&H00000000"; c["tertiarycolour"] = "&H00000000"; c["backcolour"] = if (s.box) "&H66000000" else SHADOW
                c["borderstyle"] = if (s.box) "4" else "1"; c["outline"] = n(s.border * u); c["shadow"] = n(s.shadow * u)
            }
            for (k in listOf("fontsize", "spacing", "outline", "shadow")) c[k]?.toDoubleOrNull()?.let { c[k] = n(it * scale) }
            line(c)
        }
        var inStyles = false; val out = ArrayList<String>(); var placed = false; var scaled = false
        for (raw in lines) {
            val l = raw.trim()
            if (l.startsWith("[")) { if (inStyles && !placed) { out += copies; placed = true }; inStyles = l.contains("styles", true) }
            if (forced && l.startsWith("ScaledBorderAndShadow:", true)) { out += "ScaledBorderAndShadow: yes"; scaled = true; continue }
            if (inStyles && l.startsWith("Style:", true)) { val parts = l.substring(6).split(',').map { it.trim() }; val m = all[parts.getOrNull(max(0, styleFormat.indexOf("name"))) ?: ""]; out += if (m != null && parts.size == styleFormat.size) line(m) else raw; continue }
            out += raw
            if (l.startsWith("[Script Info]", true) && forced && !scaled && lines.none { it.trim().startsWith("ScaledBorderAndShadow:", true) }) { out += "ScaledBorderAndShadow: yes"; scaled = true }
        }
        return Look(out.joinToString("\n")) { l ->
            val text = l.fields[7]; val effect = l.fields[6].trim()
            if (exact(text) || effect.startsWith("Banner;", true) || effect.startsWith("Scroll ", true)) return@Look l.fields
            val name = known(l.fields[1]) ?: return@Look l.fields; val m = all.getValue(name); val new = l.fields.toMutableList(); new[1] = OWN + name
            if (raise != 0.0 && bottom(text, m["alignment"]?.toIntOrNull() ?: 2, old)) {
                val v = l.fields[5].trim().toDoubleOrNull()?.takeIf { it != 0.0 } ?: m["marginv"]?.toDoubleOrNull() ?: 0.0
                new[5] = i(v + raise).let { if (it == "0") "1" else it }   // 0 would mean the style's own
            }
            new[7] = tags(text) { t ->
                RESET.replace(t) { r -> known(r.groupValues[1])?.let { "\\r$OWN$it" } ?: r.value }.let { if (Math.abs(scale - 1) < 0.001) it else SIZES.replace(it) { m -> if (m.groupValues[1] == "fs" && m.groupValues[2].startsWith("-")) m.value /* a change, not a size */ else "\\" + m.groupValues[1] + n(m.groupValues[2].toDouble() * scale) } }
            }
            new
        }
    }

    /** The style libass would use for this name: the last one called that, else "Default", else the first. */
    private fun known(name: String): String? { val n = name.trim().trimStart('*'); return styles.keys.lastOrNull { it == n } ?: if (name.isBlank()) null else styles.keys.lastOrNull { it == "Default" } ?: styles.keys.firstOrNull() }

    companion object {
        private const val OWN = "JR-"
        /** mpv's shadow colour: black, 175 of 255. */
        private const val SHADOW = "&H50000000"
        const val FORMAT = "Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding"
        private val STYLE_FORMAT = FORMAT.split(',').map { it.trim().lowercase() }
        const val EVENTS = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        private val LINE_FORMAT = listOf("layer", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        private val SIZES = Regex("""\\(fsp|fs|[xy]?bord|[xy]?shad|blur)(-?\d*\.?\d+)"""); private val RESET = Regex("""\\r([^\\}]+)""")
        private val EXACT = Regex("""\\(pos|move|clip|iclip|org|pbo|p)"""); private val DRAWING = Regex("""\\p(\d+)""")

        val Plain = SubtitleScript(emptyList(), true)
        fun styled(header: String): SubtitleScript = SubtitleScript(headerLines(header) + EVENTS.trimEnd().split('\n'), false)
        /** Without the events part (and its broken end that some files have). */
        private fun headerLines(h: String) = h.trimEnd('\u0000').removePrefix("\uFEFF").lines().let { all -> all.indexOfFirst { it.trim().startsWith("[Events]", true) }.let { if (it < 0) all else all.take(it) } }

        private fun n(v: Double) = String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.')
        private fun i(v: Double) = "${Math.round(v)}"
        private fun bgr(rgb: String) = rgb.substring(4, 6) + rgb.substring(2, 4) + rgb.substring(0, 2)

        /** Changes only what's inside { }. */
        private fun tags(text: String, change: (String) -> String): String = BLOCK.replace(text) { change(it.value) }
        private val BLOCK = Regex("""\{[^}]*\}""")
        private fun blocks(text: String) = BLOCK.findAll(text).map { it.value }
        fun exact(text: String) = blocks(text).any { EXACT.containsMatchIn(it) }
        /** At the bottom of the screen? The first \an counts, else the style's own place. */
        private fun bottom(text: String, style: Int, old: Boolean = false): Boolean {
            for (b in blocks(text)) { AN.find(b)?.let { return it.groupValues[1].toInt() in 1..3 }; A.find(b)?.let { return it.groupValues[1].toInt() in 1..3 } }
            return style in 1..3 && (!old || style and 12 == 0)
        }
        private val AN = Regex("""\\an([1-9])"""); private val A = Regex("""\\a(\d+)""")
        /** Only the words: no tags, no drawings. */
        fun stripped(text: String): String {
            val out = StringBuilder(); var drawing = false; var at = 0
            for (m in BLOCK.findAll(text)) { if (!drawing) out.append(text, at, m.range.first); at = m.range.last + 1; DRAWING.findAll(m.value).lastOrNull()?.let { drawing = it.groupValues[1] != "0" } }
            if (!drawing) out.append(text, at, text.length); return out.toString()
        }

        // Reading files

        /** A whole subtitle file: ASS, WebVTT or SRT, whatever it's called. */
        fun file(text: String): Pair<SubtitleScript, List<ScriptLine>> {
            val t = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
            if (t.contains("[Script Info]", true) || t.contains("[Events]", true) || Regex("(?m)^Dialogue:").containsMatchIn(t)) {
                val script = styled(t.lines().filterNot { it.startsWith("Dialogue:") || it.startsWith("Comment:") }.joinToString("\n")); var format: List<String>? = null; var events = false; val out = ArrayList<ScriptLine>()
                for (raw in t.lines()) {
                    val l = raw.trimStart(); if (l.startsWith("[")) { events = l.startsWith("[Events]", true); continue }
                    if (events && l.startsWith("Format:", true)) format = l.substring(7).split(',').map { it.trim().lowercase() }
                    if (!l.startsWith("Dialogue:")) continue
                    val f = format ?: listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text"); val v = l.substring(9).trimStart().split(",", limit = f.size); if (v.size < f.size) continue
                    val m = f.zip(v).toMap(); val a = time(m["start"] ?: continue) ?: continue; val b = time(m["end"] ?: continue) ?: continue
                    if (b > a) out += ScriptLine(a, b - a, LINE_FORMAT.map { m[it] ?: if (it == "layer" || it.startsWith("margin")) "0" else "" })
                }
                return script to out
            }
            return Plain to cues(t, t.startsWith("WEBVTT"))
        }

        /** A line inside a film: ReadOrder, Layer, Style, Name, margins, effect, text. */
        fun chunk(data: String): Pair<String, List<String>>? { val f = data.split(",", limit = 9); return if (f.size < 9) null else f[0].trim() to f.drop(1) }

        fun cues(text: String, vtt: Boolean): List<ScriptLine> {
            val out = ArrayList<ScriptLine>(); val l = text.lines(); var i = 0
            while (i < l.size) {
                val arrow = l[i].indexOf("-->"); if (arrow < 0) { i++; continue }
                val a = time(l[i].substring(0, arrow)); val b = time(l[i].substring(arrow + 3).trim().substringBefore(' ')); i++
                val words = ArrayList<String>()
                while (i < l.size && !l[i].contains("-->")) {
                    // SRT files have empty lines inside a subtitle now and then: it only ends at the next number and time.
                    if (l[i].isBlank() && (vtt || (i + 1 >= l.size) || l[i + 1].isBlank() || (l[i + 1].trim().toIntOrNull() != null && l.getOrNull(i + 2)?.contains("-->") == true) || l[i + 1].contains("-->"))) break
                    words += l[i]; i++
                }
                if (a != null && b != null && b > a) plainText(words.joinToString("\n"), vtt).takeIf { it.isNotBlank() }?.let { out += line(a, b - a, it) }
            }
            return out
        }
        fun line(start: Long, duration: Long, text: String) = ScriptLine(start, duration, listOf("0", "Default", "", "0", "0", "0", "", text))

        /** Milliseconds: 1:02:03.45, 02:03,456… */
        fun time(s: String): Long? {
            val m = Regex("""^\s*(?:(\d+):)?(\d+):(\d+)(?:[.,:](\d+))?\s*$""").find(s) ?: return null; val (h, min, sec, part) = m.destructured
            return ((h.toLongOrNull() ?: 0) * 3600 + min.toLong() * 60 + sec.toLong()) * 1000 + if (part.isEmpty()) 0 else part.padEnd(3, '0').take(3).toLong()
        }

        /** SRT's and WebVTT's few tags as ASS ones; everything else in < > goes. */
        fun plainText(text: String, vtt: Boolean): String {
            var t = text.trim('\n', ' ', '\t')
            // {\an8} and the like are common in SRT; any other brace is just text.
            t = if (vtt) t.replace("{", "\\{") else Regex("""\{(?!\\)""").replace(t, "\\\\{")
            t = TAG.replace(t) { m ->
                val end = m.groupValues[1].isNotEmpty(); val name = m.groupValues[2].lowercase(); val on = if (end) 0 else 1
                when (name) { "i", "b", "u", "s" -> "{\\$name$on}"; "font" -> if (vtt) "" else if (end) "{\\c}" else COLOR.find(m.groupValues[3])?.let { c -> color(c.groupValues[1])?.let { "{\\c&H${bgr(it)}&}" } } ?: ""; "br" -> "\n"; else -> if (vtt || name == "span" || name == "p" || name == "div") "" else m.value }
            }
            if (vtt) t = Regex("""<\d[\d:.]*>""").replace(t, "")
            for ((a, b) in listOf("&lt;" to "<", "&gt;" to ">", "&nbsp;" to "\\h", "&lrm;" to "\u200E", "&rlm;" to "\u200F", "&quot;" to "\"", "&#39;" to "'", "&amp;" to "&")) t = t.replace(a, b)
            return t.lines().joinToString("\\N") { it.trimEnd() }
        }
        private val TAG = Regex("""<(/?)([A-Za-z]+)([^>]*)>"""); private val COLOR = Regex("""(?i)color\s*=\s*["']?(#?\w+)""")
        private fun color(s: String): String? = Regex("#?([0-9A-Fa-f]{6})").matchEntire(s)?.groupValues?.get(1)?.uppercase() ?: mapOf("white" to "FFFFFF", "yellow" to "FFFF00", "red" to "FF0000", "green" to "008000", "blue" to "0000FF", "cyan" to "00FFFF", "magenta" to "FF00FF", "black" to "000000", "orange" to "FFA500", "gray" to "808080", "grey" to "808080", "silver" to "C0C0C0", "lime" to "00FF00", "pink" to "FFC0CB")[s.lowercase()]
    }
}
