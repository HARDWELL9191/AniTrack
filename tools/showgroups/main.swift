// The lists' "one row per show" (ShowGroups) on live AniList data: seasons with their own names are one
// show, sequels are their own. swiftc <the models file> <AnimeSeriesData.swift> tools/showgroups/main.swift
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
let groups = ShowGroups.group(media)
var failed = media.count != shows.flatMap(\.1).count
print("loaded", media.count)
for (name, want) in shows {
    let g = groups.first { $0.contains { $0.id == want[0] } } ?? []
    let ok = Set(g.map(\.id)) == Set(want) && g.first?.id == want[0]
    print(ok ? "ok:" : "FAIL:", name, "is one row:", g.map { $0.title.english ?? $0.title.romaji ?? "?" }.joined(separator: " + "))
    if !ok { failed = true }
}
exit(failed ? 1 : 0)
