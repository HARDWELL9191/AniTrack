import Foundation
import Observation
import SwiftUI

@Observable
@MainActor
final class AppModel {
    let client = AniListClient()
    let settings = AppSettings()
    /// Match % for every show (instant genre/tag layer + cached on-device AI layer).
    let matcher = MatchEngine()

    private(set) var mode: AccountMode = .none
    private(set) var viewer: Viewer?
    private(set) var entries: [ListEntry] = [] {
        didSet {
            entryIndex = Dictionary(entries.indices.map { (entries[$0].mediaId, $0) }, uniquingKeysWith: { a, _ in a })
            franchises = ListFranchises(entries.map(\.media))
            grouping = nil   // worked out again on next use
            turnedDownShows = nil
            matcher.update(entries: tasteEntries)
        }
    }
    /// mediaId → position in `entries`, so every cover/badge lookup is O(1) instead of a scan.
    @ObservationIgnored private var entryIndex: [Int: Int] = [:]
    /// Shows on your list by title, so other seasons of them aren't suggested.
    @ObservationIgnored private(set) var franchises = ListFranchises()
    private(set) var isLoadingList = false
    /// True once AniList has answered for your list at least once (or failed): until then an
    /// empty list means "still loading", never "your list is empty".
    private(set) var listLoadedOnce = false
    private(set) var didBootstrap = false
    /// List entries deleted in this session. A details page loaded earlier still carries the
    /// entry AniList sent with it; this tells the page that entry is gone (a re-added show
    /// gets a new entry id, so nothing ever needs to leave this set).
    private(set) var deletedEntryIds: Set<Int> = []
    var errorMessage: String?

    // Recommendations ("Hoshi" picks), one feed per category ("any" = no category).
    private(set) var feeds: [String: RecommendationResult] = [:]
    private(set) var loadingFeeds: Set<String> = []
    private(set) var loadingMore: Set<String> = []
    /// Picks errors per feed (category), so one category's error never shows on another.
    private(set) var recommendationErrors: [String: String] = [:]

    func recommendationError(for category: AnimeCategory?) -> String? {
        recommendationErrors[Self.feedKey(category)]
    }

    // Categories (AniList genres + tags), loaded once and cached.
    private(set) var allCategories: [AnimeCategory] = []

    /// Set when pick settings change, so the next visit rebuilds instead of reusing saved picks.
    @ObservationIgnored private var forceRebuild: Set<String> = []

    // Lets Home jump to another tab.
    var selectedTab: AppTab = .home

    /// When set, a quick "how did you like it?" sheet appears (scores sharpen picks the most).
    var ratePrompt: Media?
    /// The same prompt when "Watched" is used inside a sheet ("More like this"):
    /// shown by that sheet, since nothing can open on top of it from the main screen.
    var sheetRatePrompt: Media?
    /// "More like this" / "Why would I like this?" opened from a card's long-press menu.
    var cardSheet: CardSheet?
    /// Age ratings for covers (Kitsu), saved on the phone for good.
    let ages = AgeRatings()

    private let defaults = UserDefaults.standard
    private static let tokenKey = "anilistToken"

    var canEdit: Bool { mode == .loggedIn }

