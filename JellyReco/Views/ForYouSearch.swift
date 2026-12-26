import SwiftUI

/// For You's search: any title by name, to plan it right away. It follows the library picked above:
/// Anime and Anime Movies search AniList (Plan to watch: your Planning list), movie and show libraries
/// TMDB (My List), All everything. Anime always go to AniList once you're logged in, so those libraries
/// show them from AniList too, never twice.
struct ForYouSearch: View {
    /// Movies, shows or both, and whether only anime.
    struct Scope: Hashable {
        var animeOnly = false
        var movies: Bool?

        init(library: AniListLibrary?, collectionType: String?) {
            if let library {
                animeOnly = true
                movies = library == .movies
            } else {
                movies = collectionType == "movies" ? true : collectionType == "tvshows" ? false : nil
            }
        }

        var prompt: String {
            if animeOnly { return movies == true ? "Search anime movies to plan" : "Search anime to plan" }
            return movies.map { $0 ? "Search movies for My List" : "Search shows for My List" } ?? "Search movies, shows and anime"
        }
    }

    private struct Request: Hashable { let query: String; let scope: Scope; let loggedIn: Bool }

    @Environment(AppModel.self) private var model
    let query: String
    let scope: Scope
    @State private var results: [ExternalSearchHit] = []
    @State private var done: Request?
    @State private var error: String?
    @State private var index = ServerTitleIndex()
    @State private var detail: ExternalTitle?

    var body: some View {
        let request = Request(query: query, scope: scope, loggedIn: model.anilist.isLoggedIn)
        LazyVStack(spacing: 0) {
            if let error, done == request {
                ContentUnavailableView("The search didn't answer", systemImage: "exclamationmark.triangle", description: Text(error))
            } else if done != request && results.isEmpty {
                ProgressView().padding(40)
            } else if results.isEmpty {
                ContentUnavailableView.search(text: query)
            } else {
                ForEach(results) { hit in
                    ForYouSearchRow(hit: hit, index: index) { detail = $0 }
                    Divider().padding(.leading, 82)
                }
            }
        }
        .modifier(ServerIndexLoader(index: $index))
        .task(id: request) { await search(request) }
        .sheet(item: $detail) { ExternalDetailSheet(title: $0) }
    }

    private func search(_ request: Request) async {
        try? await Task.sleep(for: .milliseconds(350))   // while you type
        guard !Task.isCancelled else { return }
        let withAniList = scope.animeOnly || request.loggedIn
        var lists: [[ExternalSearchHit]] = []
        var failure: Error?
        if !scope.animeOnly, model.discovery.hasKey {
            for tv in [false, true] where scope.movies == nil || scope.movies == !tv {
                do {
                    lists.append(try await model.discovery.search(request.query, tv: tv)
                        .filter { !(withAniList && $0.isAnime) }.map { ExternalSearchHit(title: $0, media: nil) })
                } catch { failure = error }
            }
        }
        if withAniList {
            do {
                lists.append(try await model.anilist.search(request.query, movies: scope.movies)
                    .map { ExternalSearchHit(title: model.anilist.title(for: $0), media: $0) })
            } catch { failure = error }
        }
        guard !Task.isCancelled else { return }
        // The best of each site in turn, so neither buries the other's.
        results = (0..<(lists.map(\.count).max() ?? 0)).flatMap { i in lists.compactMap { i < $0.count ? $0[i] : nil } }
        error = lists.isEmpty ? failure?.localizedDescription : nil
        done = request
    }
}

struct ExternalSearchHit: Identifiable {
    let title: ExternalTitle
    let media: Media?
    var id: String { title.id }
}

