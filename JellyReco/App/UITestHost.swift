#if DEBUG
import SwiftUI
import CoreText
import MPVUI
import AVFoundation

/// Only used by the UI tests (launched with JELLYRECO_UITEST set): the real For You screen
/// without a Jellyfin server, so the TMDB key flow can be reproduced in the simulator.
/// "foryou" = the app as shipped; "foryou-unattached" = the old bug (engine not connected).
struct UITestHost: View {
    @Environment(AppModel.self) private var model
    let mode: String
    @State private var ready = false

    /// A Jellyfin 10.11 encoding configuration as the server returns it (Quick Sync chosen).
    static let encodingJSON = """
    {"EncodingThreadCount":-1,"FallbackFontPath":"","EnableFallbackFont":false,"EnableAudioVbr":false,"DownMixAudioBoost":2,
     "DownMixStereoAlgorithm":"None","MaxMuxingQueueSize":2048,"EnableThrottling":false,"ThrottleDelaySeconds":180,
     "EnableSegmentDeletion":false,"SegmentKeepSeconds":720,"HardwareAccelerationType":"qsv",
     "EncoderAppPathDisplay":"/usr/lib/jellyfin-ffmpeg/ffmpeg","VaapiDevice":"/dev/dri/renderD128","QsvDevice":"",
     "EnableTonemapping":false,"EnableVppTonemapping":false,"EnableVideoToolboxTonemapping":false,"TonemappingAlgorithm":"bt2390",
     "TonemappingMode":"auto","TonemappingRange":"auto","TonemappingDesat":0,"TonemappingPeak":100,"TonemappingParam":0,
     "VppTonemappingBrightness":16,"VppTonemappingContrast":1,"H264Crf":23,"H265Crf":28,"EncoderPreset":"auto",
     "DeinterlaceDoubleRate":false,"DeinterlaceMethod":"yadif","EnableDecodingColorDepth10Hevc":true,
     "EnableDecodingColorDepth10Vp9":true,"EnableDecodingColorDepth10HevcRext":false,"EnableDecodingColorDepth12HevcRext":false,
     "EnableEnhancedNvdecDecoder":true,"PreferSystemNativeHwDecoder":true,"EnableIntelLowPowerH264HwEncoder":false,
     "EnableIntelLowPowerHevcHwEncoder":false,"EnableHardwareEncoding":true,"AllowHevcEncoding":false,"AllowAv1Encoding":false,
     "EnableSubtitleExtraction":true,"HardwareDecodingCodecs":["h264","hevc","mpeg2video","vc1","vp9","av1"],
     "HlsAudioSeekStrategy":"TranscodeAudio"}
    """

    /// Made-up plugins: one up to date, one with an update, one not installed.
    static var plugins: (packages: [[String: Any]], installed: [PluginInfo]) {
        func package(_ id: String, _ name: String, _ about: String, _ version: String) -> [String: Any] {
            ["Guid": id, "Name": name, "Overview": about, "Category": "General", "Versions": [["Version": version]]]
        }
        return ([package("a", "Sample A", "Up to date on this server.", "2.0.0.0"),
                 package("b", "Sample B", "An older version is installed.", "1.10.0.0"),
                 package("c", "Sample C", "Not installed yet.", "1.0.0.0")],
                [PluginInfo(id: "a", name: "Sample A", version: "2.0.0.0"), PluginInfo(id: "b", name: "Sample B", version: "1.9.0.0")])
    }

    static let episodeJSON = """
    {"Id":"e1","Name":"Romio and Hasuki","Type":"Episode","SeriesName":"Boarding School Juliet","IndexNumber":4,"ParentIndexNumber":1,"OfficialRating":"TV-14"}
    """

    var body: some View {
        ZStack {
            Color.clear
            if mode == "anilist-reco" {
                AniListRecoTestHost()
            } else if mode.hasPrefix("lists-") {
                ListsScreensHost(mode: mode)
            } else if mode == "identify" {
                #if DEBUG
                IdentifyTestHost()
                #endif
            } else if mode == "subrender" {
                SubtitleRenderHost(settings: model.settings)
            } else if mode == "airplay" {
                AirPlayHost(model: model)
            } else if mode == "jump" {
                JumpHost(model: model)
            } else if mode == "zoom" {
                ZoomHost(model: model)
            } else if mode == "https" {
                OwnCertificateHost(settings: model.settings)
            } else if mode == "videoend" {
                VideoEndHost(settings: model.settings)
            } else if mode == "lastepisode" || mode == "comeback" {
                LastEpisodeHost(model: model)
            } else if mode == "formats" {
                FormatsHost(settings: model.settings)
            } else if ready, mode == "tracks" {
                TracksHost(model: model)
            } else if mode == "fonttest" {
                FontFallbackHost(settings: model.settings)
            } else if ready, mode == "transcoding" {
                NavigationStack {
                    ConfigPageView(page: ServerSettingsCatalog.transcoding, preview: [
                        .encoding: (try? JSONSerialization.jsonObject(with: Data(Self.encodingJSON.utf8)) as? [String: Any]) ?? [:],
                    ])
                }
            } else if ready, mode == "account-switch" {
                MainTabView().overlay(alignment: .top) {
                    Button("Other account") { model.leaveAccountForTesting() }.font(.caption)
                }
            } else if mode == "quick-settings" {
                QuickSettingsHost()
            } else if mode == "one-show" {
                OneShowHost()
            } else if ready, mode == "dashboard" {
                NavigationStack { AdminDashboardView() }
            } else if ready, mode == "plugins" {
                NavigationStack { PluginCatalogView(preview: Self.plugins) }
            } else if ready, mode == "settings" {
                SettingsView()
            } else if ready, mode == "start" {
                SignInFlow()
            } else if ready, mode == "longpress" {
                // Your Next Up card: text starting at the card's left edge, where the lifted
                // preview's rounded corner cut the "S".
                ScrollView {
                    HStack(spacing: 14) {
                        if let item = try? JSONCoding.decoder.decode(BaseItem.self, from: Data(Self.episodeJSON.utf8)) {
                            LandscapeCard(item: item, width: 280)
                            PosterCard(item: item, width: 112)
                        }
                    }
                    .padding(.horizontal)
                    .padding(.top, 120)
                }
            } else if ready {
                ForYouView()
                    .overlay(alignment: .bottom) {
                        Text(model.discovery.hasKey ? "STATE: For You sees the key" : "STATE: For You sees no key")
                            .font(.caption).accessibilityIdentifier("tmdb-state").padding(.bottom, 90)
                    }
            }
        }
        .onAppear {
            model.settings.tmdbKey = ""
            #if DEBUG
            if mode == "foryou-unattached" { model.discovery.detachForTesting() }
            #endif
            ready = true
        }
    }
}


/// UI test only: plays a test file (black picture, one white picture-subtitle caption from 0.5 s
/// to 5 s) with the app's own player configuration on the chosen renderer, selects the subtitle
/// and pauses inside the caption, so the test can count the caption's pixels on screen.
@MainActor private final class LogBox {
    var lines: [String] = []
}

/// Opens a server with its own certificate the three ways the app does: requests, pictures, the player.
private struct OwnCertificateHost: View {
    let settings: AppSettings
    @State private var player: MPVPlayer?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            if let player { MPVVideoPlayer(player: player).ignoresSafeArea() }
            Text(status).font(.footnote).padding().accessibilityIdentifier("https-state")
        }
        .task { await run() }
    }

    private func run() async {
        guard let s = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLE"], let base = URL(string: s) else { status = "FAIL no address"; return }
        var requests = "ok", why = ""
        do { _ = try await JellyfinClient(baseURL: base).publicInfo() } catch { requests = "refused"; why = error.localizedDescription }
        // AsyncImage goes through this session.
        let pictures = (try? await URLSession.shared.data(from: base.appendingPathComponent("render/render_pgs.mkv"))) == nil ? "refused" : "ok"
        let p = MPVPlayer(configuration: PlaybackController.configuration(settings: settings, output: .sampleBuffer))
        player = p
        let log = LogBox()
        p.logHandler = { log.lines.append($0.message.trimmingCharacters(in: .whitespacesAndNewlines)) }
        p.load(base.appendingPathComponent("render/render_pgs.mkv"), playAutomatically: true, startTime: nil)
        for _ in 0..<150 where p.duration <= .zero && !log.lines.contains(where: { $0.contains("TLS verification") }) {
            try? await Task.sleep(for: .milliseconds(100))
        }
        let video = p.duration > .zero ? "ok" : log.lines.contains { $0.contains("TLS verification") } ? "refused" : "failed(\(log.lines.suffix(3).joined(separator: " | ")))"
        status = "READY requests=\(requests) pictures=\(pictures) player=\(video) \(why)"
    }
}

