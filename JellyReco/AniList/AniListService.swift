import Foundation
import Observation
import SwiftUI

/// For You on the Anime / Anime Movies libraries, the AniReco way: your AniList account is
/// the list. Picks are learned from your AniList list (AniReco's recommender), "Add to My List"
/// puts a show on your AniList Planning list (every season), "Not for me" files it in a private,
/// hidden "Not for me" custom list on AniList, "Already seen" marks it Completed. Anything
/// already on your Jellyfin server is never picked.
///
/// The AniList login belongs to the Jellyfin account it was made in (each person on a shared
/// iPhone has their own); the token is kept in the iOS Keychain.
@Observable
@MainActor
final class AniListService {
    let client = AniListClient()
    /// Age ratings for AniList covers (Kitsu, as in AniReco).
    let ages = AgeRatings()
    @ObservationIgnored private weak var model: AppModel?

    private(set) var viewer: Viewer?
    private(set) var entries: [ListEntry] = [] {
        didSet {
            entryIndex = Dictionary(entries.indices.map { (entries[$0].mediaId, $0) }, uniquingKeysWith: { a, _ in a })
            franchises = ListFranchises(entries.map(\.media))
            grouping = nil
            ratedShows = nil
            turnedDownShows = nil
            matcher.update(entries: tasteEntries)
        }
    }
    /// Match % for any anime (AniReco's MatchEngine), for the Anime lists.
    let matcher = AniListMatchEngine()
    @ObservationIgnored private var entryIndex: [Int: Int] = [:]
    @ObservationIgnored private(set) var franchises = ListFranchises()
    private(set) var isLoadingList = false
    /// True once AniList answered for your list at least once (or failed).
    private(set) var listLoadedOnce = false
    private(set) var isLoggingIn = false
    /// Why the list couldn't be read (offline, AniList down), shown instead of "your list is empty".
    private(set) var listError: String?

    // Picks, one feed per library kind and category.
    private(set) var feeds: [String: RecommendationResult] = [:]
    private(set) var loadingFeeds: Set<String> = []
    private(set) var loadingMore: Set<String> = []
    private(set) var feedErrors: [String: String] = [:]
    /// AniList's genres and tags (featured first), for the category dropdown.
    private(set) var categories: [AnimeCategory] = []

    /// "How did you like it?" after "Already seen" (scores sharpen picks the most).
    var ratePrompt: Media?
    /// The prompt is there because you just finished it on your server.
    var promptAfterFinishing = false
    /// The same after finishing something on the server (shown once the player is closed).
    var finishedPrompt: Media?
    /// What you finished on the server (as far as AniList misses something about it).
    private(set) var finished: [FinishedShow] = []
    /// "Mark Completed" running: done / total.
    private(set) var completing: (done: Int, total: Int)?
    @ObservationIgnored private var serverTaste: [Recommender.ServerTaste] = []
    @ObservationIgnored private var mediaCache: [Int: Media]?
    @ObservationIgnored private var freshMedia: [Int: (at: Date, media: Media)] = [:]
    @ObservationIgnored private var ratedShows: Set<Int>?

    /// Shows marked "Not for me" (AniList ids).
    private(set) var dismissed: Set<Int> = [] {
        didSet {
            guard dismissed != oldValue else { return }
            turnedDownShows = nil
            matcher.update(entries: tasteEntries)
        }
    }
    /// Their details, for the Not for me screen.
    private(set) var notForMeMedia: [Int: Media] = [:] { didSet { turnedDownShows = nil } }

    @ObservationIgnored private var accountKey: String?
    @ObservationIgnored private var forceRebuild: Set<String> = []
    @ObservationIgnored private var generationTasks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var moreTasks: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var showSyncTask: Task<Void, Never>?
    @ObservationIgnored private var loadTask: Task<Void, Never>?

    private let defaults = UserDefaults.standard

    func attach(model: AppModel) {
        self.model = model
        matcher.aiEnabled = { [weak model] in (model?.settings.useOnDeviceAI ?? true) && SemanticEngine.shouldRunNow }
    }

    // MARK: Account

    /// Observed copy of "the client has a token" (the client itself isn't observable).
    private(set) var isLoggedIn = false

    private func useToken(_ token: String?) {
        client.token = token
        isLoggedIn = token?.isEmpty == false
    }

    var language: TitleLanguage {
        if let raw = model?.settings.anilistTitleLanguage, let chosen = TitleLanguage(rawValue: raw) { return chosen }
        return TitleLanguage(anilistOption: viewer?.options?.titleLanguage)
    }

    private var tokenKey: String? { accountKey.map { "anilist-token|\($0)" } }

    /// An account or server removed from this iPhone: its AniList login goes too.
    static func forgetLogin(server: String, user: String) { Keychain.set(nil, for: "anilist-token|\(server)|\(user)") }

    /// The Jellyfin account in use: its own AniList login. Called before anything reads the
    /// AniList state; switching Jellyfin accounts puts the previous account's AniList away.
    func syncAccount() {
        guard let model else { return }
        let key: String? = {
            guard let sid = model.store.currentServerId, let uid = model.client?.userId else { return nil }
            return "\(sid)|\(uid)"
        }()
        guard key != accountKey else { return }
        clearState()
        accountKey = key
        guard let tokenKey, let token = Keychain.get(tokenKey), !token.isEmpty else { return }
        useToken(token)
        loadAccount()
    }

    /// Loads the profile and the list once per account (later refreshes: `refreshList`).
    func loadAccount() {
        guard isLoggedIn, loadTask == nil else { return }
        let task = Task { await reloadAll() }
        loadTask = task
        Task {
            await task.value
            if loadTask == task { loadTask = nil }
        }
    }

    func reloadAll() async {
        useCachedViewer()
        await loadCachedList()
        await loadViewer()
        await refreshList()
    }

    func logIn(token: String) async {
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        syncAccount()
        guard !trimmed.isEmpty, let tokenKey else { return }
        Keychain.set(trimmed, for: tokenKey)
        clearState(keepAccount: true)
        useToken(trimmed)
        isLoggingIn = true
        defer { isLoggingIn = false }
        await reloadAll()
    }

    func handleAuthCallback(_ url: URL) async {
        // Only after a login started here: any website or app can open this link, with someone else's login in it.
        guard let started = AniListAuth.startedAt, Date().timeIntervalSince(started) < 15 * 60 else { return }
        AniListAuth.startedAt = nil
        guard let token = AniListAuth.token(from: url) else {
            model?.errorMessage = "AniList login failed: AniList didn't send an access token back."
            return
        }
        await logIn(token: token)
    }

    func logOut() {
        if let tokenKey { Keychain.set(nil, for: tokenKey) }
        clearState(keepAccount: true)
    }

