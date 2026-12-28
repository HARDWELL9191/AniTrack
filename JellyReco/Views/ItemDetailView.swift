import SwiftUI
import UIKit

struct ItemDetailView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    let item: BaseItem

    @State private var detail: BaseItem?
    @State private var seasons: [BaseItem] = []
    @State private var selectedSeason: String?
    @State private var episodesSeason: String?
    @State private var episodesLoading = false
    @State private var episodes: [BaseItem] = []
    @State private var nextUp: BaseItem?
    @State private var similar: [BaseItem] = []
    @State private var extras: [BaseItem] = []
    @State private var children: [BaseItem] = []
    @State private var sourceIndex = 0
    @State private var audioIndex: Int?
    @State private var subtitleIndex: Int?
    @State private var expanded = false
    @State private var showMediaInfo = false
    @State private var showIdentify = false
    /// The item and content version the page last loaded completely.
    @State private var loadedKey: String?

    private var current: BaseItem { detail ?? item }
    private var loadKey: String { "\(item.id)#\(model.contentVersion)" }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                header
                actions.padding(.horizontal)
                overview.padding(.horizontal)
                if current.kind == .series || current.kind == .season { episodesSection }
                if current.kind == .boxSet || current.kind == .folder || current.kind == .playlist {
                    childrenSection
                }
                if !(current.chapters ?? []).isEmpty && current.kind.isPlayableVideo { chaptersSection }
                castSection
                if !extras.isEmpty { Shelf(title: "Extras", items: extras, landscape: true, playOnTap: true) }
                if !similar.isEmpty { Shelf(title: "More like this on your server", items: similar) }
                infoSection.padding(.horizontal)
            }
            .padding(.bottom, 30)
        }
        .ignoresSafeArea(edges: .top)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if [.movie, .series, .season, .episode, .video].contains(current.kind) {
                    Button {
                        Task { await model.toggleMyList(current) }
                    } label: {
                        Image(systemName: model.isOnMyList(current) ? "bookmark.fill" : "bookmark")
                    }
                    .accessibilityLabel("My List")
                    .accessibilityAddTraits(model.isOnMyList(current) ? .isSelected : [])
                }
                Button {
                    Task { await model.toggleFavorite(current) }
                } label: {
                    Image(systemName: model.isFavorite(current) ? "heart.fill" : "heart")
                        .foregroundStyle(model.isFavorite(current) ? Theme.pink : .primary)
                }
                .accessibilityLabel("Favourite")
                .accessibilityAddTraits(model.isFavorite(current) ? .isSelected : [])
                Menu {
                    Button(model.isPlayed(current) ? "Mark as unwatched" : "Mark as watched",
                           systemImage: model.isPlayed(current) ? "eye.slash" : "checkmark.circle") {
                        Task { await model.togglePlayed(current) }
                    }
                    if current.kind.isPlayableVideo { Button("Media info", systemImage: "info.circle") { showMediaInfo = true } }
                    ForEach(externalLinks) { link in
                        Button(link.name, systemImage: "safari") { openURL(link.url) }
                    }
                    if model.isAdmin {
                        if IdentifySheet.canIdentify(current) {
                            Button("Identify", systemImage: "magnifyingglass") { showIdentify = true }
                        }
                        Button("Refresh metadata", systemImage: "arrow.clockwise") { Task { await refreshMetadata() } }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
                .accessibilityLabel("More")
            }
        }
        // Loads again after playback / watched changes elsewhere (contentVersion), so the page
        // never keeps showing the old "Resume from…" or watched state; coming back to the page
        // (from a person, a genre…) with nothing changed doesn't load it all again.
        .task(id: loadKey) {
            guard loadedKey != loadKey else { return }
            await load()
        }
        // Track numbers belong to one version: another version starts from its defaults.
        .onChange(of: sourceIndex) { _, _ in audioIndex = nil; subtitleIndex = nil }
        .sheet(isPresented: $showIdentify) { IdentifySheet(item: current) }
        .sheet(isPresented: $showMediaInfo) {
            MediaInfoSheet(item: current, sourceIndex: sourceIndex).presentationDetents([.medium, .large])
        }
    }

    // MARK: Header

    private var header: some View {
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: model.client?.backdropURL(current) ?? model.client?.landscapeURL(current, width: 1280))
                .frame(height: 300)
                .frame(maxWidth: .infinity)
                .clipped()
                .overlay(LinearGradient(colors: [.clear, .clear, Color(.systemBackground)], startPoint: .top, endPoint: .bottom))
            HStack(alignment: .bottom, spacing: 14) {
                if current.kind != .episode {
                    RemoteImage(url: model.client?.posterURL(current, width: 360))
                        .frame(width: ScreenFit.x(120), height: ScreenFit.x(180))
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .bigCoverBubbles(match: model.settings.showRatingBadges ? model.reco.match(for: current) : nil) {
                            if let age = model.reco.ageLabel(for: current) { GlassLabel(text: age) }
                        }
                        .shadow(color: .black.opacity(0.3), radius: 10, y: 5)
                }
                VStack(alignment: .leading, spacing: 6) {
                    if let logo = model.client?.logoURL(current), current.kind != .episode {
                        // The title as a logo: press and hold to copy its name.
                        RemoteImage(url: logo, contentMode: .fit)
                            .frame(maxWidth: 220, maxHeight: 70, alignment: .leading)
                            .contextMenu {
                                Button { UIPasteboard.general.string = current.displayName } label: {
                                    Label("Copy Title", systemImage: "doc.on.doc")
                                }
                            }
                    } else {
                        if current.kind == .episode, let s = current.seriesName {
                            SelectableText(text: s, style: .subheadline, weight: .semibold, color: .secondaryLabel)
                        }
                        SelectableText(text: current.displayName, style: .title2, weight: .bold, lineLimit: 3)
                    }
                    let subtitle = current.subtitleLine
                    if !subtitle.isEmpty {
                        SelectableText(text: subtitle, style: .caption1, color: .secondaryLabel)
                    }
                    HStack(spacing: 10) {
                        RatingLabel(item: current)
                        ListMatchBadge(value: model.reco.match(for: current))
                        if let age = model.reco.ageLabel(for: current) { GlassLabel(text: age) }
                    }
                }
            }
            .padding(.horizontal)
        }
    }

    // MARK: Actions

    @ViewBuilder
    private var actions: some View {
        let playTarget = current.kind == .series || current.kind == .season ? nextUp : current
        let canPlay = current.kind.isPlayableVideo || playTarget != nil
        VStack(alignment: .leading, spacing: 10) {
            if canPlay {
                let resume = playTarget.flatMap { model.userData(for: $0)?.playbackPositionTicks } ?? 0
                GlassEffectContainer(spacing: 10) {
                    HStack(spacing: 10) {
                        Button {
                            playCurrent(from: nil)
                        } label: {
                            VStack(spacing: 2) {
                                Label(resume > 0 ? "Resume" : "Play", systemImage: "play.fill").font(.headline)
                                if let t = playTarget, current.kind != t.kind, let label = t.episodeLabel {
                                    Text(label + (t.name.map { " · \($0)" } ?? "")).font(.caption2).lineLimit(1)
                                } else if resume > 0 {
                                    Text("from \(Fmt.clock(Fmt.seconds(resume)))").font(.caption2)
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.tintedGlass)
                        if resume > 0 {
                            Button { playCurrent(from: 0) } label: {
                                Image(systemName: "arrow.counterclockwise").font(.headline).frame(width: 44)
                            }
                            .buttonStyle(.glass)
                            .accessibilityLabel("Play from beginning")
                        }
                        if trailerAvailable {
                            Button { Task { await playTrailer() } } label: {
                                Image(systemName: "film.stack").font(.headline).frame(width: 44)
                            }
                            .buttonStyle(.glass)
                            .accessibilityLabel("Trailer")
                        }
                        Button { Task { await model.togglePlayed(current) } } label: {
                            Image(systemName: model.isPlayed(current) ? "checkmark.circle.fill" : "checkmark.circle")
                                .font(.headline).frame(width: 44)
                        }
                        .buttonStyle(.glass)
                        .accessibilityLabel("Watched")
                        .accessibilityAddTraits(model.isPlayed(current) ? .isSelected : [])
                    }
                    .controlSize(.large)
                }
            }
            if current.kind.isPlayableVideo { trackPickers }
        }
    }

    /// Version / audio / subtitle picked before pressing play (Swiftfin's item page options).
    @ViewBuilder
    private var trackPickers: some View {
        let sources = current.mediaSources ?? []
        let source = sources.indices.contains(sourceIndex) ? sources[sourceIndex] : sources.first
        let streams = source?.mediaStreams ?? current.mediaStreams ?? []
        let audio = streams.filter(\.isAudio)
        let subs = streams.filter(\.isSubtitle)
        if sources.count > 1 || audio.count > 1 || !subs.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    if sources.count > 1 {
                        Menu {
                            Picker("Version", selection: $sourceIndex) {
                                ForEach(sources.indices, id: \.self) { i in Text(sources[i].name ?? "Version \(i + 1)").tag(i) }
                            }
                        } label: { pill(source?.name ?? "Version", symbol: "square.stack") }
                    }
                    if audio.count > 1 {
                        Menu {
                            Picker("Audio", selection: $audioIndex) {
                                Text("Default").tag(Int?.none)
                                ForEach(audio, id: \.index) { Text($0.label).tag(Int?.some($0.index)) }
                            }
                        } label: { pill(audio.first { $0.index == audioIndex }?.label ?? "Audio: default", symbol: "waveform") }
                    }
                    if !subs.isEmpty {
                        Menu {
                            Picker("Subtitles", selection: $subtitleIndex) {
                                Text("Default").tag(Int?.none)
                                Text("Off").tag(Int?.some(-1))
                                ForEach(subs, id: \.index) { Text($0.label).tag(Int?.some($0.index)) }
                            }
                        } label: {
                            pill(subtitleIndex == -1 ? "Subtitles off" : (subs.first { $0.index == subtitleIndex }?.label ?? "Subtitles: default"),
                                 symbol: "captions.bubble")
                        }
                    }
                }
            }
            .scrollClipDisabled()
        }
    }

    private func pill(_ text: String, symbol: String) -> some View {
        Label(text, systemImage: symbol)
            .font(.caption.weight(.semibold))
            .lineLimit(1)
            .padding(.horizontal, 12).padding(.vertical, 8)
            .glassEffect(.regular, in: .capsule)
    }

    private func playCurrent(from start: Double?) {
        let target = current.kind == .series || current.kind == .season ? (nextUp ?? current) : current
        let sources = current.mediaSources ?? []
        let sourceId = sources.indices.contains(sourceIndex) && sources.count > 1 ? sources[sourceIndex].id : nil
        model.play(target, from: start, audio: audioIndex, subtitle: subtitleIndex, mediaSourceId: sourceId)
    }

    private var trailerAvailable: Bool {
        (current.localTrailerCount ?? 0) > 0 || !(current.remoteTrailers ?? []).isEmpty
    }

    private func playTrailer() async {
        if (current.localTrailerCount ?? 0) > 0, let client = model.client,
           let trailer = try? await client.localTrailers(current.id).first {
            model.play(trailer, from: 0)
        } else if let url = current.remoteTrailers?.first?.url.flatMap(URL.init(string:)) {
            openURL(url)
        }
    }

    // MARK: Overview

    @ViewBuilder
    private var overview: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let tagline = current.taglines?.first, !tagline.isEmpty {
                SelectableText(text: tagline, style: .headline, italic: true)
            }
            let text = current.plainOverview
            if !text.isEmpty {
                let hidden = model.settings.hideSpoilers && current.kind == .episode && !model.isPlayed(current) && !expanded
                // Double-tap or press and hold to select; a single tap still expands it.
                SelectableText(text: hidden ? "Overview hidden until you've watched this episode. Tap to show." : text,
                               style: .subheadline, color: .secondaryLabel, lineLimit: expanded ? nil : 5,
                               onTap: { expanded.toggle() })
            }
            if let genres = current.genres, !genres.isEmpty {
                FlowLayout {
                    ForEach(genres, id: \.self) { g in
                        NavigationLink(value: GenreLink(name: g, parentId: nil)) { Chip(text: g) }
                            .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    // MARK: Seasons & episodes

    /// AniReco's episodes block: "Episodes" header with a glass season dropdown, then every
    /// episode of the season in one endless list (rows are built lazily as you scroll).
    @ViewBuilder
    private var episodesSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Episodes").font(.headline)
                Spacer()
                if current.kind == .series && !seasons.isEmpty { seasonMenu }
            }
            LazyVStack(alignment: .leading, spacing: 14) {
                // In the Specials season, whatever numbers its files have (Jellyfin can't number "NCOP").
                let inSpecials = seasons.first { $0.id == selectedSeason }?.isSpecialsSeason == true
                ForEach(episodes) { ep in
                    EpisodeRow(episode: ep, special: inSpecials || ep.isSpecialEpisode)
                }
            }
            // Only while loading: a failed load or an empty season doesn't spin forever.
            if episodes.isEmpty && episodesLoading {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Loading episodes…").foregroundStyle(.secondary)
                }
            }
        }
        .padding(.horizontal)
        .onChange(of: selectedSeason) { _, _ in
            Task { await loadEpisodes() }
        }
    }

    // MARK: Season dropdown (AniReco)

    private var seasonMenu: some View {
        let selected = seasons.first { $0.id == selectedSeason }
        return Menu {
            ForEach(seasons) { season in
                Button {
                    selectedSeason = season.id
                } label: {
                    if season.id == selectedSeason {
                        Label(season.displayName, systemImage: "checkmark")
                    } else {
                        Text(season.displayName)
                    }
                    Text(seasonDetail(season))
                }
            }
            if let selected {
                Divider()
                Button(model.isPlayed(selected) ? "Mark \(selected.displayName) unwatched" : "Mark \(selected.displayName) watched",
                       systemImage: model.isPlayed(selected) ? "circle" : "checkmark.circle") {
                    // togglePlayed bumps contentVersion, which reloads the page and its episodes.
                    Task { await model.togglePlayed(selected) }
                }
            }
        } label: {
            HStack(spacing: 6) {
                Text(selected?.displayName ?? "Season")
                Image(systemName: "chevron.down").font(.caption.weight(.semibold))
            }
            .menuButtonHeight()   // same size as every other dropdown
            .font(.subheadline.weight(.semibold))
        }
        .menuStyle(.button)
        .buttonStyle(.glass)
    }

    private func seasonDetail(_ season: BaseItem) -> String {
        var parts: [String] = []
        if let year = season.productionYear { parts.append(String(year)) }
        if let count = season.childCount { parts.append("\(count) eps") }
        if model.isPlayed(season) { parts.append("Watched") }
        return parts.joined(separator: " · ")
    }

    @ViewBuilder
    private var childrenSection: some View {
        if !children.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("\(children.count) items").font(.title3.bold()).padding(.horizontal)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: ScreenFit.x(104)), spacing: 12)], spacing: 16) {
                    ForEach(children) { c in
                        NavigationLink(value: ItemLink(item: c)) { PosterCard(item: c, width: ScreenFit.x(104)) }
                            .buttonStyle(PressStyle())
                    }
                }
                .padding(.horizontal)
            }
        }
    }

    private var chaptersSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Chapters").font(.title3.bold()).padding(.horizontal)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 12) {
                    ForEach(Array((current.chapters ?? []).enumerated()), id: \.offset) { i, ch in
                        Button {
                            model.play(current, from: Fmt.seconds(ch.startPositionTicks))
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                RemoteImage(url: model.client?.chapterImageURL(itemId: current.id, index: i, tag: ch.imageTag))
                                    .frame(width: ScreenFit.x(180), height: ScreenFit.x(101))
                                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                                Text(ch.name ?? "Chapter \(i + 1)").font(.caption.weight(.semibold)).lineLimit(1)
                                Text(Fmt.clock(Fmt.seconds(ch.startPositionTicks))).font(.caption2).foregroundStyle(.secondary)
                            }
                            .frame(width: ScreenFit.x(180), alignment: .leading)
                        }
                        .buttonStyle(PressStyle())
                    }
                }
                .padding(.horizontal)
            }
            .scrollClipDisabled()
        }
    }

    @ViewBuilder
    private var castSection: some View {
        let people = current.people ?? []
        if !people.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Cast & crew").font(.title3.bold()).padding(.horizontal)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        // By position: one person can be listed twice (director and writer).
                        ForEach(Array(people.prefix(40).enumerated()), id: \.offset) { _, p in
                            NavigationLink(value: PersonLink(id: p.id, name: p.name ?? "")) {
                                VStack(spacing: 4) {
                                    RemoteImage(url: model.client?.personImageURL(p), placeholderSymbol: "person.fill")
                                        .frame(width: ScreenFit.x(76), height: ScreenFit.x(76))
                                        .clipShape(Circle())
                                    Text(p.name ?? "").font(.caption.weight(.semibold)).lineLimit(2)
                                        .multilineTextAlignment(.center)
                                    Text(p.role.flatMap { $0.isEmpty ? nil : $0 } ?? p.type ?? "")
                                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                }
                                .frame(width: ScreenFit.x(86))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal)
                }
            }
        }
    }

    @ViewBuilder
    private var infoSection: some View {
        let c = current
        VStack(alignment: .leading, spacing: 8) {
            Text("Information").font(.title3.bold())
            Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 6) {
                if let d = c.premiereDate { infoRow("Released", d.formatted(date: .long, time: .omitted)) }
                if let age = c.ageLabel { infoRow("Rated", age) }
                if let rt = c.runtimeSeconds, rt > 0 { infoRow("Runtime", Fmt.runtime(rt)) }
                if let st = c.studios?.compactMap(\.name), !st.isEmpty { infoRow("Studio", st.joined(separator: ", ")) }
                let directors = (c.people ?? []).filter { $0.type == "Director" }.compactMap(\.name)
                if !directors.isEmpty { infoRow("Director", directors.joined(separator: ", ")) }
                let writers = (c.people ?? []).filter { $0.type == "Writer" }.compactMap(\.name)
                if !writers.isEmpty { infoRow("Writers", writers.prefix(3).joined(separator: ", ")) }
                if let status = c.status, c.kind == .series { infoRow("Status", status) }
                if let air = c.airDays, !air.isEmpty { infoRow("Airs", air.joined(separator: ", ") + (c.airTime.map { " · \($0)" } ?? "")) }
                if let src = c.mediaSources?.first {
                    if let size = src.size { infoRow("File", "\(src.container?.uppercased() ?? "") · \(Fmt.bytes(size))") }
                    let v = (src.mediaStreams ?? []).first(where: \.isVideo)
                    if let v { infoRow("Video", [v.codec?.uppercased(), v.width.flatMap { w in v.height.map { "\(w)×\($0)" } }, v.videoRangeType].compactMap { $0 }.joined(separator: " · ")) }
                    if let a = (src.mediaStreams ?? []).first(where: \.isAudio) { infoRow("Audio", a.label) }
                }
            }
            .font(.subheadline)
        }
    }

    private func infoRow(_ title: String, _ value: String) -> some View {
        GridRow {
            // The title column never gives up width to a long value (no one-letter-wide column).
            Text(title).foregroundStyle(.secondary).fixedSize()
            Text(value).textSelection(.enabled)
        }
    }

    struct LinkItem: Identifiable {
        var id: String { name }
        let name: String
        let url: URL
    }

    private var externalLinks: [LinkItem] {
        var out: [LinkItem] = []
        for link in current.externalUrls ?? [] {
            if let name = link.name, let s = link.url, let url = URL(string: s), !out.contains(where: { $0.name == name }) {
                out.append(LinkItem(name: name, url: url))
            }
        }
        return out
    }

    // MARK: Loading

    private func load() async {
        guard let client = model.client else { return }
        let key = loadKey
        // A different item (the view reused for another page): start from a clean page.
        if let shown = detail, shown.id != item.id { resetForNewItem() }
        do {
            let full = try await client.item(item.id)
            detail = full
            switch full.kind {
            case .series:
                async let s = client.seasons(seriesId: full.id)
                // Where you were, else Season 1; specials only once the seasons are watched.
                async let n = model.seriesStart(seriesId: full.id)
                seasons = ((try? await s) ?? []).filter { (model.user?.configuration?.displayMissingEpisodes ?? false) || $0.locationType != "Virtual" }
                    .specialsLast()
                nextUp = await n
                // Opens on the season you're watching, else the first one you haven't finished;
                // Specials only once every season is watched.
                let regular = seasons.filter { !$0.isSpecialsSeason }
                if selectedSeason == nil {
                    let upSeason = seasons.first { $0.id == nextUp?.seasonId }
                    selectedSeason = (upSeason?.isSpecialsSeason == false ? upSeason?.id : nil)
                        ?? regular.first(where: { !model.isPlayed($0) })?.id
                        ?? seasons.first(where: { !model.isPlayed($0) })?.id
                        ?? seasons.first?.id
                }
                // Nothing started yet: Play starts the first season, not a special.
                if nextUp == nil { nextUp = try? await client.episodes(seriesId: full.id, seasonId: regular.first?.id, limit: 1).first }
                await loadEpisodes(force: true)
            case .season:
                selectedSeason = full.id
                await loadEpisodes(force: true)
                nextUp = AppModel.rewatching(episodes) ?? episodes.first { !model.isPlayed($0) } ?? episodes.first
            case .boxSet, .folder, .playlist:
                var q = JellyfinClient.ItemQuery()
                q.parentId = full.id
                q.recursive = false
                q.sortBy = full.kind == .playlist ? [] : ["ProductionYear", "PremiereDate", "SortName"]
                q.limit = 500
                children = (try? await client.items(q).items) ?? []
            default:
                break
            }
            if [.movie, .series, .episode].contains(full.kind) {
                // Extras don't change with watched state: fetched once per page.
                if extras.isEmpty { extras = (try? await client.specialFeatures(full.id)) ?? [] }
                // AI-ranked, local only: unwatched titles on your server closest to this one.
                // Worked out once per page; what you watched meanwhile leaves it.
                if similar.isEmpty { similar = Array(await model.reco.moreLike(full).prefix(16)) } else { similar.removeAll { model.isPlayed($0) } }
            }
            if !Task.isCancelled { loadedKey = key }
        } catch {
            model.report(error)
        }
    }

    private func resetForNewItem() {
        detail = nil
        seasons = []; selectedSeason = nil
        episodes = []; episodesSeason = nil; episodesLoading = false
        nextUp = nil
        similar = []; extras = []; children = []
        sourceIndex = 0; audioIndex = nil; subtitleIndex = nil
        expanded = false
        loadedKey = nil
    }

    /// The selected season's episodes. Only the latest selection's answer is shown (switching
    /// seasons quickly used to let an older, slower answer win), and the season change that the
    /// first load makes doesn't load the same episodes a second time.
    private func loadEpisodes(force: Bool = false) async {
        guard let client = model.client else { return }
        let season = selectedSeason
        if !force, season == episodesSeason, episodesLoading || !episodes.isEmpty { return }
        episodesSeason = season
        episodesLoading = true
        let seriesId = current.kind == .series ? current.id : (current.seriesId ?? current.parentId ?? current.id)
        let eps = (try? await client.episodes(seriesId: seriesId, seasonId: season)) ?? []
        // A cancelled load (the page reloading or going away) keeps what's shown.
        guard selectedSeason == season, !Task.isCancelled else { return }
        episodesLoading = false
        episodes = eps.filter { (model.user?.configuration?.displayMissingEpisodes ?? false) || $0.locationType != "Virtual" }
    }

    private func refreshMetadata() async {
        guard let client = model.client else { return }
        do {
            try await client.send("POST", "/Items/\(current.id)/Refresh", query: [
                "metadataRefreshMode": "FullRefresh", "imageRefreshMode": "FullRefresh",
                "replaceAllMetadata": false, "replaceAllImages": false,
            ])
        } catch { model.report(error) }
    }
}

