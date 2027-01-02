import AVFoundation
import Foundation
import MediaPlayer
import MPVUI
import Observation
import UIKit

/// One playback session: finds the file on the server, plays it directly in mpv, keeps the
/// server informed (resume points, Continue Watching, the dashboard), and handles tracks,
/// skipping, next episode and the fallback ladder:
///
///   1. Direct play, native video layer (PiP, AirPlay, Dolby Vision)
///   2. Direct play, mpv's Metal renderer (anything the native layer can't show)
///   3. Server conversion, only if allowed in Settings (last resort)
@Observable
@MainActor
final class PlaybackController {
    enum Phase: Equatable {
        case loading
        case playing
        case failed(String)
    }

    enum PlayMethod: String { case directPlay = "DirectPlay", transcode = "Transcode" }

    struct TrackOption: Identifiable, Hashable {
        let id: MPVMediaTrackIdentifier
        let title: String
        let detail: String
        let isSelected: Bool
        let isExternal: Bool
    }

    // Public state
    private(set) var player: MPVPlayer
    private(set) var item: BaseItem
    private(set) var phase: Phase = .loading
    private(set) var source: MediaSourceInfo?
    private(set) var method: PlayMethod = .directPlay
    private(set) var queue: [BaseItem]
    private(set) var segments: [MediaSegment] = []
    private(set) var activeSegment: MediaSegment?
    private(set) var upNext: BaseItem?
    /// The episode before this one in the whole series (across seasons), nil on the very first.
    private(set) var previousEpisode: BaseItem?
    private(set) var upNextCountdown: Int?
    private(set) var askStillWatching = false
    private(set) var audioDelay: Double = 0
    private(set) var subtitleDelay: Double = 0
    /// Fill instead of fit (the surface is scaled up to cover the screen, like Apple's player).
    /// Fit (whole picture), Fill (zoom until the screen is covered) or Stretch (picture pulled
    /// to the screen's shape: nothing cut off, nothing black).
    enum AspectMode: String, CaseIterable { case fit, fill, stretch }
    private(set) var aspectMode: AspectMode = .fit
    var isFilled: Bool { aspectMode == .fill }
    /// Recent engine messages (shown in Playback info) so problems are visible.
    private(set) var diagnostics: [String] = []
    var trickplay: TrickplayProvider?

    @ObservationIgnored private let model: AppModel
    @ObservationIgnored private let client: JellyfinClient
    @ObservationIgnored private var request: PlaybackRequest
    @ObservationIgnored private var playSessionId: String?
    @ObservationIgnored private var streams: [MediaStream] = []
    @ObservationIgnored private var externalSubs: [MediaStream] = []
    @ObservationIgnored private var ticker: Task<Void, Never>?
    @ObservationIgnored private var lastReport = Date.distantPast
    @ObservationIgnored private var lastPaused = true
    @ObservationIgnored private var didApplyTracks = false
    /// The tracks this file should start with (see TrackChoice).
    @ObservationIgnored private var startTracks = TrackChoice.Tracks()
    /// The account's settings on the server (languages, subtitle mode), read again for every video.
    @ObservationIgnored private var account: UserConfiguration?
    /// `request`'s tracks were picked on the title's page (not set by a renderer switch or a restart).
    @ObservationIgnored private var pickedOnPage = true
    @ObservationIgnored private var triedMetal = false
    @ObservationIgnored private var triedTranscode = false
    @ObservationIgnored private var skippedSegments: Set<String> = []
    /// By series (or movie) ID: the series, for its provider IDs (the open skip databases are asked
    /// by them), and whether it's in an Anime / Anime Movies library.
    @ObservationIgnored private var skipSeries: [String: (series: BaseItem, animeLibrary: Bool)] = [:]
    @ObservationIgnored private var autoplayStreak = 0
    @ObservationIgnored private var playedIds: [String] = []
    @ObservationIgnored private var countdownTask: Task<Void, Never>?
    @ObservationIgnored private var started = false
    @ObservationIgnored private var remoteCommandsInstalled = false
    @ObservationIgnored private var playingSince: Date?
    /// "Cancel" on the Up Next card: no countdown again for this episode (the credits segment and
    /// the end of the file used to restart it every half second).
    @ObservationIgnored private var countdownDismissed = false
    /// The Up Next card is up before the end of the file: it counts the time left in the episode and
    /// the next one starts when this one ends (the countdown setting is for credits that run to the end).
    @ObservationIgnored private var countdownUntilEnd = false
    /// The card counts from the start of credits that run to the end: where they start.
    @ObservationIgnored private var creditsCountdownFrom: Double?
    /// Seconds before the end the card shows when there are no credits that run to the end.
    static let upNextLeadSeconds = 30.0
    @ObservationIgnored private var stopped = false
    /// Where this file was opened and whether it ever actually played: until it does, reports
    /// carry the start position, so a file that failed to open doesn't reset your resume point to 0.
    @ObservationIgnored private var openedAt: Double = 0
    @ObservationIgnored private var hasPlayed = false
    /// A file is being looked up on the server: the player still shows the previous one (or
    /// nothing), so the ticker leaves its state alone until the new file is loaded.
    @ObservationIgnored private var opening = false

    var settings: AppSettings { model.settings }

    init(request: PlaybackRequest, model: AppModel, client: JellyfinClient) {
        self.request = request
        self.model = model
        self.client = client
        self.item = request.item
        self.queue = request.queue
        self.player = MPVPlayer(configuration: Self.configuration(settings: model.settings,
                                                                  output: .sampleBuffer))   // renderer is automatic (see open())
        player.setDiagnosticsEnabled(true)
        attachLog()
        appliedSubtitleProperties = Self.initialSubtitleProperties(model.settings)
        attachAirPlay()
    }

    private func attachLog() {
        player.logHandler = { [weak self] msg in
            guard let self else { return }
            // Info messages only carry the ASS header the app asks mpv to print (see
            // requestASSHeader); Playback info keeps showing warnings and errors as before.
            if msg.level == .info {
                self.collectASSHeader(msg)
                return
            }
            let line = JellyfinClient.redacted("[\(msg.prefix)] \(msg.message.trimmingCharacters(in: .whitespacesAndNewlines))")
            self.noteSkippedTrack(msg.message)
            self.noteDecodeError(msg.message)
            self.noteAudioFailure(msg.message)
            // A message repeating every frame would push everything else out of Playback info.
            if self.diagnostics.suffix(4).contains(line) { return }
            self.diagnostics.append(line)
            if self.diagnostics.count > 40 { self.diagnostics.removeFirst(self.diagnostics.count - 40) }
        }
    }

    // MARK: Configuration

    static func configuration(settings: AppSettings, output: MPVPlayerConfiguration.VideoOutput,
                              logLevel: MPVPlayerConfiguration.LogLevel = .info) -> MPVPlayerConfiguration {
        var options: [String: String] = [
            // Subtitles: mpv/libass renders ASS with its own styles; these shape plain text ones.
            "sub-auto": "no",
            "sid": "no",
            "sub-codepage": "auto",
            "sub-ass-override": Self.mpvASSOverride(settings.subtitleASSMode),
            "sub-ass-force-font": Self.mpvASSForceFont(settings.subtitleASSMode),
            "sub-scale": String(format: "%.2f", settings.subtitleSize),
            "secondary-sub-scale": String(format: "%.2f", settings.subtitleSize),   // its own option since mpv 0.42
            // Subtitles in HDR video as bright as with mpv 0.41 (0.42 made picture subtitles much brighter).
            "sub-hdr-peak": "sdr",
            "image-subs-hdr-peak": "sdr",
            "sub-color": settings.subtitleColor.mpvHex,
            "sub-bold": settings.subtitleBold ? "yes" : "no",
            "sub-pos": "\(min(settings.subtitlePosition, 100))",   // the exact place is set per subtitle once it's known
            "sub-font-size": "52",
            "demuxer-readahead-secs": "30",
            // Decode every frame on an exact jump. mpv otherwise skips those the file marks as not needed; some films
            // (Dolby Vision ones among them) mark frames others do need: from the first one skipped the picture stood
            // still until the next keyframe, seconds later ("Could not find ref", "Error constructing the frame RPS").
            "hr-seek-framedrop": "no",
            "embeddedfonts": "yes",
            "network-timeout": "30",
            "screenshot-format": "png",
        ]
        switch settings.subtitleBackground {
        case .outline:
            options["sub-border-style"] = "outline-and-shadow"
            options["sub-border-size"] = String(format: "%g", settings.subtitleOutlineSize)
            options["sub-shadow-offset"] = "1"
        case .shadow:
            options["sub-border-style"] = "outline-and-shadow"
            options["sub-border-size"] = "1"
            options["sub-shadow-offset"] = "3"
        case .box:
            options["sub-border-style"] = "background-box"
            options["sub-back-color"] = "#99000000"
        }
        // Fonts for mpv's subtitle renderer: without them text subtitles have nothing to draw with.
        if let fonts = SubtitleFonts.prepare() {
            options["sub-fonts-dir"] = fonts.directory
            options["sub-font"] = fonts.family
            options["osd-font"] = fonts.family
            // Only so mpv finds subfont.ttf (libass's last-resort font); the folder holds nothing else.
            if let config = fonts.configDirectory {
                options["config"] = "yes"
                options["config-dir"] = config
            }
        }
        if settings.stereoDownmix { options["audio-channels"] = "stereo" }
        return MPVPlayerConfiguration(
            additionalOptions: options,
            audio: MPVAudioConfiguration(audioSession: .automatic, dolbyDecoding: .automatic,
                                         spatialization: settings.stereoDownmix ? .disabled : .automatic),
            automaticallyPlays: true,
            cache: MPVCacheConfiguration(mode: .enabled, maximumBytes: 300 * 1024 * 1024, maximumBackBytes: 120 * 1024 * 1024),
            dolbyVisionPolicy: .strict,
            hardwareDecoding: settings.hardwareDecoding ? .automatic : .disabled,
            initialBufferDuration: .seconds(1),
            logLevel: logLevel,   // info: for the ASS header the app reads (only warnings are shown)
            networkCacheDuration: .seconds(30),
            playbackRate: settings.defaultSpeed,
            videoOutput: output
        )
    }

    // MARK: Start

    func start() async {
        guard !started else { return }
        started = true
        aspectMode = AspectMode(rawValue: settings.defaultAspect) ?? .fit
        installRemoteCommands()
        observeAudioRoute()
        await open(item, start: request.startSeconds, fallback: false)
        startTicker()
    }

