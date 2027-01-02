import Foundation
import Observation
import SwiftUI

enum AppPhase: Equatable {
    case launching
    case signedOut
    case ready
}

enum AppTab: Hashable {
    case home, forYou, library, search, settings
}

/// What the player is asked to play: an item plus where to start and which tracks.
struct PlaybackRequest: Identifiable, Equatable {
    let id = UUID()
    var item: BaseItem
    var startSeconds: Double? = nil       // nil = resume point (or the start)
    var mediaSourceId: String? = nil
    var audioIndex: Int? = nil
    var subtitleIndex: Int? = nil
    /// Episodes after this one, for autoplay / "next episode".
    var queue: [BaseItem] = []
    static func == (a: PlaybackRequest, b: PlaybackRequest) -> Bool { a.id == b.id }
}

@Observable
@MainActor
final class AppModel {
    let settings = AppSettings()
    let store = ServerStore()
    let reco = RecoEngine()
    let discovery = DiscoveryEngine()
    /// For You on the Anime / Anime Movies libraries: your AniList account (as in AniReco).
    let anilist = AniListService()

    var phase: AppPhase = .launching
    var selectedTab: AppTab = .home
    private(set) var client: JellyfinClient?
    private(set) var user: UserDto?
    private(set) var serverInfo: SystemInfo?
    private(set) var libraries: [BaseItem] = []
    var errorMessage: String?
    var playback: PlaybackRequest?
    /// "More like this" opened from any card's long-press menu (one sheet for the whole app).
    var moreLikeItem: BaseItem?
    var isLocked = false

    /// Played/favorite changes made in this session, applied over any item the app shows,
    /// so a tick set on one screen shows everywhere straight away.
    private(set) var userDataOverrides: [String: UserItemData] = [:]
    /// Bumped after playback or watched changes so shelves reload.
    private(set) var contentVersion = 0
    /// My List: anything you want to watch — titles on your server and For You picks that
    /// aren't on it yet — newest first. Saved in your account's JellyReco storage on the server.
    private(set) var myList: [MyListEntry] = [] { didSet { updateHidden() } }
    /// For You picks you said you've already seen elsewhere / don't want.
    private(set) var externalSeen: [ExternalTitle] = [] { didSet { updateHidden() } }
    private(set) var externalNotForMe: [ExternalTitle] = [] { didSet { updateHidden() } }
    /// For You never shows these again. Kept up to date when the lists change (it used to be
    /// rebuilt on every read, which For You and "More like this" do once per title).
    private(set) var externalHidden: Set<String> = []
    private func updateHidden() {
        externalHidden = Set(myList.compactMap { $0.external?.id }).union(externalSeen.map(\.id)).union(externalNotForMe.map(\.id))
    }

    /// The engines read your settings and library through this model. Connected once, here,
    /// so no sign-in route (password, Quick Connect, saved account, account switch) can leave
    /// For You unable to see your TMDB key.
    init() {
        reco.attach(model: self)
        discovery.attach(model: self)
        anilist.attach(model: self)
        // Installed here (not after the server answers) so a saved key always starts For You.
        settings.onTMDBKeyChange = { [weak self] in
            guard let self else { return }
            self.markDirty("tmdbkey")
            self.discovery.keyChanged()
        }
    }

    var isAdmin: Bool { user?.policy?.isAdministrator ?? false }
    /// Does what's on the server say something about you? Unless you chose: only for its administrator.
    var learnFromLibrary: Bool { settings.learnFromLibrary ?? isAdmin }
    /// Read-only access for the AI engines (GET requests only).
    var reader: LibraryReader? { client.map(LibraryReader.init) }
    var serverName: String { store.currentServer?.name ?? serverInfo?.serverName ?? "Jellyfin" }

    // MARK: Launch

    func bootstrap() async {
        guard phase == .launching else { return }
        if settings.requireFaceID { isLocked = true }
        guard let server = store.currentServer, let user = store.currentUser,
              let url = server.url, let token = store.token(for: user) else {
            phase = .signedOut
            return
        }
        let client = JellyfinClient(baseURL: url, token: token, userId: user.id)
        self.client = client
        phase = .ready
        await refreshSession()
    }

    @ObservationIgnored private var refreshTask: Task<Void, Never>?

    /// Re-validates the token, refreshes the user and libraries (works offline-tolerantly).
    /// One refresh at a time: a caller that comes while one is running (Home's first load right
    /// after launch / sign-in, pull-to-refresh) waits for that one instead of starting a second.
    func refreshSession() async {
        if let running = refreshTask { await running.value; return }
        let task = Task { await self.performRefresh(triedOtherAddresses: false) }
        refreshTask = task
        await task.value
        if refreshTask == task { refreshTask = nil }
    }

    private func performRefresh(triedOtherAddresses: Bool) async {
        guard let client else { return }
        do {
            let me = try await client.me()
            guard client === self.client else { return }   // the account changed meanwhile
            user = me
            if let sid = store.currentServerId { store.updateUser(me, on: sid) }
            anilist.syncAccount()   // this Jellyfin account's own AniList login
            async let views = client.userViews()
            async let info = try? client.get("/System/Info", as: SystemInfo.self)
            let fetchedViews = try? await views
            let fetchedInfo = await info
            guard client === self.client else { return }
            libraries = fetchedViews ?? libraries
            serverInfo = fetchedInfo
            await loadAccountStorage()
            // Match % on every poster from the start: the saved library snapshot is read at once and
            // a fresh one in the background (it used to wait until a details page or For You asked).
            if client === self.client { reco.warmUp() }
            // Autoplay of the next episode is a Jellyfin account setting: follow it. Applied after
            // the synced settings (they'd put an older value back) and not as a change made here
            // (that skipped the import of the server's settings and uploaded this device's instead).
            if client === self.client, let auto = me.configuration?.enableNextEpisodeAutoPlay {
                settings.applyFromAccount(autoPlayNext: auto)
            }
            await client.reportCapabilities()
        } catch JellyfinError.http(401, _) {
            guard client === self.client else { return }
            errorMessage = JellyfinError.http(401, nil).errorDescription
            signOutCurrentUser(revoke: false)
        } catch {
            // Server unreachable: try the other saved addresses (LAN ↔ remote), once, before giving
            // up. Only for network errors: a server that answers with an error (500, bad data) at
            // every address would otherwise be switched back and forth forever.
            let network: Bool = if case JellyfinError.certificate = error { true } else { error is URLError }
            guard !triedOtherAddresses, network, client === self.client else { return }
            if await switchToReachableAddress() { await performRefresh(triedOtherAddresses: true) }
        }
    }

