package com.jelly.jellyreco.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor

/**
 * Every text subtitle goes through libass, as in the iPhone's player: styled ones as they are, SRT, WebVTT and MP4 text as a script with
 * your style. The lines are kept, so a new size or place shows at once.
 */
@OptIn(UnstableApi::class)
class Subtitles(private val context: Context, private val ass: AssHandler) {
    private class Known(val format: Format, var script: SubtitleScript) { val lines = ArrayList<ScriptLine>(); val seen = HashSet<Any>(); var look: SubtitleScript.Look? = null; var track: AssTrack? = null; var order = 0 }

    private val known = HashMap<String, Known>()
    /** What each track really is, as libass is told they're all ASS. */
    private val codecs = HashMap<String, String>()
    private var style = SubtitleStyle(); private var fitted = Fitted(16f, 9f, 16f, 9f, Picture.Fit)

    private var fonts = false

    @Synchronized fun codec(id: String): String? = codecs[id]

    /** Your settings or the picture's place changed. */
    @Synchronized fun look(style: SubtitleStyle, fitted: Fitted) {
        val old = this.fitted; if (style == this.style && old.hidden == fitted.hidden && old.zoom == fitted.zoom && old.text == fitted.text && old.aspect == fitted.aspect) return
        this.style = style; this.fitted = fitted; known.values.forEach(::build)
        // While paused nothing else asks for a new picture.
        ass.videoTime.let { if (it >= 0) ass.videoTimeCallback?.invoke(it) }
    }

    private fun build(k: Known) {
        val look = k.script.look(style, fitted); k.look = look; val old = k.track
        k.track = ass.createTrack(k.format.buildUpon().setInitializationData(listOf(ByteArray(0), look.header.toByteArray())).build())
        // Not before the first track: the library forgets them when a film is opened.
        if (!fonts) { fonts = true; for (n in listOf("Regular", "Bold")) {
            val font = context.assets.open("fonts/Inter-$n.ttf").use { it.readBytes() }; ass.addFont("Inter-$n.ttf", font)
            // What the library asks for when a film's own font is missing: Inter then too, as in the backup player, not the phone's Roboto.
            ass.addFont("Fallback-$n.ttf", FontName.renamed(font, "sans-serif", n))
        } }
        k.order = 0; k.lines.forEach { feed(k, it) }; old?.release()
    }
    private fun feed(k: Known, l: ScriptLine) {
        val f = k.look?.line?.invoke(l) ?: return
        k.track?.readChunk(l.start, l.duration, "${k.order++},${f.joinToString(",")}".toByteArray())
    }
    @Synchronized private fun open(id: String, format: Format, codec: String, script: SubtitleScript) { codecs[id] = codec; if (id !in known) known[id] = Known(format, script).also(::build) }
    /** After seeking back the same lines come by again: `key` says which line it is. */
    @Synchronized private fun add(id: String, key: Any, l: ScriptLine) { val k = known[id] ?: return; if (k.seen.add(key)) { k.lines += l; feed(k, l) } }

    // Reading

    private fun Format.text() = sampleMimeType == MimeTypes.TEXT_SSA || sampleMimeType == MimeTypes.APPLICATION_SUBRIP || sampleMimeType == MimeTypes.TEXT_VTT

    /** Whole files next to the film. MP4 text gives its words to the wrapper below; the rest is Media3's. */
    val parsers: SubtitleParser.Factory = object : SubtitleParser.Factory {
        private val others = DefaultSubtitleParserFactory()
        override fun supportsFormat(format: Format) = others.supportsFormat(format)
        override fun getCueReplacementBehavior(format: Format) = if (format.text() || format.sampleMimeType == MimeTypes.APPLICATION_TX3G) Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE else others.getCueReplacementBehavior(format)
        override fun create(format: Format): SubtitleParser = when {
            format.sampleMimeType == MimeTypes.APPLICATION_TX3G -> Reader(true) { b -> words[format.id ?: ""] = mp4Text(b) }
            !format.text() -> others.create(format)
            format.containerMimeType == MimeTypes.VIDEO_MATROSKA -> Reader {}   // its lines are taken where they have their times
            else -> Reader { b ->
                val (script, lines) = SubtitleScript.file(decode(b)); val id = format.id ?: return@Reader
                open(id, format, "", script); lines.forEachIndexed { i, l -> add(id, i, l) }
            }
        }
    }
    private val words = HashMap<String, String>()