    /// Asks the server for the file (direct play only, or conversion when falling back) and loads it.
    private func open(_ target: BaseItem, start: Double?, fallback: Bool) async {
        guard !stopped else { return }   // closed meanwhile (a Next or retry still on its way)
        phase = .loading
        didApplyTracks = false
        playingSince = nil
        lastAudio = nil      // track numbers belong to the previous file
        lostAudio = nil
        audioRecoveries = 0
        externalSubs = []
        loadGeneration &+= 1
        // A newer open (a second tap on Next, closing the player) makes this one give up after
        // each server call, so it never loads its file over the newer one.
        let generation = loadGeneration
        opening = true
        defer { if loadGeneration == generation { opening = false } }
        // mpv starts every file without audio / subtitle delay: the same file opened again
        // (renderer switch, fallback, retry) keeps yours, another one starts at 0.
        let sameFile = target.id == item.id
        if !sameFile {
            audioDelay = 0
            subtitleDelay = 0
        }
        // A decoder fallback for the previous file doesn't carry over.
        if decoderRecoveries > 0 {
            decoderRecoveries = 0
            hwdecAlternated = false
            player.setProperty("hwdec", to: settings.hardwareDecoding ? hwdecValue : "no")
        }
        skippedEmbedded = []
        pendingSubtitleSelection = nil
        skippedSegments = []
        activeSegment = nil
        // A countdown left running would read the cleared value as "finished" and skip ahead.
        countdownTask?.cancel()
        upNextCountdown = nil
        countdownDismissed = false
        countdownUntilEnd = false
        creditsCountdownFrom = nil
        askStillWatching = false
        upNext = queue.first
        lookingForMore = false
        hasPlayed = false
        // The previous episode's intro / credits times and lock-screen picture don't carry over.
        segments = []
        nowPlayingArtwork = nil
        artworkItemId = nil
        previousEpisode = nil
        layoutKind = nil
        let resumeSeconds: Double = {
            if let start { return start }
            let ticks = model.userData(for: target)?.playbackPositionTicks ?? target.resumeTicks
            // Watched before or not: Jellyfin 12 keeps the watched mark while you watch something again, and
            // puts the position back to 0 when it's watched through.
            guard ticks > 0 else { return 0 }
            return max(0, Fmt.seconds(ticks) - Double(settings.resumeOffset))
        }()
        openedAt = resumeSeconds

        do {
            // Full item (streams, chapters, trickplay) when the caller only had a list entry.
            async let user = try? client.me()
            let full = (target.mediaSources == nil || target.chapters == nil) ? ((try? await client.item(target.id)) ?? target) : target
            account = await user?.configuration ?? account ?? model.user?.configuration
            guard loadGeneration == generation else { return }
            item = full
            // A converted video carries one sound track: it's asked for with the right one.
            let known = fallback ? full.mediaSources?.first(where: { $0.id == request.mediaSourceId }) ?? full.mediaSources?.first : nil
            let converted = known.map { chosenTracks($0, item: full) }
            let info = try await client.playbackInfo(itemId: full.id, JellyfinClient.PlaybackInfoRequest(
                userId: client.userId ?? "",
                maxStreamingBitrate: fallback ? 40_000_000 : 400_000_000,
                startTimeTicks: Fmt.ticks(resumeSeconds),
                audioStreamIndex: fallback ? converted?.audio ?? request.audioIndex : nil,
                subtitleStreamIndex: fallback ? converted?.subtitle ?? request.subtitleIndex : nil,
                maxAudioChannels: settings.stereoDownmix ? 2 : 8,
                mediaSourceId: request.mediaSourceId,
                deviceProfile: fallback ? .fallback(hevc: true) : .directPlay,
                enableDirectPlay: !fallback,
                enableDirectStream: fallback,
                enableTranscoding: fallback,
                allowVideoStreamCopy: fallback,
                allowAudioStreamCopy: fallback,
                autoOpenLiveStream: true,
                alwaysBurnInSubtitleWhenTranscoding: nil
            ))
            guard loadGeneration == generation else {
                // A live TV tuner the server opened for this answer is let go again.
                let live = (info.mediaSources ?? []).compactMap(\.liveStreamId)
                if !live.isEmpty { Task { [client] in for id in live { await client.closeLiveStream(id) } } }
                return
            }
            playSessionId = info.playSessionId
            let sources = info.mediaSources ?? []
            guard let src = sources.first(where: { $0.id == request.mediaSourceId }) ?? sources.first else {
                throw JellyfinError.message(info.errorCode.map { "The server can't play this (\($0))." } ?? "No playable file found.")
            }
            source = src
            streams = src.mediaStreams ?? full.mediaStreams ?? []
            if pickedOnPage {
                pickedOnPage = false
                rememberTracks(audio: request.audioIndex, subtitle: request.subtitleIndex)
            }
            startTracks = converted ?? chosenTracks(src, item: full)

            if !usesNativeOutput, !triedMetal {
                // Only the previous file needed Metal (it failed on the native layer): every new file
                // and every retry starts on the native layer again.
                rebuildPlayer(output: .sampleBuffer)
            }

            let url: URL?
            if fallback, let t = src.transcodingUrl {
                url = client.absolute(t)
                method = .transcode
                transcodedAudioIndex = startTracks.audio
                    ?? streams.first(where: \.isAudio)?.index
            } else {
                url = client.directStreamURL(itemId: full.id, source: src, playSessionId: playSessionId)
                method = .directPlay
            }
            guard let url else { throw JellyfinError.message("Couldn't build the stream address.") }

            player.load(url, playAutomatically: true, startTime: resumeSeconds > 1 ? .seconds(resumeSeconds) : nil)
            opening = false   // the player is on this file now: the ticker may follow it
            if sameFile {
                if audioDelay != 0 { player.setAudioDelay(.milliseconds(Int(audioDelay * 1000))) }
                if subtitleDelay != 0 { player.setSubtitleDelay(.milliseconds(Int(subtitleDelay * 1000))) }
            }
            applySubtitleLayout()
            player.setPlaybackRate(settings.defaultSpeed)
            loadExternalSubtitles(itemId: full.id, source: src)
            prepareTrickplay(full, source: src)
            Task { [weak self, client = self.client] in
                let found = await client.mediaSegments(itemId: full.id)
                // A late answer for an episode that's no longer playing is dropped.
                guard let self, self.loadGeneration == generation else { return }
                self.segments = found
                // What the server has no times for comes from the open skip databases.
                let settings = self.settings
                guard settings.onlineSkipDatabase, full.kind == .episode || full.kind == .movie else { return }
                let have = Set(found.map(\.type))
                let wanted = SkipDatabase.types.filter { !have.contains($0) && settings.segmentAction($0) != "none" }
                guard !wanted.isEmpty else { return }
                // The series (for its provider IDs) and whether it sits in an Anime / Anime Movies library.
                guard let ownerId = full.kind == .episode ? full.seriesId : full.id else { return }
                var known = self.skipSeries[ownerId]
                if known == nil {
                    var fetched: BaseItem? = full
                    if full.kind == .episode { fetched = try? await client.item(ownerId) }
                    let ancestors = await client.ancestors(ownerId)
                    guard self.loadGeneration == generation, let series = fetched else { return }
                    let animeLibrary = ancestors.contains { AniListLibrary(libraryName: $0.name) != nil }
                    if self.skipSeries.count >= 50 { self.skipSeries.removeAll() }
                    self.skipSeries[ownerId] = (series, animeLibrary)
                    known = (series, animeLibrary)
                }
                guard let owner = known,
                      let lookup = SkipDatabase.lookup(item: full, series: full.kind == .episode ? owner.series : nil,
                                                       animeLibrary: owner.animeLibrary) else { return }
                let extra = await SkipDatabase.segments(for: lookup, wanted: wanted)
                guard self.loadGeneration == generation, !extra.isEmpty else { return }
                self.segments = SkipDatabase.merge(found, extra)
            }

            if full.kind == .episode { findNeighbours(of: full, generation: generation) }

            if !playedIds.contains(full.id) { playedIds.append(full.id) }
            // No progress report before the start report has gone out.
            lastPaused = player.isPaused
            lastReport = Date()
            updateNowPlaying()
            await client.reportStart(report())
            lastReport = Date()
        } catch {
            guard loadGeneration == generation, !AppModel.isCancellation(error) else { return }
            // The previous episode (still loaded after Next / an episode pick) stops with the error.
            player.stop()
            phase = .failed(error.localizedDescription)
        }
    }

    // MARK: Tracks the player library can't read (zlib-compressed in the MKV)

    /// mkvmerge stores PGS (and some other) subtitle tracks zlib-compressed; the player
    /// library's libmpv is built without zlib, so it drops those tracks entirely
    /// ("Track N was compressed with zlib… Skipping track."). Jellyfin's own ffmpeg can read
    /// them: fetch each such subtitle from the server (PGS as the original .sup stream, text
    /// as-is) and add it as a separate subtitle. Nothing is converted or burned in.
    @ObservationIgnored private var skippedEmbedded: Set<Int> = []
    @ObservationIgnored private var loadGeneration = 0
    @ObservationIgnored private var pendingSubtitleSelection: Int?

    private func noteSkippedTrack(_ message: String) {
        guard message.contains("compressed with zlib"),
              let range = message.range(of: #"Track (\d+)"#, options: .regularExpression),
              let number = Int(message[range].dropFirst(6)) else { return }
        // MKV track numbers follow the file's track order, as do Jellyfin's embedded streams.
        let tracks = streams.filter { !($0.isExternal ?? false) && ($0.isVideo || $0.isAudio || $0.isSubtitle || $0.type == "Data") }
            .sorted { $0.index < $1.index }
        guard tracks.indices.contains(number - 1) else { return }
        let stream = tracks[number - 1]
        guard stream.isSubtitle, !skippedEmbedded.contains(stream.index), let src = source else { return }
        let codec = (stream.codec ?? "").lowercased()
        let format: String
        switch codec {
        case "pgssub", "hdmv_pgs_subtitle", "pgs", "sup": format = "pgssub"
        // DVD VobSub: Jellyfin hands its copy over as a plain (uncompressed) Matroska file, which
        // the player opens as it is (checked against a real server and the app's libmpv in CI).
        case "dvdsub", "dvd_subtitle", "vobsub": format = "mks"
        case "ass", "ssa": format = "ass"
        case "subrip", "srt", "text": format = "srt"
        case "webvtt", "vtt": format = "vtt"
        default: return   // DVB: Jellyfin can't hand it over in a form the player can add
        }
        var plain = stream
        plain.deliveryUrl = nil
        guard let url = client.subtitleURL(itemId: item.id, sourceId: src.id, stream: plain, format: format) else { return }
        skippedEmbedded.insert(stream.index)
        diagnostics.append("[JellyReco] Loading subtitle \(stream.index) (\(codec)) from the server instead")
        addServerSubtitle(stream, url: url, rawPGS: format == "pgssub")
        // It's the subtitle that should be on: select it as soon as it arrives.
        if wantedSubtitleIndex == stream.index { pendingSubtitleSelection = stream.index }
    }

    /// Adds a subtitle file the server provides as a separate track. Raw PGS (.sup) can't be
    /// opened by the player as it is, so it's downloaded and wrapped in Matroska first (off the
    /// main thread); everything else is added straight from its address. `externalSubs` follows
    /// the order tracks are added to mpv, which is how they're told apart.
    private func addServerSubtitle(_ stream: MediaStream, url: URL, rawPGS: Bool) {
        guard rawPGS else {
            externalSubs.append(stream)
            player.loadExternalSubtitle(url, selecting: nil)
            return
        }
        let itemId = item.id
        let generation = loadGeneration
        let language = stream.language ?? "und"
        let index = stream.index
        Task { [weak self] in
            do {
                let (data, response) = try await URLSession.shared.data(from: url)
                let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                let file = try await Task.detached(priority: .userInitiated) { () -> URL? in
                    guard (200..<300).contains(code), let mks = PGSContainer.matroska(fromSUP: data, language: language) else { return nil }
                    let file = Self.subtitleDirectory.appendingPathComponent("\(itemId)-\(index).mks")
                    try mks.write(to: file, options: .atomic)
                    return file
                }.value
                guard let file else {
                    self?.diagnostics.append("[JellyReco] Subtitle \(index): server answered HTTP \(code), \(data.count) bytes, not PGS")
                    return
                }
                guard let self, self.loadGeneration == generation else { return }
                self.externalSubs.append(stream)
                self.player.loadExternalSubtitle(file, selecting: nil)
                self.diagnostics.append("[JellyReco] Subtitle \(index) ready (\(data.count) bytes of PGS)")
            } catch {
                self?.diagnostics.append("[JellyReco] Subtitle \(index): \(error.localizedDescription)")
            }
        }
    }

    /// The subtitle that should be on when the file starts (-1: off).
    private var wantedSubtitleIndex: Int {
        request.subtitleIndex ?? startTracks.subtitle ?? -1
    }

    private func chosenTracks(_ source: MediaSourceInfo, item: BaseItem) -> TrackChoice.Tracks {
        TrackChoice.choose(streams: source.mediaStreams ?? item.mediaStreams ?? [],
                           server: .init(audio: source.defaultAudioStreamIndex, subtitle: source.defaultSubtitleStreamIndex),
                           picked: .init(audio: request.audioIndex, subtitle: request.subtitleIndex), config: account,
                           hand: TrackMemory.picks(user: client.userId, title: item.seriesId ?? item.id, config: account))
    }

    /// Tracks you picked by hand go on through the show. -1: subtitles off.
    private func rememberTracks(audio: Int? = nil, subtitle: Int? = nil) {
        var picks = TrackChoice.Picks()
        if let audio, let s = streams.first(where: { $0.isAudio && $0.index == audio }) { picks.audio = .init(s) }
        if subtitle == -1 { picks.subtitle = .init(language: nil, off: true) }
        if let subtitle, let s = streams.first(where: { $0.isSubtitle && $0.index == subtitle }) { picks.subtitle = .init(s) }
        TrackMemory.remember(user: client.userId, title: item.seriesId ?? item.id, config: account, picks)
    }

    /// Converted picture subtitles for this session (emptied when the player closes).
    nonisolated static var subtitleDirectory: URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("jellyreco-subs", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// Subtitle files beside the video (and, when the server converts, every subtitle it
    /// delivers separately): each one as its own track, in a form the player can open.
    private func loadExternalSubtitles(itemId: String, source: MediaSourceInfo) {
        let separate: [MediaStream]
        if method == .transcode {
            // A converted stream carries no subtitles: Jellyfin extracts the text ones (and sends
            // PGS as-is) at their delivery addresses; picture ones it can't send are burned in.
            separate = streams.filter { $0.isSubtitle && $0.deliveryMethod?.lowercased() == "external" && !($0.deliveryUrl ?? "").isEmpty }
        } else {
            separate = streams.filter { $0.isSubtitle && ($0.isExternal ?? false) }
        }
        for sub in separate {
            let codec = (sub.codec ?? "").lowercased()
            var plain = sub
            let format: String
            switch codec {
            case "pgssub", "hdmv_pgs_subtitle", "pgs", "sup":
                format = "pgssub"                     // the original .sup, wrapped before adding
                plain.deliveryUrl = nil
            case "dvdsub", "dvd_subtitle", "vobsub", "dvbsub", "dvb_subtitle":
                // External VobSub is an .idx + .sub pair and the server only hands out the .idx:
                // not added (a track that fails to load would shift every later one's name).
                if method != .transcode { continue }
                format = "mks"
                plain.deliveryUrl = nil
            case "ass", "ssa": format = codec
            case "subrip", "srt": format = "srt"
            case "webvtt", "vtt": format = "vtt"
            default:
                // Other text formats (SAMI, MicroDVD, TTML…): the server converts them to SRT.
                format = "srt"
                plain.deliveryUrl = nil
            }
            guard let url = client.subtitleURL(itemId: itemId, sourceId: source.id, stream: plain, format: format) else { continue }
            addServerSubtitle(sub, url: url, rawPGS: format == "pgssub")
        }
    }

    private func prepareTrickplay(_ item: BaseItem, source: MediaSourceInfo) {
        guard settings.trickplayPreviews,
              let bySource = item.trickplay?[source.id] ?? item.trickplay?.values.first,
              let best = bySource.values.min(by: { abs($0.width - 320) < abs($1.width - 320) }) else {
            trickplay = nil
            return
        }
        trickplay = TrickplayProvider(client: client, itemId: item.id, sourceId: source.id, info: best)
    }

    // MARK: Ticker (state, reporting, segments, next up, failures)

    /// The player's controls (or a panel, menu or Playback info) are on screen: set by PlayerScreen.
    /// Showing them, seeking or jumping wakes the ticker so it's back on the quick rhythm at once.
    @ObservationIgnored var controlsVisible = true {
        didSet { if controlsVisible && !oldValue { wakeTicker() } }
    }

    private func startTicker() {
        ticker?.cancel()
        ticker = Task { [weak self] in
            var interval: UInt64 = 500_000_000
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: interval)
                guard let self, !Task.isCancelled else { return }   // the player is gone: stop
                self.tickInProgress = true
                await self.tick()
                self.tickInProgress = false
                // Battery: twice a second only while something can need it soon; otherwise
                // every 2.5 s (progress reports, sync and failure checks don't need more).
                interval = self.needsQuickTick ? 500_000_000 : 2_500_000_000
            }
        }
    }