    private func switchToReachableAddress() async -> Bool {
        guard let original = client, let server = store.currentServer, server.urls.count > 1,
              let token = original.token, let userId = original.userId else { return false }
        for candidate in server.urls.dropFirst() {
            guard let url = URL(string: candidate) else { continue }
            let probe = JellyfinClient(baseURL: url)
            let reachable = (try? await probe.publicInfo()) != nil
            // An account switch or sign-out during the probe: never put this account's session back.
            guard client === original else { return false }
            if reachable {
                var urls = server.urls
                urls.removeAll { $0 == candidate }
                urls.insert(candidate, at: 0)
                store.setURLs(urls, for: server.id)
                client = JellyfinClient(baseURL: url, token: token, userId: userId)
                return true
            }
        }
        return false
    }

    /// New addresses for a saved server: the one that's open moves to its first one right away.
    func setAddresses(_ urls: [String], for server: SavedServer) {
        store.setURLs(urls, for: server.id)
        guard server.id == store.currentServerId, let old = client, let url = store.currentServer?.url, url != old.baseURL else { return }
        refreshTask?.cancel(); refreshTask = nil
        client = JellyfinClient(baseURL: url, token: old.token, userId: old.userId)
        Task { await refreshSession() }
    }

    // MARK: Sign-in

    func signIn(server info: PublicSystemInfo, url: URL, result: AuthenticationResult) {
        guard let user = result.user, let token = result.accessToken else {
            errorMessage = "The server didn't return a session."
            return
        }
        let saved = store.upsert(server: info, url: url)
        store.addUser(user, token: token, to: saved.id)
        resetAccountState()
        client = JellyfinClient(baseURL: url, token: token, userId: user.id)
        self.user = user
        phase = .ready
        selectedTab = .home
        Task { await refreshSession() }
    }

    func switchTo(server: SavedServer, user: SavedUser) {
        guard let url = server.url, let token = store.token(for: user) else {
            errorMessage = "Sign in to \(server.name) again."
            return
        }
        store.currentServerId = server.id
        store.currentUserId = user.id
        resetAccountState()
        client = JellyfinClient(baseURL: url, token: token, userId: user.id)
        self.user = nil
        phase = .ready
        selectedTab = .home
        Task { await refreshSession() }
    }

    func signOutCurrentUser(revoke: Bool = true) {
        let old = client
        if revoke { Task { await old?.logout() } }
        if let sid = store.currentServerId, let uid = store.currentUserId {
            // Its AniList login goes with it (not when only the sign-in expired: you'll be back).
            if revoke { AniListService.forgetLogin(server: sid, user: uid) }
            store.removeUser(uid, from: sid)
        }
        resetAccountState()
        client = nil
        user = nil
        DiskCache.clearPersonal()
        // Another saved account (with a session) on any server: switch to it; otherwise back to
        // sign-in (the app used to stay on an empty, signed-out screen when that switch failed).
        for server in store.servers where server.url != nil {
            if let next = server.users.first(where: { store.token(for: $0) != nil }) {
                switchTo(server: server, user: next)
                break
            }
        }
        if client == nil { phase = .signedOut }
    }

    /// Removing a saved server or account also signs those sessions out on the server (they used
    /// to stay valid there, listed under Devices).
    func removeSavedServer(_ server: SavedServer) {
        let wasCurrent = server.id == store.currentServerId
        revoke(server.users, on: server)
        for u in server.users { AniListService.forgetLogin(server: server.id, user: u.id) }
        store.removeServer(server.id)
        if wasCurrent { signOutCurrentUser(revoke: false) }
    }

    func removeSavedUser(_ user: SavedUser, from server: SavedServer) {
        if server.id == store.currentServerId && user.id == store.currentUserId {
            signOutCurrentUser(revoke: true)
            return
        }
        revoke([user], on: server)
        AniListService.forgetLogin(server: server.id, user: user.id)
        store.removeUser(user.id, from: server.id)
    }

    private func revoke(_ users: [SavedUser], on server: SavedServer) {
        guard let url = server.url else { return }
        let sessions = users.compactMap { u in store.token(for: u).map { JellyfinClient(baseURL: url, token: $0, userId: u.id) } }
        Task { for c in sessions { await c.logout() } }
    }

    func addAnotherAccount() {
        phase = .signedOut
    }

    /// Everything that belongs to the signed-in account, cleared on every account change (sign in,
    /// switch, sign out), so a new account never shows (or saves into its storage) the previous
    /// account's My List, Not for me, hidden picks or a half-finished save.
    // MARK: Account settings (Jellyfin saves them all together)

    /// Changed here, not back from the server yet: the switches show these.
    private(set) var pendingConfig: [String: Any] = [:]
    @ObservationIgnored private var configQueue: [String: Any] = [:]
    @ObservationIgnored private var configSave: Task<Void, Never>?
    @ObservationIgnored private var homeSave: Task<Void, Never>?

    /// Saves one of the account's Jellyfin settings. One save at a time, the last choice wins (as Swiftfin does it):
    /// two at once, and the slower one put the other's old value back.
    func saveAccountSetting(_ key: String, _ value: Any) {
        pendingConfig[key] = value
        configQueue[key] = value
        guard configSave == nil else { return }
        let account = accountGeneration
        configSave = Task {
            repeat {
                while !configQueue.isEmpty {
                    let changes = configQueue
                    configQueue = [:]
                    do { try await client?.updateUserConfiguration(changes) } catch { if account == accountGeneration { report(error) } }
                    guard account == accountGeneration else { return }
                }
                await refreshTask?.value   // one that began before the save has the old settings
                guard account == accountGeneration else { return }
                await refreshSession()
                guard account == accountGeneration else { return }
            } while !configQueue.isEmpty
            pendingConfig = [:]
            configSave = nil
        }
    }

