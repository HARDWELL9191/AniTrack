// The lists' "one row per show" (ShowGroups) on live AniList data: seasons with their own names are one
// show, sequels are their own. swiftc <the models file> AnimeSeries.swift AnimeSeriesData.swift DiskCache.swift tools/showgroups/main.swift
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
struct Answer: Decodable { struct D: Decodable { struct P: Decodable { var media: [Media] }; var Page: P }; var data: D }
let shows: [(String, [Int])] = [
    ("The Seven Deadly Sins", [20789, 21385, 99539, 108928, 116752]), ("Four Knights of the Apocalypse", [148862, 176292]),
    ("To Love Ru", [3455, 9181, 13663, 20995]), ("Naruto", [20]), ("Naruto Shippuden", [1735]), ("Boruto", [97938]),
    ("Dragon Ball", [223]), ("Dragon Ball Z", [813]), ("Dragon Ball GT", [225]), ("Dragon Ball Super", [21175]),
    ("Fairy Tail", [6702, 20626, 99749]), ("Fairy Tail: 100 Years Quest", [139095]),
    ("Sword Art Online", [11757, 20594, 100182, 108759, 114308]), ("Gun Gale Online", [100183, 167141]),
    ("Mushoku Tensei", [108465, 127720, 146065, 166873, 178789]), ("KonoSuba", [21202, 21699, 136804, 187924]),
]
let query = "query($ids:[Int]){Page(perPage:50){media(id_in:$ids,type:ANIME){id format episodes season seasonYear title{romaji english} relations{edges{relationType node{id type format episodes title{romaji english}}}}}}}"
var request = URLRequest(url: URL(string: "https://graphql.anilist.co")!)
request.httpMethod = "POST"
request.setValue("application/json", forHTTPHeaderField: "Content-Type")
request.httpBody = try JSONSerialization.data(withJSONObject: ["query": query, "variables": ["ids": shows.flatMap(\.1)]])
let media = try JSONDecoder().decode(Answer.self, from: try await URLSession.shared.data(for: request).0).data.Page.media
var failed = media.count != shows.flatMap(\.1).count
func check(_ ok: Bool, _ what: String) { print(ok ? "ok:" : "FAIL:", what); if !ok { failed = true } }
print("loaded", media.count)
// First with the built-in copy (offline), then with the list as it is online now.
for source in ["built-in", "online"] {
    if source == "online" {
        _ = await AnimeSeries.refresh(force: true)
        // (304 on a second try: the first one already saved it.)
        check([200, 304].contains(AnimeSeries.lastStatus), "the season list was fetched online (HTTP \(AnimeSeries.lastStatus))")
        check((DiskCache.load(AnimeSeries.Saved.self, name: "anime-series-v2")?.text.count ?? 0) > 10_000, "and saved")
        let again = await AnimeSeries.refresh(force: true)
        check(AnimeSeries.lastStatus == 304 && !again, "unchanged list isn't downloaded again (HTTP \(AnimeSeries.lastStatus))")
        let quiet = await AnimeSeries.refresh()
        check(!quiet, "not asked again within 6 hours")
    }
    let groups = ShowGroups.group(media)
    for (name, want) in shows {
        let g = groups.first { $0.contains { $0.id == want[0] } } ?? []
        check(Set(g.map(\.id)) == Set(want) && g.first?.id == want[0],
              "\(source): \(name), one row: " + g.map { $0.title.english ?? $0.title.romaji ?? "?" }.joined(separator: " + "))
    }
}
exit(failed ? 1 : 0)