    /// Restarts the ticker's wait (a seek may land right before an intro, for example). Never in the
    /// middle of a tick: that may be opening a file (renderer fallback), which must not be cancelled.
    @ObservationIgnored private var tickInProgress = false
    private func wakeTicker() {
        guard ticker != nil, !stopped, !tickInProgress else { return }
        startTicker()
    }

    /// Whether the next tick should come after 0.5 s rather than 2.5 s.
    private var needsQuickTick: Bool {
        if controlsVisible || phase == .loading { return true }
        switch player.state {
        case .playing: break
        case .paused, .ended, .failed: return false   // nothing moves (a failure is handled on the next tick)
        default: return true                           // loading / buffering: catch the start quickly
        }
        if !didApplyTracks || pendingSubtitleSelection != nil || restoreTracks != nil { return true }
        if activeSegment != nil || upNextCountdown != nil || askStillWatching { return true }
        // Media time that passes in one slow tick (more at higher speeds), plus a margin.
        let now = currentSeconds
        let ahead = 2.5 * max(1, player.playbackRate) + 1
        if segments.contains(where: { seg in
            let a = Fmt.seconds(seg.startTicks), b = Fmt.seconds(seg.endTicks)
            return (now >= a - ahead && now < b) })
        { return true }
        let duration = durationSeconds
        return duration > 0 && duration - now < ahead
    }

    private func tick() async {
        // The player still has the previous file while the next one is looked up (its "ended"
        // started another countdown); after a final failure there's nothing left to follow.
        if opening { return }
        if case .failed = phase { return }
        let state = player.state
        if case .failed(let error) = state {
            await handleFailure(error)
            return
        }
        if phase == .loading, state == .playing || state == .paused || (player.duration > .zero && state != .loading) {
            phase = .playing
        }
        if state == .playing && playingSince == nil { playingSince = Date() }
        if state == .playing { hasPlayed = true }
        if let a = player.audioTracks.first(where: \.isSelected)?.id { lastAudio = a }
        // Track lists arrive in pieces: wait until subtitles are known (or 3 s of playback)
        // before choosing, otherwise the subtitle choice is made against an empty list.
        let expectsSubs = streams.contains(where: \.isSubtitle)
        let subsReady = !expectsSubs || !player.subtitleTracks.isEmpty
        let waitedEnough = playingSince.map { Date().timeIntervalSince($0) > 3 } ?? false
        // After a renderer switch, wait for the exact subtitle track (external ones load a moment later).
        let restoreReady = restoreTracks?.subtitle.map { id in player.subtitleTracks.contains { $0.mpvID == id } } ?? true
        // Not while the file is still opening: the list can then still be the previous episode's, and
        // mpv drops a choice made for a file with other tracks.
        if !didApplyTracks, state != .loading, !player.audioTracks.isEmpty || !streams.contains(where: \.isAudio), (subsReady && restoreReady) || waitedEnough {
            didApplyTracks = true
            applyInitialTracks()
            // The next episode follows to the TV this one was on.
            player.externalPlayback.continueOnCurrentRoute()
        }
        if let wanted = pendingSubtitleSelection, didApplyTracks,
           let t = track(forJellyfinIndex: wanted, type: .subtitle) {
            pendingSubtitleSelection = nil
            player.selectSubtitle(t.id)
        }
        followAirPlay()
        if !isOnAirPlay {
            checkAudioSync()
            if didApplyTracks, currentLayoutKey != layoutKind { applySubtitleLayout() }
        }
        updateSegments()

        if state == .ended { await handleEnded() }

        let paused = player.isPaused
        if paused != lastPaused || Date().timeIntervalSince(lastReport) >= 10 {
            lastPaused = paused
            lastReport = Date()
            if phase == .playing { reportProgressInBackground() }
            updateNowPlaying()
        }
    }

    private func handleFailure(_ error: MPVPlayerError) async {
        let at = seconds(player.position)
        // 2) Native layer can't show this file: same file, mpv's own renderer.
        if player.configuration.videoOutput == .sampleBuffer && !triedMetal {
            triedMetal = true
            endSession(failed: true)
            rebuildPlayer(output: .metal)
            await open(item, start: at > 1 ? at : openedAt, fallback: false)
            return
        }
        // 3) The iPhone really can't play it: server conversion, only if allowed.
        if settings.transcodeFallback && !triedTranscode {
            triedTranscode = true
            endSession(failed: true)
            await open(item, start: at > 1 ? at : openedAt, fallback: true)
            return
        }
        let codecs = describeFile()
        phase = .failed("\(error.message)\(codecs.isEmpty ? "" : "\n\n\(codecs)")")
    }

    private func rebuildPlayer(output: MPVPlayerConfiguration.VideoOutput) {
        // The old player's last messages (decoder errors, skipped tracks) aren't about the new one.
        player.logHandler = nil
        player.stop()
        player = MPVPlayer(configuration: Self.configuration(settings: settings, output: output))
        appliedSubtitleProperties = Self.initialSubtitleProperties(settings)
        hwdecAlternated = false
        layoutKind = nil
        assHeaderRequested = nil
        player.pictureInPicture.allowsAutomaticStartFromInline = settings.pipAutomatically
        player.setDiagnosticsEnabled(true)
        attachLog()
        attachAirPlay()
    }

    var usesNativeOutput: Bool { player.configuration.videoOutput == .sampleBuffer }

    // MARK: AirPlay (the whole video on an Apple TV or an AirPlay TV)

    // iOS sends video to a TV only from Apple's own player, and that can't read MKV files: the server repacks the file
    // into a stream it can (DeviceProfile.airPlay), which the TV gets straight from the server. Before, the hand-over
    // failed without a word and only the sound went to the TV.

    /// Playing (or about to play) on the TV; the phone only controls it.
    var isOnAirPlay: Bool { player.externalPlayback.isPreparing || player.externalPlayback.isPrepared }
    /// Where the sound goes over AirPlay ("Living Room").
    var airPlayName: String? { Self.airPlayRoute?.portName }
    /// Why the video couldn't go to the TV (shown once).
    var airPlayProblem: String?
    @ObservationIgnored private var airPlaySession: String?
    @ObservationIgnored private var airPlaySessionSince = Date.distantPast
    /// Tracks just chosen while on the TV: mpv reports them as selected a moment later.
    @ObservationIgnored private var airPlayAudio: MPVMediaTrackIdentifier?
    @ObservationIgnored private var airPlaySubtitle: MPVMediaTrackIdentifier??
    @ObservationIgnored private var airPlayPreparedAt: Date?
    /// Speakers (HomePod): sound only, the picture stays here.
    @ObservationIgnored private var soundOnlyRoutes: Set<String> = []

    private static var airPlayRoute: AVAudioSessionPortDescription? {
        AVAudioSession.sharedInstance().currentRoute.outputs.first { $0.portType == .airPlay }
    }

    private func attachAirPlay() {
        player.externalPlayback.sourceProvider = { [weak self] in
            guard let self else { throw CancellationError() }
            return try await self.airPlaySource()
        }
    }

    /// The server's stream for the tracks that are on now.
    private func airPlaySource() async throws -> MPVExternalPlaybackSource? {
        if let route = Self.airPlayRoute, soundOnlyRoutes.contains(route.uid) { throw CancellationError() }
        guard let source, source.liveStreamId == nil, streams.contains(where: \.isVideo) else { throw CancellationError() }
        let generation = loadGeneration
        // A new episode is handed over as soon as it's open: its tracks are chosen first (or the TV gets other ones).
        if !didApplyTracks {
            for _ in 0..<100 where !didApplyTracks {
                try await Task.sleep(nanoseconds: 50_000_000)
                guard loadGeneration == generation, !stopped else { throw CancellationError() }
            }
            try await Task.sleep(nanoseconds: 300_000_000)      // (the player reports the choice a moment later)
            guard loadGeneration == generation, !stopped else { throw CancellationError() }
        }
        let audioTrack = airPlayAudio.flatMap { id in player.audioTracks.first { $0.id == id } } ?? player.audioTracks.first(where: \.isSelected)
        let audio = audioTrack.flatMap { stream(for: $0)?.index } ?? startTracks.audio
        let subtitleTrack: MPVMediaTrack?
        if let chosen = airPlaySubtitle { subtitleTrack = player.subtitleTracks.first { $0.id == chosen } }
        else { subtitleTrack = player.selectedSubtitle() }
        airPlayAudio = nil
        airPlaySubtitle = nil
        // (A chosen subtitle whose file is still on its way counts too.)
        var subtitle = subtitleTrack.flatMap { stream(for: $0)?.index } ?? pendingSubtitleSelection ?? -1
        // Text of the same kind and language instead of pictures: those have to be drawn into the video, which costs
        // the original picture (and the server a lot of work).
        if let text = textInstead(of: subtitle) { subtitle = text }
        let codec = (streams.first { $0.isSubtitle && $0.index == subtitle }?.codec ?? "").lowercased()
        let plainText = Self.textSubtitleCodecs.contains(codec) && !["ass", "ssa"].contains(codec)
        let info = try await client.playbackInfo(itemId: item.id, JellyfinClient.PlaybackInfoRequest(
            userId: client.userId ?? "", maxStreamingBitrate: 400_000_000, startTimeTicks: 0,
            audioStreamIndex: audio, subtitleStreamIndex: subtitle, maxAudioChannels: 8, mediaSourceId: source.id,
            deviceProfile: .airPlay(textSubtitles: subtitle < 0 || plainText),
            enableDirectPlay: false, enableDirectStream: true, enableTranscoding: true,
            allowVideoStreamCopy: true, allowAudioStreamCopy: true, autoOpenLiveStream: false,
            alwaysBurnInSubtitleWhenTranscoding: subtitle >= 0 && !plainText
        ))
        guard loadGeneration == generation, !stopped else { throw CancellationError() }
        guard let path = info.mediaSources?.first?.transcodingUrl, let url = client.absolute(path) else {
            throw JellyfinError.message("Only the sound can go to the TV: your Jellyfin account isn't allowed to convert videos. Turn on video conversion (remuxing and transcoding) for this user in the dashboard.")
        }
        endAirPlayStream()
        airPlaySession = info.playSessionId
        airPlaySessionSince = Date()
        diagnostics.append("[JellyReco] AirPlay: the server streams the video\(subtitle >= 0 ? plainText ? " with subtitles" : ", subtitles drawn in" : "")")
        return MPVExternalPlaybackSource(url: url, showsSubtitles: subtitle >= 0 && plainText)
    }