/// Plays every test file with the player as the app ships it: does the picture move, with each sound track and subtitle?
private struct FormatsHost: View {
    let settings: AppSettings
    @State private var player: MPVPlayer?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            if let player { MPVVideoPlayer(player: player).ignoresSafeArea() }
            Text(status).font(.footnote).padding().accessibilityIdentifier("formats-state")
        }
        .task { await run() }
    }

    private func seconds(_ p: MPVPlayer) -> Double {
        Double(p.position.components.seconds) + Double(p.position.components.attoseconds) / 1e18
    }

    /// Waits until playback gets `by` seconds further (true), or 12 s.
    private func moves(_ p: MPVPlayer, by: Double) async -> Bool {
        let from = seconds(p)
        for _ in 0..<120 {
            if case .failed = p.state { return false }
            if seconds(p) >= from + by, p.hasVideoFrame { return true }
            try? await Task.sleep(for: .milliseconds(100))
        }
        return false
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let base = URL(string: s),
              let data = (try? await URLSession.shared.data(from: base.appendingPathComponent("list.txt")))?.0,
              let list = String(data: data, encoding: .utf8) else { status = "FAIL no list"; return }
        let p = MPVPlayer(configuration: PlaybackController.configuration(settings: settings, output: env["JELLYRECO_OUTPUT"] == "metal" ? .metal : .sampleBuffer))
        player = p
        let log = LogBox()
        p.logHandler = { msg in
            if msg.level == .error || msg.level == .fatal { log.lines.append("[\(msg.prefix)] \(msg.message.trimmingCharacters(in: .whitespacesAndNewlines))") }
        }
        var good = 0, bad: [String] = [], seen: [String] = []
        for name in list.split(separator: "\n").map(String.init) {
            log.lines = []
            p.load(base.appendingPathComponent(name), playAutomatically: true, startTime: nil)
            var ok = await moves(p, by: 0.7)
            let audio = p.audioTracks, subtitles = p.subtitleTracks
            for t in audio.dropFirst() where ok { p.selectTrack(t.id); ok = await moves(p, by: 0.4) && p.audioTracks.contains { $0.id == t.id && $0.isSelected } }
            for t in subtitles where ok { p.selectSubtitle(t.id); ok = await moves(p, by: 0.4) && p.selectedSubtitle()?.id == t.id }
            let what = "\(name)[\(p.mediaInformation.videoCodec ?? "?") \(audio.map { $0.codec ?? "?" }.joined(separator: "+")) subs \(subtitles.count)]"
            // The simulator has no hardware decoder, which Dolby Vision needs on the native layer: the app then plays it
            // with its Metal renderer (PlaybackController.handleFailure), which testMetalRenderer does.
            if !ok, env["JELLYRECO_OUTPUT"] != "metal", case .failed(.nativeVideoOutputUnavailable) = p.state, name.contains("dolbyvision") {
                good += 1
                seen.append(what + " (handed to Metal)")
            } else if ok { good += 1; seen.append(what) } else { bad.append("\(what) state=\(p.state) at=\(seconds(p)) \(log.lines.suffix(3).joined(separator: " | "))") }
            status = "playing \(good + bad.count)"
        }
        p.stop()
        status = "READY ok=\(good) failed=\(bad.count) \(bad.joined(separator: "; ")) played: \(seen.joined(separator: ", "))"
    }
}

/// Plays a file to its end: is the screen kept on while it plays, while paused, and after the end?
private struct VideoEndHost: View {
    let settings: AppSettings
    @State private var player: MPVPlayer?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            if let player { MPVVideoPlayer(player: player).ignoresSafeArea() }
            Text(status).font(.footnote).padding().accessibilityIdentifier("end-state")
        }
        .task { await run() }
    }

    private func run() async {
        guard let s = ProcessInfo.processInfo.environment["JELLYRECO_SAMPLE"], let url = URL(string: s) else { status = "FAIL no sample"; return }
        let p = MPVPlayer(configuration: PlaybackController.configuration(settings: settings, output: .sampleBuffer))
        player = p
        let on = { PlaybackController.keepsScreenOn(paused: p.isPaused, state: p.state) ? "on" : "off" }
        p.load(url, playAutomatically: true, startTime: nil)
        for _ in 0..<150 where p.state != .playing { try? await Task.sleep(for: .milliseconds(100)) }
        let playing = on()
        p.pause()
        for _ in 0..<30 where !p.isPaused { try? await Task.sleep(for: .milliseconds(100)) }
        let paused = on()
        p.play()
        for _ in 0..<300 where p.state != .ended { try? await Task.sleep(for: .milliseconds(100)) }
        status = "READY playing=\(playing) paused=\(paused) ended=\(on()) state=\(p.state) mpvPaused=\(p.isPaused)"
    }
}

