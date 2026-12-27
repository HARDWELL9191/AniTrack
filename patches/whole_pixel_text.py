#!/usr/bin/env python3
"""whole_pixel_text.py <WebKit source>: rows of text take whole pixels, as in WebKitGTK up to 2.52.

2.54 dropped the setting for it (SubpixelInlineLayoutEnabled, which was off) and lets rows have fractions of a pixel:
14 px text with a line height of 1.45 is 20.3 px high instead of 20, and JellyReco's pages come out up to 2 px different.
This puts back what the setting did when it was off, everywhere but in MathML. Every place has to be found as often as
stated here, or the build stops: then look at what WebKit changed."""
import pathlib, re, sys

root = pathlib.Path(sys.argv[1]) / "Source/WebCore"


def change(file, *edits):
    path = root / file
    text = path.read_text()
    for old, new, times in edits:
        if isinstance(old, re.Pattern): text, n = old.subn(new, text)
        else: n, text = text.count(old), text.replace(old, new)
        if n != times: sys.exit(f"{file}: found {n} instead of {times} times: {getattr(old, 'pattern', old)[:140]}")
    path.write_text(text)
    print(file, sum(e[2] for e in edits), "places")


down = lambda value: f"LayoutUnit {{ floorf(LayoutUnit {{ {value} }}.toFloat()) }}"
nearest = lambda value: f"LayoutUnit {{ roundf(LayoutUnit {{ {value} }}.toFloat()) }}"
cut = lambda value: f"LayoutUnit({value}.toInt())"

change("layout/formattingContexts/inline/InlineLineBoxBuilder.cpp",
    # The font's own numbers, rounded.
    (re.compile(r"\b(fontMetrics|primaryFontMetrics)\.ascent\(((?:FontBaseline::)?\w+)\)"), r"InlineLayoutUnit(\1.intAscent(\2))", 14),
    (re.compile(r"\b(fontMetrics|primaryFontMetrics)\.descent\(((?:FontBaseline::)?\w+)\)"), r"InlineLayoutUnit(\1.intDescent(\2))", 13),
    (re.compile(r"\b(fontMetrics|primaryFontMetrics)\.(capHeight|xHeight)\(\)\.value_or\(0\.f\)"), r"roundf(\1.\2().value_or(0.f))", 7),
    ("(fontMetrics.lineSpacing() - ", "(roundf(fontMetrics.lineSpacing()) - ", 1),
    ("auto lineGap = inlineBox.primarymetricsOfPrimaryFont().lineSpacing();", "auto lineGap = roundf(inlineBox.primarymetricsOfPrimaryFont().lineSpacing());", 2),
    # The row: its height down to whole pixels, then above the baseline down and below it up.
    ("auto halfLeading = (inlineBox.preferredLineHeight() - ", "auto halfLeading = (floorf(inlineBox.preferredLineHeight()) - ", 1),
    ("auto halfLeading = (inlineLevelBox.preferredLineHeight() - ", "auto halfLeading = (floorf(inlineLevelBox.preferredLineHeight()) - ", 1),
    ("inlineLevelBox.setLayoutBounds({ ascentAndDescent.ascent + halfLeading, ascentAndDescent.descent + halfLeading });",
     "inlineLevelBox.setLayoutBounds({ floorf(ascentAndDescent.ascent + halfLeading), ceilf(ascentAndDescent.descent + halfLeading) });", 1),
    ("    return { maxAscent, maxDescent };", "    return { floorf(maxAscent), ceilf(maxDescent) };", 1),
    ("    inlineBox.setLayoutBounds(layoutBounds);\n", "    layoutBounds = { floorf(layoutBounds.ascent), ceilf(layoutBounds.descent) };\n    inlineBox.setLayoutBounds(layoutBounds);\n", 1),
    ("auto setVerticalProperties = [&] (InlineLevelBox::AscentAndDescent ascentAndDescent) {\n",
     "auto setVerticalProperties = [&] (InlineLevelBox::AscentAndDescent ascentAndDescent, bool wholePixels = true) {\n        if (wholePixels)\n            ascentAndDescent = { floorf(ascentAndDescent.ascent), ceilf(ascentAndDescent.descent) };\n", 1),
    ("setVerticalProperties({ ascent, marginBoxHeight - ascent });", "setVerticalProperties({ ascent, marginBoxHeight - ascent }, false);", 1),
    ("inlineBox->setLayoutBounds({ ascent, descent });", "inlineBox->setLayoutBounds({ ceilf(ascent), ceilf(descent) });", 1))

own = "fontMetricsBasedBaseline({0}) + (writingMode.isHorizontal() ? {1}borderTop() + {1}paddingTop() : {1}borderRight() + {1}paddingRight())"
change("layout/integration/LayoutIntegrationBoxGeometryUpdater.cpp",
    ("auto fontHeight = LayoutUnit { fontMetrics.ascent() } + LayoutUnit { fontMetrics.descent() };\n    return LayoutUnit { fontMetrics.ascent() + ",
     "auto fontHeight = LayoutUnit { fontMetrics.intAscent() } + LayoutUnit { fontMetrics.intDescent() };\n    return LayoutUnit { fontMetrics.intAscent() + ", 1),
    ("return baselineValue;", f"return {down('baselineValue')};", 2),
    ("return marginBoxBottom - baselineAdjustment;", f"return {nearest('marginBoxBottom')} - baselineAdjustment;", 1),
    ("baseline = innerTextRenderer->logicalTop() + baseline;", f"baseline = {down('innerTextRenderer->logicalTop() + baseline')};", 1),
    ("baseline = ancestor->logicalTop() + baseline;", f"baseline = {down('ancestor->logicalTop() + baseline')};", 1),
    (f"lastBaseline = {own.format('renderBox', 'renderBox.')};", f"lastBaseline = {down(own.format('renderBox', 'renderBox.'))};", 1),
    ("return fontMetricsBasedBaseline(*listMarker);", f"return {down('fontMetricsBasedBaseline(*listMarker)')};", 1),
    (f"return {own.format('*blockFlow', 'blockFlow->')};", f"return {down(own.format('*blockFlow', 'blockFlow->'))};", 1),
    ("return marginBefore + contentBoxBottom;", f"return marginBefore + {nearest('contentBoxBottom')};", 1),
    ("marginBoxLogicalHeight / 2 : marginBoxLogicalHeight;", f"marginBoxLogicalHeight / 2 : {nearest('marginBoxLogicalHeight')};", 1))

