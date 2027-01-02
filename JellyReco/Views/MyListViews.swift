import SwiftUI

/// Not for me: every For You pick you turned down, with the lists' rows, search and sorting, by type
/// and category. Movies and shows are saved on your server, anime on AniList's private "Not for me"
/// list. Undo puts a title back in the running for For You.
struct NotForMeView: View {
    enum Sort: String, CaseIterable, Identifiable {
        case title = "Title"
        case type = "Type"
        case match = "Best match"
        case average = "Average score"
        case age = "Age rating"
        case year = "Year"
        var id: String { rawValue }
    }

    @Environment(AppModel.self) private var model
    @Environment(\.openDetails) private var openDetails
    @State private var type: TitleType = .all
    @State private var category: String?
    @State private var sort: Sort = .title
    @State private var text = ""
    @State private var index = ServerTitleIndex()
    @State private var detail: ExternalTitle?
    @State private var confirmClear = false

    private struct Row: Identifiable {
        let title: ExternalTitle
        let media: Media?
        let type: TitleType
        let name: String
        let categories: Set<String>
        var id: String { title.id }
        var score: Int? { media?.averageScore ?? title.score.map { Int(($0 * 10).rounded()) } }
    }

    private var all: [Row] {
        let every = type == .all
        let saved = model.externalNotForMe.map { t in
            Row(title: t, media: nil, type: TitleType(of: t), name: t.title,
                categories: TitleCategories.of(genres: t.genres, tags: [], everyType: every))
        }
        let anime = model.anilist.notForMeTitles.map { m in
            let t = model.anilist.title(for: m)
            return Row(title: t, media: m, type: TitleType(of: t), name: m.displayTitle(model.anilist.language),
                       categories: TitleCategories.of(genres: m.genres ?? [], tags: (m.tags ?? []).map(\.name).filter(TitleCategories.tags.contains),
                                                      everyType: every))
        }
        return saved + anime
    }

    private func fits(_ r: Row, _ ty: TitleType) -> Bool {
        guard ty == .all || r.type == ty else { return false }
        let t = text.trimmingCharacters(in: .whitespaces)
        return t.isEmpty || [r.name, r.title.title, r.title.originalTitle, r.media?.title.english, r.media?.title.romaji, r.media?.title.native]
            .compactMap { $0 }.contains { $0.localizedCaseInsensitiveContains(t) }
    }

    private func match(_ r: Row) -> Int? {
        if let media = r.media { return model.anilist.matcher.match(for: media) }
        return model.discovery.match(for: r.title)
    }

    private func age(_ r: Row) -> Int {
        ageRank(r.media.map { model.anilist.ages.rating(for: $0.id)?.label } ?? r.title.ageLabel)
    }

