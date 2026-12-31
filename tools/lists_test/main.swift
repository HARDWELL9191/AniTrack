// AniReco's lists on the app's own code, against a pretend AniList that keeps a list like the real one: a show is one
// thing, whatever you do counts for all its seasons; watched and Not for me is on both lists, and nothing you
// scored is ever deleted by Not for me. (The same rules as JellyReco's tools/anilist_lists_check.ts.)
import Foundation

// The two small types the model takes from the screens.
enum AppTab: Hashable { case home, forYou, lists, profile, discover }
enum CardSheet { case moreLikeThis(Media), why(Media) }

struct Row { var id: Int; var mediaId: Int; var status: String; var score = 0; var progress = 0; var hidden = false; var lists: [String] = [] }

final class Pretend: URLProtocol {
    static let lock = NSLock()
    nonisolated(unsafe) static var rows: [Row] = []
    nonisolated(unsafe) static var lists = ["Mine"]
    nonisolated(unsafe) static var down = false
    nonisolated(unsafe) static var nextId = 100
    /// The real one's limit: 30 requests a minute, then a minute of "too many requests".
    nonisolated(unsafe) static var limited = false
    nonisolated(unsafe) static var sent: [Date] = []
    nonisolated(unsafe) static var closedUntil = Date.distantPast
    nonisolated(unsafe) static var refused = 0
    /// This many saves lose their connection, after AniList saved them.
    nonisolated(unsafe) static var drops = 0

