import Foundation

enum SubtitlePlacement {
    /// A place for picture subtitles as mpv reads it; "-1.00" = where the disc put them.
    static func percent(_ percent: Double, _ range: ClosedRange<Double>) -> String {
        // (Not `percent < 0 ? -1 : …` inside String(format:): there -1 is a whole number, which %f prints as "nan".)
        let value: Double = percent < 0 ? -1 : min(range.upperBound, max(range.lowerBound, percent))
        return String(format: "%.2f", value)
    }
}