/// The real player screen through a show's last two episodes, with a special after them (tools/tracks_server.py).
private struct LastEpisodeHost: View {
    @Bindable var model: AppModel
    @State private var player: PlaybackController?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            if let player { MPVVideoPlayer(player: player.player).ignoresSafeArea() }
            Text(status).font(.footnote).padding().accessibilityIdentifier("last-state")
        }
            .fullScreenCover(item: $model.playback) { PlayerScreen(request: $0) }
            .task { await run() }
    }

    private func run() async {
        guard let s = ProcessInfo.processInfo.environment["JELLYRECO_SERVER"], let url = URL(string: s),
              let item = try? JSONCoding.decoder.decode(BaseItem.self, from: Data(#"{"Id":"x1","Name":"x1","Type":"Episode","SeriesId":"ends","ParentIndexNumber":1,"IndexNumber":1}"#.utf8)),
              let user = try? JSONCoding.decoder.decode(UserDto.self, from: Data(#"{"Id":"u","Name":"test"}"#.utf8)) else { status = "FAIL no server"; return }
        let client = JellyfinClient(baseURL: url, token: "t", userId: UUID().uuidString)
        if ProcessInfo.processInfo.environment["JELLYRECO_UITEST"] == "comeback" {
            model.injectClientForTesting(client, user: user)
            model.play(item, from: 0)
            return
        }
        // At the end, 10 seconds back: it plays on by itself.
        let c = PlaybackController(request: PlaybackRequest(item: item, startSeconds: 26, queue: []), model: model, client: client)
        player = c
        await c.start()
        for _ in 0..<600 where c.player.state != .ended { try? await Task.sleep(for: .milliseconds(50)) }
        let ended = c.player.state == .ended
        c.jump(-10)
        for _ in 0..<100 where c.player.state != .playing { try? await Task.sleep(for: .milliseconds(100)) }
        let from = c.currentSeconds
        for _ in 0..<80 where c.currentSeconds < from + 1 { try? await Task.sleep(for: .milliseconds(100)) }
        let back = "\(ended)/\(c.player.state)/\(from < 25 && c.currentSeconds >= from + 1)"
        await c.stop()
        player = nil
        model.injectClientForTesting(client, user: user)
        model.play(item, from: 20)
        for _ in 0..<300 where model.playback == nil { try? await Task.sleep(for: .milliseconds(100)) }
        guard let first = model.playback else { status = "FAIL didn't open"; return }
        let queue = first.queue.map(\.id).joined(separator: ",")
        // 10 seconds of the first one, 30 of the last, and a slow simulator.
        let begun = Date()
        while model.playback != nil, Date().timeIntervalSince(begun) < 150 { try? await Task.sleep(for: .milliseconds(200)) }
        let closed = model.playback == nil
        let data = (try? await URLSession.shared.data(from: url.appendingPathComponent("started")))?.0 ?? Data()
        let told = ((try? JSONSerialization.jsonObject(with: data)) as? [[Any]] ?? []).compactMap { $0.first.map { "\($0)" } }.filter { $0.hasPrefix("x") }
        model.playback = nil
        status = "READY back=\(back) queue=\(queue) closed=\(closed) played=\(told.joined(separator: ","))"
    }
}

/// The app's own player going through episodes with different tracks (tools/tracks_server.py): what plays in each?
private struct TracksHost: View {
    let model: AppModel
    @State private var controller: PlaybackController?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            if let controller { MPVVideoPlayer(player: controller.player).ignoresSafeArea() }
            Text(status).font(.footnote).padding().accessibilityIdentifier("tracks-state")
        }
        .task { await run() }
    }

    private func item(_ id: String) -> BaseItem? {
        try? JSONCoding.decoder.decode(BaseItem.self, from: Data(#"{"Id":"\#(id)","Name":"\#(id)","Type":"Episode","SeriesId":"show"}"#.utf8))
    }

    /// Plays on for a while, so a track that changes later is caught too.
    private func playing(_ c: PlaybackController, _ id: String) async -> String {
        for _ in 0..<200 where !(c.item.id == id && c.player.state == .playing) { try? await Task.sleep(for: .milliseconds(100)) }
        try? await Task.sleep(for: .seconds(3))
        guard c.item.id == id else { return "\(id)=not-playing" }
        let audio = c.player.audioTracks.first(where: \.isSelected)?.language ?? "off"
        return "\(id)=\(audio)/\(c.player.selectedSubtitle()?.language ?? "off")"
    }

    private func run() async {
        guard let s = ProcessInfo.processInfo.environment["JELLYRECO_SERVER"], let url = URL(string: s),
              let e1 = item("e1"), let e2 = item("e2"), let e3 = item("e3"), let e4 = item("e4") else { status = "FAIL no server"; return }
        // An account of its own each time: choices by hand are remembered per account.
        let client = JellyfinClient(baseURL: url, token: "t", userId: UUID().uuidString)
        var seen: [String] = []
        let first = PlaybackController(request: PlaybackRequest(item: e1, startSeconds: 0, queue: [e2, e3, e4]), model: model, client: client)
        controller = first
        await first.start()
        seen.append(await playing(first, "e1"))
        for id in ["e2", "e3", "e4"] {
            await first.playNext(auto: false)
            seen.append(await playing(first, id))
        }
        if let french = first.player.audioTracks.first(where: { $0.language == "fre" }) { first.selectAudio(french.id) }
        first.selectSubtitle(nil)
        await first.stop()
        let second = PlaybackController(request: PlaybackRequest(item: e3, startSeconds: 0), model: model, client: client)
        controller = second
        await second.start()
        let byHand = await playing(second, "e3")
        await second.stop()
        let data = (try? await URLSession.shared.data(from: url.appendingPathComponent("started")))?.0 ?? Data()
        let told = ((try? JSONSerialization.jsonObject(with: data)) as? [[Any]] ?? []).map { $0.map { "\($0)" }.joined(separator: ":") }
        status = "cancelling"
        let cancelled = await afterCancel(e1, then: e2, client: client, autoplay: true)
        let off = await afterCancel(e1, then: e2, client: client, autoplay: false)
        status = "credits"
        let usual = model.settings.nextUpCountdown
        model.settings.nextUpCountdown = 5
        let credits = await throughCredits(e1, then: [e2, e3], client: client, from: 10, to: 30)
        model.settings.nextUpCountdown = usual
        let short = await throughCredits(e1, then: [e2, e3], client: client, from: 23, to: 30)
        let scene = await throughCredits(e1, then: [e2, e3], client: client, from: 8, to: 18)
        status = "rewatch"
        let again = await watchedAgain(e1, others: [e2, e3], client: client)
        status = "renderer"
        let renderer = await afterMetal(e1, then: e2, client: client)
        status = "READY \(seen.joined(separator: " ")) byhand \(byHand) told \(told.joined(separator: " ")) cancelled \(cancelled) off \(off) usual=\(usual) credits \(credits) short \(short) scene \(scene) again \(again) renderer \(renderer)"
    }

    /// An episode that went to the Metal renderer: the next one starts on Apple's video layer again.
    private func afterMetal(_ episode: BaseItem, then next: BaseItem, client: JellyfinClient) async -> String {
        func name(_ c: PlaybackController) -> String { c.usesNativeOutput ? "native" : "metal" }
        let c = PlaybackController(request: PlaybackRequest(item: episode, startSeconds: 0, queue: [next]), model: model, client: client)
        controller = c
        await c.start()
        _ = await playing(c, episode.id)
        await c.switchRenderer(toMetal: true)   // leaves the player as a failure of the native layer does
        _ = await playing(c, episode.id)
        let during = "\(name(c))/\(c.player.state == .playing)"
        await c.playNext(auto: true)
        let tracks = await playing(c, next.id)
        let result = "\(during) then=\(name(c))/\(c.player.state == .playing) \(tracks)"
        await c.stop()
        return result
    }

    /// A watched episode stopped partway (Jellyfin 12 keeps it marked as watched): it goes on from there, and
    /// Play on its show or season picks it. One watched to its end starts from the beginning.
    private func watchedAgain(_ episode: BaseItem, others: [BaseItem], client: JellyfinClient) async -> String {
        func seen(_ item: BaseItem, at seconds: Double, daysAgo: Double) -> BaseItem {
            var item = item
            var data = UserItemData()
            data.played = true
            data.playbackPositionTicks = Fmt.ticks(seconds)
            data.lastPlayedDate = Date().addingTimeInterval(-daysAgo * 86_400)
            item.userData = data
            return item
        }
        func start(_ item: BaseItem) async -> Int {
            let c = PlaybackController(request: PlaybackRequest(item: item), model: model, client: client)
            controller = c
            await c.start()
            for _ in 0..<200 where !(c.player.state == .playing && c.durationSeconds > 0) { try? await Task.sleep(for: .milliseconds(100)) }
            try? await Task.sleep(for: .seconds(1))
            let at = c.currentSeconds
            await c.stop()
            return Int(at)
        }
        let partway = seen(episode, at: 18, daysAgo: 0)
        let whole = seen(others[0], at: 0, daysAgo: 1), older = seen(others[1], at: 10, daysAgo: 9)
        func pick(_ eps: [BaseItem]) -> String {
            AppModel.startEpisode(eps, nextUp: others[0], played: { $0.isPlayed }, isSpecial: { _ in false })?.id ?? "none"
        }
        let on = await start(partway), over = await start(seen(episode, at: 0, daysAgo: 0))
        return "on=\((10...24).contains(on)) over=\(over < 8) show=\(pick([partway, whole, older])) next=\(pick([seen(episode, at: 0, daysAgo: 0), whole, older]))"
    }

    /// Into the credits: how many times does the pop-up come, is there a skip button, and what plays next?
    private func throughCredits(_ episode: BaseItem, then queue: [BaseItem], client: JellyfinClient, from: Double, to: Double) async -> String {
        let c = PlaybackController(request: PlaybackRequest(item: episode, startSeconds: 0, queue: queue), model: model, client: client)
        controller = c
        await c.start()
        for _ in 0..<200 where !(c.player.state == .playing && c.durationSeconds > 0) { try? await Task.sleep(for: .milliseconds(100)) }
        try? await Task.sleep(for: .seconds(1))
        c.setCreditsForTesting(from: from, to: to)
        // These clips are 30 s long, so the pop-up for episodes without known credits (30 s before the end) is
        // already up: it goes away now that the credits are known. Only then the counting starts.
        for _ in 0..<50 where c.upNextCountdown != nil { try? await Task.sleep(for: .milliseconds(100)) }
        c.seek(to: from + 0.5)
        var cards = 0, up = false, skip = false, last = 0.0, offered = ""
        for _ in 0..<400 where c.item.id == episode.id {
            let now = c.upNextCountdown != nil
            if now && !up { cards += 1; offered = c.upNext?.id ?? "" }
            up = now
            if c.activeSegment != nil { skip = true }
            if c.item.id == episode.id, c.currentSeconds > last { last = c.currentSeconds }
            try? await Task.sleep(for: .milliseconds(100))
        }
        for _ in 0..<100 where c.player.state != .playing { try? await Task.sleep(for: .milliseconds(100)) }
        let result = "cards=\(cards) offered=\(offered) skip=\(skip) early=\(last < 24) then=\(c.item.id)/\(c.player.state == .playing)"
        await c.stop()
        return result
    }

    /// The Up Next card cancelled: what plays once the episode is over? With the setting off there's no card.
    private func afterCancel(_ episode: BaseItem, then next: BaseItem, client: JellyfinClient, autoplay: Bool) async -> String {
        let before = model.settings.autoPlayNext
        model.settings.autoPlayNext = autoplay
        defer { model.settings.autoPlayNext = before }
        let c = PlaybackController(request: PlaybackRequest(item: episode, startSeconds: 0, queue: [next]), model: model, client: client)
        controller = c
        await c.start()
        for _ in 0..<200 where c.player.state != .playing { try? await Task.sleep(for: .milliseconds(100)) }
        for _ in 0..<50 where c.upNextCountdown == nil { try? await Task.sleep(for: .milliseconds(100)) }
        let card = c.upNextCountdown != nil
        c.cancelCountdown()
        c.seek(to: max(0, c.durationSeconds - 4))
        try? await Task.sleep(for: .seconds(2))
        let stays = c.item.id == episode.id && c.upNextCountdown == nil
        for _ in 0..<120 where c.item.id == episode.id { try? await Task.sleep(for: .milliseconds(100)) }
        let result = "card=\(card) hidden=\(stays) then=\(c.item.id)"
        await c.stop()
        return result
    }
}

/// Exact jumps in a film that marks frames as not needed although others need them, then the app left while paused and
/// a jump before pressing play: does the picture come back at once, without the decoder missing frames?
/// The hand-over to a TV: the server's stream takes over where mpv was, with its subtitles, and gives playback back there.
private struct AirPlayHost: View {
    let model: AppModel
    @State private var controller: PlaybackController?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let controller {
                VideoSurface(controller: controller, pinch: nil).ignoresSafeArea()
                if controller.isOnAirPlay { AirPlayCard(name: "Living Room", connecting: controller.player.externalPlayback.isPreparing) }
            }
            Text(status).font(.system(size: 9)).foregroundStyle(.white).frame(maxHeight: .infinity, alignment: .top)
                .accessibilityIdentifier("airplay-state")
        }
        .task { await run() }
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let url = URL(string: s), let h = env["JELLYRECO_STREAM"], let stream = URL(string: h),
              let server = URL(string: "http://127.0.0.1:1"),
              let item = try? JSONCoding.decoder.decode(BaseItem.self, from: Data(#"{"Id":"a","Name":"a","Type":"Movie"}"#.utf8))
        else { status = "FAIL no sample"; return }
        let c = PlaybackController(request: PlaybackRequest(item: item, startSeconds: 0, queue: []), model: model,
                                   client: JellyfinClient(baseURL: server, token: "t", userId: "airplay"))
        controller = c
        let p = c.player
        p.load(url, playAutomatically: true, startTime: .seconds(20))
        for _ in 0..<200 where p.state != .playing { try? await Task.sleep(for: .milliseconds(100)) }
        try? await Task.sleep(for: .seconds(2))
        if env["JELLYRECO_NEXT"] == "1" { await next(c, url, stream); return }
        let before = c.currentSeconds
        do { try await p.externalPlayback.start(with: MPVExternalPlaybackSource(url: stream, showsSubtitles: true)) }
        catch { status = "FAIL \(error)"; return }
        try? await Task.sleep(for: .seconds(4))
        let on = c.isOnAirPlay, there = c.currentSeconds, playing = p.state == .playing
        let subtitle = p.externalPlayback.shownSubtitle ?? "none"
        status = "CARD"
        try? await Task.sleep(for: .seconds(4))
        c.seek(to: 40)
        try? await Task.sleep(for: .seconds(4))
        let jumped = c.currentSeconds
        p.externalPlayback.stop()
        try? await Task.sleep(for: .seconds(4))
        let back = c.currentSeconds
        let went = there - before
        status = "READY on=\(on) playing=\(playing) follows=\(went > 1 && went < 9) sub=\(subtitle) jump=\(jumped >= 40 && jumped < 46) "
            + "back=\(!c.isOnAirPlay && p.state == .playing && back > jumped && back - jumped < 7) | \(before) \(there) \(jumped) \(back)"
    }
}

private extension AirPlayHost {
    /// A receiver is chosen, then the next episodes: one follows to the TV by itself, a speaker and a TV that refuses get
    /// the sound while the picture goes on here (it must never stay stopped), and everything can be paused.
    func next(_ c: PlaybackController, _ film: URL, _ stream: URL) async {
        let p = c.player, tv = p.externalPlayback
        enum Kind { case tv, speaker, broken }
        @MainActor final class Receiver { var kind = Kind.tv, asked = 0 }
        let receiver = Receiver()
        tv.sourceProvider = {
            receiver.asked += 1
            switch receiver.kind {
            case .tv: return MPVExternalPlaybackSource(url: stream, showsSubtitles: true)
            case .speaker: throw CancellationError()
            case .broken: return MPVExternalPlaybackSource(url: URL(string: "http://127.0.0.1:1/none.m3u8")!, showsSubtitles: false)
            }
        }
        /// Runs on (3 s at least) where it should, and pauses and goes on there.
        func runs(onTV: Bool) async -> String {
            for _ in 0..<250 where c.isOnAirPlay != onTV || p.state != .playing || tv.isPreparing { try? await Task.sleep(for: .milliseconds(100)) }
            try? await Task.sleep(for: .seconds(1))
            let a = c.currentSeconds
            try? await Task.sleep(for: .seconds(4))
            let b = c.currentSeconds, moves = b - a > 2 && b - a < 7
            p.pause(); try? await Task.sleep(for: .seconds(2))
            let still = c.currentSeconds
            try? await Task.sleep(for: .seconds(2))
            let pauses = p.isPaused && abs(c.currentSeconds - still) < 0.6
            p.play(); try? await Task.sleep(for: .seconds(4))
            let goesOn = c.currentSeconds - still > 1.5
            return c.isOnAirPlay == onTV && moves && pauses && goesOn ? "ok" : "bad(tv\(c.isOnAirPlay),moves\(moves),pauses\(pauses),on\(goesOn),\(p.state))"
        }
        tv.pretendReceiver(true)
        var said = "chosen=" + (await runs(onTV: true))
        p.load(film, playAutomatically: true, startTime: .seconds(5))
        said += " next=" + (await runs(onTV: true)) + " asked=\(receiver.asked)"
        tv.pretendReceiver(false)
        said += " left=" + (await runs(onTV: false))
        receiver.kind = .speaker
        tv.pretendReceiver(true)
        said += " speaker=" + (await runs(onTV: false))
        p.load(film, playAutomatically: true, startTime: .seconds(5))
        said += " speakernext=" + (await runs(onTV: false))
        receiver.kind = .broken
        p.load(film, playAutomatically: true, startTime: .seconds(5))
        for _ in 0..<300 where tv.lastError == nil { try? await Task.sleep(for: .milliseconds(100)) }
        said += " refused=" + (tv.lastError == nil ? "bad(no error)" : await runs(onTV: false))
        receiver.kind = .tv
        p.load(film, playAutomatically: true, startTime: .seconds(5))
        said += " again=" + (await runs(onTV: true))
        status = "READY " + said
    }
}

private struct JumpHost: View {
    let model: AppModel
    @State private var controller: PlaybackController?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let controller { VideoSurface(controller: controller, pinch: nil).ignoresSafeArea() }
            Text(status).font(.system(size: 9)).foregroundStyle(.white).accessibilityIdentifier("jump-state")
        }
        .task { await run() }
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let url = URL(string: s), let server = URL(string: "http://127.0.0.1:1"),
              let item = try? JSONCoding.decoder.decode(BaseItem.self, from: Data(#"{"Id":"j","Name":"j","Type":"Movie"}"#.utf8))
        else { status = "FAIL no sample"; return }
        let c = PlaybackController(request: PlaybackRequest(item: item, startSeconds: 0, queue: []), model: model,
                                   client: JellyfinClient(baseURL: server, token: "t", userId: "jump"))
        controller = c
        c.observeAudioRoute()      // (and leaving the app, as in start())
        let p = c.player
        p.load(url, playAutomatically: true, startTime: nil)
        for _ in 0..<200 where p.duration <= .zero { try? await Task.sleep(for: .milliseconds(100)) }
        try? await Task.sleep(for: .seconds(2))
        for t in [35.0, 17.3, 48.6, 5.5] { c.seek(to: t); try? await Task.sleep(for: .seconds(3)) }
        let jumps = missing(c)
        c.pause()
        status = "LEAVE"
        for _ in 0..<300 where UIApplication.shared.applicationState == .active { try? await Task.sleep(for: .milliseconds(100)) }
        for _ in 0..<600 where UIApplication.shared.applicationState != .active { try? await Task.sleep(for: .milliseconds(100)) }
        try? await Task.sleep(for: .seconds(1))
        c.seek(to: 26.4)
        try? await Task.sleep(for: .seconds(4))
        let renewed = c.diagnostics.contains { $0.contains("New video decoder") }
        status = "READY missing=\(jumps) later=\(missing(c) - jumps) renewed=\(renewed) at=\(Int(c.currentSeconds)) | " + c.diagnostics.suffix(6).joined(separator: " / ")
    }

    private func missing(_ c: PlaybackController) -> Int {
        c.diagnostics.filter { $0.contains("find ref with POC") || $0.contains("frame RPS") || $0.contains("undecodable") }.count
    }
}

/// The player's own video surface in Fit and Fill, in landscape and portrait: where on the screen is the
/// subtitle each time, and how big is the picture?
private struct ZoomHost: View {
    let model: AppModel
    @State private var controller: PlaybackController?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let controller { VideoSurface(controller: controller, pinch: nil).ignoresSafeArea() }
            Text(status).font(.system(size: 9)).foregroundStyle(Color(white: 0.35)).accessibilityIdentifier("zoom-state")
        }
        .task { await run() }
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let url = URL(string: s), let server = URL(string: "http://127.0.0.1:1"),
              let item = try? JSONCoding.decoder.decode(BaseItem.self, from: Data(#"{"Id":"z","Name":"z","Type":"Movie"}"#.utf8))
        else { status = "FAIL no sample"; return }
        let c = PlaybackController(request: PlaybackRequest(item: item, startSeconds: 0, queue: []), model: model,
                                   client: JellyfinClient(baseURL: server, token: "t", userId: "zoom"))
        await turn(landscape: true)
        controller = c
        let p = c.player
        // As in the player: ready for picture in picture, subtitles are drawn into the picture.
        p.pictureInPicture.allowsAutomaticStartFromInline = env["JELLYRECO_PIP"] == "1"
        if env["JELLYRECO_SOFTWARE"] == "1" { p.setProperty("hwdec", to: "no") }
        if env["JELLYRECO_PIP"] == "draw" { p.setDiagnosticsEnabled(true) }
        p.load(url, playAutomatically: true, startTime: nil)
        for _ in 0..<150 where p.subtitleTracks.isEmpty || p.duration <= .zero { try? await Task.sleep(for: .milliseconds(100)) }
        guard let sub = p.subtitleTracks.first else { status = "FAIL no subtitle track (\(p.state))"; return }
        p.selectSubtitle(sub.id)
        for _ in 0..<50 where p.selectedSubtitle() == nil { try? await Task.sleep(for: .milliseconds(100)) }
        c.applySubtitleScale()
        p.seek(to: .seconds(1))
        // (The simulator needs a while until the first line is really on the layer.)
        for _ in 0..<300 where Self.subtitle() == nil { try? await Task.sleep(for: .milliseconds(100)) }
        if env["JELLYRECO_SEEK"] == "1" { p.seek(to: .seconds(1)) }
        var seen: [String] = [], missing = ""
        func note(_ name: String) async {
            try? await Task.sleep(for: .milliseconds(1500))
            for _ in 0..<30 where Self.subtitle() == nil { try? await Task.sleep(for: .milliseconds(100)) }
            if Self.subtitle() == nil { missing += " \(name)@\(p.position.components.seconds)s:\(Self.states())" }
            seen.append("\(name)=\(Self.subtitle().map(Self.text) ?? "none")/\(Self.picture().map(Self.text) ?? "none")")
        }
        if env["JELLYRECO_PIP"] == "draw" {
            // Picture in picture: the lines are in the picture itself, and back on their own layer afterwards.
            Self.limit = 105      // (white on an HDR picture is stored darker)
            await note("full"); let full = Self.drawnBy
            p.drawsAsPictureInPicture(true)
            try? await Task.sleep(for: .seconds(2))
            await note("small"); let small = Self.drawnBy
            let drew = p.playbackDiagnostics.nativeOutputStatistics?.pictureInPicturePresentation.map { "\($0)" } ?? "unknown"
            let small2 = "picture\(Self.subtitle(onlyOn: 0) != nil)-layer\(Self.subtitle(onlyOn: 1) != nil)@\(p.position.components.seconds)s-\(p.state)"
            p.seek(to: .seconds(30)); await note("jumped")
            p.pause(); await note("paused"); p.play()
            p.drawsAsPictureInPicture(false)
            try? await Task.sleep(for: .seconds(2))
            await note("fullagain")
            // Again and again: each switch has to get there (a missed one would be picture in picture without subtitles).
            var missed: [String] = []
            for i in 1...12 {
                let on = i % 2 == 1, began = ContinuousClock.now
                p.drawsAsPictureInPicture(on)
                func right() -> Bool { (Self.subtitle(onlyOn: 0) != nil) == on && (Self.subtitle(onlyOn: 1) != nil) != on }
                for _ in 0..<40 where !right() { try? await Task.sleep(for: .milliseconds(100)) }
                if !right() { missed.append("\(i):\(ContinuousClock.now - began)@\(p.position.components.seconds)s-\(p.state)\(Self.states())") }
                try? await Task.sleep(for: .milliseconds(i % 3 == 0 ? 50 : 400))
            }
            seen.append("where=\(small2) switches=12 missed=\(missed.count)")
            missing += missed.joined(separator: " ")
            status = "READY full:\(full) small:\(small) after:\(Self.drawnBy) " + seen.joined(separator: " ") + " shown=\(drew) | missing:" + missing
            return
        }
        if env["JELLYRECO_AGAIN"] == "1" {
            // Lines coming and going: whatever the subtitle layer shows, also between them, has one size and place. (A tiny
            // empty picture between lines made the layer change its scale each time, and a line jumped now and then.)
            var sizes: Set<String> = [], places: Set<String> = [], shown = 0, gone = 0, was = false
            let began = ContinuousClock.now
            while ContinuousClock.now - began < .seconds(24) {
                if let pb = Self.layers().last?.sampleBufferRenderer.displayedPixelBuffer() { sizes.insert("\(CVPixelBufferGetWidth(pb))x\(CVPixelBufferGetHeight(pb))") }
                let now = Self.subtitle(onlyOn: 1)
                if let now { places.insert(Self.text(now)) }
                if (now != nil) != was { was.toggle(); if was { shown += 1 } else { gone += 1 } }
                try? await Task.sleep(for: .milliseconds(20))
            }
            status = "READY lines=\(min(shown, gone) >= 3 ? "many" : "\(shown)/\(gone)") sizes=\(sizes.count) places=\(places.count) | \(sizes.sorted().joined(separator: " ")) at \(places.sorted().joined(separator: " "))"
            return
        }
        await note("fit"); let screen = Self.text(Self.window?.bounds ?? .zero)
        c.setFill(true); await note("fill")
        c.setFill(false); await note("back")
        await turn(landscape: false); await note("tallfit")
        c.setFill(true); await note("tallfill")
        // Again and again: does each change get to the screen, or does a half-done one stay there?
        await turn(landscape: true); c.setFill(false)
        try? await Task.sleep(for: .milliseconds(1500))
        for _ in 0..<50 where Self.subtitle() == nil { try? await Task.sleep(for: .milliseconds(100)) }
        let fitPlace = Self.subtitle() ?? .null
        c.setFill(true); try? await Task.sleep(for: .milliseconds(1500))
        let fillPlace = Self.subtitle() ?? .null     // (a wide film takes the line down with it)
        c.setFill(false); try? await Task.sleep(for: .milliseconds(1500))
        var stuck: [String] = []
        for i in 1...16 {
            c.setFill(i % 2 == 1)
            try? await Task.sleep(for: .milliseconds(900))
            let now = Self.subtitle() ?? .null, place = i % 2 == 1 ? fillPlace : fitPlace
            if now.isNull || abs(now.maxY - place.maxY) > 3 || abs(now.width - place.width) > 4 { stuck.append("\(i):\(now.isNull ? "none" : Self.text(now))") }
        }
        seen.append("changes=16 stuck=\(stuck.count)" + (stuck.isEmpty ? "" : "[\(stuck.joined(separator: ";"))]"))
        status = "READY screen=\(screen) drawn=\(Self.drawnBy) " + seen.joined(separator: " ") + (missing.isEmpty ? "" : " | missing:" + missing)
    }

    /// Why no line was found: what each layer says about itself.
    private static func states() -> String {
        layers().map { l in
            let v = l.sampleBufferRenderer, t = l.controlTimebase.map { String(format: "%.1f", CMTimebaseGetTime($0).seconds) } ?? "-"
            let pb = v.displayedPixelBuffer()
            return "[\(brightest(pb)) status\(v.status.rawValue) ready=\(v.isReadyForMoreMediaData) flush=\(v.requiresFlushToResumeDecoding) time=\(t) frame=\(pb.map { "\(CVPixelBufferGetWidth($0))x\(CVPixelBufferGetHeight($0))" } ?? "none") size=\(Int(l.bounds.width))x\(Int(l.bounds.height))]"
        }.joined()
    }

    /// The format of a frame and the highest value of each of the first 16 bytes' places (rows of the lower half).
    private static func brightest(_ pb: CVPixelBuffer?) -> String {
        guard let pb else { return "" }
        CVPixelBufferLockBaseAddress(pb, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
        let planar = CVPixelBufferIsPlanar(pb), h = CVPixelBufferGetHeight(pb)
        guard let base = planar ? CVPixelBufferGetBaseAddressOfPlane(pb, 0) : CVPixelBufferGetBaseAddress(pb) else { return "no memory" }
        let row = planar ? CVPixelBufferGetBytesPerRowOfPlane(pb, 0) : CVPixelBufferGetBytesPerRow(pb)
        var top = [UInt8](repeating: 0, count: 8)
        for y in stride(from: h / 2, to: h, by: 3) {
            let line = base.advanced(by: y * row).assumingMemoryBound(to: UInt8.self)
            for x in 0..<row { top[x % 8] = max(top[x % 8], line[x]) }
        }
        let f = CVPixelBufferGetPixelFormatType(pb)
        let shifts: [UInt32] = [24, 16, 8, 0]
        let letters: [UInt8] = shifts.map { (s: UInt32) -> UInt8 in
            let c = UInt8(truncatingIfNeeded: f >> s)
            return c > 31 && c < 127 ? c : 46
        }
        let name = String(decoding: letters, as: UTF8.self)
        return "\(name)(\(f)) row\(row) top\(top)"
    }

    private func turn(landscape: Bool) async {
        OrientationLock.enterPlayer(landscape: landscape)
        for i in 0..<100 where OrientationLock.isLandscape != landscape {
            if i % 10 == 0 { OrientationLock.request(landscape ? .landscape : .portrait) }
            try? await Task.sleep(for: .milliseconds(100))
        }
    }

    @MainActor private static var drawnBy = "nobody"
    @MainActor private static var limit: UInt8 = 150
    private static func text(_ r: CGRect) -> String { [r.minX, r.minY, r.maxX, r.maxY].map { String(Int($0.rounded())) }.joined(separator: ",") }
    private static var window: UIWindow? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first
    }
    private static func layers() -> [AVSampleBufferDisplayLayer] {
        var found: [AVSampleBufferDisplayLayer] = []
        func walk(_ l: CALayer) {
            if let d = l as? AVSampleBufferDisplayLayer { found.append(d) }
            l.sublayers?.forEach(walk)
        }
        if let window { walk(window.layer) }
        return found
    }
    /// A layer's place on the screen as it's shown right now (also in the middle of an animation).
    private static func place(_ layer: CALayer, _ rect: CGRect) -> CGRect {
        guard let window else { return .null }
        guard let shown = layer.presentation(), let top = window.layer.presentation() else { return layer.convert(rect, to: window.layer) }
        return shown.convert(rect, to: top)
    }
    /// (The video is the lowest one.)
    private static func picture() -> CGRect? {
        layers().first.map { place($0, $0.bounds) }
    }
    /// The bright part (the caption; the picture is black) of what the layers show, on the screen.
    private static func subtitle(onlyOn only: Int? = nil) -> CGRect? {
        for (n, layer) in layers().enumerated().reversed() where only == nil || (only == 0) == (n == 0) {   // (the subtitle layer first)
            guard let pb = layer.sampleBufferRenderer.displayedPixelBuffer() else { continue }
            CVPixelBufferLockBaseAddress(pb, .readOnly)
            defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
            // The video's brightness plane (8 bits, or 10 in two bytes), or the subtitle layer's colours.
            let planar = CVPixelBufferIsPlanar(pb)
            guard let base = planar ? CVPixelBufferGetBaseAddressOfPlane(pb, 0) : CVPixelBufferGetBaseAddress(pb) else { continue }
            let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb)
            let row = planar ? CVPixelBufferGetBytesPerRowOfPlane(pb, 0) : CVPixelBufferGetBytesPerRow(pb)
            guard w > 0, h > 0 else { continue }
            let step = planar ? (row >= w * 2 ? 2 : 1) : 4
            guard row >= w * step, planar || row < w * 8 else { continue }
            func bright(_ x: Int, _ y: Int) -> Bool {
                let px = base.advanced(by: y * row + x * step).assumingMemoryBound(to: UInt8.self)
                return planar ? px[step - 1] > limit : max(px[0], px[1], px[2]) > limit
            }
            // A rough look first: reading every pixel each time took so long that the film was over.
            var x0 = w, x1 = -1, y0 = h, y1 = -1
            func look(_ xs: Range<Int>, _ ys: Range<Int>, every n: Int) {
                for y in stride(from: ys.lowerBound, to: ys.upperBound, by: n) {
                    for x in stride(from: xs.lowerBound, to: xs.upperBound, by: n) where bright(x, y) {
                        x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                    }
                }
            }
            look(0..<w, 0..<h, every: 6)
            guard x1 >= 0 else { continue }
            look(max(0, x0 - 48)..<min(w, x1 + 49), max(0, y0 - 24)..<min(h, y1 + 25), every: 1)   // (thin letters at the ends)
            drawnBy = n == 0 ? "picture" : "layer"
            let b = layer.bounds, sx = b.width / CGFloat(w), sy = b.height / CGFloat(h)
            return place(layer, CGRect(x: CGFloat(x0) * sx, y: CGFloat(y0) * sy, width: CGFloat(x1 - x0 + 1) * sx, height: CGFloat(y1 - y0 + 1) * sy))
        }
        return nil
    }
}

private struct SubtitleRenderHost: View {
    let settings: AppSettings
    @State private var player: MPVPlayer?
    @State private var status = "starting"

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player { MPVVideoPlayer(player: player).ignoresSafeArea() }
            VStack {
                Text(status).font(.system(size: 9)).foregroundStyle(Color(white: 0.35))
                    .accessibilityIdentifier("subrender-state")
                Spacer()
            }
        }
        .task { await run() }
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let url = URL(string: s) else { status = "FAIL no sample"; return }
        let output: MPVPlayerConfiguration.VideoOutput = env["JELLYRECO_OUTPUT"] == "metal" ? .metal : .sampleBuffer
        let p = MPVPlayer(configuration: PlaybackController.configuration(settings: settings, output: output))
        player = p
        let log = LogBox()
        p.logHandler = { msg in
            log.lines.append("[\(msg.prefix)] \(msg.message.trimmingCharacters(in: .whitespacesAndNewlines))")
            if log.lines.count > 12 { log.lines.removeFirst() }
        }
        p.load(url, playAutomatically: true, startTime: nil)
        for _ in 0..<150 where p.subtitleTracks.isEmpty || p.duration <= .zero {
            try? await Task.sleep(for: .milliseconds(100))
        }
        guard let sub = p.subtitleTracks.first else { status = "FAIL no subtitle track (\(p.state))"; return }
        p.selectSubtitle(sub.id)
        try? await Task.sleep(for: .milliseconds(300))
        // Like a viewer turning subtitles on and then skipping: a seek makes the player read the
        // subtitle packets again even if playback was already past them when it was selected.
        p.seek(to: .seconds(0.2))   // before the caption's packets (0.5 s), whatever the keyframe spacing
        let native = p.videoFeatureCapabilities.nativeSubtitles
        var frame = ""
        if output == .metal {
            try? await Task.sleep(for: .milliseconds(1500))
        } else {
            // While it plays through the caption (0.5–5 s), read back the frames the native layer
            // shows (the simulator's screenshots leave that layer out) and keep the brightest.
            var best = -1, sample = "none", seen: [Int] = []
            for _ in 0..<40 {
                try? await Task.sleep(for: .milliseconds(100))
                let r = Self.displayedFramePixels()
                // Video layer and subtitle layer: the caption is on whichever draws it.
                let n = r.matches(of: #/brightpx:(\d+)/#).compactMap { Int($0.output.1) }.max() ?? -1
                seen.append(n)
                if n > best { best = n; sample = r }
                if best == -1 { sample = r }
            }
            frame = " frame=\(sample) best=brightpx:\(best) all=\(seen.map(String.init).joined(separator: "/"))"
        }
        p.pause()
        status = "READY output=\(output == .metal ? "metal" : "native") codec=\(sub.codec ?? "?") "
            + "nativeSubtitles=\(native.availability.rawValue) at=\(p.position)\(frame) log=\(log.lines.joined(separator: " || "))"
    }

    /// Bright pixels in the frames the native layers display ("brightpx:N" per layer: the video,
    /// then the subtitle layer above it), or why there's none.
    static func displayedFramePixels() -> String {
        var layers: [AVSampleBufferDisplayLayer] = []
        func walk(_ l: CALayer) {
            if let d = l as? AVSampleBufferDisplayLayer { layers.append(d) }
            l.sublayers?.forEach(walk)
        }
        for scene in UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }) {
            for window in scene.windows { walk(window.layer) }
        }
        guard !layers.isEmpty else { return "nolayer" }
        var results: [String] = []
        for layer in layers {
            guard let pb = layer.sampleBufferRenderer.displayedPixelBuffer() else { results.append("noframe"); continue }
            results.append(brightPixels(pb))
        }
        return results.joined(separator: ",")
    }

    private static func brightPixels(_ pb: CVPixelBuffer) -> String {
        CVPixelBufferLockBaseAddress(pb, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pb, .readOnly) }
        let format = CVPixelBufferGetPixelFormatType(pb)
        let fourCC = String(bytes: [24, 16, 8, 0].map { UInt8((format >> $0) & 0xFF) }, encoding: .ascii) ?? "\(format)"
        var count = 0
        if CVPixelBufferIsPlanar(pb) {
            // Luma plane: 8-bit (420v/420f) or 16-bit containers for 10-bit (x420…, value in the high bits).
            guard let base = CVPixelBufferGetBaseAddressOfPlane(pb, 0) else { return "nobase(\(fourCC))" }
            let w = CVPixelBufferGetWidthOfPlane(pb, 0), h = CVPixelBufferGetHeightOfPlane(pb, 0)
            let row = CVPixelBufferGetBytesPerRowOfPlane(pb, 0)
            let wide = row >= w * 2
            for y in 0..<h {
                let line = base.advanced(by: y * row)
                for x in 0..<w {
                    let v: Int = wide ? Int(line.load(fromByteOffset: x * 2, as: UInt16.self) >> 8)
                                      : Int(line.load(fromByteOffset: x, as: UInt8.self))
                    if v > 150 { count += 1 }
                }
            }
            return "brightpx:\(count)(\(fourCC) \(w)x\(h))"
        }
        guard let base = CVPixelBufferGetBaseAddress(pb) else { return "nobase(\(fourCC))" }
        let w = CVPixelBufferGetWidth(pb), h = CVPixelBufferGetHeight(pb), row = CVPixelBufferGetBytesPerRow(pb)
        let bpp = row / max(w, 1)
        guard bpp == 4 else { return "unsupported(\(fourCC) bpp=\(bpp))" }
        for y in 0..<h {
            let line = base.advanced(by: y * row)
            for x in 0..<w {
                let px = line.advanced(by: x * 4).assumingMemoryBound(to: UInt8.self)
                if max(px[0], px[1], px[2]) > 150 { count += 1 }
            }
        }
        return "brightpx:\(count)(\(fourCC) \(w)x\(h))"
    }
}