    /// Jellyfin web's home sections, one save after the other too.
    func saveHomeSections(_ changes: [String: String]) {
        let before = homeSave, client = self.client, account = accountGeneration
        homeSave = Task {
            await before?.value
            do { try await client?.saveWebUserSettings(changes) } catch { if account == accountGeneration { report(error) } }
        }
    }

    /// Goes up with every change of account: its open pages belong to it, and close.
    private(set) var accountGeneration = 0

    private func resetAccountState() {
        accountGeneration += 1
        // What was still waiting goes to the account it was meant for.
        if !configQueue.isEmpty {
            let rest = configQueue, running = configSave, old = client
            Task { await running?.value; try? await old?.updateUserConfiguration(rest) }
        }
        configQueue = [:]; pendingConfig = [:]; configSave = nil
        refreshTask?.cancel(); refreshTask = nil
        flushTask?.cancel(); flushTask = nil
        settingsSyncTask?.cancel(); settingsSyncTask = nil
        playTask?.cancel(); playTask = nil   // a lookup for the previous account mustn't open its player
        playback = nil
        user = nil
        libraries = []
        userDataOverrides = [:]
        watchedCache = [:]
        storageLoaded = false
        dirty = [:]
        myList = []; externalSeen = []; externalNotForMe = []
        baseMyList = []; baseTitles = [:]
        settings.dismissedPicks = []
        settings.forgetTMDBKey()   // after `dirty` is emptied: never saved over anyone's key
        reco.reset()
        discovery.reset()
        PickExplainer.shared.forget()
        anilistMigration?.cancel(); anilistMigration = nil
        seenMove?.cancel(); seenMove = nil
        anilist.syncAccount()
        contentVersion &+= 1
    }

    // MARK: User data

    func userData(for item: BaseItem) -> UserItemData? {
        userDataOverrides[item.id] ?? item.userData
    }

    func isPlayed(_ item: BaseItem) -> Bool { userData(for: item)?.played ?? false }
    func isFavorite(_ item: BaseItem) -> Bool { userData(for: item)?.isFavorite ?? false }

    func togglePlayed(_ item: BaseItem) async {
        guard let client else { return }
        let target = !isPlayed(item)
        let previous = userDataOverrides[item.id]
        var optimistic = userData(for: item) ?? UserItemData()
        optimistic.played = target
        if target { optimistic.playbackPositionTicks = 0; optimistic.playedPercentage = nil }
        userDataOverrides[item.id] = optimistic
        do {
            let data = try await client.setPlayed(item.id, target)
            guard client === self.client else { return }   // signed into another account meanwhile
            var merged = data
            merged.played = target
            userDataOverrides[item.id] = merged
            contentVersion &+= 1
            reco.listChanged()
            // A finished movie / show leaves My List. Not an episode or season: those stand for their
            // show on the list, and ticking one episode mustn't remove the whole show.
            if target, [.movie, .series, .video].contains(item.kind), isOnMyList(item) { await toggleMyList(item) }
            if target { await watchedSomething([item.id]) }
        } catch {
            guard client === self.client else { return }
            // Back to what was shown before (an earlier change's override, not the stale item copy).
            userDataOverrides[item.id] = previous
            report(error)
        }
    }

    func toggleFavorite(_ item: BaseItem) async {
        guard let client else { return }
        let target = !isFavorite(item)
        let previous = userDataOverrides[item.id]
        var optimistic = userData(for: item) ?? UserItemData()
        optimistic.isFavorite = target
        userDataOverrides[item.id] = optimistic
        do {
            var data = try await client.setFavorite(item.id, target)
            guard client === self.client else { return }
            data.isFavorite = target
            if data.played == nil { data.played = optimistic.played }
            userDataOverrides[item.id] = data
            reco.listChanged()
        } catch {
            guard client === self.client else { return }
            userDataOverrides[item.id] = previous
            report(error)
        }
    }

    // MARK: Account storage on the server (For You lists, synced settings)

    /// The first load of this account's storage succeeded. Until then nothing is written: a save
    /// before it would replace the server's lists with whatever (little) this device has.
    @ObservationIgnored private var storageLoaded = false
    /// Keys changed here and not saved yet, with a counter per change (a change made while a save
    /// is on its way stays pending for the next one).
    @ObservationIgnored private var dirty: [String: Int] = [:]
    @ObservationIgnored private var flushTask: Task<Void, Never>?
    /// Counts completed saves (so a read that started before one can tell it's out of date).
    @ObservationIgnored private var storageSaves = 0
    /// Each list as it was last loaded from / saved to the server: what this device's changes are
    /// worked out against when it saves (see `merge`).
    @ObservationIgnored private var baseMyList: [MyListEntry] = []
    @ObservationIgnored private var baseTitles: [ExternalList: [ExternalTitle]] = [:]

