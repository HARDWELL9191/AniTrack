import Foundation

enum SubtitlePlacement {
    /// A place for picture subtitles as mpv reads it; "-1.00" = where the disc put them.
    static func percent(_ percent: Double, _ range: ClosedRange<Double>) -> String {
        // (Not `percent < 0 ? -1 : …` inside String(format:): there -1 is a whole number, which %f prints as "nan".)
        let value: Double = percent < 0 ? -1 : min(range.upperBound, max(range.lowerBound, percent))
        return String(format: "%.2f", value)
    }

    /// mpv's usual gap below the lowest line (22 of 720 lines).
    static let gap = 22.0 / 720

    /// Every subtitle's lowest line sits at the same height on the screen, whatever the film's shape and the kind of
    /// subtitle: where it sits on a 2.40:1 film, so it's inside the picture on (nearly) every film. `position` moves
    /// it by % of a 16:9 picture's height on this screen, the same distance everywhere; downwards until the
    /// picture ends. Returned: how far the line is above the picture's bottom edge in Fit (fraction of its height).
    static func aboveBottom(position: Double, screenWidth: Double, screenHeight: Double, pictureHeight: Double) -> Double {
        guard screenWidth > 0, screenHeight > 0, pictureHeight > 1 else { return gap }
        let reference = min(screenHeight, screenWidth * 9 / 16)
        let moved = (position - 100) / 100 * reference                      // down (+) or up (-)
        // Distances below the middle of the screen. (A picture taller than 16:9, on an upright phone: from its own bottom.)
        let common = min(screenHeight, screenWidth / 2.4) / 2 - gap * reference + max(0, pictureHeight - reference) / 2
        let smallest = max(0.0055, gap - max(0, position - 100) / 100)       // never quite at the edge
        let line = min(common + moved, pictureHeight / 2 - smallest * reference)
        return (pictureHeight / 2 - line) / pictureHeight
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

    /// mpv's sub-pos that puts lines with a gap of `margin` below them (as in Fit) `aboveBottom` above the picture's
    /// bottom instead (both fractions of its height). mpv counts from the picture's top edge to the line.
    static func textPosition(aboveBottom: Double, margin: Double, zoom: Double) -> Double {
        let out = movedOut(zoom: zoom), z = max(zoom, 1)
        return 100 * (out + (1 - aboveBottom) / z) / (out + (1 - margin) / z)
    }
}