    /// Every tick: a speaker gets the sound only, problems are shown, and the server stops once the TV is done.
    private func followAirPlay() {
        let airPlay = player.externalPlayback
        if let error = airPlay.lastError {
            airPlay.clearLastError()
            diagnostics.append("[JellyReco] AirPlay: \(JellyfinClient.redacted(error.message))")
            if airPlaySession != nil || Self.airPlayRoute != nil { airPlayProblem = JellyfinClient.redacted(error.message) }
        }
        guard isOnAirPlay else {
            airPlayPreparedAt = nil
            // (Not in the moment between the server's answer and the start on the TV.)
            guard airPlaySession != nil, Date().timeIntervalSince(airPlaySessionSince) > 2 else { return }
            endAirPlayStream()
            if videoNeedsRefresh, !player.isPaused { refreshAfterBackground() }
            applySubtitleLayout()
            return
        }
        guard airPlay.isPrepared, !airPlay.isActive, !player.isPaused else { airPlayPreparedAt = nil; return }
        // Ready, but nothing takes the picture: a speaker.
        let since = airPlayPreparedAt ?? Date()
        airPlayPreparedAt = since
        if Date().timeIntervalSince(since) > 12 {
            if let route = Self.airPlayRoute { soundOnlyRoutes.insert(route.uid) }
            diagnostics.append("[JellyReco] AirPlay: this device only takes sound")
            airPlay.stop()
        }
    }

    private func endAirPlayStream() {
        guard let session = airPlaySession else { return }
        airPlaySession = nil
        Task { [client] in await client.stopEncoding(playSessionId: session) }
    }

    /// The TV plays one sound track (and drawn-in subtitles): another choice needs a new stream.
    private func leaveAirPlayForTrackChange() -> Bool {
        guard isOnAirPlay else { return false }
        player.externalPlayback.stop()
        return true
    }

    // MARK: Audio/video sync

    /// mpv's own measurement of how far audio is from the picture (seconds).
    var audioVideoDrift: Double? { player.playbackDiagnostics.audioVideoDriftSeconds }
    @ObservationIgnored private var driftStrikes = 0
    @ObservationIgnored private var driftSince: Date?
    @ObservationIgnored private var lastAudioReload = Date.distantPast
    @ObservationIgnored private var routeObserver: NSObjectProtocol?

    /// Switching audio track and back fixed drift for you: it restarts the audio output.
    /// Do the same automatically when mpv measures drift for 2 s, and after the audio
    /// route changes (AirPods, AirPlay, speaker), whose latency differs.
    private func checkAudioSync() {
        guard player.state == .playing, let drift = audioVideoDrift, drift.isFinite else { driftStrikes = 0; driftSince = nil; return }
        guard abs(drift) > 0.12 else { driftStrikes = 0; driftSince = nil; return }
        driftStrikes += 1
        if driftSince == nil { driftSince = Date() }
        // Off for 2 s (measured by the clock, as the ticker's rhythm varies), seen at least twice.
        if driftStrikes >= 2, let since = driftSince, Date().timeIntervalSince(since) >= 1.9 {
            driftSince = nil
            reloadAudio(reason: String(format: "audio was %+.2f s off", drift))
        }
    }

    @ObservationIgnored private var interruptionObservers: [NSObjectProtocol] = []
    @ObservationIgnored private var audioNeedsReload = false
    @ObservationIgnored private var audioInterrupted = false
    @ObservationIgnored private var resumeAfterInterruption = false
    /// When the player's audio output last restarted itself (route / output configuration change).
    @ObservationIgnored private var lastRendererRestart = Date.distantPast

    /// Takes the audio session back and restarts mpv's audio output (no 15 s limit).
    private func restoreAudio(reason: String) {
        do {
            try AVAudioSession.sharedInstance().setActive(true)
            audioNeedsReload = false
        } catch {
            // Still busy (a call in progress): try again on the next resume.
            diagnostics.append("[JellyReco] Audio session: \(error.localizedDescription)")
        }
        lastAudioReload = Date()
        driftStrikes = 0
        player.executeCommand("ao-reload")
        diagnostics.append("[JellyReco] Restarted audio output (\(reason))")
    }

    func reloadAudio(reason: String) {
        guard Date().timeIntervalSince(lastAudioReload) > 15 else { return }
        lastAudioReload = Date()
        driftStrikes = 0
        player.executeCommand("ao-reload")
        diagnostics.append("[JellyReco] Restarted audio output (\(reason))")
    }