    /// For You lists and synced settings, from this account's storage on the server.
    /// A list with an unsaved change here gets that change applied onto the server's copy (see
    /// `merge`); a setting with an unsaved change keeps this device's value (it's the newer one).
    func loadAccountStorage() async {
        guard let client else { return }
        let savesBefore = storageSaves
        // A save that finished while this read was on its way: the read is older than what's here
        // (applying it put the old list back, and the next change then saved that over the server's).
        if let prefs = try? await client.loadAppStorage(), client === self.client, storageSaves == savesBefore {
            let custom = prefs.customPrefs ?? [:]
            func value(_ key: String) -> String? { custom[key] ?? nil }

            let serverList = Self.decodeList(value("mylist"))
            if dirty["mylist"] == nil {
                myList = serverList
            } else {
                // Changed here and not saved yet (also: added before the server first answered).
                myList = Self.merge(local: myList, base: baseMyList, server: serverList)
            }
            baseMyList = serverList
            // Older builds kept For You picks in a separate "wishlist": fold them into My List.
            let legacy = Self.decodeTitles(value("wishlist"))
            if !legacy.isEmpty {
                for t in legacy where !myList.contains(where: { $0.external?.id == t.id }) {
                    myList.append(MyListEntry(external: t))
                }
                markDirty("mylist", "wishlist")
            }
            for list in [ExternalList.seenelsewhere, .notforme] {
                let server = Self.decodeTitles(value(list.rawValue))
                if dirty[list.rawValue] == nil {
                    setTitles(list, server)
                } else {
                    setTitles(list, Self.merge(local: titles(list), base: baseTitles[list] ?? [], server: server))
                }
                baseTitles[list] = server
            }
            // TMDB key: the phone's copy and the server's copy keep each other filled in.
            let serverKey = (value("tmdbkey") ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if settings.tmdbKey.isEmpty && !serverKey.isEmpty {
                settings.tmdbKey = serverKey
            } else if !settings.tmdbKey.isEmpty && serverKey != settings.tmdbKey {
                markDirty("tmdbkey")
            }
            // Settings: the server's copy, unless a change made here is still waiting to be saved
            // (importing then put the old values back, and the pending save uploaded them).
            if let json = value("settings"), !json.isEmpty {
                if dirty["settings"] == nil { settings.importJSON(json) }
            } else {
                markDirty("settings")   // first device for this account: upload what's here
            }
            storageLoaded = true
            scheduleFlush()   // anything changed before the first load can be saved now
            migrateAnimeListsToAniList()
        }
        settings.onChange = { [weak self] in self?.scheduleSettingsSync() }
    }

    @ObservationIgnored private var settingsSyncTask: Task<Void, Never>?

    /// Saves settings to the server a moment after the last change (one request per burst). The
    /// change counts as pending right away, so a refresh in between doesn't undo it.
    func scheduleSettingsSync() {
        dirty["settings", default: 0] += 1
        settingsSyncTask?.cancel()
        settingsSyncTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard !Task.isCancelled else { return }
            self?.scheduleFlush()
        }
    }

    /// Marks keys as changed and saves them (together with anything else pending) shortly.
    private func markDirty(_ keys: String...) {
        for k in keys { dirty[k, default: 0] += 1 }
        scheduleFlush()
    }

    private func scheduleFlush() {
        guard flushTask == nil, storageLoaded, !dirty.isEmpty else { return }
        let token = UUID()
        flushToken = token
        flushTask = Task { [weak self] in
            await Task.yield()   // changes made in the same moment go in the same save
            await self?.flushStorage()
            // (A save cancelled by an account change mustn't clear the new account's save.)
            if self?.flushToken == token { self?.flushTask = nil }
        }
    }
    @ObservationIgnored private var flushToken: UUID?

    /// Saves the pending keys, one save at a time. Jellyfin replaces the whole stored record on
    /// every save, so each save starts from a fresh copy of it (keeping what other devices wrote)
    /// and puts in every pending key: a list as this device's changes merged onto that copy's list,
    /// a setting as its current value. If that copy can't be read, nothing is written (writing
    /// over an old or empty copy would erase the other keys); the keys stay pending and go with
    /// the next change or refresh.
    private func flushStorage() async {
        while storageLoaded, !dirty.isEmpty, let client {
            let pending = dirty
            guard let fresh = try? await client.loadAppStorage() else { return }
            guard client === self.client, storageLoaded else { return }
            var prefs = fresh
            var custom = prefs.customPrefs ?? [:]
            // Each merged list: this device's copy it was made from, and what was saved.
            var sentList: (local: [MyListEntry], saved: [MyListEntry])?
            var sentTitles: [ExternalList: (local: [ExternalTitle], saved: [ExternalTitle])] = [:]
            for key in pending.keys {
                let server: String? = custom[key] ?? nil
                if key == "mylist" {
                    let saved = Self.merge(local: myList, base: baseMyList, server: Self.decodeList(server))
                    custom[key] = .some(Self.encodeList(saved))
                    sentList = (local: myList, saved: saved)
                } else if let list = ExternalList(rawValue: key) {
                    let saved = Self.merge(local: titles(list), base: baseTitles[list] ?? [], server: Self.decodeTitles(server))
                    custom[key] = .some(Self.encodeTitles(saved))
                    sentTitles[list] = (local: titles(list), saved: saved)
                } else if let v = currentValue(key) {
                    custom[key] = .some(v)
                }
            }
            prefs.customPrefs = custom
            do {
                try await client.saveAppStorage(prefs)
                guard client === self.client else { return }
                storageSaves &+= 1
                for (key, n) in pending where dirty[key] == n { dirty[key] = nil }
                // The saved list is the new base and shows here (other devices' additions appear);
                // a change made here while the save was on its way goes on top of it again.
                if let sent = sentList {
                    baseMyList = sent.saved
                    let now = Self.merge(local: myList, base: sent.local, server: sent.saved)
                    if now != myList { myList = now }
                }
                for (list, sent) in sentTitles {
                    baseTitles[list] = sent.saved
                    let now = Self.merge(local: titles(list), base: sent.local, server: sent.saved)
                    if now != titles(list) { setTitles(list, now) }
                }
            } catch {
                report(error)
                return
            }
        }
    }

    /// Three-way merge of one saved list. This device's changes since `base` (ids added here, ids
    /// removed here) are applied onto the server's copy: what another device added stays, what was
    /// removed here goes, and what was added here is added once, on top (titles appended at the
    /// end here, like older picks folded in, stay at the end).
    private static func merge<T: Identifiable>(local: [T], base: [T], server: [T]) -> [T] where T.ID == String {
        let baseIds = Set(base.map(\.id))
        let localIds = Set(local.map(\.id))
        var top: [T] = [], bottom: [T] = []
        var addedIds = Set<String>()
        var pastKnown = false
        for entry in local {
            if baseIds.contains(entry.id) { pastKnown = true; continue }
            guard addedIds.insert(entry.id).inserted else { continue }
            if pastKnown { bottom.append(entry) } else { top.append(entry) }
        }
        let kept = server.filter { entry in
            !addedIds.contains(entry.id) && !(baseIds.contains(entry.id) && !localIds.contains(entry.id))
        }
        return top + kept + bottom
    }

