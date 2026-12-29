package com.jelly.jellyreco

import com.jelly.jellyreco.player.Fitted
import com.jelly.jellyreco.player.Picture
import com.jelly.jellyreco.player.ScriptLine
import com.jelly.jellyreco.player.SubtitleScript
import com.jelly.jellyreco.player.SubtitleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTest {
    private val fit = Fitted(1920f, 1080f, 1920f, 1080f, Picture.Fit)
    private fun style(header: String, name: String) = header.lines().first { it.startsWith("Style: $name,") }.substringAfter(": ").split(',')
    private fun line(style: String, text: String, v: String = "0") = ScriptLine(0, 1000, listOf("0", style, "", "0", "0", v, "", text))
    private val header = "[Script Info]\nPlayResX: 1280\nPlayResY: 720\n[V4+ Styles]\nFormat: ${SubtitleScript.FORMAT}\n" +
        "Style: Talk,Arial,54,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,1,0,1,3,1,2,20,30,40,1\nStyle: Sign,Arial,90,&H0000FF00,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,3,0,8,20,20,60,1\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text"

    @Test fun plainTextLooksAsOnTheIPhone() {
        val l = SubtitleScript.Plain.look(SubtitleStyle(), fit); val s = style(l.header, "Default")
        // 52 of 720 lines, on 288 lines; bold, outline 3, 8 lines from the bottom edge.
        assertEquals("20.8", s[2]); assertEquals("&H00FFFFFF", s[3]); assertEquals("-1", s[7]); assertEquals("1.2", s[16]); assertEquals("0.4", s[17]); assertEquals("8", s[21])
        assertTrue("PlayResX: 512" in l.header); assertEquals("13", s[19])
        assertEquals("20.8", "Default".let { style(SubtitleScript.Plain.look(SubtitleStyle(mode = "no"), fit).header, it)[2] })
    }
    @Test fun wideFilmsGetTheSameSize() {
        val wide = Fitted(1920f, 1080f, 2400f, 1000f, Picture.Fit); assertEquals(1.35f, wide.text, 0.001f)
        // Bigger against the lower picture, so it's as big on the screen.
        val s = style(SubtitleScript.Plain.look(SubtitleStyle(), wide).header, "Default"); assertEquals(20.8 * 1.35 * wide.height, 20.8 * 1080, 1.0); assertEquals("28.08", s[2])
    }
    @Test fun fillMovesThemIntoSightAtTheSameSize() {
        val f = Fitted(2400f, 1080f, 1920f, 1080f, Picture.Fill); assertEquals(1.25f, f.zoom, 0.001f); assertEquals(0.1f, f.hidden, 0.001f)
        val s = style(SubtitleScript.Plain.look(SubtitleStyle(), f).header, "Default"); assertEquals("16.64", s[2]); assertTrue(s[21].toInt() > 25)
        assertEquals(1f, Fitted(2400f, 1080f, 1920f, 1080f, Picture.Fit).zoom, 0f)
    }
    @Test fun placeMovesOnlyWhatsAtTheBottom() {
        val l = SubtitleScript.Plain.look(SubtitleStyle(position = 90), fit); assertEquals("37", style(l.header, "Default")[21]); assertEquals("8", style(l.header, "Top")[21])
        assertEquals("Top", l.line(line("Default", "{\\an8}Up"))!![1]); assertEquals("Default", l.line(line("Default", "Down"))!![1])
        assertEquals("1", style(SubtitleScript.Plain.look(SubtitleStyle(position = 110), fit).header, "Default")[21])   // no further than the edge
    }
    @Test fun styledOnesStayAsTheyAre() {
        val s = SubtitleScript.styled(header); val l = s.look(SubtitleStyle(), fit); val x = line("Talk", "{\\i1}Hi\\Nyou")
        assertEquals(header, l.header); assertEquals(x.fields, l.line(x)); assertEquals(header, s.look(SubtitleStyle(size = 1.5f, mode = "no"), fit).header)
    }
    @Test fun yourSizeCountsForDialogueNotForSigns() {
        val l = SubtitleScript.styled(header).look(SubtitleStyle(size = 1.5f), fit)
        assertEquals("54", style(l.header, "Talk")[2]); val c = style(l.header, "JR-Talk"); assertEquals("81", c[2]); assertEquals("4.5", c[16]); assertEquals("1.5", c[13]); assertEquals("Arial", c[1])
        val f = l.line(line("Talk", "{\\fs40\\bord2\\fscx90}Big{\\rSign}er"))!!; assertEquals("JR-Talk", f[1]); assertEquals("{\\fs60\\bord3\\fscx90}Big{\\rJR-Sign}er", f[7])
        val sign = line("Sign", "{\\pos(1,2)\\fs40}SHOP"); assertEquals(sign.fields, l.line(sign))
        assertTrue(l.header.indexOf("Style: JR-Sign") < l.header.indexOf("[Events]"))
    }
    @Test fun placeOfStyledDialogue() {
        val l = SubtitleScript.styled(header).look(SubtitleStyle(position = 90), fit)
        assertEquals("112", l.line(line("Talk", "x"))!![5]); assertEquals("82", l.line(line("Talk", "x", "10"))!![5]); assertEquals("0", l.line(line("Sign", "x"))!![5]); assertEquals("0", l.line(line("Talk", "{\\an8}x"))!![5])
    }
    @Test fun forcedStyleAndForcedWithItsOwnFont() {
        val s = SubtitleScript.styled(header); val c = style(s.look(SubtitleStyle(mode = "force", color = "yellow", bold = false), fit).header, "JR-Talk")
        assertEquals("Inter", c[1]); assertEquals("52", c[2]); assertEquals("&H003BEBFF", c[3]); assertEquals("0", c[7]); assertEquals("25", c[19]); assertEquals("22", c[21]); assertEquals("0", c[13])
        assertEquals("Arial", style(s.look(SubtitleStyle(mode = "forcefonts"), fit).header, "JR-Talk")[1])
        assertTrue("ScaledBorderAndShadow: yes" in s.look(SubtitleStyle(mode = "force"), fit).header)
    }
    @Test fun plainModeTakesOnlyTheWords() {
        val l = SubtitleScript.styled(header).look(SubtitleStyle(mode = "strip"), fit)
        assertEquals("Hi there", l.line(line("Sign", "{\\pos(1,2)\\b1}Hi {\\i1}there"))!![7]); assertEquals(null, l.line(line("Sign", "{\\p1}m 0 0 l 10 0{\\p0}")))
    }
    @Test fun boxAndShadow() {
        val b = style(SubtitleScript.Plain.look(SubtitleStyle(background = "box"), fit).header, "Default"); assertEquals("4", b[15]); assertEquals("&H66000000", b[6])
        val d = style(SubtitleScript.Plain.look(SubtitleStyle(background = "shadow"), fit).header, "Default"); assertEquals("0.4", d[16]); assertEquals("1.2", d[17])
    }
    @Test fun readsSrt() {
        val (_, l) = SubtitleScript.file("\uFEFF1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>One</i> & {two}\r\nsecond\r\n\r\n2\r\n00:01:00,000 --> 00:01:02,000\r\n{\\an8}<font color=\"#ff0000\">Red</font>\r\n")
        assertEquals(2, l.size); assertEquals(1500, l[0].start); assertEquals(1500, l[0].duration); assertEquals("{\\i1}One{\\i0} & \\{two}\\Nsecond", l[0].fields[7]); assertEquals("{\\an8}{\\c&H0000FF&}Red{\\c}", l[1].fields[7])
    }
    @Test fun readsWebVtt() {
        val (_, l) = SubtitleScript.file("WEBVTT\n\nNOTE x\n\nid\n00:01.000 --> 00:02.000 line:10% align:start\n<v Ann>Hi <c.loud>you</c> &amp; me</v>\n")
        assertEquals(1, l.size); assertEquals("Hi you & me", l[0].fields[7])
    }
    @Test fun readsWholeAssFiles() {
        val (s, l) = SubtitleScript.file("$header\nDialogue: 0,0:00:01.00,0:00:02.50,Talk,Ann,0,0,0,,Hi, there\nComment: 0,0:00:01.00,0:00:02.50,Talk,,0,0,0,,no\n")
        assertEquals(1, l.size); assertEquals(1500, l[0].duration); assertEquals("Hi, there", l[0].fields[7]); assertEquals("Talk", l[0].fields[1]); assertFalse("Dialogue" in s.look(SubtitleStyle(), fit).header)
    }
    @Test fun readsALineInsideAFilm() {
        val (n, f) = SubtitleScript.chunk("12,0,Talk,,0,0,0,,Hi, there")!!; assertEquals("12", n); assertEquals(listOf("0", "Talk", "", "0", "0", "0", "", "Hi, there"), f)
    }
}
