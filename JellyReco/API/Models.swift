import Foundation

// Jellyfin's JSON uses PascalCase ("ImageTags"); the coders map it to Swift's camelCase.

enum JSONCoding {
    static let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.keyDecodingStrategy = .custom { keys in
            let last = keys.last!.stringValue
            return AnyKey(lowerFirst(last))
        }
        d.dateDecodingStrategy = .custom { decoder in
            let c = try decoder.singleValueContainer()
            // An odd date must never break a whole page: unknown formats become "long ago".
            guard let s = try? c.decode(String.self) else { return .distantPast }
            return parseDate(s) ?? .distantPast
        }
        return d
    }()

    static let encoder: JSONEncoder = {
        let e = JSONEncoder()
        e.keyEncodingStrategy = .custom { keys in
            AnyKey(upperFirst(keys.last!.stringValue))
        }
        e.dateEncodingStrategy = .custom { date, encoder in
            var c = encoder.singleValueContainer()
            try c.encode(isoFormatter.string(from: date))
        }
        return e
    }()

    private static let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private static let isoPlain: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    static func parseDate(_ raw: String) -> Date? {
        // Jellyfin sends 7 fractional digits ("2026-10-30T18:00:00.0000000Z"); trim to 3.
        var s = raw
        if let dot = s.firstIndex(of: ".") {
            let afterDot = s.index(after: dot)
            var end = afterDot
            while end < s.endIndex, s[end].isNumber { end = s.index(after: end) }
            let digits = s[afterDot..<end]
            let trimmed = String(digits.prefix(3)).padding(toLength: 3, withPad: "0", startingAt: 0)
            s.replaceSubrange(afterDot..<end, with: trimmed)
        }
        if !s.hasSuffix("Z") && !s.contains("+") && s.count >= 19 && s.dropFirst(10).firstIndex(of: "-") == nil {
            s += "Z"
        }
        return isoFormatter.date(from: s) ?? isoPlain.date(from: s)
    }

    private static func lowerFirst(_ s: String) -> String {
        guard let first = s.first else { return s }
        // "ImageTags" → "imageTags", "Id" → "id".
        return first.lowercased() + s.dropFirst()
    }

    private static func upperFirst(_ s: String) -> String {
        guard let first = s.first else { return s }
        return first.uppercased() + s.dropFirst()
    }

    struct AnyKey: CodingKey {
        var stringValue: String
        var intValue: Int?
        init(_ s: String) { stringValue = s }
        init?(stringValue: String) { self.stringValue = stringValue }
        init?(intValue: Int) { self.intValue = intValue; stringValue = "\(intValue)" }
    }
}

// MARK: - Server & auth

struct PublicSystemInfo: Codable, Hashable {
    var localAddress: String?
    var serverName: String?
    var version: String?
    var productName: String?
    var id: String?
    var startupWizardCompleted: Bool?
}

struct SystemInfo: Codable, Hashable {
    var serverName: String?
    var version: String?
    var id: String?
    var operatingSystem: String?
    var operatingSystemDisplayName: String?
    var hasPendingRestart: Bool?
    var hasUpdateAvailable: Bool?
    var canSelfRestart: Bool?
    var localAddress: String?
    var webSocketPortNumber: Int?
    var programDataPath: String?
    var logPath: String?
    var cachePath: String?
    var transcodingTempPath: String?
    var systemArchitecture: String?
}

struct UserDto: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var serverId: String?
    var primaryImageTag: String?
    var hasPassword: Bool?
    var hasConfiguredPassword: Bool?
    var enableAutoLogin: Bool?
    var lastLoginDate: Date?
    var lastActivityDate: Date?
    var policy: UserPolicy?
    var configuration: UserConfiguration?
}

