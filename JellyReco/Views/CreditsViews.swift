import SwiftUI

// Settings › About: where the data comes from, and everything others made that JellyReco is built with
// (Licences.json, made by tools/licences/make_licences.py). The PC's page: jellyreco/src/ui/credits.tsx.

struct CreditsSections: View {
    private static let source = URL(string: "https://github.com/HARDWELL9191/AniTrack/tree/third-party-sources")!

    /// The wording each one asks for, where it asks for one.
    private static let data: [(name: String, url: String, text: String)] = [
        ("AniList", "https://anilist.co", "Anime details, covers, your lists and what fans recommend."),
        ("Kitsu", "https://kitsu.app", "Age ratings of anime."),
        ("TheIntroDB", "https://theintrodb.org", "Times of intros, recaps and credits."),
        ("IntroDB", "https://introdb.app", "Contains data from IntroDB (introdb.app), available under the ODbL."),
        ("AniSkip", "https://aniskip.com", "Skip times from AniSkip (https://aniskip.com), available under the ODbL 1.0."),
        ("Anime season list", "https://github.com/Fribb/anime-lists", "Contains information from Fribb/anime-lists, which is made from anime-offline-database (manami-project), available under the ODbL 1.0, and Anime-Lists/anime-lists. JellyReco's shortened copy is available under the ODbL 1.0 too."),
    ]

    var body: some View {
        Section("Credits") {
            Link(destination: URL(string: "https://www.themoviedb.org")!) {
                HStack(spacing: 14) {
                    Image("TMDB").resizable().scaledToFit().frame(width: 40, height: 40)
                        .accessibilityLabel("TMDB")
                    Text("This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB.")
                        .font(.footnote)
                }
                .foregroundStyle(Color.primary)
            }
            ForEach(Self.data, id: \.name) { d in
                Link(destination: URL(string: d.url)!) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(d.name).foregroundStyle(Theme.accent)
                        // (verbatim: the address in it isn't a second link)
                        Text(verbatim: d.text).font(.footnote).foregroundStyle(Color.secondary)
                    }
                }
            }
        }
        Section {
            NavigationLink("Licences") { LicencesView() }
            Link("Source code of the player", destination: Self.source)
        } footer: {
            Text("JellyReco plays with mpv and FFmpeg, which are under the GNU Lesser General Public License (LGPL). Their source code, as used here, is on GitHub.\n\nJellyReco is an unofficial Jellyfin client, not affiliated with the Jellyfin project. Jellyfin is a trademark of Jellyfin, Inc.")
        }
    }
}

struct Licences: Decodable, Sendable {
    struct Part: Decodable, Hashable, Identifiable, Sendable {
        let name, version, licence, url: String
        let text: Int
        var id: String { name }
    }
    let parts: [Part]
    let texts: [String]

    nonisolated static func load() -> Licences? {
        Bundle.main.url(forResource: "Licences", withExtension: "json")
            .flatMap { try? Data(contentsOf: $0) }
            .flatMap { try? JSONDecoder().decode(Licences.self, from: $0) }
    }
}

struct LicencesView: View {
    @State private var licences: Licences?
    @State private var missing = false

    var body: some View {
        List {
            if let licences {
                Section {
                    ForEach(licences.parts) { part in
                        NavigationLink {
                            LicenceTextView(part: part, text: licences.texts[part.text])
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(part.name)
                                Text([part.version, part.licence].filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: {
                    Text("What JellyReco is made with, by the people who made it.")
                }
            } else if missing {
                Text("The licences couldn't be opened.").foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Licences")
        .task {
            guard licences == nil else { return }
            licences = await Task.detached { Licences.load() }.value
            missing = licences == nil
        }
    }
}

private struct LicenceTextView: View {
    let part: Licences.Part
    private let paragraphs: [String]

    init(part: Licences.Part, text: String) {
        self.part = part
        paragraphs = text.components(separatedBy: "\n\n")   // (drawn as you scroll: some are very long)
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 10) {
                ForEach(paragraphs.indices, id: \.self) { i in
                    Text(verbatim: paragraphs[i]).font(.system(.caption, design: .monospaced)).textSelection(.enabled)
                }
            }
            .padding()
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .navigationTitle(part.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let url = URL(string: part.url) {
                Link(destination: url) { Image(systemName: "safari") }.accessibilityLabel("Website")
            }
        }
    }
}
