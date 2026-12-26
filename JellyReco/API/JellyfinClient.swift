import Foundation
import UIKit

enum JellyfinError: LocalizedError {
    case badURL
    case http(Int, String?)
    case notLoggedIn
    case decoding(String)
    case message(String)
    case certificate(String)

    var errorDescription: String? {
        switch self {
        case .badURL: return "That server address doesn't look right."
        case .http(401, _): return "Your session has expired. Sign in again."
        case .http(403, _): return "Your account isn't allowed to do that on this server."
        case .http(404, _): return "Not found on the server."
        case .http(let code, let body):
            if let body, !body.isEmpty, body.count < 300 { return "Server error \(code): \(body)" }
            return "Server error \(code)."
        case .notLoggedIn: return "Not signed in."
        case .decoding(let what): return "Unexpected server response (\(what))."
        case .message(let m), .certificate(let m): return m
        }
    }
}

extension Error {
    /// What's wrong with a server's certificate, in words; nil when that isn't it. As in Jellyfin's own
    /// apps, a certificate has to be one the iPhone trusts: from a public authority, or your own once
    /// it's installed and trusted in Settings.
    func certificateProblem(host: String?) -> String? {
        guard let code = (self as? URLError)?.code else { return nil }
        let host = host ?? "the server"
        switch code {
        case .serverCertificateHasBadDate, .serverCertificateNotYetValid:
            return "The certificate of \(host) has expired or isn't valid yet. It has to be renewed on the server."
        case .serverCertificateUntrusted, .serverCertificateHasUnknownRoot:
            return "Your iPhone doesn't trust the certificate of \(host). If it's your own, install it on the iPhone and turn it on in Settings > General > About > Certificate Trust Settings. It also has to be made for this address."
        default:
            return nil
        }
    }
}