    /** `sample`: hands on an empty picture for each line, so the wrapper below hears of its time. */
    private class Reader(val sample: Boolean = false, val read: (ByteArray) -> Unit) : SubtitleParser {
        override fun getCueReplacementBehavior() = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
        override fun parse(data: ByteArray, offset: Int, length: Int, options: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
            read(data.copyOfRange(offset, offset + length)); if (sample) output.accept(CuesWithTiming(emptyList(), C.TIME_UNSET, C.TIME_UNSET))
        }
    }

    /** Matroska: also reads the fonts inside the file, and takes the lines as they come. */
    fun matroska(parsers: SubtitleParser.Factory): Extractor = object : AssMatroskaExtractor(parsers, ass) {
        override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
            val plain = extractorOutput.get(this) as ExtractorOutput
            super.startMasterElement(id, contentPosition, contentSize)
            // The library puts its own reader in here, which knows only ASS and can't restyle it.
            if (id == ID_EBML) extractorOutput.set(this, plain as? Lines ?: Lines(plain))
        }
    }

    private inner class Lines(val output: ExtractorOutput) : ExtractorOutput by output {
        private val tracks = HashMap<Int, TrackOutput>()
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { output.track(id, type).let { if (type == C.TRACK_TYPE_TEXT) Track(it) else it } }

        private inner class Track(output: TrackOutput) : ForwardingTrackOutput(output) {
            private var id: String? = null; private var kind: String? = null; private var last = ""
            override fun format(format: Format) {
                if (!format.text()) return super.format(format)
                val name = format.id ?: return super.format(format); id = name; kind = format.sampleMimeType
                val script = if (kind == MimeTypes.TEXT_SSA) SubtitleScript.styled(format.initializationData.getOrNull(1)?.decodeToString() ?: "") else SubtitleScript.Plain
                val f = format.buildUpon().setSampleMimeType(MimeTypes.TEXT_SSA).build()
                open(name, f, when (kind) { MimeTypes.TEXT_SSA -> "ass"; MimeTypes.TEXT_VTT -> "webvtt"; else -> "subrip" }, script); super.format(f)
            }
            private fun note(data: ParsableByteArray, length: Int) { if (id != null) last = data.data.decodeToString(data.position, data.position + length) }
            override fun sampleData(data: ParsableByteArray, length: Int) { note(data, length); super.sampleData(data, length) }
            override fun sampleData(data: ParsableByteArray, length: Int, part: Int) { note(data, length); super.sampleData(data, length, part) }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
                id?.let { take(it, timeUs / 1000) }; super.sampleMetadata(timeUs, flags, size, offset, crypto)
            }
            private fun take(id: String, start: Long) {
                if (kind == MimeTypes.TEXT_SSA) {
                    // "Dialogue: 0:00:00:00,0:00:02:10," and the line as Matroska keeps it.
                    val a = last.indexOf(','); val b = last.indexOf(',', a + 1); if (a < 0 || b < 0) return
                    val length = CLOCK.matchEntire(last.substring(a + 1, b).trim())?.destructured?.let { (h, m, s, c) -> ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + c.toLong() * 10 } ?: return
                    val (order, fields) = SubtitleScript.chunk(last.substring(b + 1)) ?: return
                    add(id, order.toIntOrNull() ?: (start to fields.last()), ScriptLine(start, length, fields))
                } else SubtitleScript.cues(last, kind == MimeTypes.TEXT_VTT).forEach { add(id, start to it.fields.last(), ScriptLine(start + it.start, it.duration, it.fields)) }
            }
        }
    }

    /** MP4 text says nothing about how long a line stays: until the next one. */
    inner class Mp4Text(private val inner: Extractor) : Extractor by inner {
        override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
            private val tracks = HashMap<Int, TrackOutput>()
            override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { output.track(id, type).let { if (type == C.TRACK_TYPE_TEXT) Track(it) else it } }
        })
        override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
        override fun getSniffFailureDetails() = inner.sniffFailureDetails

        private inner class Track(output: TrackOutput) : ForwardingTrackOutput(output) {
            private var id: String? = null; private var open: Pair<Long, String>? = null
            override fun format(format: Format) {
                if (format.codecs != MimeTypes.APPLICATION_TX3G) return super.format(format)
                val name = format.id ?: return super.format(format); id = name
                open(name, format.buildUpon().setSampleMimeType(MimeTypes.TEXT_SSA).build(), "mov_text", SubtitleScript.Plain); super.format(format.buildUpon().setCodecs(MimeTypes.TEXT_SSA).build())
            }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
                id?.let { name ->
                    val now = timeUs / 1000
                    open?.let { (from, text) -> if (now > from) add(name, from to text, SubtitleScript.line(from, now - from, text)) }
                    open = words.remove(name)?.takeIf { it.isNotBlank() }?.let { now to it }
                }
                super.sampleMetadata(timeUs, flags, size, offset, crypto)
            }
        }
    }

    companion object {
        private val CLOCK = Regex("""(\d+):(\d+):(\d+)[:.](\d+)""")
        /** Files come as UTF-8 from the server; those on the phone can be anything. */
        fun decode(b: ByteArray): String = when {
            b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, Charsets.UTF_16LE); b.size > 1 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, Charsets.UTF_16BE)
            else -> try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)).toString() } catch (_: java.nio.charset.CharacterCodingException) { String(b, charset("windows-1252")) }
        }
        /** Two bytes of length, the words, then boxes: "styl" has bold, italic and underline. */
        fun mp4Text(b: ByteArray): String {
            if (b.size < 2) return ""
            fun u16(i: Int) = ((b[i].toInt() and 255) shl 8) or (b[i + 1].toInt() and 255)
            val end = min(2 + u16(0), b.size)
            val text = decode(b.copyOfRange(2, end)).removePrefix("\uFEFF"); val marks = java.util.TreeMap<Int, StringBuilder>(); var p = end
            while (p + 8 <= b.size) {
                val size = (u16(p) shl 16) or u16(p + 2); if (size < 8 || p + size > b.size) break
                if (String(b, p + 4, 4, Charsets.ISO_8859_1) == "styl" && size >= 10) for (i in 0 until u16(p + 8)) {
                    val e = p + 10 + i * 12; if (e + 12 > p + size) break; val flags = b[e + 6].toInt()
                    for ((bit, tag) in listOf(1 to "b", 2 to "i", 4 to "u")) if (flags and bit != 0) { marks.getOrPut(u16(e)) { StringBuilder() }.append("{\\${tag}1}"); marks.getOrPut(u16(e + 2)) { StringBuilder() }.append("{\\${tag}0}") }
                }
                p += size
            }
            val points = text.codePointCount(0, text.length); val out = StringBuilder(); var from = 0
            for ((at, tags) in marks) { val x = text.offsetByCodePoints(0, at.coerceIn(0, points)); out.append(text.substring(from, x).replace("{", "\\{")).append(tags); from = x }
            return out.append(text.substring(from).replace("{", "\\{")).toString().trim().replace(Regex("\r\n|\r|\n"), "\\\\N")
        }
        private fun min(a: Int, b: Int) = if (a < b) a else b
    }
}