    private func sorted(_ rows: [Row]) -> [Row] {
        let byName: (Row, Row) -> Bool = { $0.name.localizedCompare($1.name) == .orderedAscending }
        func by(_ key: (Row) -> Int) -> [Row] {
            rows.map { ($0, key($0)) }.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : byName($0.0, $1.0) }.map(\.0)
        }
        switch sort {
        case .title: return rows.sorted(by: byName)
        case .type:
            let order = TitleType.allCases
            return by { -(order.firstIndex(of: $0.type) ?? 0) }
        case .match: return by { match($0) ?? -1 }
        case .average: return by { $0.score ?? 0 }
        case .age: return by(age)
        case .year: return by { $0.title.year ?? 0 }
        }
    }

    var body: some View {
        let all = all
        let rows = sorted(all.filter { r in fits(r, type) && (category.map { r.categories.contains($0) } ?? true) })
        List {
            controls(all, shown: rows.count)
                .listRowInsets(EdgeInsets(top: 16, leading: 16, bottom: 12, trailing: 16))
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
            if rows.isEmpty {
                Text(all.isEmpty ? "Nothing here. Titles you mark \"Not for me\" in For You appear here." : "No matches.")
                    .foregroundStyle(.secondary)
            } else {
                Text("Hidden from your picks. Swipe left on a title to bring it back.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .listRowSeparator(.hidden)
            }
            ForEach(rows) { row($0) }
        }
        .listStyle(.plain)
        .navigationTitle("Not for me")
        .searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "Filter this list")
        .refreshable {
            await model.loadAccountStorage()
            await model.anilist.refreshList()
        }
        .toolbar {
            // "Clear all" clears what's saved on the server; AniList titles are undone one by one.
            if !model.externalNotForMe.isEmpty {
                ToolbarItem(placement: .topBarTrailing) { Button("Clear all") { confirmClear = true } }
                ToolbarSpacer(.fixed, placement: .topBarTrailing)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker("Sort", selection: $sort) {
                        ForEach(Sort.allCases) { Text($0.rawValue).tag($0) }
                    }
                } label: { Image(systemName: "arrow.up.arrow.down") }
                .accessibilityLabel("Sort")
            }
        }
        .modifier(ServerIndexLoader(index: $index))
        .task { model.anilist.syncAccount() }
        .task(id: "\(sort.rawValue)|\(model.anilist.dismissed.count)") {
            guard sort == .age else { return }
            for m in model.anilist.notForMeTitles { model.anilist.ages.request(id: m.id, mal: m.idMal) }
        }
        .confirmationDialog("Clear Not for me?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear all", role: .destructive) { Task { await model.clearExternal(.notforme) } }
        } message: {
            Text(model.anilist.notForMeTitles.isEmpty
                 ? "These titles can be suggested on For You again."
                 : "Movies and shows here can be suggested on For You again. Anime on your AniList \"Not for me\" list stay: swipe left on one to undo it.")
        }
        .sheet(item: $detail) { ExternalDetailSheet(title: $0) }
    }

    /// Type on the left, that type's categories on the right.
    private func controls(_ all: [Row], shown: Int) -> some View {
        let names = Set(all.filter { type == .all || $0.type == type }.flatMap(\.categories))
            .sorted { $0.localizedCompare($1) == .orderedAscending }
        return HStack {
            Menu {
                ForEach(TitleType.allCases) { ty in
                    Button { type = ty; category = nil } label: {
                        Label("\(ty.label) (\(all.filter { fits($0, ty) }.count))", systemImage: ty == type ? "checkmark" : ty.symbol)
                    }
                }
            } label: {
                DropdownLabel(text: type.label, symbol: type.symbol, count: shown)
            }
            .menuStyle(.button)
            .buttonStyle(.glass)
            .accessibilityLabel("Type")
            Spacer(minLength: 8)
            Menu {
                CategoryMenuItems(genres: names.filter { !TitleCategories.tags.contains($0) },
                                  tags: names.filter(TitleCategories.tags.contains), selected: $category)
            } label: {
                DropdownLabel(text: category ?? "Any category", symbol: "square.grid.2x2")
            }
            .menuStyle(.button)
            .buttonStyle(.glass)
            .accessibilityLabel("Category")
        }
    }

    @ViewBuilder
    private func row(_ r: Row) -> some View {
        let owned = r.media.map { index.item(for: $0) } ?? index.item(for: r.title)
        Button {
            if let owned, let open = openDetails { open(owned) } else { detail = r.title }
        } label: {
            ListRow(imageURL: r.media.flatMap { $0.thumbURL.flatMap(URL.init(string:)) } ?? r.title.posterURL, title: r.name,
                    subtitle: r.media.map { [$0.formatLabel, $0.seasonLabel].compactMap { $0 }.joined(separator: " · ") } ?? r.title.metaLine,
                    placeholder: r.title.isMovie ? "film" : "tv", notOnServer: owned == nil) {
                ListScoreBadge(score: r.score)
                ListMatchBadge(value: match(r))
                ExternalAgeBubble(title: r.title)
            }
        }
        .buttonStyle(ListRowPressStyle())
        .contextMenu {
            Button("Details", systemImage: "info.circle") { detail = r.title }
            Button("Undo Not for me", systemImage: "arrow.uturn.backward") { undo(r) }
            Button(model.isOnMyList(r.title) ? "Remove from My List" : "Add to My List",
                   systemImage: model.isOnMyList(r.title) ? "bookmark.slash" : "bookmark") {
                Task { await model.toggleMyList(r.title) }
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button { undo(r) } label: { Label("Undo", systemImage: "arrow.uturn.backward") }.tint(.blue)
        }
    }

    private func undo(_ r: Row) { Task { await model.markExternalNotForMe(r.title, false) } }
}