struct UserPolicy: Codable, Hashable {
    var isAdministrator: Bool?
    var isHidden: Bool?
    var isDisabled: Bool?
    var enableCollectionManagement: Bool?
    var enableSubtitleManagement: Bool?
    var enableLyricManagement: Bool?
    var enableRemoteControlOfOtherUsers: Bool?
    var enableSharedDeviceControl: Bool?
    var enableRemoteAccess: Bool?
    var enableLiveTvManagement: Bool?
    var enableLiveTvAccess: Bool?
    var enableMediaPlayback: Bool?
    var enableAudioPlaybackTranscoding: Bool?
    var enableVideoPlaybackTranscoding: Bool?
    var enablePlaybackRemuxing: Bool?
    var forceRemoteSourceTranscoding: Bool?
    var enableContentDeletion: Bool?
    var enableContentDownloading: Bool?
    var enableSyncTranscoding: Bool?
    var enableMediaConversion: Bool?
    var enableAllDevices: Bool?
    var enableAllChannels: Bool?
    var enableAllFolders: Bool?
    var enabledFolders: [String]?
    var enablePublicSharing: Bool?
    var invalidLoginAttemptCount: Int?
    var loginAttemptsBeforeLockout: Int?
    var maxActiveSessions: Int?
    var remoteClientBitrateLimit: Int?
    var maxParentalRating: Int?
    var blockedTags: [String]?
    var allowedTags: [String]?
    var blockUnratedItems: [String]?
    var authenticationProviderId: String?
    var passwordResetProviderId: String?
    var syncPlayAccess: String?
}

struct UserConfiguration: Codable, Hashable {
    var audioLanguagePreference: String?
    var playDefaultAudioTrack: Bool?
    var subtitleLanguagePreference: String?
    var displayMissingEpisodes: Bool?
    var subtitleMode: String?
    var enableNextEpisodeAutoPlay: Bool?
    var rememberAudioSelections: Bool?
    var rememberSubtitleSelections: Bool?
    var hidePlayedInLatest: Bool?
    /// Libraries hidden from the home screen's "Recently added" rows (Jellyfin → Home settings).
    var latestItemsExcludes: [String]?
    /// Libraries hidden from My Media (the server already leaves them out of /UserViews).
    var myMediaExcludes: [String]?
    /// Library order set in Jellyfin.
    var orderedViews: [String]?
    var groupedFolders: [String]?
    var displayCollectionsView: Bool?
}

struct AuthenticationResult: Codable {
    var user: UserDto?
    var accessToken: String?
    var serverId: String?
}

struct QuickConnectResult: Codable {
    var authenticated: Bool?
    var secret: String?
    var code: String?
}

// MARK: - Items

struct QueryResult<T: Codable>: Codable {
    var items: [T]?
    var totalRecordCount: Int?
    var startIndex: Int?
}

enum ItemKind: String, Codable, CaseIterable {
    case movie = "Movie", series = "Series", season = "Season", episode = "Episode"
    case boxSet = "BoxSet", collectionFolder = "CollectionFolder", folder = "Folder", userView = "UserView"
    case person = "Person", musicAlbum = "MusicAlbum", musicArtist = "MusicArtist", audio = "Audio"
    case video = "Video", trailer = "Trailer", tvChannel = "TvChannel", program = "Program"
    case playlist = "Playlist", photo = "Photo", photoAlbum = "PhotoAlbum", musicVideo = "MusicVideo"
    case recording = "Recording", genre = "Genre", studio = "Studio"
    case unknown

    init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
        self = ItemKind(rawValue: raw) ?? .unknown
    }

    var isPlayableVideo: Bool {
        [.movie, .episode, .video, .trailer, .musicVideo, .tvChannel, .program, .recording].contains(self)
    }
}

struct UserItemData: Codable, Hashable {
    var playbackPositionTicks: Int64?
    var playCount: Int?
    var isFavorite: Bool?
    var likes: Bool?
    var played: Bool?
    var playedPercentage: Double?
    var unplayedItemCount: Int?
    var lastPlayedDate: Date?
    var rating: Double?
}

struct NameIdPair: Codable, Hashable {
    var name: String?
    var id: String?
}

struct PersonInfo: Codable, Hashable, Identifiable {
    var name: String?
    var id: String
    var role: String?
    var type: String?
    var primaryImageTag: String?
}