    static func media(_ id: Int) -> [String: Any]? {
        func edge(_ type: String, _ to: Int) -> [String: Any] { ["relationType": type, "node": ["id": to, "type": "ANIME", "format": "TV", "episodes": 12, "title": ["romaji": name(to)]]] }
        func name(_ i: Int) -> String { [1: "Quiet Harbor", 2: "Quiet Harbor Season 2", 3: "Quiet Harbor Season 3", 10: "Paper Lanterns", 11: "Glass Orchard", 20: "Night Ferry"][i % 1000] ?? "\(["Amber", "Cobalt", "Crimson", "Ivory", "Jade", "Onyx", "Pearl", "Ruby", "Sable", "Teal", "Umber", "Violet"][i % 1000 - 30]) Story" }
        guard [1, 2, 3, 10, 11, 20].contains(id % 1000) || (30...41).contains(id % 1000) else { return nil }
        var edges: [[String: Any]] = []
        if [2, 3].contains(id % 1000) { edges.append(edge("PREQUEL", id - 1)) }
        if [1, 2].contains(id % 1000) { edges.append(edge("SEQUEL", id + 1)) }
        return ["id": id, "title": ["romaji": name(id), "english": name(id)], "format": id % 1000 == 20 ? "MOVIE" : "TV", "status": "FINISHED", "episodes": 12,
                "season": "SPRING", "seasonYear": 2010 + id % 10, "genres": ["Drama"], "tags": [[String: Any]](), "relations": ["edges": edges]]
    }
    static func json(_ r: Row) -> [String: Any] {
        ["id": r.id, "mediaId": r.mediaId, "status": r.status, "score": r.score, "progress": r.progress, "updatedAt": 1, "createdAt": 1, "media": media(r.mediaId) as Any]
    }
    static func answer(_ q: String, _ v: [String: Any]) -> [String: Any] {
        switch q {
        case Queries.viewer: return ["Viewer": ["id": 7, "name": "tester"]]
        case Queries.listCollection:
            return ["MediaListCollection": ["lists": [["name": "All", "isCustomList": false, "entries": rows.filter { !$0.hidden }.map(json)],
                                                      ["name": "Not for me", "isCustomList": true, "entries": rows.filter { $0.lists.contains("Not for me") }.map(json)]]]]
        case Queries.mediaByIds: return ["Page": ["media": (v["ids"] as? [Int] ?? []).compactMap(media), "pageInfo": ["hasNextPage": false]]]
        case Queries.listOptions: return ["Viewer": ["id": 7, "mediaListOptions": ["animeList": ["customLists": lists]]]]
        case Queries.updateCustomLists:
            lists = v["lists"] as? [String] ?? lists
            return ["UpdateUser": ["id": 7, "mediaListOptions": ["animeList": ["customLists": lists]]]]
        case Queries.entryState:
            guard let r = rows.first(where: { $0.id == v["id"] as? Int }) else { return ["MediaList": NSNull()] }
            return ["MediaList": ["id": r.id, "status": r.status, "hiddenFromStatusLists": r.hidden, "customLists": lists.map { ["name": $0, "enabled": r.lists.contains($0)] as [String: Any] }]]
        case Queries.deleteEntry:
            rows.removeAll { $0.id == v["id"] as? Int }
            return ["DeleteMediaListEntry": ["deleted": true]]
        case Queries.saveNotForMe, Queries.saveEntry:
            let id = v["mediaId"] as? Int ?? 0
            if !rows.contains(where: { $0.mediaId == id }) { nextId += 1; rows.append(Row(id: nextId, mediaId: id, status: "PLANNING")) }
            let i = rows.firstIndex { $0.mediaId == id }!
            if q == Queries.saveNotForMe {
                rows[i].status = "PLANNING"; rows[i].hidden = true; rows[i].lists = v["lists"] as? [String] ?? []
            } else {
                if let s = v["status"] as? String { rows[i].status = s }
                if let l = v["customLists"] as? [String] { rows[i].lists = l }
                if let h = v["hiddenFromStatusLists"] as? Bool { rows[i].hidden = h }
                if let p = v["progress"] as? Int { rows[i].progress = p }
                if let s = v["scoreRaw"] as? Int { rows[i].score = s }
            }
            return ["SaveMediaListEntry": json(rows[i])]
        default: return ["Page": ["media": [[String: Any]](), "pageInfo": ["hasNextPage": false]]]
        }
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        var body = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 65_536)
            while case let n = stream.read(&buffer, maxLength: buffer.count), n > 0 { body.append(contentsOf: buffer[0..<n]) }
        }
        Self.lock.lock(); defer { Self.lock.unlock() }
        guard !Self.down, let asked = try? JSONSerialization.jsonObject(with: body) as? [String: Any] else {
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return
        }
        let query = asked["query"] as? String ?? ""
        if Self.limited {
            let now = Date()
            Self.sent.removeAll { now.timeIntervalSince($0) >= 60 }
            if now < Self.closedUntil || Self.sent.count >= 30 {
                if now >= Self.closedUntil { Self.closedUntil = now.addingTimeInterval(60) }
                Self.refused += 1
                let wait = String(Int(Self.closedUntil.timeIntervalSince(now).rounded(.up)))
                client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 429, httpVersion: nil, headerFields: ["Retry-After": wait])!, cacheStoragePolicy: .notAllowed)
                client?.urlProtocolDidFinishLoading(self)
                return
            }
            Self.sent.append(now)
        }
        let out = try! JSONSerialization.data(withJSONObject: ["data": Self.answer(query, asked["variables"] as? [String: Any] ?? [:])])
        if query == Queries.saveEntry, Self.drops > 0 {
            Self.drops -= 1
            client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost)); return
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: out)
        client?.urlProtocolDidFinishLoading(self)
    }

    static func locked<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; return f() }
    static func put(_ mediaId: Int, _ status: String, score: Int = 0, notForMe: Bool = false, hidden: Bool = false) {
        locked { nextId += 1; rows.append(Row(id: nextId, mediaId: mediaId, status: status, score: score, progress: status == "COMPLETED" ? 12 : 0, hidden: hidden, lists: notForMe ? ["Not for me"] : [])) }
    }
    static var state: String {
        locked { rows.map { r in "\(r.mediaId % 1000):" + ([r.hidden ? "" : r.status + (r.score > 0 ? "/\(r.score)" : "")] + r.lists.map { $0 == "Not for me" ? "NOT" : $0 }).filter { !$0.isEmpty }.joined(separator: "+") }.sorted().joined(separator: " ") }
    }
}

let base = 99_000_000   // (ids AniList's own season list doesn't have)
@MainActor func media(_ i: Int) -> Media {
    try! JSONDecoder().decode(Media.self, from: JSONSerialization.data(withJSONObject: Pretend.media(base + i)!))
}

