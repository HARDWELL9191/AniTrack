package com.jelly.jellyreco

import com.jelly.jellyreco.admin.ConfigEditor
import com.jelly.jellyreco.admin.LibraryOptions
import com.jelly.jellyreco.admin.Select
import com.jelly.jellyreco.admin.ServerSettings
import com.jelly.jellyreco.admin.Store
import com.jelly.jellyreco.admin.Switches
import com.jelly.jellyreco.admin.newer
import com.jelly.jellyreco.admin.objects
import com.jelly.jellyreco.admin.obj
import com.jelly.jellyreco.admin.ratingLimits
import com.jelly.jellyreco.admin.spaced
import com.jelly.jellyreco.admin.str
import com.jelly.jellyreco.admin.texts
import com.jelly.jellyreco.data.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminTest {
    private fun o(text: String) = AppJson.parseToJsonElement(text) as JsonObject
    private val pages = ServerSettings.run { listOf(general, branding, display, metadata, nfo, transcoding, resume, streaming, trickplay, dvr, networking) }

    @Test fun keepsWhatItDoesntKnow() {
        val e = ConfigEditor(); e.values[Store.system] = o("""{"ServerName":"A","New":{"x":1},"TrickplayOptions":{"Interval":1,"Other":2}}""")
        e.set(Store.system, "trickplayoptions.interval", JsonPrimitive(5)); e.set(Store.system, "ServerName", JsonPrimitive("B"))
        assertEquals(o("""{"ServerName":"B","New":{"x":1},"TrickplayOptions":{"Interval":5,"Other":2}}"""), e.values[Store.system])
        e.set(Store.network, "EnableIPv4", JsonPrimitive(true)); assertFalse("a page that didn't load can't be saved over", Store.network in e.values)
    }

    /** With every kind of hardware, every dropdown has choices and nothing breaks. */
    @Test fun everyPageDraws() {
        var seen = 0
        for (hw in listOf("", "none", "amf", "nvenc", "qsv", "vaapi", "rkmpp", "videotoolbox", "v4l2m2m")) {
            val e = ConfigEditor(); Store.entries.forEach { e.values[it] = JsonObject(emptyMap()) }; e.set(Store.encoding, "HardwareAccelerationType", JsonPrimitive(hw))
            for (p in pages) { assertTrue(p.title, p.sections.isNotEmpty()); for (s in p.sections) { if (s.show?.invoke(e) != false) seen++; for (f in s.fields) { if (f.show?.invoke(e) != false) seen++; when (val k = f.kind) { is Select -> if (e.lists.isEmpty() && k.options(e).isEmpty()) assertTrue("${p.title}: ${f.label}", p.context.isNotEmpty()); is Switches -> seen += k.list(e).size; else -> {} } } } }
        }
        assertTrue(seen > 1000); assertEquals(1, ServerSettings.trickplay.stores.size); assertTrue(pages.sumOf { p -> p.sections.sumOf { it.fields.size } } > 120)
    }

    @Test fun hardwareSwitches() {
        val e = ConfigEditor(); e.values[Store.encoding] = o("""{"HardwareAccelerationType":"qsv","EnableDecodingColorDepth10HevcRext":true}"""); val k = ServerSettings.transcoding.sections.flatMap { it.fields }.firstNotNullOf { it.kind as? Switches }
        assertEquals(listOf("H264", "HEVC", "MPEG2", "VC1", "VP8", "VP9", "AV1", "HEVC 10bit", "VP9 10bit", "HEVC RExt 8/10bit"), k.list(e).map { it.label })
    }

    @Test fun libraryListsAreCompleted() {
        val a = o("""{"MetadataSavers":[{"Name":"Nfo","DefaultEnabled":false}],"MetadataReaders":[{"Name":"R1"},{"Name":"R2"}],"SubtitleFetchers":[{"Name":"S1","DefaultEnabled":true},{"Name":"S2","DefaultEnabled":false}],"TypeOptions":[{"Type":"Movie","MetadataFetchers":[{"Name":"TMDB","DefaultEnabled":true},{"Name":"OMDB","DefaultEnabled":false}],"ImageFetchers":[]}]}""")
        val x = LibraryOptions.filled(o("""{"Mine":1,"LocalMetadataReaderOrder":["R2"],"TypeOptions":[{"Type":"Movie","MetadataFetcherOrder":["OMDB","TMDB"],"Keep":2},{"Type":"Series","Keep":3}]}"""), a)
        assertEquals("1", x.str("Mine")); assertEquals(listOf("R1", "R2"), x.texts("LocalMetadataReaderOrder")); assertEquals(listOf("S2"), x.texts("DisabledSubtitleFetchers")); assertEquals(emptyList<String>(), x.texts("MetadataSavers"))
        val t = x.objects("TypeOptions"); assertEquals(2, t.size); assertEquals(listOf("TMDB"), t[0].texts("MetadataFetchers")); assertEquals(listOf("OMDB", "TMDB"), t[0].texts("MetadataFetcherOrder")); assertEquals("2", t[0].str("Keep")); assertEquals("3", t[1].str("Keep"))
        assertEquals("done twice changes nothing", x, LibraryOptions.filled(x, a))
    }

    @Test fun smallThings() {
        assertEquals("Enable Hw Decoding", spaced("EnableHwDecoding")); assertEquals("Server URL", spaced("serverURL"))
        assertTrue(newer("1.10.0.0", "1.9.0.0")); assertFalse(newer("2.0", "2.0.0.0")); assertFalse(newer("1.9", "1.10"))
        val r = ratingLimits((AppJson.parseToJsonElement("""[{"Name":"G","RatingScore":{"score":0}},{"Name":"TV-Y","RatingScore":{"score":0}},{"Name":"PG-13","RatingScore":{"score":13,"subScore":0}},{"Name":"TV-MA","RatingScore":{"score":17,"subScore":1}},{"Name":"XXX","Value":1000}]""") as JsonArray).objects())
        assertEquals(listOf("PG · all ages", "13+ · up to age 13", "17+ · up to age 17, level 2", "18+ · everything rated"), r.map { it.label })
    }
}