struct ChapterInfo: Codable, Hashable {
    var startPositionTicks: Int64
    var name: String?
    var imageTag: String?
}

struct ExternalUrl: Codable, Hashable {
    var name: String?
    var url: String?
}

struct MediaUrl: Codable, Hashable {
    var url: String?
    var name: String?
}

struct TrickplayInfo: Codable, Hashable {
    private var _width: Int?
    private var _height: Int?
    private var _tileWidth: Int?
    private var _tileHeight: Int?
    private var _thumbnailCount: Int?
    private var _interval: Int?
    var bandwidth: Int?

    enum CodingKeys: String, CodingKey {
        case _width = "width", _height = "height", _tileWidth = "tileWidth", _tileHeight = "tileHeight"
        case _thumbnailCount = "thumbnailCount", _interval = "interval", bandwidth
    }

    var width: Int { _width ?? 320 }
    var height: Int { _height ?? 180 }
    var tileWidth: Int { max(1, _tileWidth ?? 10) }
    var tileHeight: Int { max(1, _tileHeight ?? 10) }
    var thumbnailCount: Int { _thumbnailCount ?? 0 }
    var interval: Int { _interval ?? 10_000 }
}

struct BaseItem: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var originalTitle: String?
    var serverId: String?
    var type: ItemKind?
    var mediaType: String?
    var collectionType: String?
    var isFolder: Bool?
    var parentId: String?

    var overview: String?
    var taglines: [String]?
    var genres: [String]?
    var tags: [String]?
    var studios: [NameIdPair]?
    var genreItems: [NameIdPair]?
    var people: [PersonInfo]?
    var productionYear: Int?
    var premiereDate: Date?
    var endDate: Date?
    var dateCreated: Date?
    var officialRating: String?
    var customRating: String?
    var communityRating: Double?
    var criticRating: Double?
    var runTimeTicks: Int64?
    var status: String?
    var airDays: [String]?
    var airTime: String?
    var productionLocations: [String]?
    var externalUrls: [ExternalUrl]?
    var remoteTrailers: [MediaUrl]?
    var localTrailerCount: Int?
    var providerIds: [String: String]?

    var seriesId: String?
    var seriesName: String?
    /// A series' episode order on the server (aired, dvd, absolute, …).
    var displayOrder: String?
    var seasonId: String?
    var seasonName: String?
    var indexNumber: Int?
    var indexNumberEnd: Int?
    var parentIndexNumber: Int?
    var childCount: Int?
    var recursiveItemCount: Int?
    var episodeCount: Int?

    var imageTags: [String: String]?
    var backdropImageTags: [String]?
    var primaryImageAspectRatio: Double?
    var parentBackdropItemId: String?
    var parentBackdropImageTags: [String]?
    var parentThumbItemId: String?
    var parentThumbImageTag: String?
    var parentLogoItemId: String?
    var parentLogoImageTag: String?
    var seriesPrimaryImageTag: String?
    var seriesThumbImageTag: String?
    var imageBlurHashes: [String: [String: String]]?

    var userData: UserItemData?
    var mediaSources: [MediaSourceInfo]?
    var mediaStreams: [MediaStream]?
    var chapters: [ChapterInfo]?
    var trickplay: [String: [String: TrickplayInfo]]?
    var container: String?
    var path: String?
    var width: Int?
    var height: Int?
    var video3DFormat: String?
    var locationType: String?

    // Live TV
    var channelId: String?
    var channelName: String?
    var channelNumber: String?
    var startDate: Date?
    var currentProgram: CurrentProgram?

    final class CurrentProgram: Codable, Hashable {
        var id: String?
        var name: String?
        var startDate: Date?
        var endDate: Date?
        static func == (a: CurrentProgram, b: CurrentProgram) -> Bool { a.id == b.id }
        func hash(into h: inout Hasher) { h.combine(id) }
    }

    // MARK: Convenience

    var kind: ItemKind { type ?? .unknown }
    /// Jellyfin's "Specials" season (season 0), which it lists first.
    var isSpecialsSeason: Bool { kind == .season && indexNumber == 0 }
    /// An episode in season 0 (a special, OP/ED, recap…).
    var isSpecialEpisode: Bool { kind == .episode && parentIndexNumber == 0 }
    var displayName: String { name ?? "Untitled" }
    var isPlayed: Bool { userData?.played ?? false }
    var isFavorite: Bool { userData?.isFavorite ?? false }
    var resumeTicks: Int64 { userData?.playbackPositionTicks ?? 0 }
    var progress: Double? {
        guard let p = userData?.playedPercentage, p > 0, p < 100 else { return nil }
        return p / 100
    }
    var runtimeSeconds: Double? { runTimeTicks.map { Double($0) / 10_000_000 } }

    var episodeLabel: String? {
        guard kind == .episode else { return nil }
        var parts: [String] = []
        if let s = parentIndexNumber { parts.append("S\(s)") }
        if let e = indexNumber {
            if let end = indexNumberEnd, end != e { parts.append("E\(e)-\(end)") } else { parts.append("E\(e)") }
        }
        return parts.isEmpty ? nil : parts.joined()
    }

    /// PG, 13+, 17+ or 18+: the only way the app shows an age rating.
    var ageLabel: String? { officialRating.flatMap(TMDBCertification.bucket) }

    /// The age rating isn't in it: that's a bubble wherever this line is shown.
    var subtitleLine: String {
        var parts: [String] = []
        switch kind {
        case .episode:
            if let label = episodeLabel { parts.append(label) }
            if let series = seriesName { parts.append(series) }
        case .series:
            if let y = productionYear {
                if status == "Ended", let end = endDate.map({ Calendar.current.component(.year, from: $0) }), end != y {
                    parts.append("\(y)–\(end)")
                } else if status == "Continuing" {
                    parts.append("\(y)–present")
                } else {
                    parts.append("\(y)")
                }
            }
        default:
            if let y = productionYear { parts.append("\(y)") }
        }
        if kind != .series, let rt = runtimeSeconds, rt > 0 { parts.append(Fmt.runtime(rt)) }
        return parts.joined(separator: " · ")
    }

    var plainOverview: String {
        (overview ?? "")
            .replacingOccurrences(of: "<br>", with: "\n")
            .replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// The best item to read cover art from (an episode can fall back to its series poster).
    var primaryTag: String? { imageTag("Primary") }

    /// JSONDecoder applies the key strategy to dictionary keys too, so "Primary" may arrive as
    /// "primary": look up both spellings.
    func imageTag(_ type: String) -> String? {
        guard let tags = imageTags else { return nil }
        return tags[type] ?? tags[type.prefix(1).lowercased() + type.dropFirst()]
    }
}

