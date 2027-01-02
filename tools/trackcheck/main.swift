import Foundation

// The sound track and subtitle a video starts with, on the cases the PC app is checked with too.
// swiftc JellyReco/Player/TrackChoice.swift tools/trackcheck/main.swift -o trackcheck && ./trackcheck tools/track_cases.json

// The parts of the app's models the rules use.
struct MediaStream {
    var type: String?
    var index: Int
    var language: String?
    var title: String?
    var isDefault: Bool?
    var isForced: Bool?
    var isHearingImpaired: Bool? = nil
    var isExternal: Bool?
    var isTextSubtitleStream: Bool? = nil
    var supportsExternalStream: Bool? = nil
    var isAudio: Bool { type == "Audio" }
    var isSubtitle: Bool { type == "Subtitle" }
}
struct UserConfiguration {
    var audioLanguagePreference: String?
    var playDefaultAudioTrack: Bool?
    var subtitleLanguagePreference: String? = nil
    var subtitleMode: String? = nil
    var rememberAudioSelections: Bool? = nil
    var rememberSubtitleSelections: Bool? = nil
}

typealias Json = [String: Any]
var failed = 0
func check(_ ok: Bool, _ what: String) {
    print(ok ? "ok  " : "FAIL", what)
    if !ok { failed += 1; print("::error::track choice: \(what)") }
}
func tracks(_ j: Json) -> TrackChoice.Tracks { .init(audio: j["audio"] as? Int, subtitle: j["sub"] as? Int) }
func pick(_ any: Any?) -> TrackChoice.Pick? {
    (any as? Json).map { .init(language: $0["language"] as? String, title: $0["title"] as? String, off: $0["off"] as? Bool ?? false) }
}

let cases = try JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))) as! [Json]
for c in cases {
    let streams = (c["streams"] as! [Json]).map {
        MediaStream(type: $0["Type"] as? String, index: $0["Index"] as! Int, language: $0["Language"] as? String, title: $0["Title"] as? String,
                    isDefault: $0["IsDefault"] as? Bool, isForced: $0["IsForced"] as? Bool, isHearingImpaired: $0["IsHearingImpaired"] as? Bool, isExternal: $0["IsExternal"] as? Bool)
    }
    let config = (c["config"] as? Json).map {
        UserConfiguration(audioLanguagePreference: $0["AudioLanguagePreference"] as? String, playDefaultAudioTrack: $0["PlayDefaultAudioTrack"] as? Bool,
                          subtitleLanguagePreference: $0["SubtitleLanguagePreference"] as? String, subtitleMode: $0["SubtitleMode"] as? String)
    }
    let hand = c["hand"] as! Json
    let got = TrackChoice.choose(streams: streams, server: tracks(c["server"] as! Json), picked: tracks(c["picked"] as! Json), config: config,
                                 hand: .init(audio: pick(hand["audio"]), subtitle: pick(hand["sub"])))
    let want = tracks(c["want"] as! Json)
    check(got.audio == want.audio && (got.subtitle ?? -1) == (want.subtitle ?? -1), c["name"] as! String)
}

let config = UserConfiguration(audioLanguagePreference: "jpn", playDefaultAudioTrack: false)
let user = "check-\(UUID().uuidString)", english = TrackChoice.Pick(language: "eng"), off = TrackChoice.Pick(language: nil, off: true)
TrackMemory.remember(user: user, title: "show", config: config, .init(audio: english))
TrackMemory.remember(user: user, title: "show", config: config, .init(subtitle: off))
check(TrackMemory.picks(user: user, title: "show", config: config) == .init(audio: english, subtitle: off), "a pick is kept for its show")
check(TrackMemory.picks(user: user, title: "other", config: config) == .init(), "not for another show")
check(TrackMemory.picks(user: user + "2", title: "show", config: config) == .init(), "not for another account")
var changed = config; changed.audioLanguagePreference = "ger"
check(TrackMemory.picks(user: user, title: "show", config: changed).audio == nil, "not once the language setting changed")
var forget = config; forget.rememberAudioSelections = false
check(TrackMemory.picks(user: user, title: "show", config: forget).audio == nil, "not with Remember off")
UserDefaults.standard.removeObject(forKey: "trackPicks.\(user)")
print("\(cases.count) cases, \(failed) failed")
exit(failed == 0 ? 0 : 1)