/// UI test only: plays a video with a subtitle holding characters anime and film subtitles use
/// (tildes, music notes, Japanese/Korean/Chinese, other scripts, emoji) with the app's own
/// player configuration, and reports libass's font choices for each missing glyph.
private struct FontFallbackHost: View {
    let settings: AppSettings
    @State private var player: MPVPlayer?
    @State private var status = "starting"

    static let sample = """
    Whaoo～huahehu〜 ~ … — “quotes” × ° ½
    ♪ ♫ ♬ ♥ ♡ ★ ☆ ● ■ ▲ ◆ → ⇒ ※ ・ ‼ ⁉ ① Ⅰ ∞ ≒ ∼ ❤ ✓
    「こんにちは」『カタカナ』漢字ー 们这说 한국어
    Ωπ Жизнь čšžćđ ạễ שלום مرحبا สวัสดี नमस्ते 😊
    """

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let player { MPVVideoPlayer(player: player).ignoresSafeArea() }
            VStack {
                Text(status).font(.system(size: 6)).foregroundStyle(Color(white: 0.35))
                    .accessibilityIdentifier("fonttest-state")
                Spacer()
            }
        }
        .task { await run() }
    }

    private func run() async {
        let env = ProcessInfo.processInfo.environment
        guard let s = env["JELLYRECO_SAMPLE"], let url = URL(string: s) else { status = "FAIL no sample"; return }
        let srt = FileManager.default.temporaryDirectory.appendingPathComponent("fonttest.srt")
        try? "1\n00:00:00,000 --> 00:00:30,000\n\(Self.sample)\n".write(to: srt, atomically: true, encoding: .utf8)
        let p = MPVPlayer(configuration: PlaybackController.configuration(settings: settings, output: .sampleBuffer, logLevel: .verbose))
        player = p
        let log = LogBox()
        p.logHandler = { msg in
            let m = msg.message.trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = (msg.prefix + " " + m).lowercased()
            if lower.contains("ass") || lower.contains("font") || lower.contains("glyph") {
                if log.lines.count < 150 { log.lines.append("[\(msg.prefix)] \(m)") }
            }
        }
        p.load(url, playAutomatically: true, startTime: nil)
        for _ in 0..<150 where p.duration <= .zero { try? await Task.sleep(for: .milliseconds(100)) }
        p.loadExternalSubtitle(srt, selecting: .primary)
        try? await Task.sleep(for: .seconds(15))
        p.pause()
        // What Core Text itself picks for each character (the font libass is told to look for).
        let base = CTFontCreateWithName("HelveticaNeue" as CFString, 24, nil)
        var ct: [String] = []
        for ch in ["～", "〜", "♪", "♥", "★", "→", "※", "①", "「", "あ", "漢", "们", "한", "Ж", "ạ", "ש", "م", "ส", "न", "😊", "‼", "❤"] {
            let str = ch as CFString
            let f = CTFontCreateForString(base, str, CFRange(location: 0, length: CFStringGetLength(str)))
            let fam = CTFontCopyFamilyName(f) as String
            let ps = CTFontCopyPostScriptName(f) as String
            let url = CTFontCopyAttribute(f, kCTFontURLAttribute) as? URL
            let readable = url.map { FileManager.default.isReadableFile(atPath: $0.path) } ?? false
            let size = url.flatMap { (try? FileManager.default.attributesOfItem(atPath: $0.path)[.size] as? NSNumber)?.intValue } ?? -1
            ct.append("CT \(ch) -> \(fam) / \(ps) / \(url?.path ?? "no url") readable=\(readable) size=\(size)")
        }
        status = "READY " + ct.joined(separator: " || ") + " || fonts=\(SubtitleFonts.prepare().map { "\($0.family) @ \((try? FileManager.default.contentsOfDirectory(atPath: $0.directory))?.joined(separator: ",") ?? "")" } ?? "none") || "
            + log.lines.joined(separator: " || ")
    }
}


