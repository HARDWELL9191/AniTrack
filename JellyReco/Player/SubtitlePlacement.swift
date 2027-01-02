import Foundation

enum SubtitlePlacement {
    /// A place for picture subtitles as mpv reads it; "-1.00" = where the disc put them.
    static func percent(_ percent: Double, _ range: ClosedRange<Double>) -> String {
        // (Not `percent < 0 ? -1 : …` inside String(format:): there -1 is a whole number, which %f prints as "nan".)
        let value: Double = percent < 0 ? -1 : min(range.upperBound, max(range.lowerBound, percent))
        return String(format: "%.2f", value)
    }

    /// Fill makes the picture `zoom` times larger: how much of it is cut off at the top and at the bottom (fraction of
    /// its new height). Subtitles keep their gap to the lowest part you can see: a wide film grows down into the black
    /// bar and they go with it; on 16:9 the bottom is cut off and they stay.
    static func cutOff(zoom: Double, pictureHeight: Double, screenHeight: Double) -> Double {
        guard zoom > 1, pictureHeight > 0 else { return 0 }
        return max(0, (1 - screenHeight / (pictureHeight * zoom)) / 2)
    }

    /// The gap below plain text (720 lines of a 16:9 picture), the same at any size: mpv's usual 22 lines plus what the
    /// outline and shadow add below the letters. (Picture subtitles are measured to the last visible pixel.)
    static func textGap(size: Double, edge: Double) -> Double { 22 + edge * size }

    /// mpv's sub-margin-y for plain text (720 lines) that leaves the gap as it is in Fit. mpv scales this margin like
    /// the text (`size`: your size times the correction for wide films), the part that's cut off must not be.
    static func textMargin(inFit: Double, size: Double, zoom: Double, cutOff: Double) -> Double {
        inFit + cutOff * 720 * max(zoom, 1) / max(size, 0.1)
    }

    /// mpv's sub-margin-x for plain text (720 lines) that leaves the line breaks as they are in Fit: the lines get
    /// `zoom` times narrower on the picture. mpv scales this margin by the picture's shape (4:3 = as it is).
    static func sideMargin(inFit: Double, aspect: Double, zoom: Double) -> Double {
        let width = 720 * aspect, stretched = 0.75 * aspect
        guard zoom > 1, stretched > 0 else { return inFit }
        return (width - (width - 2 * inFit * stretched) / zoom) / 2 / stretched
    }

    /// mpv's sub-pos for `inFit` (100 = the normal place) that moves the lines as far as in Fit. mpv counts it from the
    /// picture's top edge. `margin`: the gap below the lines in Fit (fraction of the picture's height).
    static func textPosition(inFit: Double, margin: Double, zoom: Double, cutOff: Double) -> Double {
        let z = max(zoom, 1), line = 1 - cutOff - margin / z
        return 100 * (line - (100 - inFit) / 100 * (1 - margin) / z) / line
    }
}
