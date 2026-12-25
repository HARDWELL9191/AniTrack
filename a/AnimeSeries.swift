import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Which AniList entries are seasons of one show, by the show's IMDb id (else TVDB, TMDB), from the open
/// anime ID list (Fribb/anime-lists). A sequel has its own id, so it's another show. The list is checked
/// online with your AniList list, at most every 6 hours, and downloaded only when it changed (about once
/// a week); the built-in copy is for offline. The same logic as the PC app's series.ts.
enum AnimeSeries {
    struct Entry: Sendable { let series: String; let special: Bool }
    struct Saved: Codable, Sendable { var at: Double; var etag: String; var text: String }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var map: [Int: Entry]?
    nonisolated(unsafe) private static var saved: Saved?
    private static let file = "anime-series"
    private static let checkedKey = "animeSeriesCheckedAt"

    static func entry(_ anilistId: Int) -> Entry? {
        lock.lock(); defer { lock.unlock() }
        return loaded()[anilistId]
    }

    /// Call with the lock held.
    private static func loaded() -> [Int: Entry] {
        if let map { return map }
        // A new app version can bring a newer copy than the one saved last.
        if let s = DiskCache.load(Saved.self, name: file), s.text.count > 10_000, s.at > AnimeSeriesData.at { saved = s }
        let m = parse(saved?.text ?? AnimeSeriesData.text)
        map = m
        return m
    }

    private static func parse(_ text: String) -> [Int: Entry] {
        var m: [Int: Entry] = [:]
        m.reserveCapacity(8000)
        for part in text.split(separator: ";") {
            let pair = part.split(separator: ":")
            guard pair.count == 2 else { continue }
            let series = String(pair[0])
            for x in pair[1].split(separator: ",") { if let id = Int(x) { m[abs(id)] = Entry(series: series, special: id < 0) } }
        }
        return m
    }

    private struct Item: Decodable {
        struct Tmdb: Decodable { var tv: Int? }
        struct Season: Decodable { var tvdb: Int?; var tmdb: Int? }
        var anilist: Int?, tvdb: Int?, tmdb: Int?, type: String?, imdb: [String], season: Season?
        enum CodingKeys: String, CodingKey { case anilist_id, tvdb_id, themoviedb_id, type, imdb_id, season }
        init(from decoder: Decoder) throws {
            // Every field is optional, and one in an unexpected shape doesn't lose the entry.
            let c = try decoder.container(keyedBy: CodingKeys.self)
            anilist = try? c.decode(Int.self, forKey: .anilist_id)
            tvdb = try? c.decode(Int.self, forKey: .tvdb_id)
            tmdb = (try? c.decode(Tmdb.self, forKey: .themoviedb_id))?.tv
            type = try? c.decode(String.self, forKey: .type)
            imdb = (try? c.decode([String].self, forKey: .imdb_id)) ?? []
            season = try? c.decode(Season.self, forKey: .season)
        }
    }

    /// The list as "series:anilist,-anilist;…" (minus: one of the series' specials); nil when it isn't the list.
    static func build(_ data: Data) -> String? {
        guard let list = try? JSONDecoder().decode([Item].self, from: data) else { return nil }
        var rows: [(id: Int, imdb: String?, tvdb: Int, tmdb: Int, special: Bool)] = []
        var seen: Set<Int> = [], byTvdb: [Int: String] = [:], byTmdb: [Int: String] = [:]
        for e in list {
            let tvdb = max(e.tvdb ?? 0, 0), tmdb = max(e.tmdb ?? 0, 0)
            guard let id = e.anilist, id > 0, e.type != "MOVIE", tvdb > 0 || tmdb > 0, seen.insert(id).inserted else { continue }
            let imdb = e.imdb.first { $0.hasPrefix("tt") && $0.count > 2 && $0.dropFirst(2).allSatisfy { $0.isASCII && $0.isNumber } }
            let special = (tvdb > 0 ? e.season?.tvdb : e.season?.tmdb) == 0
            rows.append((id, imdb, tvdb, tmdb, special))
            if let imdb, !special, e.type == "TV" || e.type == "ONA" {
                if tvdb > 0, byTvdb[tvdb] == nil { byTvdb[tvdb] = imdb }
                if tmdb > 0, byTmdb[tmdb] == nil { byTmdb[tmdb] = imdb }
            }
        }
        guard rows.count >= 5000 else { return nil }
        var order: [String] = [], series: [String: [Int]] = [:]
        for r in rows {
            let shared = byTvdb[r.tvdb] ?? byTmdb[r.tmdb]
            let key = (r.special ? shared ?? r.imdb : r.imdb ?? shared) ?? (r.tvdb > 0 ? "v\(r.tvdb)" : "m\(r.tmdb)")
            if series[key] == nil { order.append(key) }
            series[key, default: []].append(r.special ? -r.id : r.id)
        }
        return order.map { "\($0):\(series[$0]!.map(String.init).joined(separator: ","))" }.joined(separator: ";")
    }

    private actor Checker {
        private var running: Task<Bool, Never>?
        private var lastTry = Date.distantPast

        func check(force: Bool) async -> Bool {
            if let running { return await running.value }
            let checked = Date(timeIntervalSince1970: UserDefaults.standard.double(forKey: AnimeSeries.checkedKey))
            let age = Date().timeIntervalSince(checked)
            // Not again within 6 hours of an answer, nor within 10 minutes of a failed try.
            if !force, (0..<6 * 3600).contains(age) || Date().timeIntervalSince(lastTry) < 600 { return false }
            lastTry = Date()
            let task = Task.detached(priority: .utility) { await AnimeSeries.fetch() }
            running = task
            let changed = await task.value
            running = nil
            return changed
        }
    }
    private static let checker = Checker()
    nonisolated(unsafe) private(set) static var lastStatus = 0

    /// Checks the list online when it's due. True when it changed.
    static func refresh(force: Bool = false) async -> Bool { await checker.check(force: force) }

    private static func current() -> (etag: String, text: String) {
        lock.lock(); defer { lock.unlock() }
        _ = loaded()
        return (saved?.etag ?? "", saved?.text ?? AnimeSeriesData.text)
    }

    private static func use(_ s: Saved) {
        let m = parse(s.text)
        lock.lock(); defer { lock.unlock() }
        saved = s
        map = m
    }

    private static func fetch() async -> Bool {
        guard let url = URL(string: "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json") else { return false }
        let before = current()
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        if !before.etag.isEmpty { request.setValue(before.etag, forHTTPHeaderField: "If-None-Match") }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.timeoutIntervalForResource = 90
        let session = URLSession(configuration: config)
        defer { session.finishTasksAndInvalidate() }
        guard let (data, response) = try? await session.data(for: request), let http = response as? HTTPURLResponse else { return false }
        lastStatus = http.statusCode
        let now = Date().timeIntervalSince1970
        if http.statusCode == 304 { UserDefaults.standard.set(now, forKey: checkedKey); return false }
        guard http.statusCode == 200, let text = build(data) else { return false }
        let new = Saved(at: now, etag: http.value(forHTTPHeaderField: "ETag") ?? "", text: text)
        use(new)
        DiskCache.save(new, name: file)
        UserDefaults.standard.set(now, forKey: checkedKey)
        return text != before.text
    }
}