/// UI test only: the Anime lists, Movie list and the AniReco pick card on a made-up list of real
/// AniList shows (no account, nothing saved), for screenshots.
private struct ListsScreensHost: View {
    @Environment(AppModel.self) private var model
    let mode: String
    @State private var pick: Recommendation?
    @State private var longTitle: ExternalTitle?
    @State private var shownDetail: ExternalTitle?
    @State private var status = "loading"
    @State private var serverItems: [BaseItem] = []
    @State private var serverEpisodes: [BaseItem] = []

    var body: some View {
        ZStack(alignment: .bottom) {
            if status == "ready" {
                switch mode {
                case "lists-anime": NavigationStack { AnimeListsView() }
                case "lists-finished":
                    NavigationStack { AnimeListsView() }
                        .sheet(item: Binding(get: { model.anilist.ratePrompt }, set: { model.anilist.ratePrompt = $0 })) { m in
                            AniListRatePrompt(media: m, finished: model.anilist.promptAfterFinishing).presentationDetents([.height(400)])
                        }
                        .overlay(alignment: .bottomLeading) {
                            Button("Finish one") {
                                model.anilist.promptAfterFinishing = true
                                model.anilist.ratePrompt = model.anilist.finished.first?.main
                            }
                            .font(.caption2).frame(minWidth: 90, minHeight: 44).contentShape(Rectangle()).padding(.bottom, 24).accessibilityIdentifier("finish-one")
                        }
                case "lists-settings": NavigationStack { Form { AniListSettingsSection() } }
                case "lists-movies": NavigationStack { TitleListView(kind: .movies) }
                case "lists-shows": NavigationStack { TitleListView(kind: .shows) }
                case "lists-turned-down": NavigationStack { NotForMeView() }
                case "lists-search":
                    NavigationStack {
                        ScrollView { ForYouSearch(query: "Frieren", scope: .init(library: .shows, collectionType: nil)) }
                            .navigationTitle("For You")
                    }
                case "lists-item":
                    // A show's own page on the server.
                    if let item = serverItems.last { NavigationStack { ItemDetailView(item: item) } }
                case "lists-covers":
                    // Continue watching / Next up (the match only) and posters (age and match).
                    ScrollView {
                        Shelf(title: "Continue watching", items: serverEpisodes, landscape: true)
                        Shelf(title: "Latest", items: serverItems)
                    }
                case "lists-pick-tmdb":
                    // The pick card for movies and TV shows.
                    if let longTitle {
                        ScrollView {
                            ExternalPickCard(pick: ExternalPick(title: longTitle, score: 1, match: 87, because: ["Arrival"], highlights: ["Drama"]),
                                             position: 3, total: 40, noun: "movies", onNext: {}, onHandled: {}, onDetails: {})
                                .padding(.horizontal)
                        }
                    }
                case "lists-detail":
                    // The details sheet for an anime from your lists (its wide AniList banner must not widen the sheet).
                    Button("Open details") { shownDetail = longTitle }
                        .buttonStyle(.glassProminent)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .sheet(item: $shownDetail) { ExternalDetailSheet(title: $0) }
                default:
                    if let pick {
                        ScrollView {
                            AniListPickCard(rec: pick, position: 3, total: 40, moreComing: true, noun: "anime",
                                            onNext: {}, onDismiss: {}, onHandled: {}, onBack: {}, onDetails: {})
                                .padding(.horizontal)
                            AniListMediaCard(media: pick.media).padding()
                        }
                    }
                }
            }
            Text("LISTS \(status)").font(.system(size: 6)).foregroundStyle(.gray).accessibilityIdentifier("lists-state")
        }
        .task { await setUp() }
    }