    #if DEBUG
    /// UI tests only: a made-up AniList list, as if signed in (no account, no writes).
    func injectForTesting(entries list: [ListEntry]) {
        isLoggedIn = true
        listLoadedOnce = true
        entries = list
    }
    func injectNotForMeForTesting(_ list: [Media]) {
        dismissed = Set(list.map(\.id))
        notForMeMedia = Dictionary(list.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
    }
    func injectFinishedForTesting(_ shows: [FinishedShow]) { finished = shows }
    #endif

    /// Forgets everything of the current AniList account in memory (saved picks stay on disk,
    /// per AniList account, so logging back in is instant).
    private func clearState(keepAccount: Bool = false) {
        if !keepAccount { accountKey = nil }
        useToken(nil)
        viewer = nil
        entries = []
        listLoadedOnce = false
        isLoadingList = false
        listError = nil
        feeds = [:]
        feedErrors = [:]
        forceRebuild = []
        dismissed = []
        notForMeMedia = [:]
        notForMeEntries = [:]
        pendingNotForMe = []
        notForMeLoadedFor = nil
        notForMeListReady = false
        notForMeSync?.cancel(); notForMeSync = nil
        showSyncTask?.cancel(); showSyncTask = nil
        loadTask?.cancel(); loadTask = nil
        generationTasks.values.forEach { $0.cancel() }
        moreTasks.values.forEach { $0.cancel() }
        generationTasks = [:]; moreTasks = [:]
        loadingFeeds = []; loadingMore = []
        ratePrompt = nil
        finishedPrompt = nil
        finished = []
        completing = nil
        serverTaste = []
        freshMedia = [:]
    }

    private func cacheName(_ kind: String) -> String { "reco-anilist-\(kind)-\(viewer?.id ?? 0)" }

    private func useCachedViewer() {
        guard viewer == nil, let accountKey,
              let cached = DiskCache.load(Viewer.self, name: "reco-anilist-viewer-\(Self.safe(accountKey))") else { return }
        viewer = cached
    }

    private func loadViewer() async {
        guard isLoggedIn else { return }
        do {
            let fresh = try await client.run(Queries.viewer, as: ViewerData.self, waitOnRateLimit: viewer == nil).viewer
            guard isLoggedIn else { return }
            if viewer?.id != fresh.id { notForMeLoadedFor = nil }
            viewer = fresh
            if let accountKey { DiskCache.save(fresh, name: "reco-anilist-viewer-\(Self.safe(accountKey))") }
            ensureNotForMeLoaded()
        } catch {
            if isAuthError(error) {
                model?.errorMessage = "Your AniList login expired. Log in again in Settings → For You."
                logOut()
            } else if viewer == nil && !Self.isCancellation(error) {
                feedErrors["login"] = error.localizedDescription
            }
        }
    }

    /// Which seasons belong together (IMDb ids), checked online when it's due.
    private func checkSeries() async {
        guard await AnimeSeries.refresh() else { return }
        grouping = nil
        ratedShows = nil
        turnedDownShows = nil
        seriesVersion += 1
    }

    func refreshList() async {
        Task { await checkSeries() }
        guard isLoggedIn, let userId = viewer?.id else { listLoadedOnce = true; return }
        isLoadingList = true
        defer { isLoadingList = false; listLoadedOnce = true }
        do {
            let data = try await client.run(Queries.listCollection, variables: ["userId": userId], as: CollectionData.self)
            guard viewer?.id == userId else { return }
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
            // Not for me and watched: on both. Only Not for me: not on your lists.
            // (Turned down while on Planning, and AniList doesn't know yet: neither.)
            ensureNotForMeLoaded()
            result.removeAll { $0.status == .PLANNING && (notForMe[$0.mediaId] == $0.id || pendingNotForMe.contains($0.mediaId)) }
            entries = result
            listError = nil
            DiskCache.saveInBackground(result, name: cacheName("list"))
            mergeNotForMe(remote: notForMe)
            removeKnownFromFeeds()
            model?.migrateAnimeListsToAniList()
            Task { await model?.findFinishedAnime() }
        } catch {
            if isAuthError(error) {
                model?.errorMessage = "Your AniList login expired. Log in again in Settings → For You."
                logOut()
            } else if !Self.isCancellation(error) {
                listError = "Couldn't read your AniList list: \(error.localizedDescription)"
            }
        }
    }

    private func loadCachedList() async {
        guard entries.isEmpty, viewer != nil,
              let cached = await DiskCache.loadInBackground([ListEntry].self, name: cacheName("list")),
              entries.isEmpty else { return }
        entries = cached
    }

    private func isAuthError(_ error: Error) -> Bool {
        if case AniListError.http(let code) = error, code == 401 { return true }
        if case AniListError.graphQL(let msg) = error, msg.localizedCaseInsensitiveContains("invalid token")
            || msg.localizedCaseInsensitiveContains("unauthorized") { return true }
        return false
    }

    static func isCancellation(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let url = error as? URLError, url.code == .cancelled { return true }
        return false
    }

    private static func safe(_ s: String) -> String {
        s.replacingOccurrences(of: "[^A-Za-z0-9]", with: "_", options: .regularExpression)
    }

    // MARK: Your list

    func entry(for mediaId: Int) -> ListEntry? {
        guard let index = entryIndex[mediaId], index < entries.count else { return nil }
        let entry = entries[index]
        return entry.mediaId == mediaId ? entry : entries.first { $0.mediaId == mediaId }
    }

    func isPlanned(_ mediaId: Int) -> Bool { entry(for: mediaId)?.status == .PLANNING }

    // MARK: Shows (AniReco's Lists)

    struct ShowRow: Identifiable {
        let entry: ListEntry
        /// The show's other seasons on your list, folded under this row.
        let extraSeasons: Int
        /// Their titles (so the filter finds the show by any season's name).
        let foldedTitles: [MediaTitle]
        var id: Int { entry.id }
    }

    private struct Grouping {
        var folded: Set<Int> = []
        var extra: [Int: Int] = [:]
        var titles: [Int: [MediaTitle]] = [:]
    }
    @ObservationIgnored private var grouping: Grouping?
    /// Counts up when the season list changed, so the rows are worked out again.
    private var seriesVersion = 0

    /// Your list as shows, not seasons (as in AniReco): every later season is folded into the
    /// show's earliest season on your list, whichever list each one is in.
    func shows(in statuses: [ListStatus]) -> [ShowRow] {
        let wanted = Set(statuses)
        _ = seriesVersion
        let g = grouping ?? makeGrouping()
        return entries
            .filter { wanted.contains($0.status) && !g.folded.contains($0.mediaId) }
            .map { ShowRow(entry: $0, extraSeasons: g.extra[$0.mediaId] ?? 0, foldedTitles: g.titles[$0.mediaId] ?? []) }
    }

    /// Does this show have a score of yours? One on any of its seasons counts.
    func hasMyScore(_ media: Media) -> Bool {
        _ = seriesVersion
        if ratedShows == nil {
            var ids = Set(entries.filter { $0.scoreValue > 0 }.map(\.mediaId))
            for show in ShowGroups.group(entries.map(\.media)) where show.contains(where: { ids.contains($0.id) }) { ids.formUnion(show.map(\.id)) }
            ratedShows = ids
        }
        return ratedShows?.contains(media.id) ?? false
    }

    private struct TurnedDown {
        /// The shows with a season on Not for me, each earliest season first.
        var shows: [[Media]] = []
        var ids: Set<Int> = []
        var franchises = ListFranchises()
    }
    @ObservationIgnored private var turnedDownShows: TurnedDown?
    /// The shows on Not for me: marking one season marks the whole show, whatever list its other seasons are on.
    private var turnedDown: TurnedDown {
        _ = seriesVersion
        let (out, list) = (dismissed, entries)
        _ = notForMeMedia.count
        if let turnedDownShows { return turnedDownShows }
        var result = TurnedDown(ids: out)
        if !out.isEmpty {
            let hidden = out.filter { entry(for: $0) == nil }.compactMap { notForMeMedia[$0] }
            result.shows = ShowGroups.group(list.map(\.media) + hidden).filter { show in show.contains { out.contains($0.id) } }
            // Movies and specials aren't seasons of anything: each is its own.
            let grouped = Set(result.shows.joined().map(\.id))
            for id in out where !grouped.contains(id) {
                if let m = notForMeMedia[id] ?? entry(for: id)?.media { result.shows.append([m]) }
            }
            result.ids.formUnion(result.shows.joined().map(\.id))
            result.franchises = ListFranchises(Array(result.shows.joined()))
        }
        turnedDownShows = result
        return result
    }

    /// The show's seasons that are on Not for me themselves (AniList has one entry per season).
    private func dismissedSeasons(_ id: Int, media: Media? = nil) -> [Int] {
        let down = turnedDown
        var show = down.shows.first { $0.contains { $0.id == id } }
        // A season that's on none of your lists: does it belong to one of them?
        if show == nil, !down.ids.contains(id), let media = media ?? entry(for: id)?.media ?? titleCache[id]?.media {
            show = ShowGroups.group(Array(down.shows.joined()) + [media]).first { $0.contains { $0.id == id } }
        }
        guard let show else { return dismissed.contains(id) ? [id] : [] }
        return show.map(\.id).filter { dismissed.contains($0) }
    }

    func showCount(of status: ListStatus) -> Int { shows(in: [status]).count }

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

    /// Your AniList Planning list, newest first (My List shows it).
    var planning: [ListEntry] {
        entries.filter { $0.status == .PLANNING }.sorted { ($0.createdAt ?? $0.updatedAt ?? 0) > ($1.createdAt ?? $1.updatedAt ?? 0) }
    }

    /// Your strongest likes on AniList (for "Why would I like this?").
    func topLiked(limit: Int = 8) -> [String] {
        entries.filter { [.COMPLETED, .REPEATING, .CURRENT].contains($0.status) }
            .sorted { ($0.scoreValue, $0.updatedAt ?? 0) > ($1.scoreValue, $1.updatedAt ?? 0) }
            .prefix(limit)
            .map { $0.media.displayTitle(language) }
    }

    // MARK: Picks

    static func feedKey(_ library: AniListLibrary, _ category: AnimeCategory?) -> String {
        "\(library.rawValue)|\(category?.id ?? "any")"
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

    func picks(_ library: AniListLibrary, _ category: AnimeCategory?) -> [Recommendation] {
        let all = (feeds[Self.feedKey(library, category)]?.picks ?? []).filter { !savingPicks.contains($0.id) }
        let owned = ownedIndex()
        return all.filter { stillWanted($0.media, library, owned: owned) }
    }

    /// The picks shaped like For You's titles, so the same cards and sheets show them.
    func externalPicks(_ library: AniListLibrary, _ category: AnimeCategory?) -> [ExternalPick] {
        picks(library, category).map {
            ExternalPick(title: title(for: $0.media), score: $0.score, match: $0.match,
                         because: $0.because, highlights: $0.sharedHighlights)
        }
    }

    @ObservationIgnored private var titleCache: [Int: (language: TitleLanguage, title: ExternalTitle, media: Media)] = [:]

    func title(for media: Media) -> ExternalTitle {
        let lang = language
        if let hit = titleCache[media.id], hit.language == lang { return hit.title }
        let t = ExternalTitle(anilist: media, language: lang)
        if titleCache.count > 2000 { titleCache.removeAll(keepingCapacity: true) }
        titleCache[media.id] = (lang, t, media)
        return t
    }

    func feed(_ library: AniListLibrary, _ category: AnimeCategory?) -> RecommendationResult? {
        feeds[Self.feedKey(library, category)]
    }

    func isBuilding(_ library: AniListLibrary, _ category: AnimeCategory?) -> Bool {
        loadingFeeds.contains(Self.feedKey(library, category))
    }

    func isLoadingMore(_ library: AniListLibrary, _ category: AnimeCategory?) -> Bool {
        loadingMore.contains(Self.feedKey(library, category))
    }

    func error(_ library: AniListLibrary, _ category: AnimeCategory?) -> String? {
        feedErrors[Self.feedKey(library, category)]
    }

    private func recommendationOptions(_ library: AniListLibrary, _ category: AnimeCategory?) -> Recommender.Options {
        let s = model?.settings
        return Recommender.Options(hideChinese: s?.anilistHideChinese ?? true,
                                   includeUnreleased: s?.anilistIncludeUnreleased ?? false,
                                   dismissed: turnedDown.ids,
                                   titleLanguage: language,
                                   useOnDeviceAI: s?.useOnDeviceAI ?? true,
                                   category: category,
                                   movies: library == .movies,
                                   owned: ownedIndex(),
                                   aiAllowedNow: SemanticEngine.shouldRunNow,
                                   server: serverTaste)
    }

    @ObservationIgnored private var owned: (revision: Int, index: AniListOwnedIndex)?

    /// Your Jellyfin server, indexed for "already yours" (rebuilt when the library changes).
    func ownedIndex() -> AniListOwnedIndex {
        guard let reco = model?.reco else { return AniListOwnedIndex() }
        if let owned, owned.revision == reco.libraryRevision { return owned.index }
        let index = AniListOwnedIndex(items: reco.libraryItems)
        if !reco.libraryItems.isEmpty { owned = (reco.libraryRevision, index) }
        return index
    }

    /// Not on your AniList list (or another season of it), not dismissed, not on your server,
    /// right for the library (Anime: shows, Anime Movies: movies) and allowed by your settings.
    private func stillWanted(_ media: Media, _ library: AniListLibrary, owned: AniListOwnedIndex) -> Bool {
        if entry(for: media.id) != nil || franchises.contains(media) { return false }
        if turnedDown.ids.contains(media.id) || turnedDown.franchises.contains(media) { return false }
        if (model?.settings.anilistHideChinese ?? true) && media.countryOfOrigin == "CN" { return false }
        if library == .movies ? !media.isMovie : (media.isMovie || media.isLaterSeason) { return false }
        if !(model?.settings.anilistIncludeUnreleased ?? false) && media.status == "NOT_YET_RELEASED" { return false }
        if owned.contains(media) { return false }
        return true
    }

    /// Your list as picks learn from it: something you watched and marked Not for me isn't a show you liked.
    private var tasteEntries: [ListEntry] {
        let ids = turnedDown.ids
        return ids.isEmpty ? entries : entries.filter { !ids.contains($0.mediaId) }
    }

    private func feedCacheName(_ key: String) -> String { cacheName("feed-\(Self.safe(key))") }

    /// Saved picks are reused unless your list changed or they're over 3 days old (AniReco's rule).
    func generate(_ library: AniListLibrary, _ category: AnimeCategory?, force: Bool = false) async {
        let key = Self.feedKey(library, category)
        if let running = generationTasks[key] {
            await running.value
            guard force else { return }
            if generationTasks[key] != nil { return }
        }
        let account = accountKey
        let task = Task {
            await self.performGenerate(library, category, force: force)
            if self.accountKey == account { self.generationTasks[key] = nil }
        }
        generationTasks[key] = task
        await task.value
    }

    func loadMore(_ library: AniListLibrary, _ category: AnimeCategory?) async {
        let key = Self.feedKey(library, category)
        if let running = moreTasks[key] { await running.value; return }
        let account = accountKey
        let task = Task {
            await self.performLoadMore(library, category)
            if self.accountKey == account { self.moreTasks[key] = nil }
        }
        moreTasks[key] = task
        await task.value
    }

    private func performGenerate(_ library: AniListLibrary, _ category: AnimeCategory?, force: Bool) async {
        let key = Self.feedKey(library, category)
        guard isLoggedIn, !loadingFeeds.contains(key) else { return }
        if viewer == nil || !listLoadedOnce {
            if let loadTask { await loadTask.value } else if viewer == nil { await reloadAll() }
        }
        guard viewer != nil else {
            feedErrors[key] = feedErrors["login"] ?? "Couldn't reach AniList. Pull down to try again."
            return
        }
        // What's on your server (never picked, but part of your taste) arrives with For You's library read.
        if model?.reco.libraryItems.isEmpty == true { await model?.reco.ensureBuilt() }
        try? await loadServerTaste()
        guard !entries.isEmpty || !serverTaste.isEmpty else {
            if let listError { feedErrors[key] = listError }
            else if listLoadedOnce { feedErrors[key] = "Your AniList list is empty. Add and rate a few shows on AniList first." }
            return
        }
        let options = recommendationOptions(library, category)
        let fingerprint = Recommender.fingerprint(entries: tasteEntries, options: options)
        let mustRebuild = force || forceRebuild.contains(key)
        forceRebuild.remove(key)
        if !mustRebuild {
            if feeds[key] == nil {
                feeds[key] = await DiskCache.loadInBackground(RecommendationResult.self, name: feedCacheName(key))
            }
            if let current = feeds[key], !current.picks.isEmpty {
                let age = Date().timeIntervalSince(current.generatedAt)
                if (current.fingerprint == fingerprint && age < 3 * 86_400) || age < 86_400 { return }
            }
        }
        loadingFeeds.insert(key)
        feedErrors[key] = nil
        let account = viewer?.id
        var found: [Recommendation] = []
        do {
            let (picks, usedAI, _) = try await Recommender.run(entries: tasteEntries, client: client, options: options)
            guard viewer?.id == account, !Task.isCancelled else { loadingFeeds.remove(key); return }
            let owned = ownedIndex()
            found = picks.filter { stillWanted($0.media, library, owned: owned) }
            let result = RecommendationResult(picks: found, generatedAt: Date(), fingerprint: fingerprint,
                                              usedOnDeviceAI: usedAI, round: 1, exhausted: false)
            feeds[key] = result
            DiskCache.saveInBackground(result, name: feedCacheName(key))
        } catch {
            loadingFeeds.remove(key)
            if !Self.isCancellation(error) { feedErrors[key] = error.localizedDescription }
            return
        }
        loadingFeeds.remove(key)
        // A thin first round (small list, narrow category, much already on your server): top up.
        if found.count < 10 { await loadMore(library, category) }
    }

    private func performLoadMore(_ library: AniListLibrary, _ category: AnimeCategory?) async {
        let key = Self.feedKey(library, category)
        guard let start = feeds[key], !start.exhausted, !loadingMore.contains(key), !loadingFeeds.contains(key) else { return }
        loadingMore.insert(key)
        defer { loadingMore.remove(key) }
        let options = recommendationOptions(library, category)
        let account = viewer?.id
        let generatedAt = start.generatedAt
        var shown = Set(start.picks.map(\.id))
        var round = start.round
        var added: [Recommendation] = []
        var usedAI = false
        var emptyRounds = 0
        var failed = false
        // Up to 3 deeper rounds to find something new before calling it the end.
        while emptyRounds < 3 {
            round += 1
            do {
                let (more, ai, _) = try await AniListPace.$background.withValue(true) {
                    try await Recommender.run(entries: tasteEntries, client: client, options: options, round: round, exclude: shown)
                }
                guard viewer?.id == account, !Task.isCancelled else { return }
                let fresh = more.filter { !shown.contains($0.id) }
                if fresh.isEmpty { emptyRounds += 1; continue }
                added = fresh
                usedAI = ai
                shown.formUnion(fresh.map(\.id))
                break
            } catch {
                if !Self.isCancellation(error) { feedErrors[key] = error.localizedDescription }
                failed = true
                break
            }
        }
        guard var latest = feeds[key], latest.generatedAt == generatedAt else { return }
        let present = Set(latest.picks.map(\.id))
        let owned = ownedIndex()
        latest.picks += added.filter { !present.contains($0.id) && stillWanted($0.media, library, owned: owned) }
        latest.round = max(latest.round, round)
        latest.usedOnDeviceAI = latest.usedOnDeviceAI || usedAI
        if !failed && emptyRounds >= 3 { latest.exhausted = true }
        feeds[key] = latest
        DiskCache.saveInBackground(latest, name: feedCacheName(key))
    }

    /// Takes a show out of every feed (it's on your list now, or dismissed).
    func removeFromFeeds(_ mediaId: Int) {
        for key in Array(feeds.keys) where feeds[key]?.picks.contains(where: { $0.id == mediaId }) == true {
            feeds[key]?.remove(mediaId)
            if let updated = feeds[key] { DiskCache.saveInBackground(updated, name: feedCacheName(key)) }
        }
    }

    private func removeKnownFromFeeds() {
        let down = turnedDown
        for (key, value) in feeds {
            let known = value.picks.filter {
                entry(for: $0.id) != nil || franchises.contains($0.media) || down.ids.contains($0.id) || down.franchises.contains($0.media)
            }.map(\.id)
            guard !known.isEmpty else { continue }
            for id in known { feeds[key]?.remove(id) }
            if let updated = feeds[key] { DiskCache.saveInBackground(updated, name: feedCacheName(key)) }
        }
    }

    /// Pick settings changed: rebuild every feed on its next visit.
    func invalidatePicks() {
        forceRebuild.formUnion(feeds.keys)
        for library in [AniListLibrary.shows, .movies] { forceRebuild.insert(Self.feedKey(library, nil)) }
        feeds = [:]
    }

    /// AniList's genres and tags, loaded once (cached for a week). Featured ones first.
    func loadCategories() async {
        if !categories.isEmpty { return }
        struct Cached: Codable { let categories: [AnimeCategory]; let savedAt: Date }
        if let cached = DiskCache.load(Cached.self, name: "anilist-categories"),
           Date().timeIntervalSince(cached.savedAt) < 7 * 86_400, !cached.categories.isEmpty {
            categories = cached.categories
            return
        }
        do {
            let data = try await client.run(Queries.categories, as: CategoryCollectionData.self, waitOnRateLimit: false)
            let genres = (data.genres ?? []).map(AnimeCategory.genre)
            let tags = (data.tags ?? []).filter { $0.isAdult != true && $0.isGeneralSpoiler != true }.map { AnimeCategory.tag($0.name) }
            let known = Set((genres + tags).map(\.id))
            let featured = AnimeCategory.featured.filter { known.contains($0.id) }
            let rest = (genres + tags).filter { !featured.contains($0) }
                .sorted { $0.name.localizedCompare($1.name) == .orderedAscending }
            categories = featured + rest
            DiskCache.save(Cached(categories: categories, savedAt: Date()), name: "anilist-categories")
        } catch {
            if !Self.isCancellation(error) { categories = AnimeCategory.featured }
        }
    }

    // MARK: Writing to your AniList

    /// AniList is strict about request rates: writes go ~2 s apart.
    static let writeSpacing: UInt64 = 2_100_000_000

    @discardableResult
    func save(media: Media, status: ListStatus, progress: Int?, scoreRaw: Int?) async throws -> EntryLite {
        let saved = try await writeEntry(media: media, status: status, progress: progress, scoreRaw: scoreRaw)
        var list = entries
        Self.apply(saved, media: media, status: status, to: &list)
        entries = list
        removeKnownFromFeeds()
        return saved
    }

    private func writeEntry(media: Media, status: ListStatus, progress: Int?, scoreRaw: Int?) async throws -> EntryLite {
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
        if planned && dismissed.contains(media.id) {
            notForMeEntries[media.id] = nil
            pendingNotForMe.remove(media.id)
            dismissed.remove(media.id)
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

    /// "Add to My List": the show (every season) goes on your AniList Planning list.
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
            model?.errorMessage = "Couldn't add \(media.displayTitle(language)) to your AniList: \(error.localizedDescription)"
            return false
        }
    }

    /// "Already seen": Completed on AniList (your score stays), then "How did you like it?".
    @discardableResult
    func markCompleted(_ media: Media, askRating: Bool = true) async -> Bool {
        let existing = entry(for: media.id)
        let progress = media.episodes ?? media.availableEpisodes ?? existing?.progress
        do {
            try await save(media: media, status: .COMPLETED, progress: progress, scoreRaw: nil)
            if askRating && (existing?.scoreValue ?? 0) == 0 { ratePrompt = media }
            removeFromFeeds(media.id)
            updateOtherSeasons(of: media, .watched)
            return true
        } catch {
            model?.errorMessage = "Couldn't mark \(media.displayTitle(language)) as watched on your AniList: \(error.localizedDescription)"
            return false
        }
    }

    // MARK: Your server's anime: taste, and what you finished

    /// A title finished on the server, for AniList.
    struct FinishedQuery {
        let key: String
        let ids: [Int]
        let movie: Bool
        /// Regular episodes watched (no specials).
        let watched: Int
    }
    /// A show (every season that is over) or movie you finished on the server.
    struct FinishedShow: Identifiable {
        let key: String
        let main: Media
        let seasons: [Media]
        var id: String { key }
    }

    /// AniList entries by id: from your list, from this phone, else from AniList. Throws when AniList can't be read.
    private func mediaFor(_ ids: [Int], fresh: Bool = false) async throws -> [Int: Media] {
        if mediaCache == nil {
            let saved = await DiskCache.loadInBackground([Media].self, name: "reco-anilist-server-media") ?? []
            if mediaCache == nil { mediaCache = Dictionary(saved.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a }) }
        }
        var out: [Int: Media] = [:]
        var missing: [Int] = []
        for id in Set(ids) {
            // Whether a season is still airing has to be current: those are kept for an hour only.
            let kept = freshMedia[id].flatMap { Date().timeIntervalSince($0.at) < 3600 ? $0.media : nil }
            if let m = entry(for: id)?.media ?? (fresh ? kept : mediaCache?[id]) { out[id] = m } else { missing.append(id) }
        }
        var start = 0
        while start < missing.count {
            let batch = Array(missing[start..<min(start + 50, missing.count)])
            start += 50
            let data = try await client.run(Queries.mediaByIds, variables: ["ids": batch, "perPage": 50], as: PageData.self)
            for m in data.page.media {
                out[m.id] = m
                mediaCache?[m.id] = m
                freshMedia[m.id] = (Date(), m)
            }
            if start < missing.count { try await Task.sleep(nanoseconds: 700_000_000) }
        }
        return out
    }

    /// The anime on your server your AniList says nothing about yet, one vote per show (your AniList always wins).
    private func loadServerTaste() async throws {
        guard let model else { return }
        let account = viewer?.id
        var wanted: [(id: Int, weight: Double, liked: Bool)] = []
        for t in model.reco.history(boosting: "none") where t.kind != .planned {
            let ids = AnimeSeries.ids(providers: t.item.providerIds, movie: t.item.kind == .movie)
            guard !ids.isEmpty, !ids.contains(where: { dismissed.contains($0) }) else { continue }
            let mine = ids.compactMap { entry(for: $0) }
            let liked = t.kind == .liked
            if mine.contains(where: { $0.status != .PLANNING || $0.scoreValue > 0 }) || (!mine.isEmpty && !liked) { continue }
            // Finished here = an unrated Completed on AniList.
            wanted.append((mine.first?.mediaId ?? ids[0], liked ? max(-1, t.weight * 0.7) : min(0.3, t.weight), liked))
        }
        let most = wanted.sorted { abs($0.weight) != abs($1.weight) ? abs($0.weight) > abs($1.weight) : $0.id < $1.id }.prefix(400)
        let media = try await mediaFor(most.map(\.id))
        guard viewer?.id == account else { return }
        var seen: Set<Int> = []
        serverTaste = most.compactMap { x in
            guard let m = media[x.id], seen.insert(x.id).inserted else { return nil }
            return Recommender.ServerTaste(media: m, weight: x.weight, liked: x.liked)
        }
        DiskCache.saveInBackground(serverTaste.map(\.media).filter { entry(for: $0.id) == nil }, name: "reco-anilist-server-media")
    }

    private static func links(_ m: Media) -> [Int] {
        (m.relations?.edges ?? []).compactMap { e in
            guard e.relationType == "PREQUEL" || e.relationType == "SEQUEL", let n = e.node, n.type == nil || n.type == "ANIME" else { return nil }
            return n.id
        }
    }

    /// Which of these you really finished: every season that is over, going by AniList. A show with a
    /// season you don't have isn't finished; one that's still airing doesn't matter yet. Throws when AniList can't be read.
    func checkFinished(_ queries: [FinishedQuery]) async throws -> [FinishedShow] {
        guard !queries.isEmpty else { return [] }
        await checkSeries()
        var known = try await mediaFor(queries.flatMap(\.ids), fresh: true)
        // The seasons linked to them that the season list doesn't have yet.
        for _ in 0..<6 {
            let more = Set(known.values.flatMap(Self.links)).subtracting(known.keys)
            guard !more.isEmpty else { break }
            let found = try await mediaFor(Array(more), fresh: true)
            if found.isEmpty { break }
            known.merge(found) { a, _ in a }
        }
        let groups = ShowGroups.group(Array(known.values))
        var out: [FinishedShow] = []
        for q in queries where !q.ids.contains(where: { dismissed.contains($0) }) {
            let mine = q.ids.compactMap { known[$0] }
            var seasons: [Media]
            if q.movie {
                seasons = Array(mine.filter(\.isMovie).prefix(1))
            } else {
                guard let first = mine.first(where: \.isSeason) else { continue }
                // Specials (Signs of Holy War) don't count. A re-cut of the show stands on its own (no
                // prequel or sequel): not a season you'd have to watch.
                seasons = (groups.first { $0.contains { $0.id == first.id } } ?? [first])
                    .filter { $0.id == first.id || (!Self.links($0).isEmpty && AnimeSeries.entry($0.id)?.special != true) }
                // A new season (airing or announced) doesn't undo or hold up the show: it's its own AniList
                // entry, and follows once it's over and you've watched it.
                let airing = seasons.filter { $0.status == "RELEASING" || $0.status == "HIATUS" }.reduce(0) { $0 + ($1.availableEpisodes ?? $1.episodes ?? 0) }
                seasons.removeAll { $0.status != "FINISHED" }
                if seasons.isEmpty { continue }
                if seasons.contains(where: { ($0.episodes ?? 0) == 0 }) { continue }
                // Counted over the show, since servers number seasons their own way. A few episodes may be
                // counted differently, but never a whole season.
                let total = seasons.reduce(0) { $0 + ($1.episodes ?? 0) }
                let slack = min(3, total * 4 / 100, (seasons.compactMap(\.episodes).min() ?? 1) - 1)
                if q.watched < total - max(0, slack) { continue }
                if airing > 0, q.watched > total + airing + 3 { continue }   // more episodes than the show has: not the same show
            }
            if let main = seasons.first { out.append(FinishedShow(key: q.key, main: main, seasons: seasons)) }
        }
        return out
    }

    func setFinished(_ shows: [FinishedShow]) { if completing == nil { finished = shows } }

    /// The seasons that aren't Completed on AniList yet.
    func openSeasons(_ f: FinishedShow) -> [Media] { f.seasons.filter { entry(for: $0.id)?.status != .COMPLETED } }
    func isRated(_ f: FinishedShow) -> Bool { f.seasons.contains { (entry(for: $0.id)?.scoreValue ?? 0) > 0 } }
    func isListed(_ f: FinishedShow) -> Bool { f.seasons.contains { entry(for: $0.id) != nil } }
    /// Finished on the server, but not Completed or not rated on AniList: what's on your lists first.
    var toRate: [FinishedShow] {
        let open = finished.filter { !openSeasons($0).isEmpty || !isRated($0) }
        return open.filter(isListed) + open.filter { !isListed($0) }
    }

    /// You just finished this: Completed on AniList, then "How did you like it?".
    func markFinished(_ f: FinishedShow) async throws {
        if !finished.contains(where: { $0.key == f.key }) { finished.append(f) }
        let open = openSeasons(f)
        guard let first = open.first else { return }
        let unrated = !isRated(f)   // a show you rated keeps that rating, a new season doesn't ask again
        try await save(media: first, status: .COMPLETED, progress: first.episodes ?? 1, scoreRaw: nil)
        if unrated { finishedPrompt = first }
        let previous = showSyncTask
        let account = viewer?.id
        showSyncTask = Task {
            await previous?.value
            var failed = false
            for m in open.dropFirst() {
                try? await Task.sleep(nanoseconds: Self.writeSpacing)
                guard viewer?.id == account, !Task.isCancelled else { return }
                do { try await save(media: m, status: .COMPLETED, progress: m.episodes ?? 1, scoreRaw: nil) } catch { failed = true }
            }
            if failed { model?.errorMessage = "Couldn't update every season of \(f.main.displayTitle(language)) on AniList. It's under Rate finished in Anime lists." }
        }
    }

    /// "Rate what you finished": Completed, with your score where you gave one (1–10).
    func completeAll(_ choices: [(show: FinishedShow, score: Int?)]) async {
        guard completing == nil, !choices.isEmpty else { return }
        let account = viewer?.id
        completing = (0, choices.count)
        var failed: Set<String> = []
        for (i, choice) in choices.enumerated() {
            for m in choice.show.seasons {
                guard viewer?.id == account else { return }
                let e = entry(for: m.id)
                let rate: Int? = (e?.scoreValue ?? 0) > 0 ? nil : choice.score.map { $0 * 10 }
                let done = e?.status == .COMPLETED
                if done && rate == nil { continue }
                do { try await save(media: m, status: .COMPLETED, progress: done ? nil : m.episodes ?? 1, scoreRaw: rate) } catch { failed.insert(choice.show.key) }
                try? await Task.sleep(nanoseconds: Self.writeSpacing)
            }
            guard viewer?.id == account else { return }
            completing = (i + 1, choices.count)
        }
        completing = nil
        if !failed.isEmpty { model?.errorMessage = "\(failed.count) couldn't be saved on AniList. They're still on the list: try again." }
    }

    /// Off your AniList list with every season of the show, watched ones and their scores too: a show is
    /// one thing here (as AniReco's "Remove").
    func removeFromList(_ mediaId: Int) async {
        guard let entry = entry(for: mediaId) else { return }
        let onlyNotForMe = dismissedSeasons(mediaId).filter { self.entry(for: $0) == nil }
        entries.removeAll { $0.id == entry.id }
        do {
            _ = try await client.run(Queries.deleteEntry, variables: ["id": entry.id], as: DeleteEntryData.self)
            gone([mediaId])
            updateOtherSeasons(of: entry.media, .removed(whole: true))
            for id in onlyNotForMe { await undoSeason(id) }
        } catch {
            if !entries.contains(where: { $0.id == entry.id }) { entries.append(entry) }
            model?.errorMessage = "Couldn't update your AniList: \(error.localizedDescription)"
        }
    }

    /// The rating from "How did you like it?" (1–10), for this show and its unscored seasons.
    func rate(_ media: Media, _ value: Int) async -> Bool {
        do {
            let status = entry(for: media.id)?.status ?? .COMPLETED
            try await save(media: media, status: status, progress: nil, scoreRaw: value * 10)
            updateOtherSeasons(of: media, .scored(value * 10))
            return true
        } catch {
            model?.errorMessage = "Couldn't save the score on AniList: \(error.localizedDescription)"
            return false
        }
    }

    // MARK: Whole show (AniReco): AniList keeps one entry per season; the app treats a show as one.

    enum ShowChange { case planned, watched, removed(whole: Bool), scored(Int) }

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
        guard isLoggedIn else { return }
        let previous = showSyncTask
        let account = viewer?.id
        showSyncTask = AniListPace.$background.withValue(true) { Task {
            await previous?.value
            guard viewer?.id == account else { return }
            let seasons = await otherSeasons(of: media)
            var failed = false
            var written: [(EntryLite, Media, ListStatus)] = []
            var removed: Set<Int> = []
            func write(_ season: Media, _ status: ListStatus, progress: Int?, score: Int?) async throws {
                let saved = try await self.writeEntry(media: season, status: status, progress: progress, scoreRaw: score)
                written.append((saved, season, status))
            }
            var removedEntries: [Int: ListEntry] = [:]
            var removing = false
            if case .removed(let whole) = change {
                removing = true
                for season in seasons { if let e = entry(for: season.id), whole || e.status == .PLANNING { removedEntries[season.id] = e } }
                let ids = Set(removedEntries.values.map(\.id))
                if !ids.isEmpty { entries.removeAll { ids.contains($0.id) } }
            }
            for season in seasons {
                guard viewer?.id == account, !Task.isCancelled else { break }
                let current = entry(for: season.id)
                do {
                    var wrote = true
                    switch change {
                    case .planned:
                        if current == nil { try await write(season, .PLANNING, progress: nil, score: nil) } else { wrote = false }
                    case .watched:
                        if current?.status == .COMPLETED { wrote = false; break }
                        switch season.status {
                        case "NOT_YET_RELEASED":
                            if current == nil { try await write(season, .PLANNING, progress: nil, score: nil) } else { wrote = false }
                        case "RELEASING":
                            let aired = season.availableEpisodes ?? current?.progress
                            try await write(season, .CURRENT, progress: max(aired ?? 0, current?.progressValue ?? 0), score: nil)
                        default:
                            try await write(season, .COMPLETED, progress: season.episodes ?? current?.progress, score: nil)
                        }
                    case .removed:
                        if let gone = removedEntries[season.id] {
                            _ = try await client.run(Queries.deleteEntry, variables: ["id": gone.id], as: DeleteEntryData.self)
                            removed.insert(gone.id)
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
                model?.errorMessage = "Couldn't update every season of \(media.displayTitle(language)) on AniList. Try again in a moment."
            }
        } }
    }

    // MARK: "Not for me", synced through AniList (as in AniReco)
    //
    // Each dismissed show becomes a private AniList entry (visible only to you, never on your
    // followers' feed), hidden from your status lists, in a custom list named "Not for me".
    // It's read back on every refresh, so it's the same in AniReco and on every device.

    static let notForMeList = "Not for me"

    /// mediaId → AniList entry id of synced "Not for me" shows.
    @ObservationIgnored private var notForMeEntries: [Int: Int] = [:]
    /// Dismissed here but not uploaded yet (offline, or just tapped).
    @ObservationIgnored private var pendingNotForMe: Set<Int> = []
    @ObservationIgnored private var notForMeSync: Task<Void, Never>?
    @ObservationIgnored private var notForMeLoadedFor: Int?
    @ObservationIgnored private var notForMeListReady = false

    private var notForMeKey: String { "anilist-notForMe-\(viewer?.id ?? 0)" }

    /// "Not for me" on any anime, for the whole show: every planned season leaves Planning; what you watched
    /// stays on its list as well, with its score. On AniList the show's first season (as the lists show it) carries it.
    func turnDown(_ media: Media) {
        let show = ShowGroups.group(entries.map(\.media).filter { $0.id != media.id } + [media]).first { $0.contains { $0.id == media.id } } ?? [media]
        let first = show.first ?? media
        let planned = show.contains { isPlanned($0.id) }
        if let entry = entry(for: first.id), entry.status == .PLANNING { entries.removeAll { $0.id == entry.id } }
        if planned { updateOtherSeasons(of: first, .removed(whole: false)) }
        removeFromFeeds(media.id)
        dismiss(first)
    }

    /// Off every feed now, onto AniList's private list in the background.
    private func dismiss(_ media: Media) {
        ensureNotForMeLoaded()
        notForMeMedia[media.id] = notForMeMedia[media.id] ?? media
        dismissed.insert(media.id)
        if notForMeEntries[media.id] == nil {
            pendingNotForMe.insert(media.id)
            saveNotForMeState()
            syncNotForMe()
        } else {
            saveNotForMeState()
        }
        removeFromFeeds(media.id)
    }

    /// Brings one show back, every season: it can be picked again (and leaves AniList's "Not for me" list).
    func undoNotForMe(_ mediaId: Int) async {
        ensureNotForMeLoaded()
        for id in dismissedSeasons(mediaId) { await undoSeason(id) }
    }

    private func undoSeason(_ mediaId: Int) async {
        ensureNotForMeLoaded()
        dismissed.remove(mediaId)
        pendingNotForMe.remove(mediaId)
        saveNotForMeState()
        guard let entryId = notForMeEntries[mediaId] else { return }
        do {
            let now = try await stateOf(entryId)
            if now.onlyNotForMe {
                _ = try await client.run(Queries.deleteEntry, variables: ["id": entryId], as: DeleteEntryData.self)
            } else {   // watched too: it only leaves Not for me, and stays on your list with its score
                _ = try await client.run(Queries.saveEntry, variables: ["mediaId": mediaId, "customLists": now.lists], as: SaveEntryData.self)
            }
            notForMeEntries[mediaId] = nil
            saveNotForMeState()
        } catch {
            dismissed.insert(mediaId)   // still on AniList: keep it consistent
            saveNotForMeState()
            model?.errorMessage = "Couldn't update AniList. Try again in a moment."
        }
    }

    /// An entry as it is on AniList now: its other custom lists, and whether it's there for Not for me alone.
    private func stateOf(_ entryId: Int) async throws -> (lists: [String], onlyNotForMe: Bool) {
        guard let s = try await client.run(Queries.entryState, variables: ["id": entryId], as: EntryStateData.self).state else { throw AniListError.empty }
        let lists = (s.customLists ?? []).filter { $0.enabled && $0.name != Self.notForMeList }.map(\.name)
        return (lists, s.status == .PLANNING && s.hiddenFromStatusLists == true)
    }

    /// Taken off your list: off Not for me too, no leftovers (on AniList it was one entry).
    private func gone(_ mediaIds: [Int]) {
        guard mediaIds.contains(where: { dismissed.contains($0) }) else { return }
        for id in mediaIds { dismissed.remove(id); notForMeEntries[id] = nil; pendingNotForMe.remove(id) }
        saveNotForMeState()
    }

    /// The "Not for me" shows, one title each (its first season), for the Not for me screen.
    var notForMeTitles: [Media] {
        turnedDown.shows.compactMap(\.first).sorted { $0.id > $1.id }
    }

    private func ensureNotForMeLoaded() {
        guard let id = viewer?.id, notForMeLoadedFor != id else { return }
        notForMeLoadedFor = id
        let stored = defaults.dictionary(forKey: notForMeKey + "-entries") as? [String: Int] ?? [:]
        notForMeEntries = Dictionary(stored.compactMap { k, v in Int(k).map { ($0, v) } }, uniquingKeysWith: { a, _ in a })
        pendingNotForMe = Set(defaults.array(forKey: notForMeKey + "-pending") as? [Int] ?? [])
        dismissed = Set(notForMeEntries.keys).union(pendingNotForMe)
        if let saved = DiskCache.load([Int: Media].self, name: cacheName("notforme")) {
            notForMeMedia.merge(saved) { current, _ in current }
        }
    }

    private func saveNotForMeState() {
        guard viewer != nil, notForMeLoadedFor == viewer?.id else { return }
        defaults.set(Dictionary(uniqueKeysWithValues: notForMeEntries.map { (String($0.key), $0.value) }),
                     forKey: notForMeKey + "-entries")
        defaults.set(Array(pendingNotForMe), forKey: notForMeKey + "-pending")
        let shown = notForMeMedia.filter { dismissed.contains($0.key) }
        DiskCache.saveInBackground(shown, name: cacheName("notforme"))
    }

    /// AniList is the source of truth; shows dismissed here but not uploaded yet are kept and sent.
    private func mergeNotForMe(remote: [Int: Int]) {
        ensureNotForMeLoaded()
        pendingNotForMe.subtract(remote.keys)
        notForMeEntries = remote
        dismissed = Set(remote.keys).union(pendingNotForMe)
        saveNotForMeState()
        syncNotForMe()
    }

    /// Uploads pending dismissals one by one, gently. Safe to call any time.
    private func syncNotForMe() {
        guard isLoggedIn, !pendingNotForMe.isEmpty, notForMeSync == nil else { return }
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
                if !dismissed.contains(mediaId) {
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
                    if dismissed.contains(mediaId) { continue }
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

    /// Adds "Not for me" to your AniList custom lists, keeping every list you already have.
    private func ensureNotForMeListExists() async -> Bool {
        if notForMeListReady { return true }
        let account = viewer?.id
        guard let data = try? await client.run(Queries.listOptions, as: ListOptionsData.self),
              let current = data.viewer?.mediaListOptions?.animeList?.customLists else {
            return false   // couldn't read your lists: never risk overwriting them
        }
        guard !Task.isCancelled, viewer?.id == account else { return false }
        if current.contains(Self.notForMeList) { notForMeListReady = true; return true }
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

    // MARK: Details

    /// AniList's page for a show (its fan recommendations feed "More like this").
    func detail(id: Int) async throws -> MediaDetail {
        try await client.run(Queries.detail, variables: ["id": id], as: MediaDetailData.self).media
    }

    /// "More like this": AniList's fan recommendations, minus anything on your list, dismissed or
    /// on your server. Later seasons shown as their first season.
    func moreLike(_ mediaId: Int) async -> [Media] {
        guard let d = try? await detail(id: mediaId) else { return [] }
        let recs = (d.recommendations?.nodes ?? []).compactMap(\.mediaRecommendation)
        let collapsed = await SeasonRoots.collapse(recs, client: client)
        let owned = ownedIndex()
        let down = turnedDown
        let hideChinese = model?.settings.anilistHideChinese ?? true
        return collapsed.filter { m in
            m.id != mediaId && entry(for: m.id) == nil && !franchises.contains(m) && !down.ids.contains(m.id) && !down.franchises.contains(m)
                && m.isAdult != true && !(hideChinese && m.countryOfOrigin == "CN") && !owned.contains(m)
        }
    }

    /// One show by AniList id (for a title that came without its full details).
    func media(id: Int) async -> Media? {
        if let e = entry(for: id) { return e.media }
        if let m = notForMeMedia[id] ?? titleCache[id]?.media { return m }
        if let m = feeds.values.lazy.flatMap(\.picks).first(where: { $0.id == id })?.media { return m }
        return try? await client.run(Queries.mediaByIds, variables: ["ids": [id], "perPage": 1], as: PageData.self).page.media.first
    }

    /// Anime by name (For You's search). `movies`: only movies, or only shows; nil: both.
    func search(_ query: String, movies: Bool?) async throws -> [Media] {
        let vars: [String: Any] = ["page": 1, "perPage": 30, "search": query, "sort": ["SEARCH_MATCH"], "isAdult": false]
        return try await client.run(Queries.browse, variables: vars, as: PageData.self).page.media
            .filter { $0.format != "MUSIC" && (movies == nil || $0.isMovie == movies!) }
    }

    /// Best AniList match for a TMDB anime (moving old My List / Not for me entries over).
    /// nil: AniList doesn't know it; throws when AniList couldn't be asked. `exact`: only by the same name.
    func find(_ t: ExternalTitle, exact onlyExact: Bool = false) async throws -> Media? {
        let vars: [String: Any] = ["page": 1, "perPage": 10, "search": t.title, "sort": ["SEARCH_MATCH"]]
        let data = try await client.run(Queries.browse, variables: vars, as: PageData.self)
        let key = TitleKey.make(t.title)
        let original = t.originalTitle.map(TitleKey.make)
        let candidates = data.page.media.filter { $0.isMovie == t.isMovie && $0.format != "MUSIC" }
        func yearOK(_ m: Media) -> Bool {
            guard let a = t.year, let b = m.seasonYear else { return true }
            return abs(a - b) <= 1
        }
        // Same name (any of its titles) and year first, then the top search hit of the right kind and year.
        if let exact = candidates.first(where: { m in
            yearOK(m) && m.allTitles.contains { let k = TitleKey.make($0); return k == key || k == original }
        }) { return exact }
        return onlyExact ? nil : candidates.first(where: yearOK)
    }
}

/// AniList's implicit-grant login (as in AniReco, with JellyReco's own redirect URL).
enum AniListAuth {
    /// Must match the redirect URL of your AniList API client (anilist.co/settings/developer).
    static let callbackScheme = "jellyreco"
    static let redirectURL = "jellyreco://auth"
    /// When "Log in with AniList" was tapped (nil: no login under way).
    @MainActor static var startedAt: Date?

    static func authorizeURL(clientId: String) -> URL? {
        let trimmed = clientId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, Int(trimmed) != nil else { return nil }
        return URL(string: "https://anilist.co/api/v2/oauth/authorize?client_id=\(trimmed)&response_type=token")
    }

    /// Pulls access_token out of jellyreco://auth#access_token=...&token_type=Bearer&expires_in=...
    static func token(from url: URL) -> String? {
        let raw = url.fragment ?? url.query ?? ""
        for pair in raw.split(separator: "&") {
            let parts = pair.split(separator: "=", maxSplits: 1).map(String.init)
            if parts.count == 2, parts[0] == "access_token" { return parts[1].removingPercentEncoding ?? parts[1] }
        }
        return nil
    }
}