    private func titles(_ list: ExternalList) -> [ExternalTitle] {
        list == .seenelsewhere ? externalSeen : externalNotForMe
    }

    private func setTitles(_ list: ExternalList, _ value: [ExternalTitle]) {
        if list == .seenelsewhere { externalSeen = value } else { externalNotForMe = value }
    }

    /// This device's current value for a stored setting (lists are merged in `flushStorage`).
    private func currentValue(_ key: String) -> String? {
        switch key {
        case "settings": return settings.exportJSON()
        case "tmdbkey": return settings.tmdbKey
        case "wishlist": return "[]"
        default: return nil
        }
    }

    // MARK: My List & Not for me — saved on the server

    enum ExternalList: String { case seenelsewhere, notforme }

    /// One element that may fail to decode on its own (the rest of the list still loads).
    private struct Lossy<T: Decodable>: Decodable {
        let value: T?
        init(from decoder: Decoder) throws { value = try? T(from: decoder) }
    }

    /// Element by element: one entry this build can't read (written by a newer app, or by the PC
    /// app) no longer makes the whole list come back empty, which the next save then stored.
    private static func decodeTitles(_ json: String?) -> [ExternalTitle] {
        guard let json, let data = json.data(using: .utf8) else { return [] }
        return ((try? JSONDecoder().decode([Lossy<ExternalTitle>].self, from: data)) ?? []).compactMap(\.value)
    }

    private static func slim(_ t: ExternalTitle) -> ExternalTitle {
        var c = t
        c.overview = String(t.overview.prefix(400))
        c.tags = Array(t.tags.prefix(8))
        return c
    }

    private static func encodeTitles(_ list: [ExternalTitle]) -> String {
        // Up to 1500 (was 500: the oldest Not for me titles silently dropped off and came back on
        // For You). The PC app keeps the same limit.
        let slimmed = list.prefix(1500).map(slim)
        return String(data: (try? JSONEncoder().encode(Array(slimmed))) ?? Data(), encoding: .utf8) ?? "[]"
    }

    private static func decodeList(_ json: String?) -> [MyListEntry] {
        guard let json, let data = json.data(using: .utf8) else { return [] }
        return ((try? JSONDecoder().decode([Lossy<MyListEntry>].self, from: data)) ?? []).compactMap(\.value)
    }

    private static func encodeList(_ list: [MyListEntry]) -> String {
        let slimmed = list.prefix(1000).map { e -> MyListEntry in
            var c = e
            c.external = e.external.map(slim)
            return c
        }
        return String(data: (try? JSONEncoder().encode(Array(slimmed))) ?? Data(), encoding: .utf8) ?? "[]"
    }

    /// Episodes and seasons go on My List as their show.
    private func listId(_ item: BaseItem) -> String {
        (item.kind == .episode || item.kind == .season) ? (item.seriesId ?? item.id) : item.id
    }

    #if DEBUG
    /// UI tests only: a made-up My List (never saved).
    func leaveAccountForTesting() { resetAccountState() }
    func injectClientForTesting(_ c: JellyfinClient, user: UserDto) { client = c; self.user = user }
    func injectMyListForTesting(_ list: [MyListEntry]) { myList = list }
    func injectTurnedDownForTesting(notForMe: [ExternalTitle], seen: [ExternalTitle]) { externalNotForMe = notForMe; externalSeen = seen }
    #endif

    func isOnMyList(_ item: BaseItem) -> Bool { myList.contains { $0.serverId == listId(item) } }
    func isOnMyList(_ t: ExternalTitle) -> Bool {
        if let id = t.anilistId { return anilist.isPlanned(id) }   // My List for anime = AniList Planning
        return myList.contains { $0.external?.id == t.id }
    }

    func toggleMyList(_ item: BaseItem) async {
        let id = listId(item)
        if let i = myList.firstIndex(where: { $0.serverId == id }) {
            myList.remove(at: i)
        } else {
            let name = (item.kind == .episode || item.kind == .season) ? (item.seriesName ?? item.displayName) : item.displayName
            myList.insert(MyListEntry(serverId: id, name: name), at: 0)
        }
        reco.listChanged()
        saveMyList()
    }

    func toggleMyList(_ t: ExternalTitle) async {
        // AniList picks go on (and off) your AniList Planning list, never into the server's copy.
        if let id = t.anilistId {
            if anilist.isPlanned(id) {
                await anilist.removeFromList(id)
            } else if let media = await anilist.media(id: id) {
                await anilist.planToWatch(media)
            }
            return
        }
        if let i = myList.firstIndex(where: { $0.external?.id == t.id }) {
            myList.remove(at: i)
        } else {
            myList.insert(MyListEntry(external: t), at: 0)
            // Only lists that change are saved (saving an unchanged one put this device's copy over
            // the server's, losing what another device added to it).
            if externalNotForMe.contains(where: { $0.id == t.id }) {
                externalNotForMe.removeAll { $0.id == t.id }
                saveExternal(.notforme)
            }
            if externalSeen.contains(where: { $0.id == t.id }) {
                externalSeen.removeAll { $0.id == t.id }
                saveExternal(.seenelsewhere)
            }
        }
        saveMyList()
    }

    func removeFromMyList(_ entry: MyListEntry) async {
        if let id = entry.external?.anilistId {   // off your AniList Planning list
            await anilist.removeFromList(id)
            return
        }
        myList.removeAll { $0.id == entry.id }
        reco.listChanged()
        saveMyList()
    }

    /// My List and the For You lists save together (one request per action, not three).
    private func saveMyList() { markDirty("mylist") }