    private func setUp() async {
        let client = AniListClient()
        let vars: [String: Any] = ["page": 1, "perPage": 30, "sort": ["POPULARITY_DESC"], "isAdult": false]
        guard let page = try? await client.run(Queries.browse, variables: vars, as: PageData.self), page.page.media.count >= 12 else {
            status = "FAIL: AniList didn't answer"
            return
        }
        let media = page.page.media
        let statuses: [ListStatus] = [.PLANNING, .PLANNING, .COMPLETED, .CURRENT, .PLANNING, .COMPLETED, .PAUSED, .DROPPED]
        let now = Int(Date().timeIntervalSince1970)
        let entries = media.enumerated().map { i, m in
            ListEntry(id: -(i + 1), mediaId: m.id, status: statuses[i % statuses.count],
                      score: statuses[i % statuses.count] == .COMPLETED ? Double(70 + i) : nil,
                      progress: nil, updatedAt: now - i * 3600, media: m, createdAt: now - i * 7200)
        }
        #if DEBUG
        model.anilist.injectForTesting(entries: entries)
        // A few of the planned shows are on the pretend server (Anime lists' "On your server" counts).
        let owned = entries.filter { $0.status == .PLANNING }.prefix(3).enumerated().map { i, e in
            ["Id": "srv\(i)", "Name": e.media.title.romaji ?? "Show \(i)", "Type": "Series", "ProviderIds": ["AniList": "\(e.mediaId)"],
             "OfficialRating": i == 1 ? "TV-MA" : "TV-14", "CommunityRating": 8.1, "ProductionYear": 2020, "Genres": e.media.genres ?? [],
             "Overview": "A sample overview.", "UserData": ["Played": i == 0, "PlayCount": i == 0 ? 1 : 0, "UnplayedItemCount": i == 0 ? 0 : 12]] as [String: Any]
        }
        if let data = try? JSONSerialization.data(withJSONObject: owned),
           let items = try? JSONCoding.decoder.decode([BaseItem].self, from: data) {
            model.reco.injectLibraryForTesting(items)
            serverItems = items
            let eps = items.enumerated().map { i, s in
                ["Id": "ep\(i)", "Name": "Episode \(i + 1)", "Type": "Episode", "SeriesId": s.id, "SeriesName": s.displayName, "IndexNumber": i + 1,
                 "ParentIndexNumber": 1, "RunTimeTicks": 14_400_000_000, "UserData": ["PlayedPercentage": 40, "PlaybackPositionTicks": 5_760_000_000, "Played": false]] as [String: Any]
            }
            if let d = try? JSONSerialization.data(withJSONObject: eps) { serverEpisodes = (try? JSONCoding.decoder.decode([BaseItem].self, from: d)) ?? [] }
        }
        if mode == "lists-finished" {
            // Finished on the pretend server: two still planned, one not on AniList. Some Completed ones have no score.
            let list = entries.enumerated().map { i, e in
                e.status == .COMPLETED && i % 3 != 2
                    ? ListEntry(id: e.id, mediaId: e.mediaId, status: e.status, score: nil, progress: nil, updatedAt: e.updatedAt, media: e.media, createdAt: e.createdAt) : e
            }
            model.anilist.injectForTesting(entries: list)
            let planned = list.filter { $0.status == .PLANNING }.prefix(2).map(\.media)
            let extra = try? await client.run(Queries.browse, variables: ["page": 3, "perPage": 30, "sort": ["POPULARITY_DESC"], "isAdult": false], as: PageData.self)
            let shows = planned + Array((extra?.page.media ?? []).prefix(1))
            model.anilist.injectFinishedForTesting(shows.map { AniListService.FinishedShow(key: "\($0.id)", main: $0, seasons: [$0]) })
        }
        let movies: [(String, Int, [String])] = [("Smile", 2022, ["Horror", "Mystery"]), ("Arrival", 2016, ["Drama", "Science Fiction"]),
                                                  ("The Grand Budapest Hotel", 2014, ["Comedy", "Drama"]), ("Hereditary", 2018, ["Horror"])]
        model.injectMyListForTesting(movies.enumerated().map { i, m in
            MyListEntry(external: ExternalTitle(source: .tmdbMovie, sourceId: 1000 + i, title: m.0, originalTitle: nil,
                                                originalLanguage: "en", year: m.1, overview: "", genres: m.2,
                                                posterURL: nil, backdropURL: nil, score: 6.5 + Double(i) * 0.5,
                                                voteCount: 1000, popularity: 50, episodes: nil, seasons: nil, runtime: 110,
                                                imdbId: nil, tvdbId: nil, status: nil, ageRating: i % 2 == 0 ? "R" : "PG-13",
                                                ageRatingCountry: "US", format: nil))
        })
        func outside(_ id: Int, _ name: String, _ year: Int, _ genres: [String], movie: Bool, _ score: Double) -> ExternalTitle {
            ExternalTitle(source: movie ? .tmdbMovie : .tmdbTV, sourceId: id, title: name, originalTitle: nil, originalLanguage: "en", year: year,
                          overview: "", genres: genres, posterURL: nil, backdropURL: nil, score: score, voteCount: 900, popularity: 9,
                          episodes: nil, seasons: movie ? nil : 2, runtime: movie ? 104 : nil, imdbId: nil, tvdbId: nil, status: nil,
                          ageRating: movie ? "PG-13" : "TV-MA", ageRatingCountry: "US", format: nil)
        }
        model.injectTurnedDownForTesting(
            notForMe: [outside(21, "Cats", 2019, ["Comedy", "Music"], movie: true, 4.2), outside(22, "Riverdale", 2017, ["Mystery", "Drama"], movie: false, 8.4),
                       outside(23, "The Bachelor", 2002, ["Reality"], movie: false, 3.4)],
            seen: [outside(24, "The Mist", 2017, ["Drama", "Mystery"], movie: false, 6.6), outside(25, "Interstellar", 2014, ["Science Fiction"], movie: true, 8.5)])
        model.anilist.injectNotForMeForTesting(Array(media.suffix(6)))
        #endif
        if mode == "lists-detail" {
            let found = try? await client.run(Queries.browse, variables: ["page": 1, "perPage": 5, "search": "S Rank ni Natteta"], as: PageData.self)
            guard let m = found?.page.media.first else { status = "FAIL: long title not found"; return }
            longTitle = model.anilist.title(for: m)
        }
        if mode == "lists-pick-tmdb" { longTitle = model.anilist.title(for: media[10]) }
        if let m = media.dropFirst(10).first {
            pick = Recommendation(media: m, score: 1, match: 87, because: [media[2].displayTitle(.english), media[5].displayTitle(.english)],
                                  sharedHighlights: Array((m.genres ?? []).prefix(3)))
            #if DEBUG
            // Not on a list yet, so the card has its "Plan to watch".
            if mode.hasPrefix("lists-pick") { model.anilist.injectForTesting(entries: entries.filter { $0.mediaId != m.id }) }
            #endif
        }
        status = "ready"
    }
}