    init() {
        let settings = self.settings
        matcher.aiEnabled = { settings.useOnDeviceAI && SemanticEngine.shouldRunNow }
        // Low Power Mode off / phone cooled down: let the AI part of match % catch up.
        for name in [Notification.Name.NSProcessInfoPowerStateDidChange,
                     ProcessInfo.thermalStateDidChangeNotification] {
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    if SemanticEngine.shouldRunNow { self?.aiAvailabilityChanged() }
                }
            }
        }
    }

    // MARK: - Lifecycle

    func bootstrap() async {
        guard !didBootstrap else { return }
        didBootstrap = true
        if let token = Keychain.get(Self.tokenKey), !token.isEmpty {
            client.token = token
            mode = .loggedIn
        } else if let name = defaults.string(forKey: "readOnlyUsername"), !name.isEmpty {
            mode = .username(name)
        }
        if mode != .none { await reloadAll() }
    }

    func reloadAll() async {
        // Your last known profile and list first: instant, offline too, and never stuck behind a
        // slow or rate-limited AniList. Fresh data replaces them as soon as it arrives.
        useCachedViewer()
        await loadCachedList()
        await loadCachedFanSignal()
        await loadViewer()
        await refreshList()
    }

    /// The saved profile, if it belongs to this account (logout clears it).
    private func useCachedViewer() {
        guard viewer == nil, let cached = DiskCache.load(Viewer.self, name: "viewer") else { return }
        switch mode {
        case .loggedIn:
            viewer = cached
        case .username(let name):
            if cached.name.caseInsensitiveCompare(name) == .orderedSame { viewer = cached }
        case .none:
            break
        }
    }

    // MARK: - Auth

    func handleAuthCallback(_ url: URL) {
        guard let token = AniListAuth.token(from: url) else {
            errorMessage = "Login failed: AniList didn't return an access token."
            return
        }
        Task { await useToken(token) }
    }

    func useToken(_ token: String) async {
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Keychain.set(trimmed, for: Self.tokenKey)
        defaults.removeObject(forKey: "readOnlyUsername")
        client.token = trimmed
        mode = .loggedIn
        feeds = [:]
        await reloadAll()
    }

    func useUsername(_ name: String) async {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        defaults.set(trimmed, forKey: "readOnlyUsername")
        mode = .username(trimmed)
        feeds = [:]
        await reloadAll()
        if viewer == nil {
            // Username not found or private profile: go back to welcome screen.
            defaults.removeObject(forKey: "readOnlyUsername")
            mode = .none
        }
    }

    func logOut() {
        Keychain.set(nil, for: Self.tokenKey)
        defaults.removeObject(forKey: "readOnlyUsername")
        client.token = nil
        mode = .none
        viewer = nil
        entries = []
        listLoadedOnce = false
        feeds = [:]
        notForMeSync?.cancel()
        notForMeSync = nil
        notForMeEntries = [:]
        pendingNotForMe = []
        notForMeListReady = false
        notForMeLoadedFor = nil
        notForMeMedia = [:]
        recommendationErrors = [:]
        forceRebuild = []
        // Builds still running for the old account must not land in the next one.
        showSyncTask?.cancel()
        showSyncTask = nil
        generationTasks.values.forEach { $0.cancel() }
        moreTasks.values.forEach { $0.cancel() }
        generationTasks = [:]
        moreTasks = [:]
        loadingFeeds = []
        loadingMore = []
        matcher.resetSignals()
        // Only your personal data: AI analysis, age ratings, categories and episode lists
        // aren't tied to an account and would just cost battery/data to rebuild.
        DiskCache.clearPersonal()
    }

    // MARK: - Loading

    func loadViewer() async {
        do {
            switch mode {
            case .loggedIn:
                viewer = try await client.run(Queries.viewer, as: ViewerData.self,
                                              waitOnRateLimit: viewer == nil).viewer
            case .username(let name):
                viewer = try await client.run(Queries.userByName, variables: ["name": name], as: UserData.self,
                                              waitOnRateLimit: viewer == nil).user
            case .none:
                viewer = nil
            }
            if let viewer {
                DiskCache.save(viewer, name: "viewer")
                useDismissedPicks(of: viewer.id)
            }
            if let lang = viewer?.options?.titleLanguage, defaults.object(forKey: "titleLanguage") == nil {
                if lang.hasPrefix("ENGLISH") { settings.titleLanguage = .english }
                else if lang.hasPrefix("NATIVE") { settings.titleLanguage = .native }
                else { settings.titleLanguage = .romaji }
            }
        } catch {
            if case .loggedIn = mode, isAuthError(error) {
                errorMessage = "Your AniList login expired. Please log in again."
                logOut()
            } else {
                // Offline: fall back to the last known profile so the cached list still shows,
                // and only bother you with an error if there's nothing to show.
                if viewer == nil { viewer = DiskCache.load(Viewer.self, name: "viewer") }
                if viewer == nil && !Self.isCancellation(error) { errorMessage = error.localizedDescription }
            }
        }
    }

    /// Which seasons belong together (IMDb ids), checked online when it's due.
    private func checkSeries() async {
        guard await AnimeSeries.refresh() else { return }
        grouping = nil
        turnedDownShows = nil
        seriesVersion += 1
    }

    func refreshList() async {
        Task { await checkSeries() }
        guard let userId = viewer?.id else { listLoadedOnce = true; return }
        isLoadingList = true
        defer {
            isLoadingList = false
            listLoadedOnce = true
        }
        do {
            let data = try await client.run(Queries.listCollection,
                                            variables: ["userId": userId],
                                            as: CollectionData.self)
            var seen = Set<Int>()
            var result: [ListEntry] = []
            var notForMe: [Int: Int] = [:]   // mediaId → entry id
            for group in data.collection?.lists ?? [] where group.isCustomList == true && group.name == Self.notForMeList {
                for entry in group.entries ?? [] {
                    notForMe[entry.mediaId] = entry.id
                    notForMeMedia[entry.mediaId] = entry.media
                }
            }
            for group in data.collection?.lists ?? [] where group.isCustomList != true {
                for entry in group.entries ?? [] where !seen.contains(entry.id) {
                    seen.insert(entry.id)
                    result.append(entry)
                }
            }
            // Not for me and watched: on both lists. Only Not for me: not on your status lists.
            // (Turned down while on Planning, and AniList doesn't know yet: neither.)
            ensureNotForMeLoaded()
            result.removeAll { $0.status == .PLANNING && (notForMe[$0.mediaId] == $0.id || pendingNotForMe.contains($0.mediaId)) }
            entries = result
            DiskCache.saveInBackground(result, name: cacheName("list"))
            if case .loggedIn = mode { mergeNotForMe(remote: notForMe) }
        } catch {
            if entries.isEmpty && !Self.isCancellation(error) { errorMessage = error.localizedDescription }
        }
    }

    /// Shows the last saved list instantly (and offline) while the network refresh runs.
    private func loadCachedList() async {
        guard entries.isEmpty, viewer != nil,
              let cached = await DiskCache.loadInBackground([ListEntry].self, name: cacheName("list")),
              entries.isEmpty else { return }
        entries = cached
    }

    /// Fan-recommendation strengths from earlier picks builds, so match % has them right away.
    private func loadCachedFanSignal() async {
        guard viewer != nil,
              let cached = await DiskCache.loadInBackground([Int: Double].self, name: cacheName("fans2")) else { return }
        matcher.addFanSignal(cached)
    }

    /// "Not for me" belongs to one account. Switching to another (e.g. a different username in
    /// read-only mode) puts the previous one's away and brings this one's back. Logged-in
    /// accounts are then brought in line with AniList's own copy on the list refresh.
    private func useDismissedPicks(of viewerId: Int) {
        let ownerKey = "dismissedPicks-owner"
        let owner = defaults.object(forKey: ownerKey) as? Int
        guard owner != viewerId else { return }
        defaults.set(viewerId, forKey: ownerKey)
        guard let owner else { return }   // first run: what's saved already belongs to this account
        defaults.set(Array(settings.dismissedPicks), forKey: "dismissedPicks-\(owner)")
        settings.dismissedPicks = Set(defaults.array(forKey: "dismissedPicks-\(viewerId)") as? [Int] ?? [])
    }

    private func isAuthError(_ error: Error) -> Bool {
        // Only a clear "not logged in" answer logs you out. A bare HTTP 400 can also be an error
        // page during an AniList outage; real expired tokens come with an "Invalid token" message.
        if case APIError.http(let code) = error, code == 401 { return true }
        if case APIError.graphQL(let msg) = error, msg.localizedCaseInsensitiveContains("invalid token")
            || msg.localizedCaseInsensitiveContains("unauthorized") { return true }
        return false
    }

    // MARK: - Queries on the local list

    func entry(for mediaId: Int) -> ListEntry? {
        guard let index = entryIndex[mediaId], index < entries.count else { return nil }
        let entry = entries[index]   // reading `entries` keeps SwiftUI observation working
        return entry.mediaId == mediaId ? entry : entries.first { $0.mediaId == mediaId }
    }

    func entries(in statuses: [ListStatus]) -> [ListEntry] {
        entries.filter { statuses.contains($0.status) }
            .sorted { ($0.updatedAt ?? 0) > ($1.updatedAt ?? 0) }
    }

    func count(of status: ListStatus) -> Int {
        entries.filter { $0.status == status }.count
    }

    /// Your list as shows: a later season sits under an earlier season of the same show that's
    /// in the same list (Completed S1 + S2 + S3 → one row, "+2 seasons"). A season that's alone
    /// in a list (watching S2 while S1 is completed) keeps its own row. AniList still has one
    /// entry per season; this only changes how they're shown.
    struct ShowRow: Identifiable {
        let entry: ListEntry
        /// The show's other seasons on your list, folded under this row.
        let extraSeasons: Int
        /// Their titles (so the Lists filter finds the show by any season's name).
        let foldedTitles: [MediaTitle]
        var id: Int { entry.id }
    }

    /// Your list as shows, not seasons: every later season is folded into the show's earliest
    /// season on your list, whichever list each one is in, so a show appears once, in the
    /// list of that row ("8 seasons"). AniList still keeps one entry per season.
    private struct Grouping {
        var folded: Set<Int> = []              // later seasons folded into another row
        var extra: [Int: Int] = [:]            // shown mediaId → seasons folded under it
        var titles: [Int: [MediaTitle]] = [:]
    }
    /// Worked out once per list change (Lists asks for it many times per redraw: every
    /// status count in its dropdown, the rows, Home's rows).
    @ObservationIgnored private var grouping: Grouping?
    /// Counts up when the season list changed, so the rows are worked out again.
    private var seriesVersion = 0

    func shows(in statuses: [ListStatus]) -> [ShowRow] {
        let wanted = Set(statuses)
        _ = seriesVersion
        let g = grouping ?? makeGrouping()
        return entries
            .filter { wanted.contains($0.status) && !g.folded.contains($0.mediaId) }
            .map { ShowRow(entry: $0, extraSeasons: g.extra[$0.mediaId] ?? 0, foldedTitles: g.titles[$0.mediaId] ?? []) }
    }

    private func makeGrouping() -> Grouping {
        var extra: [Int: Int] = [:]
        var titles: [Int: [MediaTitle]] = [:]
        var folded: Set<Int> = []
        for seasons in ShowGroups.group(entries.map(\.media)) where seasons.count > 1 {
            let later = seasons.dropFirst()
            extra[seasons[0].id] = later.count
            titles[seasons[0].id] = later.map(\.title)
            folded.formUnion(later.map(\.id))
        }
        let result = Grouping(folded: folded, extra: extra, titles: titles)
        grouping = result
        return result
    }

    // MARK: - "Not for me" as shows

    struct TurnedDown {
        /// The shows with a season on Not for me, each earliest season first.
        var shows: [[Media]] = []
        var ids: Set<Int> = []
        var franchises = ListFranchises()
        /// Marked, but its details aren't here yet.
        var unknown: Set<Int> = []

        /// Is this show (any of its seasons) on Not for me?
        func contains(_ media: Media) -> Bool { ids.contains(media.id) || franchises.contains(media) }
    }
    @ObservationIgnored private var turnedDownShows: (of: Set<Int>, result: TurnedDown)?

    /// The shows on Not for me: marking one season marks the whole show, whatever list its other seasons are on.
    var turnedDown: TurnedDown {
        _ = seriesVersion
        let out = settings.dismissedPicks, list = entries, known = notForMeMedia
        if let hit = turnedDownShows, hit.of == out { return hit.result }
        var result = TurnedDown(ids: out)
        if !out.isEmpty {
            let hidden = out.filter { entry(for: $0) == nil }.compactMap { known[$0] }
            result.shows = ShowGroups.group(list.map(\.media) + hidden).filter { show in show.contains { out.contains($0.id) } }
            // Movies and specials aren't seasons of anything: each is its own.
            let grouped = Set(result.shows.joined().map(\.id))
            for id in out where !grouped.contains(id) {
                if let m = known[id] ?? entry(for: id)?.media { result.shows.append([m]) } else { result.unknown.insert(id) }
            }
            result.ids.formUnion(result.shows.joined().map(\.id))
            result.franchises = ListFranchises(Array(result.shows.joined()))
        }
        turnedDownShows = (out, result)
        return result
    }

    /// The "Not for me" shows, one title each (its first season).
    var notForMeTitles: [Media] { turnedDown.shows.compactMap(\.first) }
    var notForMeCount: Int { turnedDown.shows.count + turnedDown.unknown.count }

    /// The show's seasons that are on Not for me themselves (AniList has one entry per season).
    private func dismissedSeasons(_ id: Int, media: Media? = nil) -> [Int] {
        let down = turnedDown, marked = settings.dismissedPicks
        var show = down.shows.first { $0.contains { $0.id == id } }
        // A season that's on none of your lists: does it belong to one of them?
        if show == nil, !down.ids.contains(id), let media {
            show = ShowGroups.group(Array(down.shows.joined()) + [media]).first { $0.contains { $0.id == id } }
        }
        guard let show else { return marked.contains(id) ? [id] : [] }
        return show.map(\.id).filter { marked.contains($0) }
    }

    /// Your list as your taste is read from it: something you watched and marked Not for me isn't a show you liked.
    private var tasteEntries: [ListEntry] {
        let ids = turnedDown.ids
        return ids.isEmpty ? entries : entries.filter { !ids.contains($0.mediaId) }
    }

    /// Shows (not seasons) in one list.
    func showCount(of status: ListStatus) -> Int { shows(in: [status]).count }

    struct ListStats {
        var count: Int
        var episodes: Int
        var minutes: Int
        var meanScore: Double?
    }

    /// Counted from your own list, because AniList's account statistics update with a delay.
    var listStats: ListStats {
        let counted = entries.filter { $0.status != .PLANNING }
        let episodes = counted.reduce(0) { $0 + $1.progressValue }
        let minutes = counted.reduce(0) { $0 + $1.progressValue * ($1.media.duration ?? 24) }
        let scores = entries.map(\.scoreValue).filter { $0 > 0 }
        let mean = scores.isEmpty ? nil : scores.reduce(0, +) / Double(scores.count) / 10
        return ListStats(count: counted.count, episodes: episodes, minutes: minutes, meanScore: mean)
    }

    // MARK: - Editing

    @discardableResult
    func save(media: Media, status: ListStatus, progress: Int?, scoreRaw: Int?) async throws -> EntryLite {
        let saved = try await writeEntry(media: media, status: status, progress: progress, scoreRaw: scoreRaw)
        var list = entries
        Self.apply(saved, media: media, status: status, to: &list)
        entries = list   // one change: one taste/match recalculation
        // Planned/added from anywhere (detail page, Home, search): it, and other seasons of
        // the same show, leave your saved picks right away.
        removeKnownFromFeeds()
        return saved
    }

    /// Sends one entry to AniList (turning a "Not for me" marker back into a normal entry).
    /// Doesn't touch your local list: callers apply the result, so several writes can land as
    /// a single change.
    private func writeEntry(media: Media, status: ListStatus, progress: Int?, scoreRaw: Int?) async throws -> EntryLite {
        detailCache[media.id] = nil   // its page would show the old status
        var vars: [String: Any] = ["mediaId": media.id, "status": status.rawValue]
        if let progress { vars["progress"] = max(0, progress) }
        if let scoreRaw { vars["scoreRaw"] = min(100, max(0, scoreRaw)) }
        ensureNotForMeLoaded()
        // Not for me until now, the same AniList entry: planned moves it to Planning; watched puts it on
        // that list as well (you watched it and didn't like it: it's on both).
        let planned = status == .PLANNING
        if let notForMe = notForMeEntries[media.id] {
            if entry(for: media.id) == nil {
                vars["private"] = false
                vars["hiddenFromStatusLists"] = false
            }
            if planned { vars["customLists"] = try await stateOf(notForMe).lists }
        }
        let saved = try await client.run(Queries.saveEntry, variables: vars, as: SaveEntryData.self).entry
        if planned && settings.dismissedPicks.contains(media.id) {
            notForMeEntries[media.id] = nil
            pendingNotForMe.remove(media.id)
            settings.dismissedPicks.remove(media.id)
            saveNotForMeState()
        }
        return saved
    }

    private static func apply(_ saved: EntryLite, media: Media, status: ListStatus, to list: inout [ListEntry]) {
        let now = Int(Date().timeIntervalSince1970)
        if let index = list.firstIndex(where: { $0.mediaId == media.id }) {
            var updated = list[index]
            updated.status = saved.status ?? status
            updated.progress = saved.progress
            updated.score = saved.score
            updated.updatedAt = saved.updatedAt ?? now
            list[index] = updated
        } else {
            list.append(ListEntry(id: saved.id, mediaId: media.id, status: saved.status ?? status,
                                  score: saved.score, progress: saved.progress,
                                  updatedAt: saved.updatedAt ?? now, media: media, createdAt: now))
        }
    }

    /// Removes picks that are on your list, or another season of a show on your list.
    func removeKnownFromFeeds() {
        let down = turnedDown
        for (key, value) in feeds {
            let known = value.picks.filter { entry(for: $0.id) != nil || franchises.contains($0.media) || down.contains($0.media) }.map(\.id)
            guard !known.isEmpty else { continue }
            withAnimation(.snappy) { for id in known { feeds[key]?.remove(id) } }   // next card slides in
            if let updated = feeds[key] { DiskCache.saveInBackground(updated, name: feedCacheName(key: key)) }
        }
    }

    /// Marks a show as fully watched and moves it to Completed (keeps your score if you have one).
    /// Returns false if AniList couldn't be updated.
    @discardableResult
    func markCompleted(_ media: Media, askRating: Bool = true, inSheet: Bool = false) async -> Bool {
        let existing = entry(for: media.id)
        let progress = media.episodes ?? media.availableEpisodes ?? existing?.progress
        do {
            // scoreRaw nil = AniList keeps whatever score you already gave it.
            try await save(media: media, status: .COMPLETED, progress: progress, scoreRaw: nil)
            if askRating && (existing?.scoreValue ?? 0) == 0 {
                if inSheet { sheetRatePrompt = media } else { ratePrompt = media }
            }
            // It's on your list now, so it no longer belongs in any picks feed (not a dislike).
            removeFromFeeds(media.id)
            updateOtherSeasons(of: media, .watched)
            return true
        } catch {
            errorMessage = "Couldn't mark \(media.displayTitle(settings.titleLanguage)) as watched on your AniList: \(error.localizedDescription)"
            return false
        }
    }

    // MARK: - Browsing

    func browse(search: String? = nil,
                sort: [String],
                season: String? = nil,
                seasonYear: Int? = nil,
                status: String? = nil,
                category: AnimeCategory? = nil,
                genres: [String]? = nil,
                excludeGenres: [String]? = nil,
                minScore: Int? = nil,
                maxPopularity: Int? = nil,
                minPopularity: Int? = nil,
                firstSeasonsOnly: Bool = false,
                page: Int = 1,
                perPage: Int = 25) async throws -> [Media] {
        try await browsePage(search: search, sort: sort, season: season, seasonYear: seasonYear, status: status,
                             category: category, genres: genres, excludeGenres: excludeGenres,
                             minScore: minScore, maxPopularity: maxPopularity, minPopularity: minPopularity,
                             firstSeasonsOnly: firstSeasonsOnly, page: page, perPage: perPage).media
    }

    /// Like `browse`, plus whether AniList has another page (judged before shows are hidden
    /// locally, so hiding e.g. Chinese animation never stops endless scrolling early).
    func browsePage(search: String? = nil,
                    sort: [String],
                    season: String? = nil,
                    seasonYear: Int? = nil,
                    status: String? = nil,
                    category: AnimeCategory? = nil,
                    genres: [String]? = nil,
                    excludeGenres: [String]? = nil,
                    minScore: Int? = nil,
                    maxPopularity: Int? = nil,
                    minPopularity: Int? = nil,
                    firstSeasonsOnly: Bool = false,
                    page: Int = 1,
                    perPage: Int = 25) async throws -> (media: [Media], hasNextPage: Bool) {
        let raw = try await rawPage(search: search, sort: sort, season: season, seasonYear: seasonYear,
                                    status: status, category: category, genres: genres,
                                    excludeGenres: excludeGenres, minScore: minScore,
                                    maxPopularity: maxPopularity, minPopularity: minPopularity,
                                    page: page, perPage: perPage)
        // A later season is shown as its first season (its own seasons are in the details
        // page's dropdown).
        let collapsed = await SeasonRoots.collapse(raw.media, client: client)
        let searching = !(search ?? "").isEmpty
        return (finish(collapsed, searching: searching, category: category, firstSeasonsOnly: firstSeasonsOnly),
                raw.hasNextPage)
    }

    /// One Discover shelf.
    struct ShelfSpec: Sendable {
        let sort: [String]
        var season: String? = nil
        var seasonYear: Int? = nil
    }

    /// Several shelves at once, with one shared first-season lookup: a show that's in two
    /// shelves is looked up once, and every shelf is ready at the same moment. Each result is
    /// that shelf's shows, or its error (one failing shelf never blanks the others).
    /// `waitOnRateLimit: false` for a refresh behind shelves that are already showing: if
    /// AniList is busy it gives up at once (the saved shelves stay) instead of waiting.
    func browseShelves(_ specs: [ShelfSpec], waitOnRateLimit: Bool = true) async -> [Result<[Media], Error>] {
        var raw: [Result<[Media], Error>] = Array(repeating: .success([]), count: specs.count)
        await withTaskGroup(of: (Int, Result<[Media], Error>).self) { group in
            for (index, spec) in specs.enumerated() {
                group.addTask {
                    do {
                        let page = try await self.rawPage(sort: spec.sort, season: spec.season,
                                                          seasonYear: spec.seasonYear,
                                                          waitOnRateLimit: waitOnRateLimit)
                        return (index, .success(page.media))
                    } catch {
                        return (index, .failure(error))
                    }
                }
            }
            for await (index, result) in group { raw[index] = result }
        }
        var known: [Int: Media] = [:]
        for result in raw { for m in (try? result.get()) ?? [] { known[m.id] = m } }
        let later = known.values.filter(\.isLaterSeason)
        var found: [Int: SeasonRoots.Found] = [:]
        if !later.isEmpty {
            found = await SeasonRoots.resolve(Array(later), known: known, client: client, waitOnRateLimit: false)
        }
        return raw.map { result in
            result.map { finish(SeasonRoots.apply($0, found: found), searching: false, category: nil, firstSeasonsOnly: false) }
        }
    }

    /// The local filters every browse result goes through.
    private func finish(_ items: [Media], searching: Bool, category: AnimeCategory?, firstSeasonsOnly: Bool) -> [Media] {
        let adultOK = category?.isAdultOnly == true
        let down = turnedDown
        return items.filter { media in
            if media.isAdult == true && !adultOK { return false }   // a first season fetched by id
            if media.isMovie && !searching { return false }
            if settings.hideChinese && media.countryOfOrigin == "CN" { return false }
            // "Not for me" stays out of every shelf and category page (search still finds it).
            if !searching && down.contains(media) { return false }
            // Suggestion shelves: a show where you already have another season is skipped.
            if firstSeasonsOnly && franchises.contains(media) { return false }
            return true
        }
    }

    /// One page from AniList as it comes (with relations), before any local filtering.
    private func rawPage(search: String? = nil,
                         sort: [String],
                         season: String? = nil,
                         seasonYear: Int? = nil,
                         status: String? = nil,
                         category: AnimeCategory? = nil,
                         genres: [String]? = nil,
                         excludeGenres: [String]? = nil,
                         minScore: Int? = nil,
                         maxPopularity: Int? = nil,
                         minPopularity: Int? = nil,
                         page: Int = 1,
                         perPage: Int = 25,
                         waitOnRateLimit: Bool = true) async throws -> (media: [Media], hasNextPage: Bool) {
        var vars: [String: Any] = ["page": page, "perPage": perPage, "sort": sort,
                                   "isAdult": category?.isAdultOnly == true]
        if let genres, !genres.isEmpty { vars["genres"] = genres }
        if let excludeGenres, !excludeGenres.isEmpty { vars["genresNot"] = excludeGenres }
        if let minScore { vars["scoreGreater"] = minScore }
        if let maxPopularity { vars["popularityLesser"] = maxPopularity }
        if let minPopularity { vars["popularityGreater"] = minPopularity }
        let searching = !(search ?? "").isEmpty
        if searching { vars["search"] = search } else { vars["formatNot"] = ["MOVIE"] }
        if let category { vars.merge(category.browseVariables) { a, _ in a } }
        if let season { vars["season"] = season }
        if let seasonYear { vars["seasonYear"] = seasonYear }
        if let status { vars["status"] = status }
        // With relations, so later seasons can be told apart and shown as their first season.
        let data = try await client.run(Queries.browseWithRelations, variables: vars, as: PageData.self,
                                        waitOnRateLimit: waitOnRateLimit)
        let hasNext = data.page.pageInfo?.hasNextPage ?? (data.page.media.count >= perPage)
        return (data.page.media, hasNext)
    }

    /// Details pages seen in the last 10 minutes, kept in memory: going back to a show (or
    /// opening it again from another row) is instant and its zoom never waits on the network.
    @ObservationIgnored private var detailCache: [Int: (detail: MediaDetail, at: Date)] = [:]

    func cachedDetail(id: Int) -> MediaDetail? {
        guard let hit = detailCache[id], Date().timeIntervalSince(hit.at) < 600 else { return nil }
        return hit.detail
    }

    func detail(id: Int) async throws -> MediaDetail {
        if let hit = cachedDetail(id: id) { return hit }
        let loaded = try await client.run(Queries.detail, variables: ["id": id], as: MediaDetailData.self).media
        if detailCache.count > 40 { detailCache.removeAll(keepingCapacity: true) }
        detailCache[id] = (loaded, Date())
        return loaded
    }

    // MARK: - Recommendations

    static func feedKey(_ category: AnimeCategory?) -> String { category?.id ?? "any" }

    private func recommendationOptions(_ category: AnimeCategory?) -> Recommender.Options {
        Recommender.Options(hideChinese: settings.hideChinese,
                            includeUnreleased: settings.includeUnreleased,
                            dismissed: turnedDown.ids,
                            titleLanguage: settings.titleLanguage,
                            useOnDeviceAI: settings.useOnDeviceAI,
                            category: category,
                            aiAllowedNow: SemanticEngine.shouldRunNow)
    }

    func feed(for category: AnimeCategory?) -> RecommendationResult? {
        feeds[Self.feedKey(category)]
    }

    func picks(for category: AnimeCategory?) -> [Recommendation] {
        let all = feed(for: category)?.picks ?? []
        return savingPicks.isEmpty ? all : all.filter { !savingPicks.contains($0.id) }
    }

    /// Picks you planned or watched, while AniList saves that.
    private var savingPicks: Set<Int> = []

    /// Takes a pick off the page at once, so you never wait for AniList. If it isn't saved, the pick is back in its place.
    @discardableResult
    func handlePick(_ id: Int, _ save: @MainActor () async -> Bool) async -> Bool {
        guard !savingPicks.contains(id) else { return false }
        withAnimation(.snappy) { _ = savingPicks.insert(id) }
        let saved = await save()
        if saved { savingPicks.remove(id) } else { withAnimation(.snappy) { _ = savingPicks.remove(id) } }
        return saved
    }

    func isLoadingFeed(_ category: AnimeCategory?) -> Bool {
        loadingFeeds.contains(Self.feedKey(category))
    }

    func isLoadingMore(_ category: AnimeCategory?) -> Bool {
        loadingMore.contains(Self.feedKey(category))
    }

    private func feedCacheName(_ category: AnimeCategory?) -> String {
        feedCacheName(key: Self.feedKey(category))
    }

    private func feedCacheName(key: String) -> String {
        let safe = key.replacingOccurrences(of: "[^A-Za-z0-9]", with: "_", options: .regularExpression)
        return cacheName("feed3-\(safe)")
    }

    /// Battery-friendly: reuses saved picks unless your list changed or they're over 3 days old.
    /// In-flight builds, owned by the model: leaving a tab (which cancels that screen's tasks)
    /// never cancels a build, and a second screen asking for the same feed just waits for it.
    @ObservationIgnored private var generationTasks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var moreTasks: [String: Task<Void, Never>] = [:]

    func generateRecommendations(category: AnimeCategory? = nil, force: Bool = false) async {
        let key = Self.feedKey(category)
        if let running = generationTasks[key] {
            await running.value
            guard force else { return }   // a refresh asked for while building: rebuild after it
            if generationTasks[key] != nil { return }
        }
        let task = Task {
            await self.performGenerate(category: category, force: force)
            self.generationTasks[key] = nil
        }
        generationTasks[key] = task
        await task.value
    }

    func loadMorePicks(category: AnimeCategory? = nil) async {
        let key = Self.feedKey(category)
        if let running = moreTasks[key] {
            await running.value
            return
        }
        let task = Task {
            await self.performLoadMore(category: category)
            self.moreTasks[key] = nil
        }
        moreTasks[key] = task
        await task.value
    }

    /// A cancelled request is not something to show you.
    static func isCancellation(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let url = error as? URLError, url.code == .cancelled { return true }
        return false
    }

    private func performGenerate(category: AnimeCategory?, force: Bool) async {
        let key = Self.feedKey(category)
        guard !loadingFeeds.contains(key) else { return }
        guard !entries.isEmpty else {
            // Only once your list has really loaded; before that it's just not here yet.
            if listLoadedOnce { recommendationErrors[key] = "Your list is empty. Add and rate a few shows first." }
            return
        }
        let options = recommendationOptions(category)
        let fingerprint = Recommender.fingerprint(entries: tasteEntries, options: options)
        let mustRebuild = force || forceRebuild.contains(key)
        forceRebuild.remove(key)
        if !mustRebuild {
            if feeds[key] == nil {
                feeds[key] = await DiskCache.loadInBackground(RecommendationResult.self, name: feedCacheName(category))
            }
            if var current = feeds[key], !current.picks.isEmpty {
                let age = Date().timeIntervalSince(current.generatedAt)
                // Same list: keep for 3 days. List changed (you planned/finished/rated something):
                // keep a fresh feed for a day so For You doesn't reshuffle under your thumb; the
                // match % and the next "load more" round already use your updated taste.
                if (current.fingerprint == fingerprint && age < 3 * 86_400) || age < 86_400 {
                    // Drop anything now on your list or excluded by your current settings.
                    let onList = current.picks.filter { !stillWanted($0.media) }.map(\.id)
                    if !onList.isEmpty {
                        for id in onList { current.remove(id) }
                        feeds[key] = current
                        DiskCache.saveInBackground(current, name: feedCacheName(category))
                    }
                    return
                }
            }
        }
        loadingFeeds.insert(key)
        recommendationErrors[key] = nil
        let account = viewer?.id
        let picks: [Recommendation]
        do {
            let (found, usedAI, fans) = try await Recommender.run(entries: tasteEntries, client: client, options: options)
            guard viewer?.id == account, !Task.isCancelled else { loadingFeeds.remove(key); return }   // logged out meanwhile
            matcher.addFanSignal(fans)
            DiskCache.saveInBackground(matcher.fanSnapshot, name: cacheName("fans2"))
            // Built from the list as it was when the build started: anything you planned,
            // watched or dismissed meanwhile stays out.
            picks = found.filter { stillWanted($0.media) }
            let result = RecommendationResult(picks: picks, generatedAt: Date(), fingerprint: fingerprint,
                                              usedOnDeviceAI: usedAI, round: 1, exhausted: false)
            feeds[key] = result
            DiskCache.saveInBackground(result, name: feedCacheName(category))
        } catch {
            loadingFeeds.remove(key)
            if !Self.isCancellation(error) { recommendationErrors[key] = error.localizedDescription }
            return
        }
        loadingFeeds.remove(key)
        // A thin first round (small list or narrow category): top it up right away.
        if picks.count < 10 { await loadMorePicks(category: category) }
    }

    /// Called when you get near the end of the feed: digs one round deeper and appends.
    /// While it runs you keep using the feed (planning, dismissing), so the result is added to
    /// the feed as it is *now*, never written over it with the copy from before.
    private func performLoadMore(category: AnimeCategory?) async {
        let key = Self.feedKey(category)
        guard let start = feeds[key], !start.exhausted,
              !loadingMore.contains(key), !loadingFeeds.contains(key) else { return }
        loadingMore.insert(key)
        defer { loadingMore.remove(key) }

        let options = recommendationOptions(category)
        let account = viewer?.id
        let generatedAt = start.generatedAt
        var shown = Set(start.picks.map(\.id))
        var round = start.round
        var added: [Recommendation] = []
        var usedAI = false
        var emptyRounds = 0
        var failed = false
        // Try up to 3 deeper rounds to find something new before calling it the end.
        while emptyRounds < 3 {
            round += 1
            do {
                let (more, ai, fans) = try await AniListPace.$background.withValue(true) {
                    try await Recommender.run(entries: tasteEntries, client: client, options: options, round: round, exclude: shown)
                }
                guard viewer?.id == account, !Task.isCancelled else { return }   // logged out meanwhile
                matcher.addFanSignal(fans)
                DiskCache.saveInBackground(matcher.fanSnapshot, name: cacheName("fans2"))
                let fresh = more.filter { !shown.contains($0.id) }
                if fresh.isEmpty {
                    emptyRounds += 1
                    continue
                }
                added = fresh
                usedAI = ai
                shown.formUnion(fresh.map(\.id))
                break
            } catch {
                if !Self.isCancellation(error) { recommendationErrors[key] = error.localizedDescription }
                failed = true
                break
            }
        }
        // The feed was rebuilt or cleared meanwhile (refresh, settings change): this is stale.
        guard var latest = feeds[key], latest.generatedAt == generatedAt else { return }
        let present = Set(latest.picks.map(\.id))
        latest.picks += added.filter { !present.contains($0.id) && stillWanted($0.media) }
        latest.round = max(latest.round, round)
        latest.usedOnDeviceAI = latest.usedOnDeviceAI || usedAI
        if !failed && emptyRounds >= 3 { latest.exhausted = true }
        feeds[key] = latest
        DiskCache.saveInBackground(latest, name: feedCacheName(category))
    }

    /// Whether a pick still belongs in a feed: not on your list (or another season of it), not
    /// dismissed, and allowed by your current settings.
    private func stillWanted(_ media: Media) -> Bool {
        if entry(for: media.id) != nil || franchises.contains(media) { return false }
        if turnedDown.contains(media) { return false }
        if settings.hideChinese && media.countryOfOrigin == "CN" { return false }
        if media.isMovie || media.isLaterSeason { return false }
        if !settings.includeUnreleased && media.status == "NOT_YET_RELEASED" { return false }
        return true
    }

    /// Takes a show out of every picks feed (it's on your list now). Not a dislike.
    func removeFromFeeds(_ mediaId: Int) {
        for key in Array(feeds.keys) where feeds[key]?.picks.contains(where: { $0.id == mediaId }) == true {
            feeds[key]?.remove(mediaId)
            if let updated = feeds[key] { DiskCache.saveInBackground(updated, name: feedCacheName(key: key)) }
        }
    }

    /// "Plan to watch": adds the show (every season) to Planning; it then leaves Home rows and
    /// picks. Returns false if AniList couldn't be updated.
    @discardableResult
    func planToWatch(_ media: Media) async -> Bool {
        let watched = dismissedSeasons(media.id, media: media).filter { $0 != media.id && entry(for: $0) != nil }
        do {
            try await save(media: media, status: .PLANNING, progress: nil, scoreRaw: nil)
            for id in watched { await undoSeason(id) }   // planned again: the show leaves Not for me
            removeFromFeeds(media.id)
            updateOtherSeasons(of: media, .planned)
            return true
        } catch {
            errorMessage = "Couldn't add \(media.displayTitle(settings.titleLanguage)) to your AniList: \(error.localizedDescription)"
            return false
        }
    }

    // MARK: - Whole show
    //
    // The app treats a show as one thing (its seasons live in the details page's dropdown),
    // but AniList keeps one entry per season. So show-level changes are copied to the other
    // seasons in the background, gently spaced, and your AniList stays complete:
    // planned → the rest are planned too; watched → all completed (an airing season becomes
    // Watching, an unreleased one Planning); removed → all removed; your score → every season
    // you haven't scored yourself. Progress always stays per season.

    enum ShowChange: Equatable {
        case planned
        case watched
        /// `whole`: watched seasons too (Remove); otherwise only what was planned (Not for me).
        case removed(whole: Bool)
        case scored(Int)
    }

    @ObservationIgnored private var showSyncTask: Task<Void, Never>?

    /// All seasons of the show `media` belongs to: TV/ONA entries with the same title, from the
    /// same chain the season dropdown shows (named spin-off series are left alone).
    private func otherSeasons(of media: Media) async -> [Media] {
        guard media.isSeason else { return [] }
        await checkSeries()
        let chain = await SeasonChain.shared.seasons(for: media, client: client)
        // The same seasons the lists show as one row (a sequel is another show).
        let show = Set((ShowGroups.group(chain).first { $0.contains { $0.id == media.id } } ?? []).map(\.id))
        return chain.filter {
            $0.id != media.id && $0.isSeason && show.contains($0.id)
        }
    }

    func updateOtherSeasons(of media: Media, _ change: ShowChange) {
        guard case .loggedIn = mode else { return }
        let previous = showSyncTask
        let account = viewer?.id
        // One after another, so two quick changes never race each other.
        showSyncTask = AniListPace.$background.withValue(true) { Task {
            await previous?.value
            guard viewer?.id == account else { return }
            let seasons = await otherSeasons(of: media)
            var failed = false
            // Collected and applied to your list once at the end: saving four seasons used to
            // change the list four times, and every change redraws every match badge.
            var written: [(EntryLite, Media, ListStatus)] = []
            var removed: Set<Int> = []
            func write(_ season: Media, _ status: ListStatus, progress: Int?, score: Int?) async throws {
                let saved = try await self.writeEntry(media: season, status: status, progress: progress, scoreRaw: score)
                written.append((saved, season, status))
            }
            var removedEntries: [Int: ListEntry] = [:]   // mediaId → entry taken off the list
            var removing = false
            if case .removed(let whole) = change {
                removing = true
                // Gone from your list at once; AniList is caught up in the background below.
                for season in seasons { if let e = entry(for: season.id), whole || e.status == .PLANNING { removedEntries[season.id] = e } }
                let ids = Set(removedEntries.values.map(\.id))
                if !ids.isEmpty {
                    deletedEntryIds.formUnion(ids)
                    entries.removeAll { ids.contains($0.id) }
                }
            }
            for season in seasons {
                guard viewer?.id == account, !Task.isCancelled else { break }   // what's written still lands
                let current = entry(for: season.id)
                do {
                    var wrote = true
                    switch change {
                    case .planned:
                        if current == nil {
                            try await write(season, .PLANNING, progress: nil, score: nil)
                        } else { wrote = false }
                    case .watched:
                        if current?.status == .COMPLETED { wrote = false; break }
                        switch season.status {
                        case "NOT_YET_RELEASED":
                            if current == nil {
                                try await write(season, .PLANNING, progress: nil, score: nil)
                            } else { wrote = false }
                        case "RELEASING":
                            let aired = season.availableEpisodes ?? current?.progress
                            try await write(season, .CURRENT,
                                            progress: max(aired ?? 0, current?.progressValue ?? 0), score: nil)
                        default:
                            try await write(season, .COMPLETED,
                                            progress: season.episodes ?? current?.progress, score: nil)
                        }
                    case .removed:
                        if let current = removedEntries[season.id] {
                            detailCache[season.id] = nil
                            _ = try await client.run(Queries.deleteEntry, variables: ["id": current.id],
                                                     as: DeleteEntryData.self)
                            removed.insert(current.id)
                        } else { wrote = false }
                    case .scored(let score):
                        if let current, current.scoreValue == 0, score > 0 {
                            try await write(season, current.status, progress: nil, score: score)
                        } else { wrote = false }
                    }
                    if wrote { try? await Task.sleep(nanoseconds: Self.writeSpacing) }
                } catch {
                    failed = true
                }
            }
            if (!written.isEmpty || !removed.isEmpty), viewer?.id == account {
                var list = entries
                for (saved, season, status) in written { Self.apply(saved, media: season, status: status, to: &list) }
                list.removeAll { removed.contains($0.id) }
                entries = list
                gone(removedEntries.filter { removed.contains($0.value.id) }.map(\.key))
                removeKnownFromFeeds()
            }
            if failed && removing && viewer?.id == account { await refreshList() }
            if failed {
                errorMessage = "Couldn't update every season of \(media.displayTitle(settings.titleLanguage)) on AniList. Try again in a moment."
            }
        } }
    }

    /// Removes the show from your list: this entry, then its other seasons.
    /// Leaves your list at once (the row never jumps back while AniList answers); if AniList
    /// says no, it comes back and the error is shown.
    func removeShow(_ media: Media, entryId: Int) async throws {
        detailCache[media.id] = nil
        let removed = entries.first { $0.id == entryId }
        let onlyNotForMe = dismissedSeasons(media.id, media: media).filter { $0 != media.id && entry(for: $0) == nil }
        deletedEntryIds.insert(entryId)
        entries.removeAll { $0.id == entryId }
        do {
            _ = try await client.run(Queries.deleteEntry, variables: ["id": entryId], as: DeleteEntryData.self)
        } catch {
            deletedEntryIds.remove(entryId)
            if let removed, !entries.contains(where: { $0.id == entryId }) { entries.append(removed) }
            throw error
        }
        gone([media.id])
        updateOtherSeasons(of: media, .removed(whole: true))
        for id in onlyNotForMe { await undoSeason(id) }
    }

    /// The on-device AI setting changed, or Low Power Mode / heat ended: bring the AI part of
    /// match % back right away (saved analysis is reused). Turning AI off changes nothing.
    func aiAvailabilityChanged() {
        matcher.aiAvailabilityChanged()
    }

    /// "Not for me" on any show, for the whole show: every planned season leaves Planning; what you watched stays
    /// on its list as well, with its score. On AniList the show's first season (as the lists show it) carries it.
    func dismissPick(_ mediaId: Int, media: Media) {
        let show = ShowGroups.group(entries.map(\.media).filter { $0.id != mediaId } + [media]).first { $0.contains { $0.id == mediaId } } ?? [media]
        let first = show.first ?? media
        if canEdit, show.contains(where: { entry(for: $0.id)?.status == .PLANNING }) {
            if let entry = entry(for: first.id), entry.status == .PLANNING { entries.removeAll { $0.id == entry.id } }
            updateOtherSeasons(of: first, .removed(whole: false))
        }
        ensureNotForMeLoaded()
        if notForMeMedia[first.id] == nil { notForMeMedia[first.id] = first }
        settings.dismissedPicks.insert(first.id)
        if case .loggedIn = mode, notForMeEntries[first.id] == nil {
            pendingNotForMe.insert(first.id)
            saveNotForMeState()
            syncNotForMe()
        }
        matcher.update(entries: tasteEntries)
        removeFromFeeds(mediaId)
        removeFromFeeds(first.id)
    }

    private func cacheName(_ kind: String) -> String {
        "\(kind)-\(viewer?.id ?? 0)"
    }

    func resetDismissedPicks() {
        ensureNotForMeLoaded()
        let marked = Array(notForMeEntries)
        settings.dismissedPicks = []
        pendingNotForMe = []
        saveNotForMeState()
        invalidatePicks()
        matcher.update(entries: tasteEntries)
        guard case .loggedIn = mode, !marked.isEmpty else {
            notForMeEntries = [:]
            saveNotForMeState()
            return
        }
        isResettingNotForMe = true
        Task {
            defer { isResettingNotForMe = false }
            for (index, item) in marked.enumerated() {
                if index > 0 { try? await Task.sleep(nanoseconds: Self.writeSpacing) }
                do {
                    try await unmark(item.key, item.value)
                    notForMeEntries[item.key] = nil
                } catch {
                    // Couldn't reach AniList: what's left stays synced and shows up again; retry later.
                    settings.dismissedPicks.formUnion(notForMeEntries.keys)
                    matcher.update(entries: tasteEntries)
                    errorMessage = "Couldn't reset all \"Not for me\" shows on AniList. Try again later."
                    break
                }
            }
            saveNotForMeState()
        }
    }

    // MARK: - "Not for me", synced through AniList
    //
    // Each dismissed show becomes a private AniList entry (visible only to you, never on your
    // followers' feed), hidden from your status lists, in a custom list named "Not for me".
    // The app reads that list back on every refresh, so it survives reinstalls and works across
    // devices. In read-only username mode it stays on this iPhone.

    static let notForMeList = "Not for me"
    /// AniList is currently strict about request rates: space writes ~2s apart.
    private static let writeSpacing: UInt64 = 2_100_000_000

    /// mediaId → AniList entry id of synced "Not for me" shows.
    @ObservationIgnored private var notForMeEntries: [Int: Int] = [:]
    /// Dismissed here but not uploaded yet (offline, or just tapped).
    @ObservationIgnored private var pendingNotForMe: Set<Int> = []
    @ObservationIgnored private var notForMeSync: Task<Void, Never>?
    private(set) var isResettingNotForMe = false
    /// Show details for the "Not for me" list in Lists (synced ones arrive with your list).
    private(set) var notForMeMedia: [Int: Media] = [:] { didSet { turnedDownShows = nil } }

    /// Fetches details for dismissed shows that aren't known yet (local-only or older ones).
    /// Returns false if AniList couldn't be reached.
    @discardableResult
    func loadNotForMeMedia() async -> Bool {
        let missing = Array(settings.dismissedPicks.filter { notForMeMedia[$0] == nil })
        var start = 0
        while start < missing.count {
            let chunk = Array(missing[start..<min(start + 50, missing.count)])
            start += 50
            guard let data = try? await client.run(Queries.mediaByIds,
                                                    variables: ["ids": chunk, "perPage": chunk.count],
                                                    as: PageData.self) else { return false }
            for m in data.page.media { notForMeMedia[m.id] = m }
        }
        return true
    }

    /// Brings one show back, every season: it can be suggested again (and leaves AniList's "Not for me" list).
    func undoNotForMe(_ mediaId: Int) async {
        ensureNotForMeLoaded()
        for id in dismissedSeasons(mediaId) { await undoSeason(id) }
    }

    private func undoSeason(_ mediaId: Int) async {
        ensureNotForMeLoaded()
        settings.dismissedPicks.remove(mediaId)
        pendingNotForMe.remove(mediaId)
        saveNotForMeState()
        matcher.update(entries: tasteEntries)
        guard case .loggedIn = mode, let entryId = notForMeEntries[mediaId] else { return }
        do {
            try await unmark(mediaId, entryId)
            notForMeEntries[mediaId] = nil
            saveNotForMeState()
        } catch {
            settings.dismissedPicks.insert(mediaId)   // still on AniList: keep it consistent
            matcher.update(entries: tasteEntries)
            errorMessage = "Couldn't update AniList. Try again in a moment."
        }
    }

    /// Takes one entry off AniList's Not for me. There for nothing else: it's deleted. Watched too: it only
    /// leaves that list, and stays on yours with its score.
    private func unmark(_ mediaId: Int, _ entryId: Int) async throws {
        let now = try await stateOf(entryId)
        if now.onlyNotForMe {
            _ = try await client.run(Queries.deleteEntry, variables: ["id": entryId], as: DeleteEntryData.self)
        } else {
            _ = try await client.run(Queries.saveEntry, variables: ["mediaId": mediaId, "customLists": now.lists], as: SaveEntryData.self)
        }
        detailCache[mediaId] = nil
    }

    /// An entry as it is on AniList now: its other custom lists, and whether it's there for Not for me alone.
    private func stateOf(_ entryId: Int) async throws -> (lists: [String], onlyNotForMe: Bool) {
        guard let s = try await client.run(Queries.entryState, variables: ["id": entryId], as: EntryStateData.self).state else {
            throw APIError.graphQL("AniList didn't say which lists this show is on.")
        }
        let lists = (s.customLists ?? []).filter { $0.enabled && $0.name != Self.notForMeList }.map(\.name)
        return (lists, s.status == .PLANNING && s.hiddenFromStatusLists == true)
    }

    /// Taken off your list: off Not for me too, no leftovers (on AniList it was one entry).
    private func gone(_ mediaIds: [Int]) {
        guard mediaIds.contains(where: { settings.dismissedPicks.contains($0) }) else { return }
        for id in mediaIds { settings.dismissedPicks.remove(id); notForMeEntries[id] = nil; pendingNotForMe.remove(id) }
        saveNotForMeState()
    }

    /// Whether AniList's own record for this show is just a "Not for me" marker.
    func isNotForMeEntry(_ lite: EntryLite?) -> Bool {
        guard let lite else { return false }
        // (Watched as well: that's a real entry of yours.)
        return (notForMeEntries[lite.mediaId] == lite.id || pendingNotForMe.contains(lite.mediaId))
            && entry(for: lite.mediaId) == nil && (lite.status ?? .PLANNING) == .PLANNING
    }

    private var notForMeKey: String { "notForMe-\(viewer?.id ?? 0)" }

    @ObservationIgnored private var notForMeLoadedFor: Int?

    /// Loads this account's saved sync state once (before anything reads or writes it).
    private func ensureNotForMeLoaded() {
        guard let id = viewer?.id, notForMeLoadedFor != id else { return }
        notForMeLoadedFor = id
        loadNotForMeState()
    }

    private func loadNotForMeState() {
        let stored = defaults.dictionary(forKey: notForMeKey + "-entries") as? [String: Int] ?? [:]
        notForMeEntries = Dictionary(stored.compactMap { k, v in Int(k).map { ($0, v) } }, uniquingKeysWith: { a, _ in a })
        pendingNotForMe = Set(defaults.array(forKey: notForMeKey + "-pending") as? [Int] ?? [])
    }

    private func saveNotForMeState() {
        guard viewer != nil, notForMeLoadedFor == viewer?.id else { return }
        defaults.set(Dictionary(uniqueKeysWithValues: notForMeEntries.map { (String($0.key), $0.value) }),
                     forKey: notForMeKey + "-entries")
        defaults.set(Array(pendingNotForMe), forKey: notForMeKey + "-pending")
    }

    /// AniList is the source of truth; shows dismissed here but not yet uploaded are kept and sent.
    private func mergeNotForMe(remote: [Int: Int]) {
        ensureNotForMeLoaded()
        let migratedKey = notForMeKey + "-migrated"
        if !defaults.bool(forKey: migratedKey) {
            // First sync: upload what was dismissed before syncing existed.
            pendingNotForMe.formUnion(settings.dismissedPicks.subtracting(remote.keys).filter { entry(for: $0) == nil })
            defaults.set(true, forKey: migratedKey)
        }
        pendingNotForMe.subtract(remote.keys)
        notForMeEntries = remote
        let merged = Set(remote.keys).union(pendingNotForMe)
        if merged != settings.dismissedPicks {
            settings.dismissedPicks = merged
            for id in merged { for key in feeds.keys { feeds[key]?.remove(id) } }
        }
        matcher.update(entries: tasteEntries)
        removeKnownFromFeeds()
        saveNotForMeState()
        syncNotForMe()
    }

    /// Uploads pending dismissals one by one, gently. Safe to call any time.
    private func syncNotForMe() {
        guard case .loggedIn = mode, !pendingNotForMe.isEmpty, notForMeSync == nil else { return }
        let account = viewer?.id
        notForMeSync = AniListPace.$background.withValue(true) { Task {
            // (Cancelled: another account is in use, and this isn't its task any more.)
            defer { if !Task.isCancelled { notForMeSync = nil } }
            guard await ensureNotForMeListExists() else { return }
            var first = true
            // One at a time until none is left (also what you turn down meanwhile).
            while let mediaId = pendingNotForMe.first {
                if !first { try? await Task.sleep(nanoseconds: Self.writeSpacing) }
                first = false
                guard !Task.isCancelled, viewer?.id == account else { return }
                // Undone or planned meanwhile: it's not a dismissal any more.
                if !settings.dismissedPicks.contains(mediaId) {
                    pendingNotForMe.remove(mediaId)
                    continue
                }
                do {
                    let entryId: Int
                    if let mine = entry(for: mediaId) {
                        // On your list (watched…): it keeps its place, its score and its other custom lists.
                        let lists = try await stateOf(mine.id).lists + [Self.notForMeList]
                        entryId = try await client.run(Queries.saveEntry, variables: ["mediaId": mediaId, "customLists": lists],
                                                       as: SaveEntryData.self).entry.id
                    } else {
                        entryId = try await client.run(Queries.saveNotForMe,
                                                       variables: ["mediaId": mediaId, "lists": [Self.notForMeList]],
                                                       as: NotForMeData.self).entry.id
                    }
                    guard !Task.isCancelled, viewer?.id == account else { return }
                    notForMeEntries[mediaId] = entryId
                    pendingNotForMe.remove(mediaId)
                    saveNotForMeState()
                    if settings.dismissedPicks.contains(mediaId) { continue }
                    // Undone, or planned again, while it went up: AniList gets that too.
                    try? await Task.sleep(nanoseconds: Self.writeSpacing)
                    guard !Task.isCancelled, viewer?.id == account else { return }
                    if let back = entry(for: mediaId), back.status == .PLANNING {
                        try await save(media: back.media, status: back.status, progress: back.progress, scoreRaw: nil)
                    } else {
                        await undoSeason(mediaId)
                    }
                } catch {
                    break   // offline or rate limited: the rest goes up on the next refresh
                }
            }
            saveNotForMeState()
        } }
    }

    /// Adds "Not for me" to your custom lists, keeping every list you already have.
    @ObservationIgnored private var notForMeListReady = false
    private func ensureNotForMeListExists() async -> Bool {
        if notForMeListReady { return true }
        let account = viewer?.id
        guard let data = try? await client.run(Queries.listOptions, as: ListOptionsData.self),
              let current = data.viewer?.mediaListOptions?.animeList?.customLists else {
            return false   // couldn't read your lists: never risk overwriting them
        }
        guard !Task.isCancelled, viewer?.id == account else { return false }
        if current.contains(Self.notForMeList) {
            notForMeListReady = true
            return true
        }
        guard let updated = try? await client.run(Queries.updateCustomLists,
                                                  variables: ["lists": current + [Self.notForMeList]],
                                                  as: UpdateUserListsData.self),
              updated.user?.mediaListOptions?.animeList?.customLists?.contains(Self.notForMeList) == true,
              !Task.isCancelled, viewer?.id == account else {
            return false
        }
        notForMeListReady = true
        try? await Task.sleep(nanoseconds: Self.writeSpacing)
        return true
    }

    /// Pick settings changed: rebuild every feed on its next visit.
    func invalidatePicks() {
        forceRebuild.formUnion(feeds.keys)
        forceRebuild.insert("any")
        feeds = [:]
    }

    // MARK: - Categories

    /// Loads AniList's genres and tags once (cached for a week). Featured chips come first.
    func loadCategories() async {
        if !allCategories.isEmpty { return }
        struct Cached: Codable { let categories: [AnimeCategory]; let savedAt: Date }
        // v2: now includes the Hentai genre (shown only when picked).
        if let cached = DiskCache.load(Cached.self, name: "categories2"),
           Date().timeIntervalSince(cached.savedAt) < 7 * 86_400, !cached.categories.isEmpty {
            allCategories = cached.categories
            return
        }
        do {
            let data = try await client.run(Queries.categories, as: CategoryCollectionData.self)
            let genres = (data.genres ?? []).map(AnimeCategory.genre)
            let tags = (data.tags ?? [])
                .filter { $0.isAdult != true && $0.isGeneralSpoiler != true }
                .map { AnimeCategory.tag($0.name) }
            let known = Set((genres + tags).map(\.id))
            let featured = AnimeCategory.featured.filter { known.contains($0.id) }
            let rest = (genres + tags)
                .filter { !featured.contains($0) }
                .sorted { $0.name.localizedCompare($1.name) == .orderedAscending }
            allCategories = featured + rest
            DiskCache.save(Cached(categories: allCategories, savedAt: Date()), name: "categories2")
        } catch {
            // Cancelled (screen left mid-load): leave it empty so it loads properly next time.
            if Self.isCancellation(error) { return }
            // Offline: fall back to the built-in featured list.
            allCategories = AnimeCategory.featured
        }
    }

    /// The quick-pick chips (featured categories AniList confirmed exist).
    var featuredCategories: [AnimeCategory] {
        let featured = AnimeCategory.featured
        guard !allCategories.isEmpty else { return featured }
        let known = Set(allCategories.map(\.id))
        return featured.filter { known.contains($0.id) }
    }

    // MARK: - Seasons

    static func currentSeason(offset: Int = 0, date: Date = Date()) -> (season: String, year: Int) {
        let cal = Calendar(identifier: .gregorian)
        let month = cal.component(.month, from: date)
        var year = cal.component(.year, from: date)
        let seasons = ["WINTER", "SPRING", "SUMMER", "FALL"]
        var index = (month - 1) / 3 + offset
        while index > 3 { index -= 4; year += 1 }
        while index < 0 { index += 4; year -= 1 }
        return (seasons[index], year)
    }
}