    func markSeenElsewhere(_ t: ExternalTitle) async {
        if let id = t.anilistId {   // Completed on AniList, then "How did you like it?"
            if let media = await anilist.media(id: id) { await anilist.markCompleted(media) }
            return
        }
        // An anime from the movie or show picks: Completed on AniList, as with every other anime.
        if t.isAnime, anilist.isLoggedIn, let media = try? await anilist.find(t, exact: true) {
            guard await anilist.markCompleted(media) else { return }
            if myList.contains(where: { $0.external?.id == t.id }) {
                myList.removeAll { $0.external?.id == t.id }
                saveMyList()
            }
            return
        }
        externalSeen.removeAll { $0.id == t.id }
        externalSeen.insert(t, at: 0)
        if myList.contains(where: { $0.external?.id == t.id }) {
            myList.removeAll { $0.external?.id == t.id }
            saveMyList()
        }
        saveExternal(.seenelsewhere)
    }

    func markExternalNotForMe(_ t: ExternalTitle, _ on: Bool = true) async {
        if let id = t.anilistId {   // AniList's private "Not for me" list (shared with AniReco)
            if !on {
                await anilist.undoNotForMe(id)
            } else if let media = await anilist.media(id: id) {
                anilist.turnDown(media)
            }
            return
        }
        externalNotForMe.removeAll { $0.id == t.id }
        if on {
            externalNotForMe.insert(t, at: 0)
            if myList.contains(where: { $0.external?.id == t.id }) {
                myList.removeAll { $0.external?.id == t.id }
                saveMyList()
            }
        }
        saveExternal(.notforme)
    }

    func unmarkSeen(_ t: ExternalTitle) async {
        externalSeen.removeAll { $0.id == t.id }
        saveExternal(.seenelsewhere)
    }

    func clearExternal(_ list: ExternalList) async {
        switch list {
        case .seenelsewhere: externalSeen = []
        case .notforme: externalNotForMe = []
        }
        saveExternal(list)
    }

    private func saveExternal(_ list: ExternalList) { markDirty(list.rawValue) }

    // MARK: Anime My List / Not for me → AniList (once)

    @ObservationIgnored private var anilistMigration: Task<Void, Never>?
    @ObservationIgnored private var seenMove: Task<Void, Never>?

    /// Anime that were on My List / Not for me (saved on the server) before For You moved anime to
    /// AniList: added to your AniList Planning / "Not for me" list once, then taken off the server's
    /// copy. A title AniList doesn't know stays where it was. Runs when both lists are loaded.
    func migrateAnimeListsToAniList() {
        moveSeenAnimeToAniList()
        guard anilistMigration == nil, storageLoaded, anilist.isLoggedIn, anilist.listLoadedOnce,
              let viewerId = anilist.viewer?.id, let sid = store.currentServerId, let uid = client?.userId else { return }
        let doneKey = "anilist-moved-lists|\(sid)|\(uid)|\(viewerId)"
        guard !UserDefaults.standard.bool(forKey: doneKey) else { return }
        let toPlan = myList.compactMap(\.external).filter { $0.isAnime && !$0.isAniList }
        let toDismiss = externalNotForMe.filter { $0.isAnime && !$0.isAniList }
        guard !toPlan.isEmpty || !toDismiss.isEmpty else {
            UserDefaults.standard.set(true, forKey: doneKey)
            return
        }
        let account = client
        anilistMigration = Task {
            defer { anilistMigration = nil }
            var incomplete = false
            @MainActor func stillHere() -> Bool { !Task.isCancelled && client === account && anilist.viewer?.id == viewerId }
            for (index, t) in toPlan.enumerated() {
                guard stillHere() else { return }
                if index > 0 { try? await Task.sleep(nanoseconds: AniListService.writeSpacing) }
                do {
                    guard let media = try await anilist.find(t) else { continue }   // AniList doesn't know it: stays
                    var ok = true
                    if anilist.entry(for: media.id) == nil { ok = await anilist.planToWatch(media) }
                    guard ok, stillHere() else { incomplete = true; continue }
                    myList.removeAll { $0.external?.id == t.id }
                    saveMyList()
                } catch {
                    incomplete = true   // offline / rate limited: tried again next time
                }
            }
            for (index, t) in toDismiss.enumerated() {
                guard stillHere() else { return }
                if index > 0 || !toPlan.isEmpty { try? await Task.sleep(nanoseconds: 700_000_000) }
                do {
                    guard let media = try await anilist.find(t) else { continue }
                    if anilist.entry(for: media.id) == nil { anilist.turnDown(media) }
                    externalNotForMe.removeAll { $0.id == t.id }
                    saveExternal(.notforme)
                } catch {
                    incomplete = true
                }
            }
            if !incomplete && stillHere() { UserDefaults.standard.set(true, forKey: doneKey) }
        }
    }

    /// Anime you marked Already seen that are saved on the server (from before anime moved to AniList, or
    /// marked while AniList wasn't connected): Completed on AniList, then off the server's list. One you're
    /// watching, paused or dropped there keeps its place; one AniList doesn't know stays on the server.
    private func moveSeenAnimeToAniList() {
        guard seenMove == nil, storageLoaded, anilist.isLoggedIn, anilist.listLoadedOnce,
              let viewerId = anilist.viewer?.id, let sid = store.currentServerId, let uid = client?.userId else { return }
        let unknownKey = "anilist-unknown-seen|\(sid)|\(uid)|\(viewerId)"
        var unknown = Set(UserDefaults.standard.stringArray(forKey: unknownKey) ?? [])
        let seen = externalSeen.filter { $0.isAnime && !$0.isAniList && !unknown.contains($0.id) }
        guard !seen.isEmpty else { return }
        let account = client
        seenMove = Task {
            defer { seenMove = nil }
            for (index, t) in seen.enumerated() {
                if index > 0 { try? await Task.sleep(nanoseconds: AniListService.writeSpacing) }
                guard !Task.isCancelled, client === account, anilist.viewer?.id == viewerId else { return }
                do {
                    guard let media = try await anilist.find(t, exact: true) else {
                        unknown.insert(t.id)
                        UserDefaults.standard.set(Array(unknown), forKey: unknownKey)
                        continue
                    }
                    guard !Task.isCancelled, client === account, anilist.viewer?.id == viewerId else { return }
                    let status = anilist.entry(for: media.id)?.status
                    if status == nil || status == .PLANNING {
                        guard await anilist.markCompleted(media, askRating: false) else { continue }
                    }
                    guard client === account else { return }
                    await unmarkSeen(t)
                } catch {}   // AniList can't be reached: next time
            }
        }
    }