    func observeAudioRoute() {
        guard routeObserver == nil else { return }
        routeObserver = NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    guard !self.stopped else { return }
                    // During a call the session isn't ours: restarting the output then left it
                    // dead. While paused or interrupted, restart it when playback resumes instead.
                    if self.audioInterrupted || self.player.isPaused {
                        self.audioNeedsReload = true
                        return
                    }
                    // The player's audio output already restarted itself for this change (iOS flushed
                    // its renderer): another restart would only make it refill a second time.
                    if Date().timeIntervalSince(self.lastRendererRestart) < 2 {
                        self.diagnostics.append("[JellyReco] Audio route changed (the audio output restarted itself)")
                        return
                    }
                    self.lastAudioReload = .distantPast
                    self.reloadAudio(reason: "audio route changed")
                }
            }
        }
        let center = NotificationCenter.default
        // The notice the player's own audio output restarts on (in this libmpv build only this one:
        // it doesn't watch output configuration changes). Its renderer isn't reachable from here,
        // so any renderer's: this app plays one thing at a time.
        interruptionObservers.append(center.addObserver(forName: .AVSampleBufferAudioRendererWasFlushedAutomatically,
                                                        object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.lastRendererRestart = Date() }
        })
        // Calls, Siri, alarms, other apps: Apple leaves interruptions to the app (MPVUI says so too).
        interruptionObservers.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let info = note.userInfo ?? [:]
            let type = (info[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init(rawValue:))
            let options = AVAudioSession.InterruptionOptions(rawValue: info[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            let suspended = (info[AVAudioSessionInterruptionReasonKey] as? UInt).flatMap(AVAudioSession.InterruptionReason.init(rawValue:)) == .appWasSuspended
            MainActor.assumeIsolated {
                guard let self, !self.stopped else { return }
                switch type {
                case .began:
                    self.audioInterrupted = true
                    self.audioNeedsReload = true
                    // A stale notice for while the app was suspended isn't a reason to resume later.
                    self.resumeAfterInterruption = !suspended && !self.player.isPaused
                    self.pause()
                    self.diagnostics.append("[JellyReco] Audio interrupted")
                case .ended:
                    self.audioInterrupted = false
                    let resume = self.resumeAfterInterruption && options.contains(.shouldResume)
                    self.resumeAfterInterruption = false
                    Task { @MainActor in
                        try? await Task.sleep(nanoseconds: 300_000_000)
                        guard !self.stopped else { return }
                        // A track turned off during the call gets its chances again now.
                        if self.lostAudio != nil { self.audioRecoveries = 0; self.restoreLostAudio() }
                        if resume { self.play() }   // restarts the audio output first
                    }
                default: break
                }
            }
        })
        // Leaving the app while paused: iOS suspends it and may hand the audio hardware to other
        // apps, after which mpv's audio output stayed silent. Restart it when playback resumes.
        // iOS also ends the hardware video decoder's session in the background (outside Picture in
        // Picture): back in the app every frame then failed to decode ("hevc: No frame decoded?"),
        // the picture froze and the sound with it. Coming back, both are started fresh.
        interruptionObservers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, !self.stopped else { return }
                if self.player.isPaused || !self.settings.backgroundAudio {
                    self.audioNeedsReload = true
                }
                self.leftInPictureInPicture = self.player.pictureInPicture.isActive
                if !self.leftInPictureInPicture {
                    self.videoNeedsRefresh = true
                    self.diagnostics.append("[JellyReco] App went to the background")
                }
            }
        })
        interruptionObservers.append(center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, !self.stopped else { return }
                // The picture in picture window was closed while the app was away: that ended the decoder too.
                if self.leftInPictureInPicture, !self.player.pictureInPicture.isActive { self.videoNeedsRefresh = true }
                self.leftInPictureInPicture = false
                if self.player.isPaused {
                    self.audioNeedsReload = true            // restarted with the video when play is pressed
                } else if self.videoNeedsRefresh {
                    self.refreshAfterBackground()          // still playing (background audio): now
                }
            }
        })
        // The phone's media services restarted: every audio output has to be set up again.
        interruptionObservers.append(center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, !self.stopped else { return }
                if self.player.isPaused { self.audioNeedsReload = true } else { self.restoreAudio(reason: "media services were reset") }
            }
        })
    }

    /// Picture-based subtitles (Blu-ray PGS, DVD VobSub, DVB).
    static func isPictureSubtitle(_ codec: String?) -> Bool {
        let c = (codec ?? "").lowercased()
        return ["hdmv_pgs_subtitle", "pgssub", "pgs", "sup", "dvd_subtitle", "dvdsub", "vobsub", "dvb_subtitle",
                "dvbsub", "xsub"].contains(c)
    }

    /// Switches between the native layer (PiP, Dolby Vision) and the Metal renderer at the same
    /// spot, keeping the chosen audio and subtitle tracks.
    func switchRenderer(toMetal: Bool) async {
        guard toMetal == usesNativeOutput else { return }
        let at = currentSeconds
        // Same file, same track numbers: restore exactly the tracks that were playing (mpv ids),
        // never through Jellyfin's numbering, which could turn the subtitle off.
        restoreTracks = RestoreTracks(audio: player.audioTracks.first(where: \.isSelected)?.mpvID,
                                      subtitle: player.selectedSubtitle()?.mpvID,
                                      secondary: player.selectedSubtitle(for: .secondary)?.mpvID)
        request.audioIndex = player.audioTracks.first(where: \.isSelected).flatMap { stream(for: $0)?.index }
        request.subtitleIndex = player.selectedSubtitle().flatMap { stream(for: $0)?.index } ?? request.subtitleIndex
        triedMetal = toMetal
        endSession()
        rebuildPlayer(output: toMetal ? .metal : .sampleBuffer)
        await open(item, start: at, fallback: method == .transcode)
    }

    private func describeFile() -> String {
        let video = streams.first(where: \.isVideo)
        let audio = streams.first(where: \.isAudio)
        return [source?.container.map { "Container: \($0.uppercased())" },
                video?.codec.map { "Video: \($0.uppercased())\(video?.profile.map { " \($0)" } ?? "")" },
                audio?.codec.map { "Audio: \($0.uppercased())" }]
            .compactMap { $0 }.joined(separator: " · ")
    }

    // MARK: Tracks

    /// The file's own audio tracks, in mpv's order. A converted stream carries only the one the
    /// server was asked for.
    private var embeddedAudio: [MediaStream] {
        let all = streams.filter { $0.isAudio && !($0.isExternal ?? false) }.sorted { $0.index < $1.index }
        guard method == .transcode else { return all }
        return all.filter { $0.index == transcodedAudioIndex }.prefix(1).map { $0 }.ifEmpty(Array(all.prefix(1)))
    }
    // mpv still lists a track it skipped (no data), so it keeps its place in the numbering.
    // A converted stream has no subtitles inside it: every one is added separately.
    private var embeddedSubs: [MediaStream] {
        guard method != .transcode else { return [] }
        return streams.filter { $0.isSubtitle && !($0.isExternal ?? false) }.sorted { $0.index < $1.index }
    }

    /// The audio track the server put into a converted stream.
    @ObservationIgnored private var transcodedAudioIndex: Int?
    /// Audio choices while the server converts are its tracks, not mpv's: picking one asks the
    /// server for a new conversion with it (ids above this number are server track numbers).
    private static let serverAudioBase = 100_000

    /// An embedded subtitle mpv skipped (zlib): its working copy is the external track.
    private func isDeadTrack(_ t: MPVMediaTrack) -> Bool {
        t.type == .subtitle && !t.isExternal && (stream(for: t).map { skippedEmbedded.contains($0.index) } ?? false)
    }

    /// The Jellyfin stream behind an mpv track (mpv numbers each type from 1 in file order;
    /// external subtitles come after the embedded ones, in the order they were added).
    func stream(for track: MPVMediaTrack) -> MediaStream? {
        switch track.type {
        case .audio:
            let i = track.mpvID - 1
            return embeddedAudio.indices.contains(i) ? embeddedAudio[i] : nil
        case .subtitle:
            if track.isExternal {
                let i = track.mpvID - embeddedSubs.count - 1
                return externalSubs.indices.contains(i) ? externalSubs[i] : nil
            }
            let i = track.mpvID - 1
            return embeddedSubs.indices.contains(i) ? embeddedSubs[i] : nil
        default:
            return nil
        }
    }

    private func track(forJellyfinIndex index: Int, type: MPVTrackType) -> MPVMediaTrack? {
        let tracks = type == .audio ? player.audioTracks : player.subtitleTracks.filter { !isDeadTrack($0) }
        return tracks.first { stream(for: $0)?.index == index }
    }

    var audioOptions: [TrackOption] {
        guard method == .transcode else { return player.audioTracks.map(option) }
        return streams.filter { $0.isAudio && !($0.isExternal ?? false) }.sorted { $0.index < $1.index }.map { s in
            var details: [String] = []
            if let c = s.codec { details.append(c.uppercased()) }
            if let ch = s.channelLayout { details.append(ch) }
            return TrackOption(id: MPVMediaTrackIdentifier(type: .audio, mpvID: Self.serverAudioBase + s.index),
                               title: s.displayTitle ?? s.languageName ?? "Track \(s.index)",
                               detail: details.joined(separator: " · "),
                               isSelected: s.index == transcodedAudioIndex, isExternal: false)
        }
    }
    var subtitleOptions: [TrackOption] { player.subtitleTracks.filter { !isDeadTrack($0) }.map(option) }

    private func option(_ t: MPVMediaTrack) -> TrackOption {
        let s = stream(for: t)
        let lang = s?.languageName ?? t.language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }
        var title = s?.displayTitle ?? [lang, t.title].compactMap { $0 }.joined(separator: " · ")
        if title.isEmpty { title = "Track \(t.mpvID)" }
        var details: [String] = []
        if let c = s?.codec ?? t.codec { details.append(c.uppercased()) }
        if let ch = s?.channelLayout { details.append(ch) }
        if t.isForced { details.append("Forced") }
        if t.isExternal { details.append("External") }
        if s?.isHearingImpaired == true { details.append("SDH") }
        return TrackOption(id: t.id, title: title, detail: details.joined(separator: " · "),
                           isSelected: t.isSelected && (t.type != .subtitle || t.subtitleRole == .primary), isExternal: t.isExternal)
    }

    func selectAudio(_ id: MPVMediaTrackIdentifier) {
        if id.mpvID >= Self.serverAudioBase {
            let index = id.mpvID - Self.serverAudioBase
            guard method == .transcode, index != transcodedAudioIndex else { return }
            rememberTracks(audio: index)
            Task { await restartConversion(audioIndex: index) }
            return
        }
        let onTV = leaveAirPlayForTrackChange()
        defer { if onTV { airPlayAudio = id; player.externalPlayback.continueOnCurrentRoute() } }
        lastAudio = id
        lostAudio = nil
        audioRecoveries = 0
        rememberTracks(audio: player.audioTracks.first { $0.id == id }.flatMap { stream(for: $0)?.index })
        player.selectTrack(id)
        reportProgressInBackground()
    }

    /// The audio track playing (or last asked for), and one mpv turned off because its audio
    /// output couldn't be opened.
    @ObservationIgnored private var lastAudio: MPVMediaTrackIdentifier?
    @ObservationIgnored private var lostAudio: MPVMediaTrackIdentifier?
    @ObservationIgnored private var audioRecoveries = 0

    /// mpv couldn't open the audio output (for a new track, or when restarting it, e.g. while a
    /// call still holds the audio): it then turns the audio track off for good ("Could not
    /// open/initialize audio device -> no sound." in player/audio.c). The track is turned on
    /// again: right away, or when the call / interruption ends (twice at most each time).
    private func noteAudioFailure(_ message: String) {
        guard message.contains("Could not open/initialize audio device")
                || message.contains("Error reinitializing audio") else { return }
        guard let id = lastAudio else { return }
        lostAudio = id
        guard !audioInterrupted else { return }      // when the interruption ends
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 400_000_000)
            self?.restoreLostAudio()
        }
    }

    private func restoreLostAudio() {
        guard !stopped, let id = lostAudio, audioRecoveries < 2 else { return }
        do {
            try AVAudioSession.sharedInstance().setActive(true)
        } catch {
            diagnostics.append("[JellyReco] Audio session: \(error.localizedDescription) (trying again when audio is free)")
            return
        }
        audioRecoveries += 1
        lostAudio = nil
        audioNeedsReload = false     // the track opens a fresh audio output
        player.selectTrack(id)
        diagnostics.append("[JellyReco] Audio output failed: turned the audio track on again")
    }

    /// While the server converts, a different audio track means a new conversion with that track,
    /// from the same spot and with the same subtitle.
    private func restartConversion(audioIndex: Int) async {
        let at = currentSeconds
        request.audioIndex = audioIndex
        request.subtitleIndex = player.selectedSubtitle().flatMap { stream(for: $0)?.index } ?? -1
        endSession()
        await open(item, start: at, fallback: true)
    }

    func selectSubtitle(_ id: MPVMediaTrackIdentifier?, secondary: Bool = false) {
        let onTV = leaveAirPlayForTrackChange()
        defer { if onTV { if !secondary { airPlaySubtitle = .some(id) }; player.externalPlayback.continueOnCurrentRoute() } }
        if secondary {
            player.selectSubtitle(id, for: .secondary)
        } else if let id {
            pendingSubtitleSelection = nil          // your choice wins over one still arriving
            rememberTracks(subtitle: player.subtitleTracks.first { $0.id == id }.flatMap { stream(for: $0)?.index })
            player.selectSubtitle(id, for: .primary)
        } else {
            pendingSubtitleSelection = nil
            rememberTracks(subtitle: -1)
            player.disableTrack(.subtitle)
        }
        reportProgressInBackground()
    }

    /// After a renderer switch: the tracks that were on (mpv's numbers).
    private struct RestoreTracks { let audio: Int?; let subtitle: Int?; let secondary: Int? }
    @ObservationIgnored private var restoreTracks: RestoreTracks?

    private func applyInitialTracks() {
        if let restore = restoreTracks {
            restoreTracks = nil
            if let a = restore.audio, let t = player.audioTracks.first(where: { $0.mpvID == a }), !t.isSelected {
                player.selectTrack(t.id)
            }
            if let sid = restore.subtitle, let t = player.subtitleTracks.first(where: { $0.mpvID == sid }) {
                player.selectSubtitle(t.id)
            } else {
                player.disableTrack(.subtitle)
            }
            if let sec = restore.secondary, let t = player.subtitleTracks.first(where: { $0.mpvID == sec }) {
                player.selectSubtitle(t.id, for: .secondary)
            }
            return
        }
        if let idx = request.audioIndex ?? startTracks.audio, let t = track(forJellyfinIndex: idx, type: .audio), !t.isSelected {
            player.selectTrack(t.id)
        }
        var subIndex = wantedSubtitleIndex
        if request.subtitleIndex == nil, let text = textAlternative(to: subIndex) {
            diagnostics.append("[JellyReco] Using text subtitle \(text) instead of picture subtitle \(subIndex) (Force my style)")
            subIndex = text
        }
        if subIndex < 0 {
            pendingSubtitleSelection = nil
            player.disableTrack(.subtitle)
        } else if let t = track(forJellyfinIndex: subIndex, type: .subtitle) {
            pendingSubtitleSelection = nil
            player.selectSubtitle(t.id)
        } else {
            // Not loaded yet (a subtitle file still downloading, or a server copy of a track the
            // player can't read): turned on when it arrives.
            pendingSubtitleSelection = subIndex
        }
    }

    /// Text subtitle formats the player reads.
    private static let textSubtitleCodecs: Set<String> = [
        "subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "tx3g", "text", "microdvd",
        "sami", "smi", "mpl2", "subviewer", "realtext", "jacosub", "vplayer",
    ]

    /// With Force my style, a picture subtitle (Blu-ray/DVD, whose look comes from the disc) is
    /// swapped for a text one in the same language, so every file looks the same. Only for the
    /// automatic choice: a subtitle picked on the item page is kept.
    private func textAlternative(to index: Int) -> Int? {
        Self.mpvASSOverride(settings.subtitleASSMode) == "force" ? textInstead(of: index) : nil
    }

    private func textInstead(of index: Int) -> Int? {
        guard index >= 0,
              let picture = streams.first(where: { $0.isSubtitle && $0.index == index }),
              Self.isPictureSubtitle(picture.codec) else { return nil }
        let language = picture.language?.lowercased()
        let candidates = streams.filter {
            $0.isSubtitle && $0.index != index && $0.language?.lowercased() == language
                && Self.textSubtitleCodecs.contains(($0.codec ?? "").lowercased())
        }
        // Same kind of track (full vs forced-only, SDH or not) first.
        let sameKind = candidates.first(where: { ($0.isForced ?? false) == (picture.isForced ?? false)
                                                  && ($0.isHearingImpaired ?? false) == (picture.isHearingImpaired ?? false) })
        let sameForced = candidates.first(where: { ($0.isForced ?? false) == (picture.isForced ?? false) })
        return (sameKind ?? sameForced)?.index
    }

    // MARK: Controls

    func togglePlay() {
        if player.isPaused { play() } else { pause() }
        autoplayStreak = 0
    }

    /// Resumes with working sound: after a call, Siri, an alarm, another app's audio, a route
    /// change while paused or leaving the app, iOS may have taken the audio session away; mpv's
    /// audio output is then restarted first (it otherwise stayed silent until the video was
    /// reopened). A plain pause in the app keeps the output as it is: restarting it there only
    /// made the sound come back 2-3 s late.
    func play() {
        if lostAudio != nil { audioRecoveries = 0; restoreLostAudio() }
        if videoNeedsRefresh {
            refreshAfterBackground()
        } else if audioNeedsReload {
            restoreAudio(reason: "audio was interrupted")
        } else {
            try? AVAudioSession.sharedInstance().setActive(true)
        }
        player.play()
    }

    func pause() {
        player.pause()
    }

    /// Whether the screen should stay on: while a video plays (or loads, or the next episode counts
    /// down). Not while it's paused, "Are you still watching?" waits, it failed, or it ended with
    /// nothing after it: mpv doesn't count an ended video as paused.
    var keepsScreenOn: Bool {
        if case .failed = phase { return false }
        if upNextCountdown != nil { return true }
        if askStillWatching { return false }
        if isOnAirPlay { return false }          // it plays on the TV
        return Self.keepsScreenOn(paused: player.isPaused, state: player.state)
    }

    static func keepsScreenOn(paused: Bool, state: MPVPlaybackState) -> Bool {
        switch state {
        case .ended, .failed: false
        default: !paused
        }
    }

    @ObservationIgnored private var videoNeedsRefresh = false
    @ObservationIgnored private var leftInPictureInPicture = false
    @ObservationIgnored private var hardwareErrors: [Date] = []
    @ObservationIgnored private var decoderRecoveries = 0
    @ObservationIgnored private var lastDecoderRecovery = Date.distantPast

    /// The hardware-decoding setting mpv gets (the same as the player library's), and an
    /// equivalent spelling of it: switching between the two makes mpv build a brand-new decoder
    /// (VideoToolbox either way), which is how a decoder iOS ended in the background is replaced.
    private var hwdecValue: String { usesNativeOutput ? "auto-safe" : "videotoolbox,auto-safe" }
    private var hwdecAlternate: String { "videotoolbox" }
    @ObservationIgnored private var hwdecAlternated = false

    /// Back in the app after the background: a new video decoder (iOS ended the old one's session,
    /// and mpv only gave up on it after ~10 s of failed frames, holding back the sound meanwhile),
    /// the picture re-read from the keyframe before the current spot, and the audio output restarted.
    private func refreshAfterBackground() {
        guard !isOnAirPlay else { return }      // (done once playback is back on the phone)
        restoreAudio(reason: "back in the app")
        renewVideoDecoder()
    }

    private func renewVideoDecoder() {
        videoNeedsRefresh = false
        hardwareErrors = []
        if settings.hardwareDecoding {
            // mpv rebuilds the decoder and itself re-reads the picture from this exact spot.
            hwdecAlternated.toggle()
            player.setProperty("hwdec", to: hwdecAlternated ? hwdecAlternate : hwdecValue)
        } else {
            player.seek(to: .seconds(max(0, currentSeconds)))
        }
        diagnostics.append("[JellyReco] New video decoder (back in the app)")
    }

    /// The hardware decoder failing frame after frame (its session is gone): restart it by
    /// briefly decoding in software, then hardware again from the keyframe before this spot.
    /// At most twice per file; after that mpv stays on software decoding, which always works.
    private func noteDecodeError(_ message: String) {
        guard message.contains("Error while decoding frame (hardware decoding)") else { return }
        let now = Date()
        hardwareErrors = hardwareErrors.filter { now.timeIntervalSince($0) < 4 } + [now]
        guard hardwareErrors.count >= 15, now.timeIntervalSince(lastDecoderRecovery) > 20 else { return }
        hardwareErrors = []
        lastDecoderRecovery = now
        decoderRecoveries += 1
        player.setProperty("hwdec", to: "no")
        guard decoderRecoveries <= 2, settings.hardwareDecoding else {
            diagnostics.append("[JellyReco] Hardware decoding keeps failing: using software decoding")
            return
        }
        diagnostics.append("[JellyReco] Hardware decoding failed: restarting it")
        let generation = loadGeneration
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard let self, !self.stopped, self.loadGeneration == generation else { return }
            self.hwdecAlternated = false
            self.player.setProperty("hwdec", to: self.hwdecValue)
            self.player.seek(to: .seconds(max(0, self.currentSeconds)))
        }
    }

    func seek(to s: Double) {
        // Paused since the app was left: the old decoder is gone, and a jump already needs one.
        if videoNeedsRefresh, !isOnAirPlay { renewVideoDecoder() }
        fromTheEnd { player.seek(to: .seconds(max(0, s))) }
        reportProgressInBackground()
        wakeTicker()
    }

    func jump(_ delta: Double) {
        if videoNeedsRefresh, !isOnAirPlay { renewVideoDecoder() }
        fromTheEnd { player.seek(by: .seconds(delta)) }
        wakeTicker()
    }

    /// Jumping back from the end plays on: mpv pauses by itself there, and stayed paused.
    private func fromTheEnd(_ jump: () -> Void) {
        let ended = player.state == .ended && !askStillWatching
        jump()
        if ended { player.play() }
    }

    func setSpeed(_ rate: Double) { player.setPlaybackRate(rate) }

    func setAudioDelay(_ s: Double) {
        audioDelay = s
        player.setAudioDelay(.milliseconds(Int(s * 1000)))
    }

    func setSubtitleDelay(_ s: Double) {
        subtitleDelay = s
        player.setSubtitleDelay(.milliseconds(Int(s * 1000)))
    }

    /// Double-tap / pinch: between fit and fill (from stretch, back to fit).
    func toggleFill() { aspectMode = aspectMode == .fit ? .fill : .fit }

    func setAspect(_ mode: AspectMode) { aspectMode = mode }

    @ObservationIgnored private var fillHidden: Double = 0
    @ObservationIgnored private var fillScale: Double = 1

    /// While the video is zoomed to fill, subtitles are zoomed with it (they're drawn at the picture's
    /// size): keep them on screen (`hiddenFraction`: SubtitlePlacement.cutOff) and
    /// scale them back to their normal size.
    func applyFill(hiddenFraction: Double, scale: Double, textScale: Double) {
        guard hiddenFraction != fillHidden || max(scale, 1) != fillScale || textScale != self.textScale else { return }
        fillHidden = hiddenFraction
        fillScale = max(scale, 1)
        self.textScale = textScale
        applySubtitleLayout()
    }

    /// mpv sizes text against the picture's height, so a wide movie (a shorter picture on the
    /// screen) got smaller subtitles than a 16:9 episode with the same setting. This factor (the
    /// height a 16:9 picture would have on this screen ÷ this picture's height in Fit) evens it
    /// out: your style comes out the same size on every file.
    @ObservationIgnored private var textScale: Double = 1

    func applySubtitleScale() { applySubtitleLayout() }

    /// The picture's width / height (16:9 until the file says otherwise).
    private var videoAspect: Double {
        guard let d = player.mediaInformation.dimensions, d.width > 0, d.height > 0 else { return 16 / 9 }
        return Double(d.width) / Double(d.height)
    }

    /// What the primary subtitle is, as far as placing it goes.
    enum SubtitleKind: Equatable { case none, text, styled, picture }
    private var primarySubtitleKind: SubtitleKind {
        guard let sub = player.selectedSubtitle() else { return .none }
        let codec = (stream(for: sub)?.codec ?? sub.codec ?? "").lowercased()
        if Self.isPictureSubtitle(codec) { return .picture }
        return ["ass", "ssa"].contains(codec) ? .styled : .text
    }
    /// The subtitle (kind and track) the layout was last worked out for.
    @ObservationIgnored private var layoutKind: String?
    private var currentLayoutKey: String { "\(primarySubtitleKind)|\(assTrackKey)" }
    /// What was last given to mpv (changing sub-ass-override reloads the subtitles, so only on change).
    @ObservationIgnored private var appliedSubtitleProperties: [String: String] = [:]

    /// mpv's sub-ass-override for the Styled subtitles setting. "Force my style, keep fonts" is
    /// mpv's force mode with sub-ass-force-font=no (JellyReco's libmpv patch 0103): everything
    /// Force my style sets, except that each ASS style keeps its own font.
    static func mpvASSOverride(_ mode: String) -> String { mode == "forcefonts" ? "force" : mode }
    static func mpvASSForceFont(_ mode: String) -> String { mode == "forcefonts" ? "no" : "yes" }

    /// The subtitle properties a new player starts with (as set by configuration(settings:)).
    static func initialSubtitleProperties(_ settings: AppSettings) -> [String: String] {
        ["sub-ass-override": mpvASSOverride(settings.subtitleASSMode),
         "sub-ass-force-font": mpvASSForceFont(settings.subtitleASSMode),
         "sub-ass-style-overrides": ""]
    }

    private func setSubtitleProperty(_ name: String, _ value: String) {
        guard appliedSubtitleProperties[name] != value else { return }
        appliedSubtitleProperties[name] = value
        player.setProperty(name, to: value)
    }

    /// Lowest text / ASS lines may go below their normal place (% of the picture): about the
    /// usual bottom margin, so they reach the edge without being cut.
    static let textLoweringLimit = 2.0

    /// Where subtitles sit (mpv sub-pos: 100 = their normal place, less = higher, more = lower).
    /// - Text and styled ASS: the Vertical position setting, relative to what's visible.
    /// - Picture subtitles (PGS, VobSub, DVB): placed by JellyReco's libmpv patch from where their
    ///   visible pixels are (each disc puts them at its own height, often well above the bottom).
    ///   With your style, the bottom lines sit exactly where text lines sit (same gap, the
    ///   Vertical position setting on top); keeping their own styling, they stay where the disc
    ///   put them and are only lifted, in Fill, by as much as is cut off. Top lines move down into
    ///   view in Fill.
    /// - Styled ASS with your size: ordinary lines at the bottom get the plain-text gap too (every file has its own);
    ///   signs and titles stay where the file puts them.
    /// - "Keep their own styling" ASS ignores any repositioning in mpv, so while it has to move
    ///   (Fill, or a position other than 100 %) it runs as "keep styling" with a size that only
    ///   cancels the zoom: same fonts, colours and look.
    private func applySubtitleLayout() {
        // On a TV the server's stream shows the subtitles; mpv takes no settings meanwhile.
        guard !isOnAirPlay else { layoutKind = nil; return }
        let kind = primarySubtitleKind
        layoutKind = currentLayoutKey
        let base = Double(settings.subtitlePosition)
        let filled = fillScale > 1.001
        // In Fill the subtitles look exactly as in Fit: the same size on screen (the zoom is
        // cancelled) and the same line breaks (the lines get proportionally narrower, by wider
        // side margins), only moved into the part that stays on screen.
        let zoom = filled ? fillScale : 1
        let k = textScale
        var scale = settings.subtitleSize / zoom
        var override = Self.mpvASSOverride(settings.subtitleASSMode)
        let pos: Double
        var marginY = 22.0                       // mpv's default gap above / below text lines (720 lines)
        var marginX = 25.0                       // and to the sides
        var styleOverrides = ""
        // Picture subtitles (% of the picture's height from its top; -1 = where the disc put them).
        var pictureBottom = -1.0
        var pictureBottomMode = "limit"
        var pictureTop = -1.0
        switch kind {
        case .picture:
            pos = 100                                // placed by sub-image-bottom/top instead
            // The plain-text gap below the lowest line (22 of 720 lines, scaled like the text),
            // as it looks on screen in Fit.
            let gap = 22.0 / 720 * 100 * k / zoom
            let visibleBottom = 100 * (1 - fillHidden)
            if override != "no" {
                let wanted = base > 100 ? 100 + min(base - 100, Self.textLoweringLimit) : base
                pictureBottom = visibleBottom - gap - (100 - wanted) / zoom
                pictureBottomMode = "anchor"
            } else if filled {
                pictureBottom = visibleBottom - gap
            }
            if filled { pictureTop = 100 * fillHidden + gap }
        case .text, .none:
            // Your style at the same size on every file; top and bottom lines move in by the
            // cropped strip in Fill; the position setting on top.
            scale = settings.subtitleSize * k / zoom
            let edge: Double = switch settings.subtitleBackground {
            case .outline: settings.subtitleOutlineSize + 1
            case .shadow: 4
            case .box: 3
            }
            let below = SubtitlePlacement.textGap(size: settings.subtitleSize, edge: edge)
            marginY = SubtitlePlacement.textMargin(inFit: below / settings.subtitleSize, size: settings.subtitleSize * k, zoom: zoom, cutOff: fillHidden)
            marginX = SubtitlePlacement.sideMargin(inFit: 25, aspect: videoAspect, zoom: zoom)
            let wanted = base > 100 ? 100 + min(base - 100, Self.textLoweringLimit) : base
            pos = SubtitlePlacement.textPosition(inFit: wanted, margin: below * k / 720, zoom: zoom, cutOff: fillHidden)
        case .styled:
            let wanted = base > 100 ? 100 + min(base - 100, Self.textLoweringLimit) : base
            pos = SubtitlePlacement.textPosition(inFit: wanted, margin: 0, zoom: zoom, cutOff: fillHidden)
            // "Keep their own styling" ignores any repositioning in mpv: while something has to
            // move, it runs as "keep styling" at the normal size (same fonts, colours, look).
            if override == "no" {
                // Their own size too (only cancelling the zoom).
                scale = 1 / zoom
                if filled || base != 100 { override = "scale" }
            } else {
                scale = settings.subtitleSize * k / zoom   // your size, the same on every file
            }
            // Force my style: mpv replaces the font, size, colours and outline but leaves each file's
            // bold, gaps and outline scaling, so every show looked a little different. Those are set
            // too: your Bold, the plain-text gaps (in the file's own units), scaled outlines.
            let forced = override == "force"
            // Top and bottom lines (\an8 / \an2 without an exact position) move in by the cropped
            // strip in Fill: every style's top/bottom margin plus that strip, in the file's units.
            let ownPlace = Self.mpvASSOverride(settings.subtitleASSMode) == "no"
            if filled || !ownPlace {
                if let header = assHeader, header.trackKey == assTrackKey {
                    var parts: [String] = []
                    if forced {
                        parts.append("Bold=\(settings.subtitleBold ? -1 : 0)")
                        parts.append("ScaledBorderAndShadow=yes")
                    }
                    let margins = header.marginOverrides(
                        hidden: fillHidden, zoom: zoom,
                        forced: forced ? (vertical: 22 * k, side: 25) : nil,
                        dialogue: ownPlace ? nil : 22 * k)
                    if !margins.isEmpty { parts.append(margins) }
                    styleOverrides = parts.joined(separator: ",")
                } else {
                    requestASSHeader()
                }
            }
        }
        setSubtitleProperty("sub-image-bottom", SubtitlePlacement.percent(pictureBottom, 40...100))
        setSubtitleProperty("sub-image-bottom-mode", pictureBottomMode)
        setSubtitleProperty("sub-image-top", SubtitlePlacement.percent(pictureTop, 0...60))
        setSubtitleProperty("sub-ass-override", override)
        setSubtitleProperty("sub-ass-force-font", Self.mpvASSForceFont(settings.subtitleASSMode))
        setSubtitleProperty("sub-ass-style-overrides", styleOverrides)   // reloads the subtitles when it changes
        setSubtitleProperty("sub-margin-y", String(Int(marginY.rounded())))
        setSubtitleProperty("sub-margin-x", String(Int(marginX.rounded())))
        setSubtitleProperty("sub-pos", String(format: "%.1f", min(150, max(0, pos))))
        setSubtitleProperty("sub-scale", String(format: "%.3f", scale))
        setSubtitleProperty("secondary-sub-scale", String(format: "%.3f", scale))
    }

    // MARK: ASS header (the file's own resolution and style margins, for Fill)

    /// An ASS file's resolution and each style's margins, as written in its header.
    struct ASSHeader {
        let trackKey: String
        let playResX: Double
        let playResY: Double
        let margins: [(style: String, left: Double, right: Double, vertical: Double, bottom: Bool)]

        /// mpv's sub-ass-style-overrides value for each style's margins (only styles whose names
        /// mpv's list syntax can carry). The base margins are the style's own, or with Force my style
        /// the plain-text ones (`forced`, in mpv's 720-line units) in this file's units. Then, with the
        /// font shrunk by `zoom` in Fill so lines look as in Fit on screen:
        /// - top/bottom margin: the cropped strip (`hidden` of the height) plus the base margin as
        ///   it looks in Fit;
        /// - side margins: wider, so each line is `zoom` times narrower and breaks as in Fit.
        /// `dialogue`: the gap below ordinary lines at the bottom (720-line units); styles far above it are titles or
        /// signs and keep their own.
        func marginOverrides(hidden: Double, zoom: Double, forced: (vertical: Double, side: Double)?, dialogue: Double?) -> String {
            let unit = playResY / 720
            return margins
                .filter { !$0.style.contains(",") && !$0.style.contains("=") && !$0.style.contains("\\") }
                .map { m in
                    let left = forced.map { $0.side * unit } ?? m.left
                    let right = forced.map { $0.side * unit } ?? m.right
                    var vertical = forced.map { $0.vertical * unit } ?? m.vertical
                    if let dialogue, m.bottom, m.vertical < playResY / 4 { vertical = dialogue * unit }
                    let width = max(0, playResX - left - right)
                    let extra = (width - width / zoom) / 2
                    return ["\(m.style).MarginL=\(Int((left + extra).rounded()))",
                            "\(m.style).MarginR=\(Int((right + extra).rounded()))",
                            "\(m.style).MarginV=\(Int((hidden * playResY + vertical / zoom).rounded()))"]
                        .joined(separator: ",")
                }
                .joined(separator: ",")
        }

        static func parse(_ text: String, trackKey: String) -> ASSHeader? {
            var playResX: Double?, playResY: Double?
            var format: [String] = []
            var margins: [(style: String, left: Double, right: Double, vertical: Double, bottom: Bool)] = []
            var inStyles = false
            for raw in text.split(whereSeparator: \.isNewline) {
                let line = raw.trimmingCharacters(in: .whitespaces)
                if line.hasPrefix("[") { inStyles = line.lowercased().contains("styles"); continue }
                let lower = line.lowercased()
                if lower.hasPrefix("playresx:") { playResX = Double(line.dropFirst(9).trimmingCharacters(in: .whitespaces)) }
                if lower.hasPrefix("playresy:") { playResY = Double(line.dropFirst(9).trimmingCharacters(in: .whitespaces)) }
                guard inStyles else { continue }
                if lower.hasPrefix("format:") {
                    format = line.dropFirst(7).split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces).lowercased() }
                } else if lower.hasPrefix("style:"), let n = format.firstIndex(of: "name"),
                          let l = format.firstIndex(of: "marginl"), let r = format.firstIndex(of: "marginr"),
                          let v = format.firstIndex(of: "marginv") {
                    let fields = line.dropFirst(6).split(separator: ",", omittingEmptySubsequences: false)
                        .map { $0.trimmingCharacters(in: .whitespaces) }
                    guard fields.count == format.count, !fields[n].isEmpty,
                          let left = Double(fields[l]), let right = Double(fields[r]), let vertical = Double(fields[v]) else { continue }
                    // 1 to 3 = at the bottom, in ASS and in the older SSA (whose top and middle are 5 to 7 and 9 to 11).
                    let alignment = format.firstIndex(of: "alignment").flatMap { Int(fields[$0]) } ?? 2
                    margins.append((style: fields[n], left: left, right: right, vertical: vertical, bottom: (1...3).contains(alignment)))
                }
            }
            // libass: neither given = 384 × 288; only one given = the other at 4:3
            // (PlayResY 1024 with no PlayResX = 1280, its special case).
            let resY = playResY ?? playResX.map { $0 * 3 / 4 } ?? 288
            let resX = playResX ?? (playResY == 1024 ? 1280 : resY * 4 / 3)
            guard resY > 0, resX > 0, !margins.isEmpty else { return nil }
            return ASSHeader(trackKey: trackKey, playResX: resX, playResY: resY, margins: margins)
        }
    }

    @ObservationIgnored private var assHeader: ASSHeader?
    @ObservationIgnored private var assHeaderRequested: String?
    @ObservationIgnored private var assHeaderLines: [String]?
    private static let assHeaderStart = "JRASS-BEGIN", assHeaderEnd = "JRASS-END"

    /// The selected primary subtitle track of this file.
    private var assTrackKey: String {
        "\(loadGeneration):\(player.selectedSubtitle()?.mpvID ?? -1)"
    }

    /// The playback library can't read mpv properties, so mpv prints the selected ASS track's
    /// header into its log, between two markers, and the log handler collects it.
    private func requestASSHeader() {
        let key = assTrackKey
        guard assHeaderRequested != key else { return }
        assHeaderRequested = key
        player.executeCommand("expand-properties", arguments: [
            "print-text", "\(Self.assHeaderStart)\n${sub-ass-extradata}\n\(Self.assHeaderEnd)",
        ])
    }

    private func collectASSHeader(_ msg: MPVLogMessage) {
        let line = msg.message.trimmingCharacters(in: .newlines)
        if line == Self.assHeaderStart { assHeaderLines = []; return }
        guard var lines = assHeaderLines else { return }
        if line == Self.assHeaderEnd {
            assHeaderLines = nil
            guard let key = assHeaderRequested,
                  let header = ASSHeader.parse(lines.joined(separator: "\n"), trackKey: key) else {
                diagnostics.append("[JellyReco] Couldn't read this subtitle's styles; top lines may be cut in Fill")
                return
            }
            assHeader = header
            applySubtitleLayout()
            return
        }
        lines.append(line)
        assHeaderLines = lines.count > 4000 ? nil : lines
    }

    func setFill(_ on: Bool) { aspectMode = on ? .fill : .fit }

    var currentSeconds: Double { seconds(player.position) }
    var durationSeconds: Double {
        let d = seconds(player.duration)
        return d > 0 ? d : (item.runtimeSeconds ?? 0)
    }

    func seconds(_ d: Duration) -> Double {
        Double(d.components.seconds) + Double(d.components.attoseconds) / 1e18
    }

    /// Chapters: Jellyfin's (with images) when present, otherwise the file's own.
    var chapters: [(title: String, start: Double, imageURL: URL?)] {
        if let ch = item.chapters, !ch.isEmpty {
            return ch.enumerated().map { i, c in
                (c.name ?? "Chapter \(i + 1)", Fmt.seconds(c.startPositionTicks),
                 client.chapterImageURL(itemId: item.id, index: i, tag: c.imageTag))
            }
        }
        return player.mediaInformation.chapters.enumerated().map { i, c in
            (c.title ?? "Chapter \(i + 1)", seconds(c.startTime), nil)
        }
    }

    // MARK: Segments (intro / recap / credits)

    #if DEBUG
    func setCreditsForTesting(from start: Double, to end: Double) {
        let json = #"{"Id":"credits","ItemId":"\#(item.id)","Type":"Outro","StartTicks":\#(Int(start * 1e7)),"EndTicks":\#(Int(end * 1e7))}"#
        segments = (try? JSONCoding.decoder.decode(MediaSegment.self, from: Data(json.utf8))).map { [$0] } ?? []
    }
    #endif

    private func updateSegments() {
        let now = currentSeconds
        let current = segments.first { seg in
            let a = Fmt.seconds(seg.startTicks), b = Fmt.seconds(seg.endTicks)
            return now >= a && now < b - 1 && ["Intro", "Recap", "Outro", "Preview", "Commercial"].contains(seg.type)
        }
        if let current, !skippedSegments.contains(current.id) {
            let action = settings.segmentAction(current.type)
            // As in the desktop client: skipping credits with another episode queued goes straight to it.
            if (action == "skip" || (action == "skipOnce" && !skippedSegments.contains("type:\(current.type)"))) {
                skippedSegments.insert("type:\(current.type)")
                skip(current, auto: true)
                return
            }
        }
        // Credits that run to the end: the "Next episode" pop-up is there for them, once, and no skip button.
        // (Skip credits is for credits with more of the episode after them.)
        let credits = current.flatMap { $0.type == "Outro" && durationSeconds > 0 && runsToEnd($0) && upNext != nil && settings.autoPlayNext ? $0 : nil }
        let shown = current.flatMap { seg in
            credits != nil || skippedSegments.contains(seg.id) || settings.segmentAction(seg.type) == "none" ? nil : seg
        }
        if shown != activeSegment { activeSegment = shown }   // every tick otherwise redraws the controls
        // The pop-up counts once from the start of the credits, then the next episode plays. An ending with more of
        // the episode after it (anime: a scene or the preview after the ending song) only gets its skip button;
        // the next episode is offered before the end of the file.
        if let credits, upNextCountdown == nil, !askStillWatching, !countdownDismissed {
            beginCreditsCountdown(from: Fmt.seconds(credits.startTicks))
        } else if let start = creditsCountdownFrom, now < start - 1 {
            clearCountdown()   // you went back before the credits: it comes again when they do
        }
        updateUpNextBeforeEnd()
    }

    /// Where the Up Next card comes up before the end of the file (nil: not before the end).
    /// - Credits that run to the end: at their start (updateSegments), 30 s unless you set another countdown.
    /// - Credits with more of the episode after them (anime: a scene or the preview): once they're
    ///   over or skipped, and at the earliest 30 s before the end, so a longer scene isn't cut short.
    /// - No credits known (the databases don't have every episode): 30 s before the end.
    private var upNextShowsAt: Double? {
        let duration = durationSeconds
        guard duration > 0 else { return nil }
        let outros = segments.filter { $0.type == "Outro" && $0.endTicks > $0.startTicks }
        if outros.contains(where: runsToEnd) { return nil }
        // Credits only hold the card back while they can be skipped (their setting isn't "Never").
        let skippable = settings.segmentAction("Outro") != "none"
        let creditsEnd = skippable ? outros.map { Fmt.seconds($0.endTicks) }.max() ?? 0 : 0
        return max(creditsEnd, duration - Self.upNextLeadSeconds)
    }

    /// Shows the Up Next card once playback reaches upNextShowsAt, and takes it away again when you
    /// go back before that (a seek), without counting that as a cancel.
    private func updateUpNextBeforeEnd() {
        guard upNext != nil, settings.autoPlayNext, !askStillWatching, let at = upNextShowsAt else {
            if countdownUntilEnd { clearCountdown() }
            return
        }
        let now = currentSeconds
        if countdownUntilEnd {
            if now < at - 1 { clearCountdown() }
            return
        }
        guard upNextCountdown == nil, !countdownDismissed, now >= at, now < durationSeconds - 0.5 else { return }
        // "Are you still watching?" waits for the end of the file instead of stopping it early.
        if settings.stillWatchingAfter > 0 && autoplayStreak >= settings.stillWatchingAfter { return }
        countdownTask?.cancel()
        creditsCountdownFrom = nil
        countdownUntilEnd = true
        upNextCountdown = secondsToEnd
        countdownTask = Task { [weak self] in
            while let self, self.countdownUntilEnd, !Task.isCancelled {
                self.upNextCountdown = self.secondsToEnd
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
        }
    }

    /// Whole seconds of the episode left at the current speed (what the Up Next card counts down).
    private var secondsToEnd: Int {
        let left = (durationSeconds - currentSeconds) / max(0.25, player.playbackRate)
        return max(0, Int(left.rounded(.up)))
    }

    private func clearCountdown() {
        countdownTask?.cancel()
        countdownUntilEnd = false
        creditsCountdownFrom = nil
        upNextCountdown = nil
    }

    /// Whether a segment ends where the file does (within 5 s), so nothing of the episode follows it.
    private func runsToEnd(_ segment: MediaSegment) -> Bool {
        let duration = durationSeconds
        return duration <= 0 || duration - Fmt.seconds(segment.endTicks) <= 5
    }

    func skip(_ segment: MediaSegment, auto: Bool = false) {
        skippedSegments.insert(segment.id)
        activeSegment = nil
        // (Skipped by themselves with autoplay off: only to the end of this one.)
        if segment.type == "Outro", upNext != nil, runsToEnd(segment), !auto || settings.autoPlayNext {
            // Credits skipped automatically count as autoplay, so "Are you still watching?" still comes.
            if auto, settings.stillWatchingAfter > 0, autoplayStreak >= settings.stillWatchingAfter {
                askStillWatching = true
                pause()
                return
            }
            Task { await playNext(auto: auto) }
            return
        }
        seek(to: Fmt.seconds(segment.endTicks))
    }

    func skipLabel(_ segment: MediaSegment) -> String {
        switch segment.type {
        case "Intro": return "Skip intro"
        case "Recap": return "Skip recap"
        case "Outro": return upNext != nil && runsToEnd(segment) ? "Next episode" : "Skip credits"
        case "Preview": return "Skip preview"
        default: return "Skip"
        }
    }

    // MARK: Next episode

    /// The end, with nothing that plays after it (a movie, the last episode, autoplay off): the player closes, as on
    /// the PC.
    private(set) var hasFinished = false
    /// Still asking the server for the episodes after this one.
    @ObservationIgnored private var lookingForMore = false

    /// The end of the file: whatever pop-up there was has been, and the next episode starts now, without another
    /// one. (Cancel only took the card away, like on the PC.)
    private func handleEnded() async {
        if askStillWatching || lookingForMore { return }
        guard upNext != nil, settings.autoPlayNext else { hasFinished = true; return }
        if upNextCountdown == nil, settings.stillWatchingAfter > 0, autoplayStreak >= settings.stillWatchingAfter {
            askStillWatching = true
            pause()
            return
        }
        await playNext(auto: true)
    }

    private func beginCreditsCountdown(from start: Double) {
        if settings.stillWatchingAfter > 0 && autoplayStreak >= settings.stillWatchingAfter {
            askStillWatching = true
            pause()
            return
        }
        countdownTask?.cancel()
        countdownUntilEnd = false
        creditsCountdownFrom = start
        upNextCountdown = min(settings.nextUpCountdown, secondsToEnd)
        countdownTask = Task { [weak self] in
            while let self, let left = self.upNextCountdown, left > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                if self.player.isPaused { continue }   // paused: it waits with you
                // Short credits: never more than what's left of the episode.
                self.upNextCountdown = max(0, min(left - 1, self.secondsToEnd))
            }
            // Cleared without a cancel (a new file opened): not a finished countdown.
            guard let self, !Task.isCancelled, self.upNextCountdown != nil, !self.opening else { return }
            if self.secondsToEnd <= 1 { return }   // the end of the file starts it (handleEnded)
            // In a task of its own: playNext cancels this one, and everything it asks the server for went with it.
            // The next episode never opened, and the one after it was offered at the end instead.
            Task { await self.playNext(auto: true) }
        }
    }

    func cancelCountdown() {
        clearCountdown()
        countdownDismissed = true   // the credits play on; the next episode starts at the end (handleEnded)
    }

    func confirmStillWatching() {
        askStillWatching = false
        autoplayStreak = 0
        Task { await playNext(auto: false) }
    }

    func playNext(auto: Bool) async {
        clearCountdown()
        guard let next = queue.first else { return }
        autoplayStreak = auto ? autoplayStreak + 1 : 0
        endSession()
        queue.removeFirst()
        request.audioIndex = nil
        request.subtitleIndex = nil
        request.mediaSourceId = nil
        restoreTracks = nil   // mpv track numbers of the file before (a renderer switch that never finished)
        triedMetal = false
        triedTranscode = false
        await open(next, start: 0, fallback: false)
    }

    /// The episode before this one (for the previous button), and more episodes ahead when the
    /// queue has run out (it reaches 50 episodes ahead, which long series outlast with autoplay).
    private func findNeighbours(of episode: BaseItem, generation: Int) {
        guard let sid = episode.seriesId else { return }
        lookingForMore = queue.isEmpty
        Task { [weak self, client] in
            defer { if let self, self.loadGeneration == generation { self.lookingForMore = false } }
            var around = (try? await client.episodes(seriesId: sid, adjacentTo: episode.id)) ?? []
            var i = around.firstIndex(where: { $0.id == episode.id })
            // The neighbour is a missing (virtual) episode: look further back in the whole list.
            if i == nil || (i! > 0 && around[i! - 1].locationType == "Virtual") {
                around = (try? await client.episodes(seriesId: sid)) ?? []
                i = around.firstIndex(where: { $0.id == episode.id })
            }
            guard let self, self.loadGeneration == generation, let i else { return }
            self.previousEpisode = around[..<i].last { $0.locationType != "Virtual" && $0.id != episode.id }
            if self.queue.isEmpty {
                let more = await self.model.episodesAfter(episode)
                guard self.loadGeneration == generation, self.queue.isEmpty, !more.isEmpty else { return }
                self.queue = more
                self.upNext = more.first
            }
        }
    }

    func playPrevious() async {
        guard let previous = previousEpisode else { return }
        clearCountdown()
        endSession()
        queue.insert(item, at: 0)
        request.audioIndex = nil
        request.subtitleIndex = nil
        request.mediaSourceId = nil
        restoreTracks = nil
        triedMetal = false
        triedTranscode = false
        await open(previous, start: 0, fallback: false)
    }

    /// Another episode chosen from the Episodes panel (the player stays open).
    func switchTo(_ episode: BaseItem) async {
        // The queue first: until the new file opens, this one keeps playing and reporting.
        let after = await model.episodesAfter(episode)
        guard !stopped else { return }
        clearCountdown()
        endSession()
        queue = after
        request.audioIndex = nil
        request.subtitleIndex = nil
        request.mediaSourceId = nil
        restoreTracks = nil
        triedMetal = false
        triedTranscode = false
        autoplayStreak = 0
        await open(episode, start: nil, fallback: false)
    }

    // MARK: Retry / stop

    func retry() async {
        triedMetal = false
        triedTranscode = false
        endSession(failed: true)
        await open(item, start: currentSeconds > 1 ? currentSeconds : openedAt, fallback: false)
    }

    func retryWithConversion() async {
        triedTranscode = true
        endSession(failed: true)
        await open(item, start: currentSeconds > 1 ? currentSeconds : openedAt, fallback: true)
    }

    /// Closing: the player stops at once and the screen can close; telling the server (which can
    /// take up to the request timeout on a slow connection) happens in the background, and the
    /// app's shelves refresh once the server has the final position.
    func stop() async {
        guard !stopped else { return }
        stopped = true
        loadGeneration &+= 1   // late answers (subtitles, segments, an open in progress) are dropped
        ticker?.cancel()
        countdownTask?.cancel()
        let finished = sessionEnd()
        player.stop()
        clearNowPlaying()
        if let routeObserver { NotificationCenter.default.removeObserver(routeObserver) }
        routeObserver = nil
        interruptionObservers.forEach { NotificationCenter.default.removeObserver($0) }
        interruptionObservers = []
        try? FileManager.default.removeItem(at: Self.subtitleDirectory)
        let ids = playedIds
        Task { [model = self.model] in
            await finished()
            model.playbackEnded(itemIds: ids)
        }
    }

    /// Tells the server this play session is over (stop report, the server's conversion, a live
    /// TV tuner) before another one starts: a renderer switch, a fallback, next / previous episode.
    /// Without it the dashboard kept ghost sessions and the server went on converting the old file.
    private func endSession(failed: Bool = false) {
        let finished = sessionEnd(failed: failed)
        Task { await finished() }
    }

    private func sessionEnd(failed: Bool = false) -> @Sendable () async -> Void {
        // The server never got this far (the file failed before it was asked), or it was ended already.
        guard playSessionId != nil else { return {} }
        let final = report(failed: failed)
        let client = client
        let transcoding = method == .transcode ? playSessionId : nil
        endAirPlayStream()
        let live = source?.liveStreamId
        playSessionId = nil
        return {
            await client.reportStopped(final)
            if let transcoding { await client.stopEncoding(playSessionId: transcoding) }
            if let live { await client.closeLiveStream(live) }
        }
    }

    private func reportProgressInBackground() {
        let r = report()
        let client = client
        Task { await client.reportProgress(r) }
    }

    // MARK: Reporting

    private func report(failed: Bool = false) -> JellyfinClient.PlaybackReport {
        // Until the file's tracks are chosen, what will be chosen: the server remembers what it's told
        // here, and "subtitles off" while opening stayed with the episode.
        let audioIdx = didApplyTracks ? player.audioTracks.first(where: \.isSelected).flatMap { stream(for: $0)?.index } : startTracks.audio
        let subIdx = didApplyTracks && pendingSubtitleSelection == nil
            ? player.selectedSubtitle().flatMap { stream(for: $0)?.index } ?? -1 : wantedSubtitleIndex
        return JellyfinClient.PlaybackReport(
            itemId: item.id,
            mediaSourceId: source?.id,
            playSessionId: playSessionId,
            positionTicks: Fmt.ticks(hasPlayed ? currentSeconds : openedAt),
            isPaused: player.isPaused,
            isMuted: player.isMuted,
            playMethod: method.rawValue,
            audioStreamIndex: audioIdx,
            subtitleStreamIndex: subIdx,
            canSeek: player.isSeekable,
            playbackRate: player.playbackRate,
            failed: failed ? true : nil,
            liveStreamId: source?.liveStreamId
        )
    }

    // MARK: Lock screen / Control Center

    private func installRemoteCommands() {
        guard !remoteCommandsInstalled else { return }
        remoteCommandsInstalled = true
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in self?.play(); return .success }
        center.pauseCommand.addTarget { [weak self] _ in self?.pause(); return .success }
        center.togglePlayPauseCommand.addTarget { [weak self] _ in self?.togglePlay(); return .success }
        center.skipForwardCommand.preferredIntervals = [NSNumber(value: settings.jumpForward)]
        center.skipBackwardCommand.preferredIntervals = [NSNumber(value: settings.jumpBackward)]
        center.skipForwardCommand.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            self.jump(Double(self.settings.jumpForward)); return .success
        }
        center.skipBackwardCommand.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            self.jump(-Double(self.settings.jumpBackward)); return .success
        }
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seek(to: e.positionTime); return .success
        }
        center.nextTrackCommand.addTarget { [weak self] _ in
            guard let self, self.upNext != nil else { return .noSuchContent }
            Task { await self.playNext(auto: false) }; return .success
        }
    }

    private func updateNowPlaying() {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: item.displayName,
            MPMediaItemPropertyPlaybackDuration: durationSeconds,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentSeconds,
            MPNowPlayingInfoPropertyPlaybackRate: player.isPaused ? 0.0 : player.playbackRate,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.video.rawValue,
        ]
        if let series = item.seriesName { info[MPMediaItemPropertyArtist] = series }
        if let label = item.episodeLabel { info[MPMediaItemPropertyAlbumTitle] = label }
        if let art = nowPlayingArtwork { info[MPMediaItemPropertyArtwork] = art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        // Asked for once per file (not on every update while it downloads, nor again after a failure).
        if nowPlayingArtwork == nil, artworkItemId != item.id, let url = client.landscapeURL(item, width: 600) {
            let itemId = item.id
            artworkItemId = itemId
            Task { [weak self] in
                guard let (data, _) = try? await URLSession.shared.data(from: url), let image = UIImage(data: data) else { return }
                // A picture for an episode that's no longer playing is dropped.
                guard let self, !self.stopped, self.item.id == itemId else { return }
                let art = Self.artwork(image)
                self.nowPlayingArtwork = art
                MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork] = art
            }
        }
    }

    /// The system asks for the picture on its own queue, so the handler mustn't be tied to the main actor.
    nonisolated private static func artwork(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { _ in image }
    }

    @ObservationIgnored private var nowPlayingArtwork: MPMediaItemArtwork?
    @ObservationIgnored private var artworkItemId: String?

    private func clearNowPlaying() {
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        let center = MPRemoteCommandCenter.shared()
        for cmd in [center.playCommand, center.pauseCommand, center.togglePlayPauseCommand, center.skipForwardCommand,
                    center.skipBackwardCommand, center.changePlaybackPositionCommand, center.nextTrackCommand] as [MPRemoteCommand] {
            cmd.removeTarget(nil)
        }
    }
}

