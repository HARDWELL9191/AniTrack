// JellyReco: turning on a subtitle inside the file makes mpv jump back some seconds and read forward
// again, while the video goes on. Picture subtitles (PGS) only say when a line ends once the next one is
// read, so every old line was shown for a moment, one after the other. The new subtitle stays hidden until
// mpv has read as far as the picture on screen.
package struct MPVSubtitleCatchUp: Equatable, Sendable {

    /// How often mpv had jumped in the file before the subtitle was turned on.
    package let jumpsBefore: Int64

    package init(jumpsBefore: Int64) {
        self.jumpsBefore = jumpsBefore
    }

    /// Whether the subtitle can be shown.
    /// - Parameters:
    ///   - jumps: how often mpv has jumped in the file by now.
    ///   - isJumping: it's jumping at this moment.
    ///   - lastRead: the time of what was read last, nil right after a jump.
    ///   - position: the picture on screen, on the same clock.
    ///   - waited: seconds since the subtitle was turned on.
    package func isDone(
        jumps: Int64?, isJumping: Bool, lastRead: Double?, position: Double?, isAtEnd: Bool, waited: Double
    ) -> Bool {
        // Never hidden for good, whatever the file or the network does.
        if waited >= 30 { return true }
        // Nothing had to be read again (the lines were in memory).
        guard let jumps, jumps > jumpsBefore else { return waited >= 0.4 }
        if isJumping { return false }
        if isAtEnd { return true }
        guard let lastRead, let position else { return false }
        return lastRead >= position
    }
}