    // MARK: Not for me — Jellyfin's own thumbs-down, saved on the server

    func isNotForMe(_ item: BaseItem) -> Bool {
        settings.dismissedPicks.contains(item.id) || userData(for: item)?.likes == false
    }

    /// After playback: forget overrides for what was played so fresh server data shows.
    func playbackEnded(itemIds: [String]) {
        for id in itemIds { userDataOverrides[id] = nil }
        contentVersion &+= 1
        reco.listChanged(refreshing: itemIds)   // their watched state changed on the server
        Task { await watchedSomething(itemIds) }
    }

    // MARK: Finished on the server → AniList

    /// Regular episodes watched, and whether that's all of them. Specials never count.
    private func watched(of seriesId: String, client: JellyfinClient) async throws -> (watched: Int, all: Bool) {
        async let eps = client.episodes(seriesId: seriesId)
        async let seasons = client.seasons(seriesId: seriesId)
        let specials = Set(try await seasons.filter(\.isSpecialsSeason).map(\.id))
        let regular = try await eps.filter { !$0.isSpecialEpisode && !($0.seasonId.map(specials.contains) ?? false) && $0.locationType != "Virtual" }
        let seen = regular.filter { $0.userData?.played == true }
        // A file with two episodes in it counts as two.
        let count = seen.reduce(0) { n, e in n + max(1, (e.indexNumberEnd ?? e.indexNumber ?? 0) - (e.indexNumber ?? 0) + 1) }
        return (count, !regular.isEmpty && seen.count == regular.count)
    }

    /// After watching (or marking) something: was that the end of an anime show, or an anime movie?
    func watchedSomething(_ itemIds: [String]) async {
        guard let client, anilist.isLoggedIn, settings.anilistMarkFinished else { return }
        var checked: Set<String> = []
        for itemId in itemIds {
            do {
                var item = try await client.item(itemId)
                // Not watched to the end: nothing was finished by it.
                guard item.userData?.played == true || item.kind == .series else { continue }
                if item.kind == .episode || item.kind == .season {
                    guard let series = item.seriesId, checked.insert(series).inserted else { continue }
                    item = try await client.item(series)
                }
                guard item.kind == .series || item.kind == .movie else { continue }
                let movie = item.kind == .movie
                let ids = AnimeSeries.ids(providers: item.providerIds, movie: movie)
                guard !ids.isEmpty else { continue }
                let seen = movie ? (watched: 1, all: true) : try await watched(of: item.id, client: client)
                guard seen.all else { continue }
                if !anilist.listLoadedOnce { await anilist.reloadAll() }
                let done = try await anilist.checkFinished([.init(key: item.id, ids: ids, movie: movie, watched: seen.watched)])
                guard client === self.client, let show = done.first else { continue }
                try await anilist.markFinished(show)
            } catch {
                // Not lost: findFinishedAnime lists it the next time your list is read.
                if client === self.client, !Self.isCancellation(error) { errorMessage = "Couldn't update your AniList: \(error.localizedDescription)" }
            }
        }
    }

    @ObservationIgnored private var findingFinished = false
    @ObservationIgnored private var watchedCache: [String: (at: String, watched: Int, all: Bool)] = [:]

    /// Everything finished on the server that AniList doesn't have as Completed, or that has no score.
    func findFinishedAnime() async {
        guard let client, !findingFinished, anilist.isLoggedIn, anilist.viewer != nil else { return }
        findingFinished = true
        defer { findingFinished = false }
        if reco.libraryItems.isEmpty { await reco.ensureBuilt() }
        var queries: [AniListService.FinishedQuery] = []
        for item in reco.libraryItems {
            let movie = item.kind == .movie, ud = userData(for: item), total = item.recursiveItemCount ?? 0
            let unplayed = ud?.unplayedItemCount ?? total
            if movie ? ud?.played != true : (total == 0 || unplayed >= total) { continue }
            let ids = AnimeSeries.ids(providers: item.providerIds, movie: movie)
            if ids.isEmpty || ids.allSatisfy({ id in anilist.entry(for: id).map { $0.status == .COMPLETED && $0.scoreValue > 0 } ?? false }) { continue }
            if movie { queries.append(.init(key: item.id, ids: ids, movie: true, watched: 1)); continue }
            let at = "\(total)/\(unplayed)"
            if watchedCache[item.id]?.at != at {
                guard let seen = try? await watched(of: item.id, client: client), client === self.client else { return }
                watchedCache[item.id] = (at, seen.watched, seen.all)
            }
            if let seen = watchedCache[item.id], seen.all { queries.append(.init(key: item.id, ids: ids, movie: false, watched: seen.watched)) }
        }
        // AniList can't be read now: tried again with the next refresh.
        guard let found = try? await anilist.checkFinished(queries), client === self.client else { return }
        anilist.setFinished(found)
    }

    // MARK: Playback

    @ObservationIgnored private var playTask: Task<Void, Never>?

    /// One play request at a time: a second tap while the first is still looking up the episode
    /// replaces it instead of opening two players.
    func play(_ item: BaseItem, from start: Double? = nil, audio: Int? = nil, subtitle: Int? = nil,
              mediaSourceId: String? = nil) {
        playTask?.cancel()
        playTask = Task {
            var target = item
            // A plain folder plays its first video (in name order).
            if item.isFolder == true && ![.series, .season, .boxSet].contains(item.kind), let client {
                var q = JellyfinClient.ItemQuery()
                q.parentId = item.id
                q.recursive = true
                q.sortBy = ["SortName"]
                q.mediaTypesVideo = true
                q.limit = 1
                guard let first = try? await client.items(q).items?.first else {
                    if !Task.isCancelled { errorMessage = "There's no video in this folder." }
                    return
                }
                target = first
            }
            // A series/season plays its next-up (or first) episode.
            if item.kind == .series || item.kind == .season {
                guard let ep = await nextEpisode(for: item) else {
                    if !Task.isCancelled { errorMessage = "Nothing to play here yet." }
                    return
                }
                target = ep
            }
            var queue: [BaseItem] = []
            if target.kind == .episode { queue = await episodesAfter(target) }
            guard !Task.isCancelled, playback == nil else { return }
            playback = PlaybackRequest(item: target, startSeconds: start, mediaSourceId: mediaSourceId,
                                       audioIndex: audio, subtitleIndex: subtitle, queue: queue)
        }
    }