/** Media3's players with your subtitle timing: later (+) or earlier (−). Microseconds. */
@OptIn(UnstableApi::class)
class TimedRenderers(private val ass: AssHandler, private val inner: RenderersFactory, private val delay: () -> Long) : RenderersFactory {
    override fun createRenderers(handler: Handler, video: VideoRendererEventListener, audio: AudioRendererEventListener, text: TextOutput, metadata: MetadataOutput): Array<Renderer> =
        (inner.createRenderers(handler, video, audio, text, metadata).map { if (it.trackType == C.TRACK_TYPE_TEXT) Text(it) else it } + Styled()).toTypedArray()

    private inner class Text(r: Renderer) : ForwardingRenderer(r) {
        override fun enable(c: RendererConfiguration, formats: Array<Format>, stream: SampleStream, positionUs: Long, joining: Boolean, startOfStream: Boolean, startUs: Long, offsetUs: Long, id: MediaSource.MediaPeriodId) =
            super.enable(c, formats, stream, positionUs - delay(), joining, startOfStream, startUs, offsetUs, id)
        override fun resetPosition(positionUs: Long, toKeyFrame: Boolean) = super.resetPosition(positionUs - delay(), toKeyFrame)
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - delay(), elapsedRealtimeUs)
    }
    private inner class Styled : NoSampleRenderer() {
        override fun getName() = "Styled subtitles"
        // Media3 counts from this number, so that times never go below 0.
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) { ass.videoTime = positionUs - 1_000_000_000_000L - delay() }
    }
}