@MainActor var failed = 0
@MainActor func check(_ ok: Bool, _ what: String) {
    print(ok ? "ok  " : "FAIL", what)
    if !ok { failed += 1; print("::error::AniReco lists: \(what)") }
}
/// Until AniList has this (the app leaves two seconds between two writes).
@MainActor func expect(_ wanted: String, _ what: String) async {
    for _ in 0..<150 where Pretend.state != wanted { try? await Task.sleep(for: .milliseconds(200)) }
    try? await Task.sleep(for: .milliseconds(300))
    check(Pretend.state == wanted, "\(what) (\(Pretend.state)\(Pretend.state == wanted ? "" : ", expected \(wanted)"))")
}
@MainActor func shown(_ m: AppModel) -> String { m.notForMeTitles.map { String($0.id % 1000) }.sorted().joined(separator: ",") }

@MainActor func run() async {
    for key in UserDefaults.standard.dictionaryRepresentation().keys { UserDefaults.standard.removeObject(forKey: key) }
    DiskCache.clearPersonal()
    AniListClient.testServer = Pretend.self
    AniListPace.minute = 1   // (dozens of requests here, one after another)

    Pretend.put(base + 1, "COMPLETED", score: 90); Pretend.put(base + 2, "PLANNING"); Pretend.put(base + 3, "PLANNING")
    let m = AppModel()
    m.settings.useOnDeviceAI = false
    await m.useToken("token")
    check(m.canEdit && m.entries.count == 3, "logged in, three seasons on the list")

    m.dismissPick(base + 2, media: media(2))
    await expect("1:COMPLETED/90+NOT", "Not for me on a planned season of a show you watched: on both lists, no season stays planned")
    check(shown(m) == "1" && m.turnedDown.contains(media(3)), "one show on Not for me, every season counts")
    await m.refreshList()
    check(m.entry(for: base + 1)?.status == .COMPLETED && m.showCount(of: .COMPLETED) == 1 && shown(m) == "1", "after a refresh it's still shown on both")
    await m.undoNotForMe(base + 1)
    await expect("1:COMPLETED/90", "undone: still Completed, score kept")

    Pretend.locked { Pretend.rows[0].lists = ["Mine"] }
    m.dismissPick(base + 1, media: media(1))
    await expect("1:COMPLETED/90+Mine+NOT", "your own AniList lists stay")
    m.resetDismissedPicks()
    await expect("1:COMPLETED/90+Mine", "Reset Not for me deletes nothing you watched")
    check(m.notForMeCount == 0, "and the list is empty")

    Pretend.locked { Pretend.rows[0].lists = [] }
    Pretend.put(base + 2, "PLANNING", notForMe: true, hidden: true); Pretend.put(base + 3, "PLANNING", notForMe: true, hidden: true)
    await m.refreshList()
    check(shown(m) == "1" && m.notForMeCount == 1 && m.entries.count == 1, "seasons marked one by one before: one show")
    await m.undoNotForMe(base + 1)
    await expect("1:COMPLETED/90", "and one undo takes them all off")

    Pretend.put(base + 3, "PLANNING", notForMe: true, hidden: true)
    await m.refreshList()
    if let e = m.entry(for: base + 1) { try? await m.removeShow(e.media, entryId: e.id) }
    await expect("", "Remove takes the show off every list")
    check(m.entries.isEmpty && m.notForMeCount == 0, "in the app too")

    _ = await m.planToWatch(media(10))
    await expect("10:PLANNING", "Plan to watch")
    m.dismissPick(base + 10, media: media(10))
    await expect("10:NOT", "Not for me: it moves from Planning to Not for me")
    check(m.entry(for: base + 10) == nil && shown(m) == "10", "in the app too")
    await m.refreshList()
    check(m.entries.isEmpty && shown(m) == "10", "and stays there after a refresh")
    _ = await m.markCompleted(media(10), askRating: false)
    await expect("10:COMPLETED+NOT", "Not for me, then watched: on both")
    check(m.entry(for: base + 10) != nil && shown(m) == "10", "in the app too")
    _ = await m.planToWatch(media(10))
    await expect("10:PLANNING", "planned again: it leaves Not for me")
    check(m.notForMeCount == 0, "in the app too")
    _ = await m.markCompleted(media(10), askRating: false)
    await expect("10:COMPLETED", "planned, then watched: it moves to Completed")

    m.dismissPick(base + 20, media: media(20))
    await expect("10:COMPLETED 20:NOT", "a movie")
    check(shown(m) == "20", "is on the page too")
    await m.undoNotForMe(base + 20)
    await expect("10:COMPLETED", "undone: gone from AniList")

    Pretend.locked { Pretend.down = true }
    m.dismissPick(base + 11, media: media(11))
    try? await Task.sleep(for: .seconds(2))
    check(shown(m) == "11" && !Pretend.state.contains("11:"), "without a connection: marked in the app")
    Pretend.locked { Pretend.down = false }
    await m.refreshList()
    await expect("10:COMPLETED 11:NOT", "it goes up once AniList answers")
    check(m.errorMessage == nil, "no error shown (\(m.errorMessage ?? "none"))")

    await quickly()
}