    /// Where Play starts a show: where you were, else Season 1. Never a special while regular
    /// episodes are left: Jellyfin's Next Up can hand back a special (one that aired before season 1,
    /// when the server shows specials within seasons). A special you're partway through is resumed.
    func seriesStart(seriesId: String) async -> BaseItem? {
        guard let client else { return nil }
        async let up = client.nextUp(seriesId: seriesId, limit: 1, enableRewatching: true)
        async let all = client.episodes(seriesId: seriesId)
        async let seasons = client.seasons(seriesId: seriesId)
        let next = (try? await up)?.first
        let eps = ((try? await all) ?? []).filter { $0.locationType != "Virtual" }
        // Episodes in the Specials season count as specials even without a season number of their
        // own (files Jellyfin can't number, e.g. "NCOP" or "S01S01", have none and sort first).
        let specialsSeasons = Set(((try? await seasons) ?? []).filter(\.isSpecialsSeason).map(\.id))
        return Self.startEpisode(eps, nextUp: next, played: { self.isPlayed($0) },
                                 isSpecial: { $0.isSpecialEpisode || $0.seasonId.map(specialsSeasons.contains) == true })
    }

    /// The episode played last, when it's one you're partway through watching again (Jellyfin 12 keeps its
    /// watched mark meanwhile, so it doesn't count as started otherwise).
    static func rewatching(_ eps: [BaseItem]) -> BaseItem? {
        let last = eps.filter { $0.userData?.lastPlayedDate != nil }
            .max { $0.userData!.lastPlayedDate! < $1.userData!.lastPlayedDate! }
        return last.flatMap { $0.isPlayed && $0.resumeTicks > 0 ? $0 : nil }
    }

    /// The rule behind seriesStart (episodes in Jellyfin's order).
    static func startEpisode(_ eps: [BaseItem], nextUp: BaseItem?, played: (BaseItem) -> Bool,
                             isSpecial: (BaseItem) -> Bool) -> BaseItem? {
        if let again = rewatching(eps) { return again }
        if let n = nextUp, !isSpecial(n) { return n }
        if let n = nextUp, n.resumeTicks > 0, !played(n) { return n }
        let regular = eps.filter { !isSpecial($0) }
        if let partway = regular.first(where: { $0.resumeTicks > 0 && !played($0) }) { return partway }
        if let last = regular.lastIndex(where: played),
           let after = regular[(last + 1)...].first(where: { !played($0) }) { return after }
        if let first = regular.first(where: { !played($0) }) { return first }
        // Every regular episode watched: now the specials.
        return nextUp ?? eps.first(where: { !played($0) }) ?? regular.first ?? eps.first
    }

    private func nextEpisode(for item: BaseItem) async -> BaseItem? {
        guard let client else { return nil }
        let seriesId = item.kind == .series ? item.id : (item.seriesId ?? item.parentId ?? item.id)
        if item.kind == .series, let start = await seriesStart(seriesId: seriesId) {
            return start
        }
        let eps = (try? await client.episodes(seriesId: seriesId, seasonId: item.kind == .season ? item.id : nil)) ?? []
        // A whole show starts with its seasons, not its specials (Jellyfin lists season 0 first).
        let main = eps.filter { !$0.isSpecialEpisode }
        return Self.rewatching(eps) ?? main.first { !$0.isPlayed } ?? eps.first { !$0.isPlayed } ?? main.first ?? eps.first
    }

    /// The next episodes (up to 50), fetched from this episode on instead of the whole series. None after the last
    /// regular one (EpisodeOrder).
    func episodesAfter(_ episode: BaseItem) async -> [BaseItem] {
        guard let client, let sid = episode.seriesId else { return [] }
        async let seasons = client.seasons(seriesId: sid)
        var list = (try? await client.episodes(seriesId: sid, startItemId: episode.id, limit: 80)) ?? []
        // Files Jellyfin can't number ("NCOP") are specials by their season only.
        let specials = Set(((try? await seasons) ?? []).filter(\.isSpecialsSeason).map(\.id))
        func following() -> [BaseItem]? {
            guard let index = list.firstIndex(where: { $0.id == episode.id }) else { return nil }
            return EpisodeOrder.following(list[(index + 1)...].filter { $0.locationType != "Virtual" }, from: list[index],
                                          isSpecial: { $0.isSpecialEpisode || $0.seasonId.map(specials.contains) == true })
        }
        // (Only specials in those 80: regular ones may still come after them.)
        if list.first?.id != episode.id || (list.count >= 80 && following()?.isEmpty != false) {
            list = (try? await client.episodes(seriesId: sid)) ?? list
        }
        return Array((following() ?? []).prefix(50))
    }

    // MARK: Helpers

    static func isCancellation(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let url = error as? URLError, url.code == .cancelled { return true }
        return false
    }

    func report(_ error: Error) {
        guard !Self.isCancellation(error) else { return }
        errorMessage = error.localizedDescription
    }

    /// Libraries of the given collection types (movies, tvshows, …).
    func libraries(of types: Set<String>) -> [BaseItem] {
        libraries.filter { types.contains($0.collectionType ?? "") }
    }

    var videoLibraries: [BaseItem] {
        libraries.filter { ["movies", "tvshows", "homevideos", "musicvideos", "boxsets", "mixed", ""].contains($0.collectionType ?? "") }
    }

    var hasLiveTV: Bool { libraries.contains { $0.collectionType == "livetv" } }

    func bumpContent() { contentVersion &+= 1 }
}