/// Talks to one Jellyfin server as one user. Hand-written on URLSession; routes follow the
/// current Jellyfin API (10.10/10.11: user-scoped routes take `userId` as a query parameter).
final class JellyfinClient: @unchecked Sendable {
    static let clientName = "JellyReco"
    static var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0.0"
    }

    /// One id per install, kept in UserDefaults so the server sees one device.
    static let deviceId: String = {
        let key = "jellyreco.deviceId"
        if let existing = UserDefaults.standard.string(forKey: key) { return existing }
        let id = UUID().uuidString
        UserDefaults.standard.set(id, forKey: key)
        return id
    }()

    static var deviceName: String {
        UIDevice.current.name.isEmpty ? "iPhone" : UIDevice.current.name
    }

    let baseURL: URL
    let token: String?
    let userId: String?

    private var session: URLSession { Self.sharedSession }
    /// One session for every client (each client made its own, never released: every account
    /// switch, address probe and avatar left one behind).
    private static let sharedSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 120
        config.waitsForConnectivity = false
        config.httpMaximumConnectionsPerHost = 6
        return URLSession(configuration: config)
    }()

    init(baseURL: URL, token: String? = nil, userId: String? = nil) {
        self.baseURL = baseURL
        self.token = token
        self.userId = userId
    }

    /// Normalizes what the user typed ("jelly.local:8096" → "http://jelly.local:8096").
    static func normalize(_ text: String) -> URL? {
        var s = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        if !s.lowercased().hasPrefix("http://") && !s.lowercased().hasPrefix("https://") { s = "http://" + s }
        while s.hasSuffix("/") { s.removeLast() }
        if s.lowercased().hasSuffix("/web/index.html") { s = String(s.dropLast("/web/index.html".count)) }
        if s.lowercased().hasSuffix("/web") { s = String(s.dropLast(4)) }
        guard let url = URL(string: s), url.host != nil else { return nil }
        return url
    }

    // MARK: Headers

    var authorizationHeader: String {
        func esc(_ s: String) -> String {
            s.replacingOccurrences(of: "\"", with: "'")
                .addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? s
        }
        var parts = [
            "Client=\"\(Self.clientName)\"",
            "Device=\"\(esc(Self.deviceName))\"",
            "DeviceId=\"\(Self.deviceId)\"",
            "Version=\"\(Self.appVersion)\"",
        ]
        if let token { parts.append("Token=\"\(token)\"") }
        return "MediaBrowser " + parts.joined(separator: ", ")
    }

    // MARK: URL building

    func url(_ path: String, _ query: [String: Any?] = [:]) -> URL? {
        var comps = URLComponents(url: baseURL.appendingPathComponent(path), resolvingAgainstBaseURL: false)
        var items: [URLQueryItem] = []
        for (key, value) in query.sorted(by: { $0.key < $1.key }) {
            guard let value else { continue }
            switch value {
            case let array as [String]:
                guard !array.isEmpty else { continue }
                items.append(URLQueryItem(name: key, value: array.joined(separator: ",")))
            case let b as Bool:
                items.append(URLQueryItem(name: key, value: b ? "true" : "false"))
            default:
                items.append(URLQueryItem(name: key, value: "\(value)"))
            }
        }
        guard var built = comps else { return nil }
        if !items.isEmpty { built.queryItems = items }
        // "+" in values (e.g. search) must be encoded or servers read it as a space.
        let encoded = built.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        built.percentEncodedQuery = encoded
        return built.url
    }

    // MARK: Requests

    @discardableResult
    func send(_ method: String, _ path: String, query: [String: Any?] = [:], body: Data? = nil,
              timeout: TimeInterval? = nil, contentType: String = "application/json") async throws -> Data {
        guard let url = url(path, query) else { throw JellyfinError.badURL }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue(authorizationHeader, forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let timeout { request.timeoutInterval = timeout }
        if let body {
            request.httpBody = body
            request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            if let why = error.certificateProblem(host: url.host) { throw JellyfinError.certificate(why) }
            throw error
        }
        guard let http = response as? HTTPURLResponse else { throw JellyfinError.http(0, nil) }
        guard (200..<300).contains(http.statusCode) else {
            throw JellyfinError.http(http.statusCode, String(data: data, encoding: .utf8))
        }
        return data
    }

    func get<T: Decodable>(_ path: String, _ query: [String: Any?] = [:], as type: T.Type = T.self) async throws -> T {
        let data = try await send("GET", path, query: query)
        return try decode(data)
    }

    func post<T: Decodable>(_ path: String, query: [String: Any?] = [:], json: some Encodable,
                            as type: T.Type = T.self) async throws -> T {
        let body = try JSONCoding.encoder.encode(json)
        let data = try await send("POST", path, query: query, body: body)
        return try decode(data)
    }

    func postVoid<B: Encodable>(_ path: String, query: [String: Any?] = [:], json: B) async throws {
        let body = try JSONCoding.encoder.encode(json)
        try await send("POST", path, query: query, body: body)
    }

    func delete(_ path: String, query: [String: Any?] = [:]) async throws {
        try await send("DELETE", path, query: query)
    }

    struct Empty: Codable {}

    private func decode<T: Decodable>(_ data: Data) throws -> T {
        do {
            return try JSONCoding.decoder.decode(T.self, from: data)
        } catch let DecodingError.keyNotFound(key, ctx) {
            throw JellyfinError.decoding("missing \(key.stringValue) at \(ctx.codingPath.map(\.stringValue).joined(separator: "."))")
        } catch let DecodingError.typeMismatch(_, ctx) {
            throw JellyfinError.decoding("type at \(ctx.codingPath.map(\.stringValue).joined(separator: "."))")
        } catch {
            throw JellyfinError.decoding(String(describing: T.self))
        }
    }

    private func requireUser() throws -> String {
        guard let userId else { throw JellyfinError.notLoggedIn }
        return userId
    }

    // MARK: Server & auth

    func publicInfo() async throws -> PublicSystemInfo {
        try await get("/System/Info/Public")
    }

    func publicUsers() async throws -> [UserDto] {
        try await get("/Users/Public")
    }

    func authenticate(username: String, password: String) async throws -> AuthenticationResult {
        struct Body: Encodable { let username: String; let pw: String }
        return try await post("/Users/AuthenticateByName", json: Body(username: username, pw: password))
    }

    func quickConnectEnabled() async -> Bool {
        (try? await get("/QuickConnect/Enabled", as: Bool.self)) ?? false
    }

    func quickConnectInitiate() async throws -> QuickConnectResult {
        let data = try await send("POST", "/QuickConnect/Initiate")
        return try decode(data)
    }

    func quickConnectState(secret: String) async throws -> QuickConnectResult {
        try await get("/QuickConnect/Connect", ["secret": secret])
    }

    func authenticateQuickConnect(secret: String) async throws -> AuthenticationResult {
        struct Body: Encodable { let secret: String }
        return try await post("/Users/AuthenticateWithQuickConnect", json: Body(secret: secret))
    }

    /// Approve a Quick Connect code shown on another device (signed-in users).
    func authorizeQuickConnect(code: String) async throws {
        try await send("POST", "/QuickConnect/Authorize", query: ["code": code, "userId": userId])
    }

    func logout() async {
        _ = try? await send("POST", "/Sessions/Logout", timeout: 5)
    }

    func me() async throws -> UserDto {
        try await get("/Users/Me")
    }

    /// Changes some of the user's Jellyfin settings (languages, subtitle mode, home exclusions…)
    /// while keeping every other field exactly as the server has it (read → change → write back).
    func updateUserConfiguration(_ changes: [String: Any]) async throws {
        let data = try await send("GET", "/Users/Me")
        guard let me = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let configKey = me.keys.first(where: { $0.caseInsensitiveCompare("Configuration") == .orderedSame }),
              var config = me[configKey] as? [String: Any] else { throw JellyfinError.decoding("user configuration") }
        for (key, value) in changes {
            let existing = config.keys.first { $0.caseInsensitiveCompare(key) == .orderedSame } ?? key
            config[existing] = value
        }
        let body = try JSONSerialization.data(withJSONObject: config)
        try await send("POST", "/Users/Configuration", query: ["userId": try requireUser()], body: body)
    }

    /// Jellyfin web's own user settings ("usersettings" for client "emby"): home screen sections.
    func loadWebUserSettings() async -> [String: String] {
        guard let data = try? await send("GET", "/DisplayPreferences/usersettings", query: ["userId": userId, "client": "emby"]),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return [:] }
        let prefsKey = json.keys.first { $0.caseInsensitiveCompare("CustomPrefs") == .orderedSame } ?? "CustomPrefs"
        let prefs = json[prefsKey] as? [String: Any] ?? [:]
        var out: [String: String] = [:]
        for (k, v) in prefs { if let s = v as? String { out[k.lowercased()] = s } }
        return out
    }

    /// Writes home sections back the way Jellyfin web does (same record, other keys untouched).
    func saveWebUserSettings(_ changes: [String: String]) async throws {
        let data = try await send("GET", "/DisplayPreferences/usersettings", query: ["userId": userId, "client": "emby"])
        guard var json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw JellyfinError.decoding("display preferences") }
        let prefsKey = json.keys.first { $0.caseInsensitiveCompare("CustomPrefs") == .orderedSame } ?? "CustomPrefs"
        var prefs = json[prefsKey] as? [String: Any] ?? [:]
        for (k, v) in changes {
            let existing = prefs.keys.first { $0.caseInsensitiveCompare(k) == .orderedSame } ?? k
            prefs[existing] = v
        }
        json[prefsKey] = prefs
        let body = try JSONSerialization.data(withJSONObject: json)
        try await send("POST", "/DisplayPreferences/usersettings", query: ["userId": userId, "client": "emby"], body: body)
    }

    func recommendedPrograms(limit: Int = 12) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/LiveTv/Programs/Recommended", [
            "userId": try requireUser(), "isAiring": true, "limit": limit, "imageTypeLimit": 1,
            "enableImageTypes": ["Primary", "Thumb", "Backdrop"], "enableTotalRecordCount": false,
            "fields": ["ChannelInfo", "PrimaryImageAspectRatio"],
        ])
        return r.items ?? []
    }

    /// Tell the server what this client can do (needed for remote control and the dashboard).
    func reportCapabilities() async {
        struct Caps: Encodable {
            var playableMediaTypes = ["Video", "Audio"]
            var supportedCommands = ["DisplayMessage", "SetAudioStreamIndex", "SetSubtitleStreamIndex"]
            var supportsMediaControl = false
            var supportsPersistentIdentifier = true
        }
        _ = try? await send("POST", "/Sessions/Capabilities/Full", body: try? JSONCoding.encoder.encode(Caps()))
    }

    // MARK: Fields

    static let listFields = [
        "PrimaryImageAspectRatio", "Overview", "Genres", "Tags", "ProductionYear", "PremiereDate",
        "OfficialRating", "CommunityRating", "RunTimeTicks", "ChildCount", "RecursiveItemCount",
        "SeriesPrimaryImageTag", "ParentId", "Status", "EndDate", "Studios", "DateCreated",
    ]
    static let detailFields = listFields + [
        "People", "Taglines", "ProviderIds", "ExternalUrls", "RemoteTrailers", "MediaSources",
        "MediaStreams", "Chapters", "Trickplay", "OriginalTitle", "AirTime", "ProductionLocations",
        "Path", "LocalTrailerCount", "Width", "Height", "CustomRating", "CriticRating",
    ]

    // MARK: Browsing

    func userViews() async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/UserViews", ["userId": try requireUser()])
        return r.items ?? []
    }

    struct ItemQuery {
        var parentId: String?
        var includeItemTypes: [ItemKind] = []
        var excludeItemTypes: [ItemKind] = []
        var recursive = true
        var sortBy: [String] = ["SortName"]
        var sortOrder = "Ascending"
        var filters: [String] = []          // IsPlayed, IsUnplayed, IsFavorite, IsResumable
        var genres: [String] = []
        var tags: [String] = []
        var years: [Int] = []
        var officialRatings: [String] = []
        var studioIds: [String] = []
        var personIds: [String] = []
        var searchTerm: String?
        var nameStartsWith: String?
        var nameLessThan: String?
        var startIndex = 0
        var limit: Int? = 100
        var fields: [String] = JellyfinClient.listFields
        var ids: [String] = []
        var isMissing: Bool? = false
        var hasOverview: Bool?
        var enableUserData = true
        var imageTypeLimit = 1
        var mediaTypesVideo = false
    }

    func items(_ q: ItemQuery) async throws -> QueryResult<BaseItem> {
        var query: [String: Any?] = [
            "userId": try requireUser(),
            "parentId": q.parentId,
            "includeItemTypes": q.includeItemTypes.map(\.rawValue),
            "excludeItemTypes": q.excludeItemTypes.map(\.rawValue),
            "recursive": q.recursive,
            "sortBy": q.sortBy,
            "sortOrder": q.sortOrder,
            "filters": q.filters,
            "genres": q.genres.isEmpty ? nil : q.genres.joined(separator: "|"),
            "tags": q.tags.isEmpty ? nil : q.tags.joined(separator: "|"),
            "years": q.years.map(String.init),
            "officialRatings": q.officialRatings.isEmpty ? nil : q.officialRatings.joined(separator: "|"),
            "studioIds": q.studioIds.isEmpty ? nil : q.studioIds.joined(separator: "|"),
            "personIds": q.personIds.isEmpty ? nil : q.personIds.joined(separator: "|"),
            "searchTerm": q.searchTerm,
            "nameStartsWith": q.nameStartsWith,
            "nameLessThan": q.nameLessThan,
            "startIndex": q.startIndex,
            "limit": q.limit,
            "fields": q.fields,
            "ids": q.ids,
            "enableUserData": q.enableUserData,
            "imageTypeLimit": q.imageTypeLimit,
            "enableImageTypes": ["Primary", "Backdrop", "Thumb", "Logo"],
            "enableTotalRecordCount": true,
        ]
        if let missing = q.isMissing { query["isMissing"] = missing }
        if q.mediaTypesVideo { query["mediaTypes"] = ["Video"] }
        if let hasOverview = q.hasOverview { query["hasOverview"] = hasOverview }
        return try await get("/Items", query)
    }

    func item(_ id: String) async throws -> BaseItem {
        try await get("/Items/\(id)", ["userId": try requireUser(), "fields": Self.detailFields])
    }

    /// Newest shows and films in a library, each show once as the whole show. Jellyfin only folds new
    /// episodes into their series when two or more came in together (UserViewManager.GetLatestItems),
    /// so on its own it can hand back a lone episode or a season (e.g. "Specials"): those become their show.
    func latest(parentId: String?, limit: Int = 20) async throws -> [BaseItem] {
        let raw: [BaseItem] = try await get("/Items/Latest", [
            "userId": try requireUser(), "parentId": parentId, "limit": limit * 2,
            "fields": Self.listFields, "imageTypeLimit": 1, "enableImageTypes": ["Primary", "Backdrop", "Thumb"],
            "groupItems": true,
        ])
        var order: [String] = []
        var byId: [String: BaseItem] = [:]
        for item in raw {
            let showId = (item.type == .season || item.type == .episode) ? item.seriesId : nil
            let id = showId ?? item.id
            if order.contains(id) { continue }
            order.append(id)
            if id == item.id { byId[id] = item }
        }
        let shows = order.filter { byId[$0] == nil }
        if !shows.isEmpty {
            var q = ItemQuery()
            q.ids = shows
            q.limit = nil
            q.isMissing = nil
            for show in try await items(q).items ?? [] { byId[show.id] = show }
        }
        return Array(order.compactMap { byId[$0] }.prefix(limit))
    }

    func resume(limit: Int = 24, mediaTypes: [String] = ["Video"]) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/UserItems/Resume", [
            "userId": try requireUser(), "limit": limit, "mediaTypes": mediaTypes,
            "fields": Self.listFields, "enableUserData": true, "imageTypeLimit": 1,
            "enableImageTypes": ["Primary", "Backdrop", "Thumb"],
        ])
        return r.items ?? []
    }

    func nextUp(seriesId: String? = nil, limit: Int = 24, enableRewatching: Bool = false,
                maxDaysOld: Int? = nil) async throws -> [BaseItem] {
        var query: [String: Any?] = [
            "userId": try requireUser(), "seriesId": seriesId, "limit": limit,
            "fields": Self.listFields, "enableUserData": true, "enableRewatching": enableRewatching,
            "imageTypeLimit": 1, "enableImageTypes": ["Primary", "Backdrop", "Thumb"],
            "enableResumable": false,
        ]
        if let maxDaysOld {
            query["nextUpDateCutoff"] = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-Double(maxDaysOld) * 86_400))
        }
        let r: QueryResult<BaseItem> = try await get("/Shows/NextUp", query)
        return r.items ?? []
    }

    func seasons(seriesId: String) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/Shows/\(seriesId)/Seasons", [
            "userId": try requireUser(), "fields": Self.listFields, "enableUserData": true,
        ])
        return r.items ?? []
    }

    /// `startItemId` + `limit`: only the episodes from that one on (long anime have 1000+);
    /// `adjacentTo`: just the episode before and after it (and itself).
    func episodes(seriesId: String, seasonId: String? = nil, startItemId: String? = nil, limit: Int? = nil,
                  adjacentTo: String? = nil) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/Shows/\(seriesId)/Episodes", [
            "userId": try requireUser(), "seasonId": seasonId,
            "startItemId": startItemId, "limit": limit, "adjacentTo": adjacentTo,
            // Light list (a season can have 1000+ episodes); the player loads the full item.
            "fields": Self.listFields,
            "enableUserData": true,
        ])
        return r.items ?? []
    }

    func similar(_ id: String, limit: Int = 20) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/Items/\(id)/Similar", [
            "userId": try requireUser(), "limit": limit, "fields": Self.listFields,
        ])
        return r.items ?? []
    }

    func specialFeatures(_ id: String) async throws -> [BaseItem] {
        try await get("/Items/\(id)/SpecialFeatures", ["userId": try requireUser()])
    }

    func localTrailers(_ id: String) async throws -> [BaseItem] {
        try await get("/Items/\(id)/LocalTrailers", ["userId": try requireUser()])
    }

    func filters(parentId: String?, types: [ItemKind]) async throws -> QueryFiltersLegacy {
        try await get("/Items/Filters", [
            "userId": try requireUser(), "parentId": parentId, "includeItemTypes": types.map(\.rawValue),
        ])
    }

    func genres(parentId: String?, types: [ItemKind]) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/Genres", [
            "userId": try requireUser(), "parentId": parentId, "includeItemTypes": types.map(\.rawValue),
            "sortBy": ["SortName"], "recursive": true,
        ])
        return r.items ?? []
    }

    func setPlayed(_ id: String, _ played: Bool) async throws -> UserItemData {
        let path = "/UserPlayedItems/\(id)"
        let data = try await send(played ? "POST" : "DELETE", path, query: ["userId": try requireUser()])
        return (try? decode(data)) ?? UserItemData(played: played)
    }

    func setFavorite(_ id: String, _ favorite: Bool) async throws -> UserItemData {
        let path = "/UserFavoriteItems/\(id)"
        let data = try await send(favorite ? "POST" : "DELETE", path, query: ["userId": try requireUser()])
        return (try? decode(data)) ?? UserItemData(isFavorite: favorite)
    }

    /// Thumbs down (`false`), thumbs up (`true`), or cleared (`nil`): Jellyfin's own like/dislike.
    @discardableResult
    func setLikes(_ id: String, _ likes: Bool?) async throws -> UserItemData {
        let data: Data
        if let likes {
            data = try await send("POST", "/UserItems/\(id)/Rating", query: ["userId": try requireUser(), "likes": likes])
        } else {
            data = try await send("DELETE", "/UserItems/\(id)/Rating", query: ["userId": try requireUser()])
        }
        return (try? decode(data)) ?? UserItemData(likes: likes)
    }

    static let storageClient = "jellyreco"
    static let storageId = "jellyreco-lists"

    func loadAppStorage() async throws -> DisplayPreferencesDto {
        try await get("/DisplayPreferences/\(Self.storageId)", ["userId": try requireUser(), "client": Self.storageClient])
    }

    func saveAppStorage(_ prefs: DisplayPreferencesDto) async throws {
        var body = prefs
        body.client = Self.storageClient
        body.id = body.id ?? Self.storageId
        body.sortBy = body.sortBy ?? "SortName"
        body.sortOrder = body.sortOrder ?? "Ascending"
        body.scrollDirection = body.scrollDirection ?? "Horizontal"
        body.showBackdrop = body.showBackdrop ?? true
        body.showSidebar = body.showSidebar ?? false
        body.rememberIndexing = body.rememberIndexing ?? false
        body.rememberSorting = body.rememberSorting ?? false
        body.primaryImageWidth = body.primaryImageWidth ?? 0
        body.primaryImageHeight = body.primaryImageHeight ?? 0
        try await postVoid("/DisplayPreferences/\(Self.storageId)",
                           query: ["userId": try requireUser(), "client": Self.storageClient], json: body)
    }

    // MARK: Images

    func imageURL(itemId: String, type: String = "Primary", tag: String? = nil, index: Int? = nil,
                  maxWidth: Int, quality: Int = 90) -> URL? {
        let path = index.map { "/Items/\(itemId)/Images/\(type)/\($0)" } ?? "/Items/\(itemId)/Images/\(type)"
        return url(path, ["maxWidth": maxWidth, "quality": quality, "tag": tag])
    }

    func userImageURL(userId: String, tag: String?, maxWidth: Int = 200) -> URL? {
        url("/Users/\(userId)/Images/Primary", ["maxWidth": maxWidth, "tag": tag])
    }

    /// Poster: own Primary, an episode's series poster as a fallback.
    func posterURL(_ item: BaseItem, width: Int = 300) -> URL? {
        if item.kind == .episode, let sid = item.seriesId, let tag = item.seriesPrimaryImageTag {
            return imageURL(itemId: sid, tag: tag, maxWidth: width)
        }
        if let tag = item.primaryTag { return imageURL(itemId: item.id, tag: tag, maxWidth: width) }
        if let sid = item.seriesId { return imageURL(itemId: sid, maxWidth: width) }
        return nil
    }

    /// Landscape still: episode/movie thumb or backdrop, then the series' backdrop.
    func landscapeURL(_ item: BaseItem, width: Int = 640) -> URL? {
        if item.kind == .episode, let tag = item.primaryTag {
            return imageURL(itemId: item.id, tag: tag, maxWidth: width)
        }
        if let tag = item.imageTag("Thumb") { return imageURL(itemId: item.id, type: "Thumb", tag: tag, maxWidth: width) }
        if let tag = item.backdropImageTags?.first { return imageURL(itemId: item.id, type: "Backdrop", tag: tag, index: 0, maxWidth: width) }
        if let pid = item.parentThumbItemId, let tag = item.parentThumbImageTag {
            return imageURL(itemId: pid, type: "Thumb", tag: tag, maxWidth: width)
        }
        if let pid = item.parentBackdropItemId, let tag = item.parentBackdropImageTags?.first {
            return imageURL(itemId: pid, type: "Backdrop", tag: tag, index: 0, maxWidth: width)
        }
        return posterURL(item, width: width)
    }

    func backdropURL(_ item: BaseItem, width: Int = 1280) -> URL? {
        if let tag = item.backdropImageTags?.first {
            return imageURL(itemId: item.id, type: "Backdrop", tag: tag, index: 0, maxWidth: width)
        }
        if let pid = item.parentBackdropItemId, let tag = item.parentBackdropImageTags?.first {
            return imageURL(itemId: pid, type: "Backdrop", tag: tag, index: 0, maxWidth: width)
        }
        return nil
    }

    func logoURL(_ item: BaseItem, width: Int = 600) -> URL? {
        if let tag = item.imageTag("Logo") { return imageURL(itemId: item.id, type: "Logo", tag: tag, maxWidth: width) }
        if let pid = item.parentLogoItemId, let tag = item.parentLogoImageTag {
            return imageURL(itemId: pid, type: "Logo", tag: tag, maxWidth: width)
        }
        return nil
    }

    func personImageURL(_ person: PersonInfo, width: Int = 200) -> URL? {
        guard let tag = person.primaryImageTag else { return nil }
        return imageURL(itemId: person.id, tag: tag, maxWidth: width)
    }

    func chapterImageURL(itemId: String, index: Int, tag: String?, width: Int = 400) -> URL? {
        guard let tag else { return nil }
        return url("/Items/\(itemId)/Images/Chapter/\(index)", ["maxWidth": width, "tag": tag])
    }

    func trickplayTileURL(itemId: String, mediaSourceId: String, width: Int, index: Int) -> URL? {
        url("/Videos/\(itemId)/Trickplay/\(width)/\(index).jpg", ["mediaSourceId": mediaSourceId, "ApiKey": token])
    }

    // MARK: Playback

    struct PlaybackInfoRequest: Encodable {
        var userId: String
        var maxStreamingBitrate: Int?
        var startTimeTicks: Int64?
        var audioStreamIndex: Int?
        var subtitleStreamIndex: Int?
        var maxAudioChannels: Int?
        var mediaSourceId: String?
        var deviceProfile: DeviceProfile
        var enableDirectPlay: Bool
        var enableDirectStream: Bool
        var enableTranscoding: Bool
        var allowVideoStreamCopy: Bool
        var allowAudioStreamCopy: Bool
        var autoOpenLiveStream: Bool
        var alwaysBurnInSubtitleWhenTranscoding: Bool?
    }

    func playbackInfo(itemId: String, _ request: PlaybackInfoRequest) async throws -> PlaybackInfoResponse {
        try await post("/Items/\(itemId)/PlaybackInfo", query: ["userId": try requireUser()], json: request)
    }

    /// The original file, untouched (mpv and AVPlayer both read it straight off the server).
    func directStreamURL(itemId: String, source: MediaSourceInfo, playSessionId: String?) -> URL? {
        // Remote files (.strm links, remote paths): play the link itself, like Jellyfin's web player.
        if source.protocol?.lowercased() == "http", let path = source.path,
           path.lowercased().hasPrefix("http"), let remote = URL(string: path) {
            return remote
        }
        // Live TV: the server's own direct-stream URL.
        if let direct = source.directStreamUrl, !direct.isEmpty, source.liveStreamId != nil {
            return absolute(direct)
        }
        var query: [String: Any?] = [
            "static": true, "mediaSourceId": source.id, "deviceId": Self.deviceId,
            "playSessionId": playSessionId, "ApiKey": token, "Tag": source.eTag,
        ]
        if let live = source.liveStreamId { query["LiveStreamId"] = live }
        // No container extension: the original file is sent as it is and mpv reads the format itself.
        return url("/Videos/\(itemId)/stream", query)
    }

    /// Server-relative URLs (TranscodingUrl, DeliveryUrl) made absolute, with the token attached.
    func absolute(_ relative: String) -> URL? {
        guard var comps = URLComponents(string: relative) else { return nil }
        // A full address on another host (an IPTV stream, a remote subtitle) is used as it is:
        // the Jellyfin token only ever goes to this server.
        if let host = comps.host, host.lowercased() != (baseURL.host ?? "").lowercased() {
            return URL(string: relative)
        }
        // Rebuilt only when the key is added (re-encoding a server URL it already has could alter it).
        var items = comps.queryItems ?? []
        if let token, !items.contains(where: { $0.name.lowercased() == "apikey" }) {
            items.append(URLQueryItem(name: "apikey", value: token))
            comps.queryItems = items
        }
        let rel = comps.string ?? relative
        if rel.lowercased().hasPrefix("http") { return URL(string: rel) }
        var base = baseURL.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        return URL(string: base + (rel.hasPrefix("/") ? rel : "/" + rel))
    }

    func subtitleURL(itemId: String, sourceId: String, stream: MediaStream, format: String) -> URL? {
        if let delivery = stream.deliveryUrl, !delivery.isEmpty { return absolute(delivery) }
        return url("/Videos/\(itemId)/\(sourceId)/Subtitles/\(stream.index)/0/Stream.\(format)", ["ApiKey": token])
    }

    struct PlaybackReport: Encodable {
        var itemId: String
        var mediaSourceId: String?
        var playSessionId: String?
        var positionTicks: Int64?
        var isPaused: Bool = false
        var isMuted: Bool = false
        var playMethod: String = "DirectPlay"
        var audioStreamIndex: Int?
        var subtitleStreamIndex: Int?
        var canSeek: Bool = true
        var playbackRate: Double?
        var eventName: String?
        var failed: Bool?
        /// Live TV: the tuner stream, so the server can release it when playback stops.
        var liveStreamId: String?
    }

    func reportStart(_ r: PlaybackReport) async { _ = try? await postVoid("/Sessions/Playing", json: r) }
    func reportProgress(_ r: PlaybackReport) async { _ = try? await postVoid("/Sessions/Playing/Progress", json: r) }
    func reportStopped(_ r: PlaybackReport) async { _ = try? await postVoid("/Sessions/Playing/Stopped", json: r) }

    /// Live TV: frees the tuner (Jellyfin keeps it open otherwise).
    func closeLiveStream(_ liveStreamId: String) async {
        _ = try? await send("POST", "/LiveStreams/Close", query: ["liveStreamId": liveStreamId])
    }

    /// Log text with any API key in it hidden (logs are shown on screen and can be shared).
    static func redacted(_ text: String) -> String {
        text.replacingOccurrences(of: #"(?i)(api_?key=)[^&\s"']+"#, with: "$1•••", options: .regularExpression)
    }

    func stopEncoding(playSessionId: String) async {
        _ = try? await send("DELETE", "/Videos/ActiveEncodings", query: ["deviceId": Self.deviceId, "playSessionId": playSessionId])
    }

    /// The folders and library an item sits in (nearest first); none when they can't be had.
    func ancestors(_ id: String) async -> [BaseItem] {
        guard let user = try? requireUser() else { return [] }
        let found: [BaseItem]? = try? await get("/Items/\(id)/Ancestors", ["userId": user])
        return found ?? []
    }

    func mediaSegments(itemId: String) async -> [MediaSegment] {
        let r: QueryResult<MediaSegment>? = try? await get("/MediaSegments/\(itemId)")
        return r?.items ?? []
    }

    // MARK: Search

    func search(_ term: String, types: [ItemKind], limit: Int = 40, genre: String? = nil) async throws -> [BaseItem] {
        var q = ItemQuery()
        q.searchTerm = term
        if let genre { q.genres = [genre] }
        q.includeItemTypes = types
        q.sortBy = ["SortName"]
        q.limit = limit
        return try await items(q).items ?? []
    }

    func searchPeople(_ term: String, limit: Int = 20) async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/Persons", [
            "userId": try requireUser(), "searchTerm": term, "limit": limit, "enableImageTypes": ["Primary"],
        ])
        return r.items ?? []
    }

    // MARK: Live TV

    func liveChannels() async throws -> [BaseItem] {
        let r: QueryResult<BaseItem> = try await get("/LiveTv/Channels", [
            "userId": try requireUser(), "addCurrentProgram": true, "enableImageTypes": ["Primary"],
            "sortBy": ["SortName"], "enableFavoriteSorting": true,
        ])
        return r.items ?? []
    }

    func programs(channelIds: [String], hours: Double = 12) async throws -> [BaseItem] {
        let fmt = ISO8601DateFormatter()
        let r: QueryResult<BaseItem> = try await get("/LiveTv/Programs", [
            "userId": try requireUser(), "channelIds": channelIds,
            "maxStartDate": fmt.string(from: Date().addingTimeInterval(hours * 3600)),
            "minEndDate": fmt.string(from: Date()), "sortBy": ["StartDate"], "limit": 500,
        ])
        return r.items ?? []
    }
}

/// The only way the AI reaches your server: read requests (GET) only. The recommendation
/// engines hold this, never the full client, so they cannot change, move or delete anything.
struct LibraryReader {
    private let client: JellyfinClient
    init(_ client: JellyfinClient) { self.client = client }

    var userId: String? { client.userId }
    func items(_ q: JellyfinClient.ItemQuery) async throws -> QueryResult<BaseItem> { try await client.items(q) }
    func similar(_ id: String, limit: Int) async throws -> [BaseItem] { try await client.similar(id, limit: limit) }
    func item(_ id: String) async throws -> BaseItem { try await client.item(id) }
}
