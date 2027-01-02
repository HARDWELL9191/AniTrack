import Foundation

// The player's small decisions, without a phone.
// swiftc -package-name jr JellyReco/Player/SubtitlePlacement.swift \
//   Vendor/MPVUI/Sources/MPVCore/Session/MPVSubtitleCatchUp.swift tools/playertest/main.swift -o playertest && ./playertest

var failed = 0
func check<T: Equatable>(_ what: String, _ got: T, _ want: T) {
    print(got == want ? "ok   \(what)" : "FAIL \(what): \(got), should be \(want)")
    if got != want { failed += 1 }
}

// Where picture subtitles go: mpv refused "nan", and they then stayed where the last screen fit had put them.
check("the disc's own place", SubtitlePlacement.percent(-1, 40...100), "-1.00")
check("moved", SubtitlePlacement.percent(87.456, 40...100), "87.46")
check("never above the middle", SubtitlePlacement.percent(12, 40...100), "40.00")
check("top", SubtitlePlacement.percent(75, 0...60), "60.00")

// Turning on a subtitle: hidden until mpv has read up to the picture.
let c = MPVSubtitleCatchUp(jumpsBefore: 4)
func done(_ jumps: Int64?, _ last: Double?, _ position: Double?, _ waited: Double, jumping: Bool = false, end: Bool = false) -> Bool {
    c.isDone(jumps: jumps, isJumping: jumping, lastRead: last, position: position, isAtEnd: end, waited: waited)
}
check("just turned on", done(4, 100, 100, 0.1), false)
check("nothing to read again", done(4, 100, 100, 0.5), true)
check("jumping", done(5, 100, 100, 1, jumping: true), false)
check("old lines", done(5, 93, 100, 1), false)
check("nothing read yet", done(5, nil, 100, 1), false)
check("caught up", done(5, 100.1, 100, 1), true)
check("end of the file", done(5, 93, 100, 1, end: true), true)
check("never hidden for good", done(nil, nil, nil, 30), true)

// What plays after an episode ("s…" = a special).
func after(_ current: String, _ rest: String...) -> String {
    EpisodeOrder.following(rest, from: current, isSpecial: { $0.hasPrefix("s") }).joined(separator: " ")
}
check("the next ones", after("e1", "e2", "e3"), "e2 e3")
check("the last episode", after("e3"), "")
check("specials after the last episode", after("e3", "s1", "s2"), "")
check("... and before it", after("e1", "e2", "e3", "s1", "s2"), "e2 e3")
check("a special between episodes", after("e1", "s1", "e2", "s2"), "s1 e2")
check("from a special", after("s1", "s2", "s3"), "s2 s3")

exit(failed == 0 ? 0 : 1)