// MARK: - Media sources & streams

struct MediaSourceInfo: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var path: String?
    var `protocol`: String?
    var container: String?
    var size: Int64?
    var bitrate: Int?
    var runTimeTicks: Int64?
    var isRemote: Bool?
    var supportsDirectPlay: Bool?
    var supportsDirectStream: Bool?
    var supportsTranscoding: Bool?
    var transcodingUrl: String?
    var transcodingSubProtocol: String?
    var transcodingContainer: String?
    var directStreamUrl: String?
    var defaultAudioStreamIndex: Int?
    var defaultSubtitleStreamIndex: Int?
    var mediaStreams: [MediaStream]?
    var videoType: String?
    var eTag: String?
    var liveStreamId: String?
    var requiresOpening: Bool?
    var isInfiniteStream: Bool?
    var transcodeReasons: [String]?
}

struct MediaStream: Codable, Hashable {
    var type: String?            // Video, Audio, Subtitle, EmbeddedImage, Data, Lyric
    var index: Int
    var codec: String?
    var codecTag: String?
    var profile: String?
    var level: Double?
    var language: String?
    var title: String?
    var displayTitle: String?
    var isDefault: Bool?
    var isForced: Bool?
    var isHearingImpaired: Bool?
    var isExternal: Bool?
    var isTextSubtitleStream: Bool?
    var supportsExternalStream: Bool?
    var deliveryMethod: String?  // Encode, Embed, External, Hls, Drop
    var deliveryUrl: String?
    var path: String?
    var channels: Int?
    var channelLayout: String?
    var sampleRate: Int?
    var bitRate: Int?
    var bitDepth: Int?
    var width: Int?
    var height: Int?
    var averageFrameRate: Double?
    var realFrameRate: Double?
    var aspectRatio: String?
    var pixelFormat: String?
    var colorSpace: String?
    var colorTransfer: String?
    var colorPrimaries: String?
    var videoRange: String?        // SDR, HDR
    var videoRangeType: String?    // SDR, HDR10, HDR10Plus, HLG, DOVI, DOVIWithHDR10 …
    var videoDoViTitle: String?
    var isInterlaced: Bool?
    var isAVC: Bool?

