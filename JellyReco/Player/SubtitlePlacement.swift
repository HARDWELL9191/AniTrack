import Foundation

enum SubtitlePlacement {
    /// A place for picture subtitles as mpv reads it; "-1.00" = where the disc put them.
    static func percent(_ percent: Double, _ range: ClosedRange<Double>) -> String {
        // (Not `percent < 0 ? -1 : …` inside String(format:): there -1 is a whole number, which %f prints as "nan".)
        let value: Double = percent < 0 ? -1 : min(range.upperBound, max(range.lowerBound, percent))
        return String(format: "%.2f", value)
    }

    /// Fill makes the picture `zoom` times larger and subtitles are drawn on it: how far its top and bottom edge
    /// moved out from where they are in Fit (fraction of its height). Not only what's cut off: a wide film grows
    /// into the black bars first, and its subtitles went down and grew with it.
    static func movedOut(zoom: Double) -> Double { zoom > 1 ? (1 - 1 / zoom) / 2 : 0 }

    /// mpv's sub-margin-y for plain text (720 lines) that leaves the lines where they are in Fit. mpv scales this
    /// margin like the text (`size`: your size times the correction for wide films), the part that moved out must not be.
    static func textMargin(inFit: Double, size: Double, zoom: Double) -> Double {
        inFit + movedOut(zoom: zoom) * 720 * max(zoom, 1) / max(size, 0.1)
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
    static func textPosition(inFit: Double, margin: Double, zoom: Double) -> Double {
        let out = movedOut(zoom: zoom), line = (1 - margin) / max(zoom, 1)
        return 100 * (out + line * inFit / 100) / (out + line)
    }
}