/// AniReco's episode row: thumbnail, "Episode N" caption, title, description that expands
/// on tap. Jellyfin extras kept: tap the thumbnail to play, progress bar, watched check.
struct EpisodeRow: View {
    @Environment(AppModel.self) private var model
    let episode: BaseItem
    var special = false
    @State private var expanded = false

    var body: some View {
        let data = model.userData(for: episode)
        let hideSpoiler = model.settings.hideSpoilers && !(data?.played ?? false)
        let overview = episode.plainOverview   // strips HTML: once per render, not three times
        HStack(alignment: .top, spacing: 12) {
            Button { model.play(episode) } label: {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(.fill.tertiary)
                    .frame(width: ScreenFit.x(128), height: ScreenFit.x(72))
                    .overlay {
                        RemoteImage(url: model.client?.landscapeURL(episode, width: 400))
                            .blur(radius: hideSpoiler ? 14 : 0)
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                    .overlay { GlassIcon(symbol: "play.fill", tint: .black.opacity(0.3)) }
                    .overlay(alignment: .bottom) {
                        if let p = data?.playedPercentage, p > 0, p < 100 { ProgressBar(value: p / 100).padding(5) }
                    }
                    .overlay(alignment: .topTrailing) {
                        if data?.played ?? false { GlassIcon(symbol: "checkmark", tint: Theme.accent.opacity(0.55)).padding(4) }
                    }
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel("Play \(episode.displayName)")
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    let word = special ? "Special" : "Episode"
                    Text(episode.indexNumber.map { "\(word) \($0)" } ?? word)
                    if let rt = episode.runtimeSeconds { Text("· \(Fmt.runtime(rt))") }
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                Text(episode.displayName)
                    .font(.subheadline.weight(.semibold))
                    .lineLimit(2)
                if (!hideSpoiler || expanded) && !overview.isEmpty {
                    Text(overview)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(expanded ? nil : 3)
                }
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        .onTapGesture {
            guard !overview.isEmpty else { return }
            withAnimation(.snappy) { expanded.toggle() }
        }
        .itemActions(episode)
    }
}

// MARK: - Media info

struct MediaInfoSheet: View {
    @Environment(\.dismiss) private var dismiss
    let item: BaseItem
    let sourceIndex: Int

    var body: some View {
        NavigationStack {
            List {
                let sources = item.mediaSources ?? []
                ForEach(Array(sources.enumerated()), id: \.offset) { i, src in
                    Section(src.name ?? "Version \(i + 1)") {
                        if let c = src.container { LabeledContent("Container", value: c.uppercased()) }
                        if let s = src.size { LabeledContent("Size", value: Fmt.bytes(s)) }
                        if let b = src.bitrate { LabeledContent("Bitrate", value: Fmt.bitrate(b)) }
                        if let p = src.path { LabeledContent("Path") { Text(p).font(.caption).textSelection(.enabled) } }
                    }
                    ForEach(src.mediaStreams ?? [], id: \.index) { stream in
                        Section("\(stream.type ?? "Stream") #\(stream.index)") {
                            LabeledContent("Title", value: stream.label)
                            if let c = stream.codec { LabeledContent("Codec", value: c.uppercased() + (stream.profile.map { " (\($0))" } ?? "")) }
                            if let l = stream.languageName { LabeledContent("Language", value: l) }
                            if let w = stream.width, let h = stream.height { LabeledContent("Resolution", value: "\(w)×\(h)") }
                            if let r = stream.videoRangeType { LabeledContent("Range", value: r) }
                            if let d = stream.bitDepth { LabeledContent("Bit depth", value: "\(d)-bit") }
                            if let f = stream.realFrameRate ?? stream.averageFrameRate { LabeledContent("Frame rate", value: String(format: "%.3f fps", f)) }
                            if let ch = stream.channelLayout ?? stream.channels.map({ "\($0) ch" }) { LabeledContent("Channels", value: ch) }
                            if let sr = stream.sampleRate { LabeledContent("Sample rate", value: "\(sr) Hz") }
                            if let b = stream.bitRate { LabeledContent("Bitrate", value: Fmt.bitrate(b)) }
                            if stream.isDefault == true { LabeledContent("Default", value: "Yes") }
                            if stream.isForced == true { LabeledContent("Forced", value: "Yes") }
                            if stream.isExternal == true { LabeledContent("External", value: "Yes") }
                        }
                    }
                }
            }
            .navigationTitle("Media info")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}

// MARK: - Person

struct PersonView: View {
    @Environment(AppModel.self) private var model
    let personId: String
    let name: String
    @State private var person: BaseItem?
    @State private var movies: [BaseItem] = []
    @State private var shows: [BaseItem] = []
    @State private var expanded = false
    @State private var loaded = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 16) {
                    RemoteImage(url: model.client?.imageURL(itemId: personId, tag: person?.primaryTag, maxWidth: 400),
                                placeholderSymbol: "person.fill")
                        .frame(width: ScreenFit.x(110), height: ScreenFit.x(150))
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    VStack(alignment: .leading, spacing: 6) {
                        SelectableText(text: name, style: .title2, weight: .bold)
                        if let b = person?.premiereDate { Text("Born \(b.formatted(date: .long, time: .omitted))").font(.caption).foregroundStyle(.secondary) }
                        if let place = person?.productionLocations?.first { Text(place).font(.caption).foregroundStyle(.secondary) }
                    }
                }
                .padding(.horizontal)
                if let bio = person?.plainOverview, !bio.isEmpty {
                    SelectableText(text: bio, style: .subheadline, color: .secondaryLabel, lineLimit: expanded ? nil : 6,
                                   onTap: { expanded.toggle() })
                        .padding(.horizontal)
                }
                Shelf(title: "Movies", items: movies)
                Shelf(title: "Shows", items: shows)
            }
            .padding(.vertical)
        }
        .navigationTitle(name)
        .navigationBarTitleDisplayMode(.inline)
        // Once per page (not again when coming back from a title), the three requests together.
        .task {
            guard !loaded, let client = model.client else { return }
            var q = JellyfinClient.ItemQuery()
            q.personIds = [personId]
            q.sortBy = ["PremiereDate", "ProductionYear", "SortName"]
            q.sortOrder = "Descending"
            q.limit = 200
            q.includeItemTypes = [.movie]
            var showsQuery = q
            showsQuery.includeItemTypes = [.series]
            async let p = client.item(personId)
            async let m = client.items(q)
            async let s = client.items(showsQuery)
            let fetchedPerson = try? await p
            let fetchedMovies = (try? await m)?.items ?? []
            let fetchedShows = (try? await s)?.items ?? []
            guard !Task.isCancelled else { return }
            person = fetchedPerson
            movies = fetchedMovies
            shows = fetchedShows
            loaded = true
        }
    }
}