    var isVideo: Bool { type == "Video" }
    var isAudio: Bool { type == "Audio" }
    var isSubtitle: Bool { type == "Subtitle" }

    var label: String {
        if let d = displayTitle, !d.isEmpty { return d }
        var parts: [String] = []
        if let l = language { parts.append(Locale.current.localizedString(forLanguageCode: l) ?? l) }
        if let c = codec { parts.append(c.uppercased()) }
        if let t = title { parts.append(t) }
        return parts.isEmpty ? "Track \(index)" : parts.joined(separator: " · ")
    }

    var languageName: String? {
        language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }
    }
}

struct PlaybackInfoResponse: Codable {
    var mediaSources: [MediaSourceInfo]?
    var playSessionId: String?
    var errorCode: String?
}

struct MediaSegment: Codable, Hashable, Identifiable {
    var id: String
    var itemId: String?
    var type: String          // Unknown, Commercial, Preview, Recap, Outro, Intro
    var startTicks: Int64
    var endTicks: Int64
}

// MARK: - Per-user app storage on the server

/// Jellyfin's per-user, per-client display preferences: JellyReco keeps My List here.
struct DisplayPreferencesDto: Codable {
    var id: String?
    var viewType: String?
    var sortBy: String?
    var indexBy: String?
    var rememberIndexing: Bool?
    var primaryImageHeight: Int?
    var primaryImageWidth: Int?
    var customPrefs: [String: String?]?
    var scrollDirection: String?
    var showBackdrop: Bool?
    var rememberSorting: Bool?
    var sortOrder: String?
    var showSidebar: Bool?
    var client: String?
}

// MARK: - Filters

struct QueryFiltersLegacy: Codable {
    var genres: [String]?
    var tags: [String]?
    var officialRatings: [String]?
    var years: [Int]?
}

// MARK: - Admin

struct SessionInfo: Codable, Hashable, Identifiable {
    var id: String
    var userId: String?
    var userName: String?
    var client: String?
    var deviceName: String?
    var deviceId: String?
    var applicationVersion: String?
    var remoteEndPoint: String?
    var lastActivityDate: Date?
    var lastPlaybackCheckIn: Date?
    var isActive: Bool?
    var supportsRemoteControl: Bool?
    var supportsMediaControl: Bool?
    var nowPlayingItem: BaseItem?
    var playState: PlayerStateInfo?
    var transcodingInfo: TranscodingInfo?
    var playableMediaTypes: [String]?
}

struct PlayerStateInfo: Codable, Hashable {
    var positionTicks: Int64?
    var canSeek: Bool?
    var isPaused: Bool?
    var isMuted: Bool?
    var volumeLevel: Int?
    var audioStreamIndex: Int?
    var subtitleStreamIndex: Int?
    var mediaSourceId: String?
    var playMethod: String?
    var repeatMode: String?
}

struct TranscodingInfo: Codable, Hashable {
    var audioCodec: String?
    var videoCodec: String?
    var container: String?
    var isVideoDirect: Bool?
    var isAudioDirect: Bool?
    var bitrate: Int?
    var framerate: Double?
    var completionPercentage: Double?
    var width: Int?
    var height: Int?
    var audioChannels: Int?
    var hardwareAccelerationType: String?
    var transcodeReasons: [String]?
}