/// One result: the lists' row with everything the lists show, and a button to plan it.
struct ForYouSearchRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openDetails) private var openDetails
    let hit: ExternalSearchHit
    let index: ServerTitleIndex
    let showDetail: (ExternalTitle) -> Void
    /// TMDB's search leaves out the runtime, seasons and keywords (which the match uses).
    @State private var full: ExternalTitle?
    @State private var busy = false

    private var title: ExternalTitle { full ?? hit.title }

    var body: some View {
        let t = title
        let owned = hit.media.map { index.item(for: $0) } ?? index.item(for: t)
        let status = hit.media.flatMap { model.anilist.entry(for: $0.id)?.status }
        let seen = hit.media == nil && model.externalSeen.contains { $0.id == t.id }
        HStack(spacing: 10) {
            Button { open(t, owned) } label: {
                ListRow(imageURL: hit.media?.thumbURL.flatMap(URL.init(string:)) ?? t.posterURL,
                        title: hit.media?.displayTitle(model.anilist.language) ?? t.title,
                        subtitle: subtitle(t, status: status, seen: seen),
                        placeholder: t.isMovie ? "film" : "tv", notOnServer: owned == nil, showsChevron: false) {
                    ListScoreBadge(score: hit.media?.averageScore ?? t.score.map { Int(($0 * 10).rounded()) })
                    ListMatchBadge(value: match(t, owned))
                    ExternalAgeBubble(title: t)
                }
            }
            .buttonStyle(ListRowPressStyle())
            action(t, owned, status: status, seen: seen)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .contextMenu {
            if let owned, let openDetails { Button("Open on your server", systemImage: "play.rectangle") { openDetails(owned) } }
            Button("Details", systemImage: "info.circle") { showDetail(t) }
            Button("Already seen", systemImage: "eye") { Task { await model.markSeenElsewhere(t) } }
            Button("Not for me", systemImage: "hand.thumbsdown") { Task { await model.markExternalNotForMe(t) } }
        }
        .task(id: hit.id) { if hit.media == nil { full = await model.discovery.details(hit.title) } }
    }

    private func open(_ t: ExternalTitle, _ owned: BaseItem?) {
        if let owned, let openDetails { openDetails(owned) } else { showDetail(t) }
    }

    private func match(_ t: ExternalTitle, _ owned: BaseItem?) -> Int? {
        if let media = hit.media { return model.anilist.matcher.match(for: media) }
        if let owned { return model.reco.match(for: owned) }
        return full == nil ? nil : model.discovery.match(for: t)
    }

    /// Where it is already, then the lists' usual facts.
    private func subtitle(_ t: ExternalTitle, status: ListStatus?, seen: Bool) -> String {
        let facts = hit.media.map { [$0.formatLabel, $0.seasonLabel].compactMap { $0 }.joined(separator: " · ") } ?? t.metaLine
        let place = status.map { $0 == .PLANNING ? "Planned" : $0.label } ?? (seen ? "Already seen" : hit.media == nil && model.isOnMyList(t) ? "On My List" : nil)
        return [place, facts].compactMap { $0 }.joined(separator: " · ")
    }

    /// On your server: opens it. On another list already: its icon. Anything else: plan it.
    @ViewBuilder
    private func action(_ t: ExternalTitle, _ owned: BaseItem?, status: ListStatus?, seen: Bool) -> some View {
        if owned != nil {
            round("play.fill", "Open on your server") { open(t, owned) }
        } else if let status, status != .PLANNING {
            round(status.symbol, status.label) { showDetail(t) }
        } else if seen {
            round("eye", "Already seen") { showDetail(t) }
        } else {
            let on = model.isOnMyList(t)
            let label = hit.media != nil ? (on ? "Remove from Planning" : "Plan to watch") : (on ? "Remove from My List" : "Add to My List")
            round(on ? "checkmark" : "plus", label) {
                busy = true
                Task { await model.toggleMyList(t); busy = false }
            }
            .disabled(busy)
        }
    }

    private func round(_ symbol: String, _ label: String, run: @escaping () -> Void) -> some View {
        Button(action: run) { Image(systemName: symbol).font(.footnote.weight(.semibold)).frame(width: 18, height: 18) }
            .buttonStyle(.glass)
            .buttonBorderShape(.circle)
            .controlSize(.small)
            .fixedSize()
            .accessibilityLabel("\(label): \(title.title)")
    }
}