#if DEBUG
/// The Identify sheet over a details page, with sample results (no server needed).
private struct IdentifyTestHost: View {
    @State private var shown = true
    var body: some View {
        Color.black.ignoresSafeArea()
            .sheet(isPresented: $shown) {
                IdentifySheet(testing: Self.item, fields: [
                    .init(key: "Tmdb", label: "TheMovieDb Id"), .init(key: "Tvdb", label: "TheTVDB Id"), .init(key: "Imdb", label: "IMDb Id"),
                ], matches: [
                    Self.match(0, "WorldEnd: What Do You Do at the End of the World? Are You Busy? Will You Save Us?", 2017, "TheMovieDb", "Tmdb 70881"),
                    Self.match(1, "Dalam Suka Dan Dusta", 2026, "TheMovieDb", "Tmdb 300123"),
                ])
            }
    }
    static let item: BaseItem = {
        let json = #"{"Id":"s1","Name":"Dalam Suka Dan Dusta","Type":"Series","Path":"/media/anime/SukaSuka"}"#
        return try! JSONCoding.decoder.decode(BaseItem.self, from: Data(json.utf8))
    }()
    static func match(_ i: Int, _ name: String, _ year: Int, _ provider: String, _ ids: String) -> IdentifySheet.Match {
        .init(id: i, raw: Data("{}".utf8), name: name, year: year, provider: provider,
              overview: "A sample overview for the identify results list, long enough to wrap onto a few lines.", imageURL: nil, ids: ids)
    }
}
#endif
#endif

