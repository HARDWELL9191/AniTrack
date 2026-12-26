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
    /// Server ids → AniList ids: "tt…", "v" + TVDB, "m" + TMDB show; movies "Mtt…", "Mn" + TMDB movie.
    nonisolated(unsafe) private static var names: [String: [Int]] = [:]
    private static let file = "anime-series-v2"
    private static let checkedKey = "animeSeriesCheckedAtV2"

    static func entry(_ anilistId: Int) -> Entry? {
        lock.lock(); defer { lock.unlock() }
        return loaded()[anilistId]
    }

    /// Call with the lock held.
    private static func loaded() -> [Int: Entry] {
        if let map { return map }
        // A new app version can bring a newer copy than the one saved last.
        if let s = DiskCache.load(Saved.self, name: file), s.text.count > 10_000, s.at > AnimeSeriesData.at { saved = s }
        let (m, n) = parse(saved?.text ?? AnimeSeriesData.text)
        map = m
        names = n
        return m
    }

    private static func parse(_ text: String) -> ([Int: Entry], [String: [Int]]) {
        var m: [Int: Entry] = [:], names: [String: [Int]] = [:], film: [String: [Int]] = [:]
        m.reserveCapacity(8000)
        for part in text.split(separator: ";") {
            let pair = part.split(separator: ":")
            guard pair.count == 2, let first = pair[0].first else { continue }
            let ids = pair[1].split(separator: ",").compactMap { Int($0) }
            if first == "M" {
                for n in pair[0].dropFirst().split(separator: "|") { film["M\(n)", default: []] += ids }
                continue
            }
            let keys = pair[0].split(separator: "|").map(String.init)
            for id in ids { m[abs(id)] = Entry(series: keys[0], special: id < 0) }
            let regular = ids.filter { $0 > 0 }
            if !regular.isEmpty { for n in keys where names[n] == nil { names[n] = regular } }
        }
        // An id shared by several films names none of them.
        for (n, ids) in film where ids.count == 1 { names[n] = ids }
        return (m, names)
    }

    /// The AniList entries of a server title by its IMDb / TVDB / TMDB ids: a show's seasons (first season
    /// first, no specials), or the one movie. Empty when it isn't anime or isn't in the list.
    static func ids(providers: [String: String]?, movie: Bool) -> [Int] {
        func id(_ name: String) -> String { providers?.first { $0.key.lowercased() == name }?.value.trimmingCharacters(in: .whitespaces) ?? "" }
        let keys = movie ? ["M\(id("imdb"))", "Mn\(id("tmdb"))"] : [id("imdb"), "v\(id("tvdb"))", "m\(id("tmdb"))"]
        lock.lock(); defer { lock.unlock() }
        _ = loaded()
        for k in keys { if let hit = names[k] { return hit } }
        return []
    }

    private struct Item: Decodable {
        struct Tmdb: Decodable { var tv: Int?; var movie: [Int]? }
        struct Season: Decodable { var tvdb: Int?; var tmdb: Int? }
        var anilist: Int?, tvdb: Int?, tmdb: Int?, type: String?, imdb: [String], season: Season?, offset: Season?, films: [Int]
        enum CodingKeys: String, CodingKey { case anilist_id, tvdb_id, themoviedb_id, type, imdb_id, season, episode_offset }
        init(from decoder: Decoder) throws {
            // Every field is optional, and one in an unexpected shape doesn't lose the entry.
            let c = try decoder.container(keyedBy: CodingKeys.self)
            anilist = try? c.decode(Int.self, forKey: .anilist_id)
            tvdb = try? c.decode(Int.self, forKey: .tvdb_id)
            let t = try? c.decode(Tmdb.self, forKey: .themoviedb_id)
            tmdb = t?.tv
            films = t?.movie ?? []
            offset = try? c.decode(Season.self, forKey: .episode_offset)
            type = try? c.decode(String.self, forKey: .type)
            imdb = (try? c.decode([String].self, forKey: .imdb_id)) ?? []
            season = try? c.decode(Season.self, forKey: .season)
        }
    }

    /// The list as "series:anilist,-anilist;…" (see tools/make_series_map.py); nil when it isn't the list.
    static func build(_ data: Data) -> String? {
        guard let list = try? JSONDecoder().decode([Item].self, from: data) else { return nil }
        struct Row { let id: Int; let imdb: String?; let tvdb: Int; let tmdb: Int; let special: Bool; let order: (Int, Int, Int) }
        var rows: [Row] = [], movies = ""
        var seen: Set<Int> = [], byTvdb: [Int: String] = [:], byTmdb: [Int: String] = [:]
        for e in list {
            let tvdb = max(e.tvdb ?? 0, 0), tmdb = max(e.tmdb ?? 0, 0)
            guard let id = e.anilist, id > 0, !seen.contains(id) else { continue }
            let imdb = e.imdb.first { $0.hasPrefix("tt") && $0.count > 2 && $0.dropFirst(2).allSatisfy { $0.isASCII && $0.isNumber } }
            if e.type == "MOVIE" {
                let films = e.films.filter { $0 > 0 }.map { "n\($0)" }
                if imdb != nil || !films.isEmpty {
                    seen.insert(id)
                    movies += ";M" + ((imdb.map { [$0] } ?? []) + films).joined(separator: "|") + ":\(id)"
                }
                continue
            }
            guard tvdb > 0 || tmdb > 0 else { continue }
            seen.insert(id)
            let season = tvdb > 0 ? e.season?.tvdb : e.season?.tmdb
            let offset = tvdb > 0 ? e.offset?.tvdb : e.offset?.tmdb
            let seriesType = e.type == "TV" || e.type == "ONA"
            rows.append(Row(id: id, imdb: imdb, tvdb: tvdb, tmdb: tmdb, special: season == 0, order: (seriesType ? 0 : 1, season ?? 999, offset ?? 0)))
            if let imdb, season != 0, seriesType {
                if tvdb > 0, byTvdb[tvdb] == nil { byTvdb[tvdb] = imdb }
                if tmdb > 0, byTmdb[tmdb] == nil { byTmdb[tmdb] = imdb }
            }
        }
        guard rows.count >= 5000 else { return nil }
        var order: [String] = [], series: [String: [Row]] = [:], names: [String: [String]] = [:]
        for r in rows {
            let shared = byTvdb[r.tvdb] ?? byTmdb[r.tmdb]
            let key = (r.special ? shared ?? r.imdb : r.imdb ?? shared) ?? (r.tvdb > 0 ? "v\(r.tvdb)" : "m\(r.tmdb)")
            if series[key] == nil { order.append(key) }
            series[key, default: []].append(r)
            guard !r.special else { continue }
            for n in [r.tvdb > 0 ? "v\(r.tvdb)" : "", r.tmdb > 0 ? "m\(r.tmdb)" : ""] where !n.isEmpty && n != key && !(names[key] ?? []).contains(n) {
                names[key, default: []].append(n)
            }
        }
        return order.map { key in
            // (Swift's sort may reorder equals: the position keeps the list's own order.)
            let ids = series[key]!.enumerated().sorted { a, b in
                a.element.order != b.element.order ? a.element.order < b.element.order : a.offset < b.offset
            }.map { $0.element.special ? "-\($0.element.id)" : "\($0.element.id)" }
            return ([key] + (names[key] ?? [])).joined(separator: "|") + ":" + ids.joined(separator: ",")
        }.joined(separator: ";") + movies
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
        let (m, n) = parse(s.text)
        lock.lock(); defer { lock.unlock() }
        saved = s
        map = m
        names = n
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.timeoutIntervalForResource = 90
        return URLSession(configuration: config)
    }()

    private static func fetch() async -> Bool {
        guard let url = URL(string: "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json") else { return false }
        let before = current()
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        if !before.etag.isEmpty { request.setValue(before.etag, forHTTPHeaderField: "If-None-Match") }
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