struct TaskInfo: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var state: String?           // Idle, Cancelling, Running
    var currentProgressPercentage: Double?
    var lastExecutionResult: TaskResult?
    var triggers: [TaskTrigger]?
    var description: String?
    var category: String?
    var isHidden: Bool?
    var key: String?
}

struct TaskResult: Codable, Hashable {
    var startTimeUtc: Date?
    var endTimeUtc: Date?
    var status: String?          // Completed, Failed, Cancelled, Aborted
    var name: String?
    var errorMessage: String?
}

struct TaskTrigger: Codable, Hashable {
    var type: String             // DailyTrigger, WeeklyTrigger, IntervalTrigger, StartupTrigger
    var timeOfDayTicks: Int64?
    var intervalTicks: Int64?
    var dayOfWeek: String?
    var maxRuntimeTicks: Int64?
}

struct DeviceInfoDto: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var customName: String?
    var appName: String?
    var appVersion: String?
    var lastUserName: String?
    var lastUserId: String?
    var dateLastActivity: Date?
}

struct AuthKey: Codable, Hashable, Identifiable {
    var id: Int?
    var accessToken: String
    var appName: String?
    var dateCreated: Date?
    var dateLastActivity: Date?
    var deviceName: String?
    var userName: String?
}

struct LogFile: Codable, Hashable, Identifiable {
    var id: String { name }
    var name: String
    var size: Int64?
    var dateCreated: Date?
    var dateModified: Date?
}

struct ActivityLogEntry: Codable, Hashable, Identifiable {
    var id: Int64
    var name: String?
    var overview: String?
    var shortOverview: String?
    var type: String?
    var itemId: String?
    var date: Date?
    var userId: String?
    var severity: String?
}

struct VirtualFolderInfo: Codable, Hashable, Identifiable {
    /// Stable (a random fallback gave the row a new identity on every read, so lists redrew it).
    var id: String { itemId ?? name ?? (locations ?? []).joined(separator: "|") }
    var name: String?
    var locations: [String]?
    var collectionType: String?
    var itemId: String?
    var refreshProgress: Double?
    var refreshStatus: String?
}

struct PluginInfo: Codable, Hashable, Identifiable {
    var id: String
    var name: String?
    var version: String?
    var description: String?
    var status: String?
    var canUninstall: Bool?
    var hasImage: Bool?
    /// An update waiting for the restart is listed next to the version it replaces, with the same id.
    var versionId: String { "\(id)|\(version ?? "")" }
}

enum Fmt {
    /// The time of day of a schedule: "00:30".
    static func timeOfDay(_ ticks: Int64?) -> String {
        let minutes = Int(seconds(ticks ?? 0)) / 60
        return String(format: "%02d:%02d", minutes / 60, minutes % 60)
    }

    static func runtime(_ seconds: Double) -> String {
        let total = Int(seconds.rounded())
        let h = total / 3600, m = (total % 3600) / 60
        if h > 0 { return m > 0 ? "\(h)h \(m)m" : "\(h)h" }
        return "\(max(m, 1))m"
    }

    static func clock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0 else { return "--:--" }
        let total = Int(seconds)
        let h = total / 3600, m = (total % 3600) / 60, s = total % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }

    static func bytes(_ value: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: value, countStyle: .file)
    }

    static func bitrate(_ bps: Int) -> String {
        if bps >= 1_000_000 { return String(format: "%.1f Mbps", Double(bps) / 1_000_000) }
        return "\(bps / 1000) kbps"
    }

    static func ticks(_ seconds: Double) -> Int64 { Int64(seconds * 10_000_000) }
    static func seconds(_ ticks: Int64) -> Double { Double(ticks) / 10_000_000 }

    static func rating(_ value: Double?) -> String? {
        guard let value, value > 0 else { return nil }
        return String(format: "%.1f", value)
    }
}

extension Array where Element == BaseItem {
    /// Seasons with Specials moved to the end (Jellyfin sorts it first, as season 0).
    func specialsLast() -> [BaseItem] { filter { !$0.isSpecialsSeason } + filter(\.isSpecialsSeason) }
}
