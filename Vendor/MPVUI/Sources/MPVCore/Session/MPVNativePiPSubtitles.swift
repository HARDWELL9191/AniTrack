// JellyReco: when subtitles are drawn into the picture for picture in picture.
//
// Dolby Vision frames can't have anything drawn into them (their metadata describes the untouched
// picture), so their subtitles stay on the separate layer, and picture in picture shows the video
// without them. Asking for them in the picture all the same hid them: the output only says "not
// possible" (mode 3) while a line is on screen; without one it says "done" (mode 2), and from then
// on no line was shown until the next change of subtitles.
package enum MPVNativePiPSubtitles {

    /// Whether the output should draw subtitles into the picture.
    package static func composites(requested: Bool, dolbyVision: Bool, hasInlineLayer: Bool) -> Bool {
        requested && !(dolbyVision && hasInlineLayer)
    }

    /// Whether the last frame's subtitle mode (0 = no frame yet, 1 = separate layer, 2 = in the
    /// picture, 3 = wanted in the picture but not possible) is the wanted one.
    /// nil: refused, or not processed yet.
    package static func isReady(
        mode: Int64?, requested: Bool, dolbyVision: Bool, hasInlineLayer: Bool, alwaysComposites: Bool
    ) -> Bool? {
        if composites(requested: requested, dolbyVision: dolbyVision, hasInlineLayer: hasInlineLayer) {
            return mode == 3 ? nil : mode == 2
        }
        // Preserved Dolby Vision overrides forced composition when inline: mode 1 counts there too.
        if mode == 1, hasInlineLayer { return true }
        return mode == (alwaysComposites || !hasInlineLayer ? 2 : 1)
    }
}