// MARK: - Trickplay thumbnails

/// Server-generated preview thumbnails (Jellyfin trickplay tiles), cut out of the tile sheets.
@MainActor
final class TrickplayProvider {
    let info: TrickplayInfo
    private let client: JellyfinClient
    private let itemId: String
    private let sourceId: String
    /// The few most recent tile sheets (each is a large decoded image: keeping every sheet of a
    /// long film used 100–200 MB), and sheets that failed (not asked for again on every redraw).
    private var sheets: [Int: UIImage] = [:]
    private var recent: [Int] = []
    private var loading: Set<Int> = []
    private var failed: Set<Int> = []
    private let keep = 4

    init(client: JellyfinClient, itemId: String, sourceId: String, info: TrickplayInfo) {
        self.client = client
        self.itemId = itemId
        self.sourceId = sourceId
        self.info = info
    }

    var aspect: CGFloat { info.height > 0 ? CGFloat(info.width) / CGFloat(info.height) : 16 / 9 }

    /// The thumbnail for a time, or nil while its sheet downloads (the next call has it).
    func thumbnail(at seconds: Double) -> UIImage? {
        guard info.interval > 0 else { return nil }
        let perSheet = max(1, info.tileWidth * info.tileHeight)
        let index = min(max(0, Int(seconds * 1000) / info.interval), max(0, info.thumbnailCount - 1))
        let sheet = index / perSheet
        guard let image = sheets[sheet], let cg = image.cgImage else {
            load(sheet)
            return nil
        }
        if recent.last != sheet { recent.removeAll { $0 == sheet }; recent.append(sheet) }
        let within = index % perSheet
        let x = (within % info.tileWidth) * info.width
        let y = (within / info.tileWidth) * info.height
        let scale = CGFloat(cg.width) / CGFloat(info.tileWidth * info.width)
        let rect = CGRect(x: CGFloat(x) * scale, y: CGFloat(y) * scale, width: CGFloat(info.width) * scale, height: CGFloat(info.height) * scale)
        guard let crop = cg.cropping(to: rect) else { return nil }
        return UIImage(cgImage: crop)
    }

    private func load(_ sheet: Int) {
        guard !loading.contains(sheet), !failed.contains(sheet), let url = client.trickplayTileURL(itemId: itemId, mediaSourceId: sourceId, width: info.width, index: sheet) else { return }
        loading.insert(sheet)
        var request = URLRequest(url: url)
        request.setValue(client.authorizationHeader, forHTTPHeaderField: "Authorization")
        Task { [weak self] in
            guard let self else { return }
            if let (data, response) = try? await URLSession.shared.data(for: request),
               ((response as? HTTPURLResponse)?.statusCode ?? 200) < 400, let image = UIImage(data: data) {
                self.sheets[sheet] = image
                self.recent.removeAll { $0 == sheet }
                self.recent.append(sheet)
                while self.recent.count > self.keep { self.sheets[self.recent.removeFirst()] = nil }
            } else {
                self.failed.insert(sheet)
            }
            self.loading.remove(sheet)
        }
    }
}

private extension Array {
    func ifEmpty(_ other: @autoclosure () -> [Element]) -> [Element] { isEmpty ? other() : self }
}