change("rendering/RenderBlockFlow.cpp",
    ("    auto ascent = fontMetrics.ascent();\n    auto fontHeight = fontMetrics.height();\n", "    auto ascent = fontMetrics.intAscent();\n    auto fontHeight = fontMetrics.intHeight();\n", 1))
change("rendering/RenderBlock.cpp", ("return child->logicalTop() + *baseline;", f"return {cut('child->logicalTop()')} + *baseline;", 2))
change("rendering/RenderGrid.cpp", ("return logicalTopForChild(*baselineGridItem) + *baseline;", f"return {cut('logicalTopForChild(*baselineGridItem)')} + *baseline;", 2))
change("rendering/RenderTable.cpp",
    ("std::optional(topNonEmptySection->logicalTop() + *baseline)", f"std::optional({cut('topNonEmptySection->logicalTop()')} + *baseline)", 1),
    ("return tableSection->logicalTop() + *lastLineBaseline;", f"return {cut('tableSection->logicalTop()')} + *lastLineBaseline;", 1))
change("layout/integration/flex/LayoutIntegrationFlexLayout.cpp",
    ("auto result = baselineFlexItem->logicalTop() + *baseline;", f"auto result = {cut('baselineFlexItem->logicalTop()')} + *baseline;", 2))
change("rendering/EllipsisBoxPainter.cpp", ("LayoutUnit(style->metricsOfPrimaryFont().ascent())", "LayoutUnit(style->metricsOfPrimaryFont().intAscent())", 1))
change("rendering/TextPainter.cpp", ("LayoutUnit(m_font->metricsOfPrimaryFont().ascent())", "LayoutUnit(m_font->metricsOfPrimaryFont().intAscent())", 1))
change("rendering/TextBoxPainter.cpp",
    ("? -font.metricsOfPrimaryFont().ascent()  - ", "? -roundf(font.metricsOfPrimaryFont().ascent())  - ", 1),
    (": font.metricsOfPrimaryFont().descent() + ", ": roundf(font.metricsOfPrimaryFont().descent()) + ", 1),
    ("decoratingBox.style->metricsOfPrimaryFont().ascent() + 2.f,", "roundf(decoratingBox.style->metricsOfPrimaryFont().ascent()) + 2.f,", 1),
    ("int baseline = m_style->metricsOfPrimaryFont().ascent();", "int baseline = roundf(m_style->metricsOfPrimaryFont().ascent());", 2))
change("rendering/RenderListMarker.cpp",
    ("markerRect.y() + systemUIFontCascade.metricsOfPrimaryFont().ascent() }", "markerRect.y() + roundf(systemUIFontCascade.metricsOfPrimaryFont().ascent()) }", 1),
    ("markerRect.y() + style().fontCascade().metricsOfPrimaryFont().ascent() }", "markerRect.y() + roundf(style().fontCascade().metricsOfPrimaryFont().ascent()) }", 1),
    ("auto ascent = fontMetrics.ascent();", "auto ascent = roundf(fontMetrics.ascent());", 2),
    ("auto descent = fontMetrics.descent();", "auto descent = roundf(fontMetrics.descent());", 1),
    ("auto height = systemUIFontMetrics.height();", "auto height = roundf(systemUIFontMetrics.height());", 1),
    ("(fontMetrics.height() - height) / 2.0f", "(roundf(fontMetrics.height()) - height) / 2.0f", 1),
    ("style())), font.metricsOfPrimaryFont().height() };", "style())), roundf(font.metricsOfPrimaryFont().height()) };", 1),
    ("(fontMetrics.lineSpacing() - (ascent + descent))", "(roundf(fontMetrics.lineSpacing()) - (ascent + descent))", 1),
    ("{ ascent + halfLeading, descent + halfLeading }", "{ floorf(ascent + halfLeading), ceilf(descent + halfLeading) }", 1),
    ("auto primaryFontHeight = metricsOfPrimaryFont.height();", "auto primaryFontHeight = roundf(metricsOfPrimaryFont.height());", 1),
    ("primaryFontHeight >= fontMetrics.height()", "primaryFontHeight >= floorf(fontMetrics.height())", 1),
    ("(style.computedLineHeight() - (primaryFont", "(floorf(style.computedLineHeight()) - (primaryFont", 1),
    ("{ primaryFontAscentAndDescent.first + halfLeading, primaryFontAscentAndDescent.second + halfLeading }",
     "{ floorf(primaryFontAscentAndDescent.first + halfLeading), ceilf(primaryFontAscentAndDescent.second + halfLeading) }", 1))