/// Adding shows quickly in For You while the app is busy with other things.
@MainActor func quickly() async {
    let picks = (30...41).map { Recommendation(media: media($0), score: 1, match: 80, because: [], sharedHighlights: []) }
    DiskCache.save(RecommendationResult(picks: picks, generatedAt: Date(), fingerprint: 0, usedOnDeviceAI: false, round: 1, exhausted: true), name: "feed3-any-7")
    let m = AppModel()   // (opened again, with these picks saved)
    m.settings.useOnDeviceAI = false
    await m.useToken("token")
    await m.generateRecommendations()
    check(m.picks(for: nil).count == 12, "twelve picks (\(m.picks(for: nil).count))")
    AniListPace.minute = 60
    Pretend.locked { Pretend.limited = true }
    let client = AniListClient()
    let busy = (0..<40).map { _ in
        AniListPace.$background.withValue(true) { Task { _ = try? await client.run(Queries.mediaByIds, variables: ["ids": [base + 11]], as: PageData.self) } }
    }
    try? await Task.sleep(for: .seconds(1))
    var slowest = 0.0, allSaved = true, atOnce = true
    for i in 30...37 {
        let start = Date()
        let saving = Task { await m.handlePick(base + i) { await m.planToWatch(media(i)) } }
        await Task.yield(); await Task.yield()
        if m.picks(for: nil).contains(where: { $0.id == base + i }) { atOnce = false }
        if !(await saving.value) { allSaved = false }
        slowest = max(slowest, Date().timeIntervalSince(start))
        try? await Task.sleep(for: .milliseconds(500))
    }
    check(atOnce, "a pick you add makes room for the next one at once")
    check(allSaved && slowest < 2, "eight added quickly: each saved right away (slowest \(String(format: "%.2f", slowest)) s)")
    check(Pretend.locked { Pretend.refused } == 0, "AniList never had to say \"too many requests\"")
    for task in busy { task.cancel() }
    Pretend.locked { Pretend.limited = false; Pretend.drops = 1 }
    check(await m.planToWatch(media(38)) && Pretend.locked { Pretend.rows.filter { $0.mediaId == base + 38 }.count } == 1, "a dropped connection: tried again, on the list once")
    check(m.errorMessage == nil, "no error shown (\(m.errorMessage ?? "none"))")
    Pretend.locked { Pretend.drops = 9 }
    let kept = await m.handlePick(base + 39) { await m.planToWatch(media(39)) }
    check(!kept && m.picks(for: nil).first?.id == base + 39, "it can't be saved: the pick is back in its place")
    check(m.errorMessage?.contains("Ivory") == false && m.errorMessage?.contains("Umber") == false && m.errorMessage?.contains("Violet") == false && m.errorMessage?.contains("Story") == true, "and says which show (\(m.errorMessage ?? "none"))")
    m.logOut()
}

Task { @MainActor in
    await run()
    print(failed == 0 ? "\nall fine" : "\n\(failed) FAILED")
    exit(failed == 0 ? 0 : 1)
}
RunLoop.main.run()
