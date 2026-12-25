// The lists' "one row per show" (ShowGroups) on live AniList data: The Seven Deadly Sins and To Love Ru
// are one show each. swiftc <the models file> tools/showgroups/main.swift
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
struct Page: Decodable { struct D: Decodable { struct P: Decodable { var media: [Media] }; var Page: P }; var data: D }
func search(_ q: String) async throws -> [Media] {
    let query = "query($q:String){Page(perPage:40){media(search:$q,type:ANIME,sort:SEARCH_MATCH,format_in:[TV,TV_SHORT,ONA]){id format episodes season seasonYear title{romaji english} relations{edges{relationType node{id type format episodes title{romaji english}}}}}}}"
    var r = URLRequest(url: URL(string: "https://graphql.anilist.co")!)
    r.httpMethod = "POST"
    r.setValue("application/json", forHTTPHeaderField: "Content-Type")
    r.httpBody = try JSONSerialization.data(withJSONObject: ["query": query, "variables": ["q": q]])
    return try JSONDecoder().decode(Page.self, from: try await URLSession.shared.data(for: r).0).data.Page.media
}
var failed = false
for (q, count) in [("Nanatsu no Taizai", 7), ("To LOVE-Ru", 4)] {
    let first = q.lowercased()
    let groups = ShowGroups.group(try await search(q))
    let show = groups.first { $0[0].title.romaji?.lowercased() == first } ?? []
    print(show.count >= count ? "ok:" : "FAIL:", q, show.map { $0.title.english ?? $0.title.romaji ?? "?" })
    if show.count < count { failed = true }
}
if CommandLine.arguments.contains("wide") {
    for q in ["Fate", "Gundam", "Naruto", "Sword Art Online", "Shingeki no Kyojin", "Re:Zero", "Bleach", "Precure", "Kimetsu no Yaiba"] {
        for g in ShowGroups.group(try await search(q)) where g.count > 1 { print(" -", g.map { $0.title.romaji ?? "?" }.joined(separator: "  +  ")) }
    }
}
exit(failed ? 1 : 0)