#if DEBUG
/// Two switches flipped quickly on the real Home settings page, with a server that takes its time.
private struct QuickSettingsHost: View {
    @Environment(AppModel.self) private var model
    @State private var state = "starting"

    var body: some View {
        NavigationStack { if model.client != nil { HomeSettingsView() } }
            .overlay(alignment: .bottom) { Text(state).font(.system(size: 7)).accessibilityIdentifier("settings-state") }
            .task {
                guard let base = URL(string: "http://127.0.0.1:8765/slow") else { return }
                model.injectClientForTesting(JellyfinClient(baseURL: base, token: "t", userId: "u1"), user: UserDto(id: "u1", name: "Tester"))
                while !Task.isCancelled {
                    if let (data, _) = try? await URLSession.shared.data(from: base.appendingPathComponent("state")),
                       let all = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let config = all["config"] as? [String: Any] {
                        let hidden = (config["MyMediaExcludes"] as? [String] ?? []).sorted().joined(separator: ",")
                        state = "saves=\(all["saves"] ?? 0) together=\(all["together"] ?? 0) hidden=[\(hidden)] "
                            + (model.pendingConfig.isEmpty ? "idle" : "saving")
                    }
                    try? await Task.sleep(for: .milliseconds(700))
                }
            }
    }
}

/// A show is one thing on Not for me, whichever season it was marked on (made-up shows, no account).
private struct OneShowHost: View {
    @Environment(AppModel.self) private var model
    @State private var state = "starting"

    private func media(_ id: Int, _ title: String, prequel: Int? = nil, format: String = "TV") -> String {
        let link = prequel.map { "{\"relationType\":\"PREQUEL\",\"node\":{\"id\":\($0),\"type\":\"ANIME\",\"format\":\"TV\",\"title\":{}}}" } ?? ""
        return "{\"id\":\(id),\"title\":{\"romaji\":\"\(title)\",\"english\":\"\(title)\"},\"format\":\"\(format)\",\"status\":\"FINISHED\",\"episodes\":12,\"seasonYear\":\(2010 + id % 10),\"relations\":{\"edges\":[\(link)]}}"
    }

    var body: some View {
        Text(state).font(.footnote).padding().accessibilityIdentifier("one-show-state")
            .task {
                let json = "[" + [media(99_000_001, "Quiet Harbor"), media(99_000_002, "Quiet Harbor Season 2", prequel: 99_000_001),
                                  media(99_000_003, "Quiet Harbor Season 3", prequel: 99_000_002), media(99_000_005, "Night Ferry", format: "MOVIE")].joined(separator: ",") + "]"
                let all: [Media]
                do { all = try JSONDecoder().decode([Media].self, from: Data(json.utf8)) } catch { state = "FAIL \(error)"; return }
                func entry(_ m: Media, _ s: ListStatus) -> ListEntry {
                    ListEntry(id: -m.id, mediaId: m.id, status: s, score: s == .COMPLETED ? 90 : nil, progress: nil, updatedAt: 1, media: m, createdAt: 1)
                }
                let a = model.anilist
                @MainActor func shown() -> String { a.notForMeTitles.map { String($0.id % 10) }.sorted().joined(separator: ",") }
                var out: [String] = []
                // Watched the first season, marked on the second.
                a.injectForTesting(entries: [entry(all[0], .COMPLETED), entry(all[1], .PLANNING)])
                a.turnDown(all[1])
                out.append("marked=\(shown()) kept=\(a.entry(for: all[0].id)?.status == .COMPLETED)")
                await a.undoNotForMe(all[1].id)
                out.append("undone=\(shown())")
                // Every season marked by itself (as older versions did), and a movie.
                a.injectNotForMeForTesting(Array(all[1...]))
                out.append("old=\(shown())")
                await a.undoNotForMe(all[0].id)
                out.append("oldUndone=\(shown())")
                state = "READY " + out.joined(separator: " ")
            }
    }
}
#endif

