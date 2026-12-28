// The app's state: servers and the signed-in user, settings, libraries, and small helpers every
// screen shares. Screens subscribe through useModel() and re-render on notify().

import { getEmbedder } from "./ai";
import { AniListService, type FinishedQuery } from "./anilistService";
import { ApiError, certificateProblem, deviceIdFor, Jellyfin, ReadOnlyJellyfin } from "./api";
import { Discovery, type DiscoveryContext } from "./discovery";
import type { PlayerController } from "./player";
import { Reco, sourcesOf } from "./reco";
import { applyShared, loadSettings, mergeServerSettings, saveSettings, type Settings, sharedPart, syncedPart } from "./settings";
import { anilistIdsOf } from "./series";
import { AccountStorage } from "./storage";
import { Tmdb } from "./tmdb";
import { isSpecialEpisode, isSpecialsSeason, type Item, type User, type UserConfiguration } from "./types";

export type Tab = "home" | "forYou" | "search" | "favorites" | "library" | "animeLists" | "movieList" | "showList" | "notForMe" | "settings" | "dashboard";

export interface SavedServer {
  id: string; // Jellyfin server id (or the URL until we know it)
  name: string;
  url: string;
  version?: string;
  /** Signed-in accounts on this server. */
  accounts: { userId: string; name: string; token: string; imageTag?: string | null }[];
  lastUserId?: string;
}

export interface TokenStore {
  load(): Promise<string | null>;
  save(data: string | null): Promise<void>;
}

export interface Toast { id: number; text: string; tone?: "info" | "error" | "success"; action?: { label: string; run: () => void } }

export class AppModel {
  version = 0;
  private listeners = new Set<() => void>();

  settings: Settings = loadSettings();
  servers: SavedServer[] = [];
  api: Jellyfin | null = null;
  user: User | null = null;
  server: SavedServer | null = null;
  views: Item[] = [];
  /** The libraries were asked for (so an empty list means there are none). */
  viewsLoaded = false;
  didBootstrap = false;
  /** Something of this account couldn't be read yet: again once the server answers (see `reconnected`). */
  private incomplete = false;
  /** Signing in to another server or account, over the one that's open. */
  addingAccount = false;
  tab: Tab = "home";
  libraryId: string | null = null;
  toasts: Toast[] = [];
  errorMessage: string | null = null;
  /** Bumped when user data (played, favorite, progress) changes anywhere, so lists refetch. */
  dataVersion = 0;
  player: PlayerController | null = null;
  /** "Not for me" set this session (the server keeps them as thumbs-down). */
  dismissed: Set<string> = new Set();
  /** My List, Not for me, Already seen, TMDB key and settings: your account's JellyReco storage
   * on the server, shared with the iPhone app. */
  storage: AccountStorage | null = null;
  /** Your library and taste (read-only), and the For You picks from TMDB: the iPhone's engines. */
  reco = new Reco(() => (this.api ? {
    api: new ReadOnlyJellyfin(this.api), views: this.views, storage: this.storage, dismissed: this.dismissed,
    includeWatchingAsLiked: this.settings.includeWatchingAsLiked, learnFromLibrary: this.learnFromLibrary,
  } : null));
  discovery = new Discovery(() => this.notify());
  /** For You on the Anime / Anime Movies libraries: your AniList account (as in AniReco and on the iPhone). */
  anilist: AniListService = new AniListService({
    notify: () => this.notify(),
    toast: (text, tone) => this.toast(text, tone),
    accountKey: () => (this.server && this.user ? `${this.server.id}|${this.user.Id}` : null),
    token: (key) => this.anilistTokens[key] ?? null,
    saveToken: async (key, token) => {
      if (token) this.anilistTokens = { ...this.anilistTokens, [key]: token };
      else { const next = { ...this.anilistTokens }; delete next[key]; this.anilistTokens = next; }
      await this.persist();
    },
    settings: () => ({ hideChinese: this.settings.anilistHideChinese, includeUnreleased: this.settings.anilistIncludeUnreleased, titleLanguage: this.settings.anilistTitleLanguage, useAI: this.settings.useOnDeviceAI && !this.powerSaver }),
    owned: () => this.reco.owned,
    ensureLibrary: () => this.reco.ensure(),
    taste: () => [...this.reco.weights].flatMap(([id, weight]) => { const item = this.reco.byId.get(id); return item ? [{ item, weight, kind: this.reco.kinds.get(id) ?? "liked" as const }] : []; }),
    listRefreshed: () => { void this.migrateAnimeLists(); void this.findFinished(); },
  });
  /** AniList logins by "<server id>|<user id>", kept with the sign-ins (DPAPI / desktop keyring). */
  private anilistTokens: Record<string, string> = {};
  private tmdbClient: { key: string; client: Tmdb } | null = null;
  /** Battery saver on: the AI part pauses (set by main.tsx). */
  powerSaver = false;
  readonly deviceId = deviceIdFor(localStorage);
  readonly deviceName: string;
  private store: TokenStore;
  private toastId = 0;

  constructor(store: TokenStore, deviceName: string) {
    this.store = store;
    this.deviceName = deviceName;
  }

  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => void this.listeners.delete(fn);
  };

  notify() {
    this.version++;
    for (const fn of this.listeners) fn();
  }

  /** Does what's on the server say something about you? Unless you chose: only for its administrator. */
  get learnFromLibrary() { return this.settings.learnFromLibrary ?? this.isAdmin; }
  get isAdmin() { return !!this.user?.Policy?.IsAdministrator; }
  get signedIn() { return !!(this.api && this.user); }

  updateSettings(patch: Partial<Settings>) {
    this.settings = { ...this.settings, ...patch };
    saveSettings(this.settings);
    this.scheduleSettingsSync();
    applyTheme(this.settings.theme);
    void this.player?.applySettings(this.settings);
    if (patch.aiHardware) void getEmbedder().setHardware?.(patch.aiHardware).catch(() => {});
    this.notify();
  }

  toast(text: string, tone: Toast["tone"] = "info", action?: Toast["action"]) {
    const id = ++this.toastId;
    this.toasts = [...this.toasts, { id, text, tone, action }];
    this.notify();
    setTimeout(() => this.dismissToast(id), action ? 7000 : 3800);
  }

  dismissToast(id: number) {
    this.toasts = this.toasts.filter((t) => t.id !== id);
    this.notify();
  }

  fail(e: unknown, context?: string) {
    if ((e as Error)?.name === "AbortError") return;
    const msg = e instanceof Error ? e.message : String(e);
    if (e instanceof ApiError && e.status === 401 && this.signedIn) {
      void this.signOut(true);
      this.errorMessage = "Your session ended. Sign in again.";
    } else this.toast(context ? `${context}: ${msg}` : msg, "error");
    this.notify();
  }

  dataChanged() {
    this.dataVersion++;
    this.notify();
  }

  // MARK: Persistence

  private async persist() {
    await this.store.save(JSON.stringify({ servers: this.servers, current: this.server?.id ?? null, anilist: this.anilistTokens }));
  }

  async bootstrap() {
    applyTheme(this.settings.theme);
    try {
      const raw = await this.store.load();
      if (raw) {
        const data = JSON.parse(raw) as { servers: SavedServer[]; current: string | null; anilist?: Record<string, string> };
        this.servers = data.servers ?? [];
        this.anilistTokens = data.anilist && typeof data.anilist === "object" ? data.anilist : {};
        const current = this.servers.find((s) => s.id === data.current);
        const account = current?.accounts.find((a) => a.userId === current.lastUserId) ?? current?.accounts[0];
        if (current && account) await this.resume(current, account);
      }
    } catch {
      /* start signed out */
    }
    this.didBootstrap = true;
    this.notify();
  }

  private async resume(server: SavedServer, account: SavedServer["accounts"][number]) {
    const api = new Jellyfin(server.url, this.deviceId, this.deviceName, account.token, account.userId);
    try {
      const user = await api.me();
      await this.enter(server, api, user);
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        // Token revoked: forget it but keep the server.
        server.accounts = server.accounts.filter((a) => a.userId !== account.userId);
        await this.persist();
      } else {
        // Offline: open signed in anyway so the user sees an error per screen, not a login page.
        this.open(server, api, { Id: account.userId, Name: account.name, HasPassword: true, HasConfiguredPassword: true, PrimaryImageTag: account.imageTag });
        this.incomplete = true;
        this.errorMessage = `Can't reach ${server.name} right now. ${(e as Error).message}`;
      }
    }
  }

  /**
   * The TMDB key belongs to the account, not to this PC: when another user signs in or is switched
   * to, the previous user's copy here goes (each account's own is on the server, read when it loads).
   * The other settings stay.
   */
  private claimTmdbKey() {
    const owner = this.server && this.user ? `${this.server.id}|${this.user.Id}` : null;
    if (!owner) return;
    try {
      const before = localStorage.getItem("tmdb-key-owner");
      if (before && before !== owner) {
        // These two are about you as well: what the last user chose isn't your choice.
        this.settings = { ...this.settings, tmdbKey: "", learnFromLibrary: null, anilistMarkFinished: true };
        saveSettings(this.settings);
      }
      localStorage.setItem("tmdb-key-owner", owner);
    } catch { /* storage blocked */ }
  }

  /** This account from here on: nothing of another one's stays (lists, libraries, taste). */
  private open(server: SavedServer, api: Jellyfin, user: User) {
    this.api = api;
    this.user = user;
    this.server = server;
    this.addingAccount = false;
    this.incomplete = false;
    this.claimTmdbKey();
    this.tab = "home";
    this.libraryId = null;
    this.views = [];
    this.viewsLoaded = false;
    this.dismissed = new Set();
    this.watchedCache.clear();
    this.reco.reset();
    this.discovery.reset();
    this.anilist.syncAccount();
    const storage = new AccountStorage(api);
    this.storage = storage;
    storage.onFirstLoad = () => {
      if (this.storage !== storage) return;
      // What's saved for your account wins: this app's settings, then the ones shared with the iPhone.
      const before = JSON.stringify(sharedPart(this.settings));
      let next = storage.windowsSettings ? mergeServerSettings(this.settings, storage.windowsSettings) : this.settings;
      next = applyShared(next, storage.phoneSettings);
      // The TMDB key: either device's copy fills in the other.
      if (storage.tmdbKey) next = { ...next, tmdbKey: storage.tmdbKey };
      else if (next.tmdbKey) void storage.saveTmdbKey(next.tmdbKey).catch(() => {});
      this.settings = next;
      saveSettings(next);
      applyTheme(next.theme);
      if (!storage.windowsSettings || JSON.stringify(sharedPart(next)) !== before) this.scheduleSettingsSync();
      this.reco.rebuild();
      this.notify();
      void this.migrateAnimeLists();
    };
  }

  private async enter(server: SavedServer, api: Jellyfin, user: User) {
    this.open(server, api, user);
    this.followAccount(user.Configuration);
    server.lastUserId = user.Id;
    await this.persist();
    void this.storage!.load().catch((e) => { if (this.api !== api) return; this.incomplete = true; this.fail(e, "Couldn't load My List"); });
    void api.reportCapabilities().catch(() => {});
    await this.loadViews();
    this.notify();
  }

  /** The connection to the server is there (again): what couldn't be loaded without it, now. */
  async reconnected() {
    const api = this.api, storage = this.storage;
    if (!api || !storage || !this.incomplete) return;
    const user = await api.me().catch(() => null);
    if (!user || this.api !== api) return;
    this.incomplete = false;
    this.user = user;
    this.followAccount(user.Configuration);
    void api.reportCapabilities().catch(() => {});
    await Promise.all([storage.load().catch(() => { this.incomplete = true; }), this.loadViews()]);
    if (this.api === api) this.dataChanged();
  }

  /** "Play the next episode automatically" is your account's: switched on another device, it's switched
   *  here too. (Only when it changed there, so this app's own Up next choice stays otherwise.) */
  followAccount(config?: UserConfiguration | null) {
    if (typeof config?.EnableNextEpisodeAutoPlay !== "boolean" || !this.server || !this.user) return;
    const on = config.EnableNextEpisodeAutoPlay, key = `autoplay-seen-${this.server.id}|${this.user.Id}`;
    let before: string | null = null;
    try { before = localStorage.getItem(key); localStorage.setItem(key, String(on)); } catch { /* storage blocked */ }
    if (before === String(on) || (before === null && on) || (this.settings.autoNext !== "off") === on) return;
    this.updateSettings({ autoNext: on ? "smart" : "off" });
  }

  async loadViews() {
    const api = this.api;
    if (!api) return;
    try {
      const r = await api.views();
      if (this.api !== api) return;
      this.views = r.Items;
      this.viewsLoaded = true;
    } catch (e) {
      if (this.api !== api) return;
      this.incomplete = true;
      this.fail(e, "Couldn't load your libraries");
    }
    this.notify();
  }

  /** Probes an address and returns a Jellyfin client for it (normalizing http/https). */
  async connect(address: string): Promise<{ api: Jellyfin; name: string; id: string; version?: string; startupDone: boolean }> {
    const candidates = /^https?:\/\//i.test(address.trim()) ? [address] : [`https://${address.trim()}`, `http://${address.trim()}`];
    let last: unknown = null, certificate: string | null = null;
    for (const url of candidates) {
      const api = new Jellyfin(url, this.deviceId, this.deviceName);
      try {
        const info = await api.publicInfo();
        if (!info?.Id) throw new Error("That address isn't a Jellyfin server.");
        return { api, name: info.ServerName ?? "Jellyfin", id: info.Id, version: info.Version ?? undefined, startupDone: info.StartupWizardCompleted !== false };
      } catch (e) {
        last = e;
        certificate ??= await certificateProblem(url);
      }
    }
    // Typed without https://: a certificate problem says more than "no answer over http".
    if (certificate) throw new Error(certificate);
    throw last instanceof Error ? last : new Error("Couldn't connect.");
  }

  async signedInWith(api: Jellyfin, serverInfo: { id: string; name: string; version?: string }, token: string, user: User) {
    api.token = token;
    api.userId = user.Id;
    let server = this.servers.find((s) => s.id === serverInfo.id);
    if (!server) {
      server = { id: serverInfo.id, name: serverInfo.name, url: api.server, version: serverInfo.version, accounts: [] };
      this.servers = [...this.servers, server];
    }
    server.url = api.server;
    server.name = serverInfo.name;
    server.version = serverInfo.version;
    server.accounts = [...server.accounts.filter((a) => a.userId !== user.Id), { userId: user.Id, name: user.Name ?? "", token, imageTag: user.PrimaryImageTag }];
    await this.enter(server, api, user);
  }

  async switchAccount(server: SavedServer, userId: string) {
    const account = server.accounts.find((a) => a.userId === userId);
    if (!account || (this.server === server && this.user?.Id === userId && this.storage?.loaded)) return;
    await this.player?.close(); // what's playing belongs to the account you leave
    await this.resume(server, account);
    this.notify();
  }

  async signOut(expired = false) {
    const api = this.api;
    const server = this.server;
    await this.player?.shutdown(); // while the server still takes where you stopped
    if (api && !expired) await api.logout().catch(() => {});
    // Its AniList login goes with it (not when only the sign-in expired: you'll be back).
    if (server && this.user && !expired) { const left = { ...this.anilistTokens }; delete left[`${server.id}|${this.user.Id}`]; this.anilistTokens = left; }
    if (server && this.user) server.accounts = server.accounts.filter((a) => a.userId !== this.user!.Id);
    this.api = null;
    this.user = null;
    this.server = null;
    this.views = [];
    this.storage = null;
    this.reco.reset();
    this.discovery.reset();
    this.anilist.syncAccount();
    await this.persist();
    this.notify();
  }

  /** Removes a server from this computer; its sign-ins end on the server too. */
  async forgetServer(id: string) {
    const server = this.servers.find((s) => s.id === id);
    this.servers = this.servers.filter((s) => s.id !== id);
    this.anilistTokens = Object.fromEntries(Object.entries(this.anilistTokens).filter(([k]) => !k.startsWith(`${id}|`)));
    await this.persist();
    this.notify();
    for (const a of server?.accounts ?? []) void new Jellyfin(server!.url, this.deviceId, this.deviceName, a.token, a.userId).logout().catch(() => {});
  }

  async refreshUser() {
    const api = this.api;
    if (!api) return;
    try {
      const user = await api.me();
      if (this.api !== api) return;
      this.user = user;
      this.notify();
    } catch (e) {
      this.fail(e);
    }
  }

  // MARK: Account storage and For You

  private settingsTimer: ReturnType<typeof setTimeout> | null = null;
  /** Saves settings to the server a moment after the last change (one request per burst). */
  scheduleSettingsSync() {
    if (this.settingsTimer) clearTimeout(this.settingsTimer);
    this.settingsTimer = setTimeout(() => {
      const st = this.storage;
      if (!st?.loaded) return;
      void st.saveSettings(syncedPart(this.settings), sharedPart(this.settings)).catch(() => {});
    }, 1500);
  }

  /** The TMDB client for the current key. */
  get tmdb(): Tmdb {
    const key = this.settings.tmdbKey;
    if (!this.tmdbClient || this.tmdbClient.key !== key) { this.tmdbClient = { key, client: new Tmdb(key) }; this.discovery.reset(true); }
    return this.tmdbClient.client;
  }

  /** Sets the TMDB key on this PC and in your account (so the iPhone has it too). */
  async setTmdbKey(key: string) {
    this.updateSettings({ tmdbKey: key.trim() });
    await this.storage?.saveTmdbKey(key.trim());
  }

  discoveryContext(): DiscoveryContext | null {
    if (!this.api || !this.user || !this.server) return null;
    return {
      reco: this.reco, tmdb: this.tmdb, storage: this.storage, sources: sourcesOf(this.views),
      serverId: this.server.id, userId: this.user.Id, useAI: this.settings.useOnDeviceAI && !this.powerSaver,
    };
  }

  /** Anime on My List / Not for me (server) move to AniList once both are loaded. */
  async migrateAnimeLists() {
    if (await this.anilist.migrateServerLists(this.storage)) this.tasteChanged();
    if (await this.anilist.moveSeenToAniList(this.storage)) this.tasteChanged();
  }

  // MARK: Finished on the server → AniList

  /** Regular episodes watched, and whether that's all of them. Specials never count. */
  private async watchedOf(api: Jellyfin, seriesId: string) {
    const [eps, seasons] = await Promise.all([api.episodes(seriesId), api.seasons(seriesId)]);
    const specials = new Set(seasons.Items.filter(isSpecialsSeason).map((s) => s.Id));
    const regular = eps.Items.filter((e) => !isSpecialEpisode(e) && !(e.SeasonId && specials.has(e.SeasonId)) && e.LocationType !== "Virtual");
    // A file with two episodes in it counts as two.
    const size = (e: Item) => Math.max(1, (e.IndexNumberEnd ?? 0) - (e.IndexNumber ?? 0) + 1 || 1);
    const watched = regular.filter((e) => e.UserData?.Played).reduce((n, e) => n + (e.IndexNumberEnd ? size(e) : 1), 0);
    return { watched, all: regular.length > 0 && regular.every((e) => e.UserData?.Played) };
  }

  /** After watching (or marking) something: was that the end of an anime show, or an anime movie? */
  async watchedSomething(item: Item) {
    const api = this.api, ani = this.anilist;
    if (!api || !ani.loggedIn || !this.settings.anilistMarkFinished) return;
    const id = item.Type === "Episode" || item.Type === "Season" ? item.SeriesId : item.Type === "Series" || item.Type === "Movie" ? item.Id : null;
    if (!id) return;
    try {
      const show = await api.itemFull(id);
      const ids = anilistIdsOf(show);
      if (!ids.length) return;
      const movie = show.Type === "Movie";
      const seen = movie ? { watched: 1, all: !!show.UserData?.Played } : await this.watchedOf(api, id);
      if (!seen.all) return;
      await (ani.listLoadedOnce ? null : ani.loadAccount());
      const [done] = await ani.checkFinished([{ key: id, ids, movie, watched: seen.watched }]);
      if (this.api !== api || !done) return;
      await ani.markFinished(done);
    } catch (e) {
      // Not lost: findFinished lists it the next time your list is read.
      if (this.api === api) this.toast(`Couldn't update your AniList: ${(e as Error).message}`, "error");
    }
  }

  private finding = false;
  private watchedCache = new Map<string, { at: string; watched: number; all: boolean }>();
  /** Everything finished on the server that AniList doesn't have as Completed, or that has no score. */
  async findFinished() {
    const api = this.api, ani = this.anilist;
    if (!api || this.finding || !ani.loggedIn || !ani.viewer) return;
    this.finding = true;
    try {
      await this.reco.ensure();
      const queries: FinishedQuery[] = [];
      for (const i of this.reco.byId.values()) {
        const movie = i.Type === "Movie", ud = i.UserData ?? {};
        const total = i.RecursiveItemCount ?? 0;
        if (movie ? !ud.Played : !total || (ud.UnplayedItemCount ?? total) >= total) continue;
        const ids = anilistIdsOf(i);
        if (!ids.length || ids.every((id) => { const e = ani.entry(id); return e?.status === "COMPLETED" && (e.score ?? 0) > 0; })) continue;
        if (movie) { queries.push({ key: i.Id, ids, movie, watched: 1 }); continue; }
        const at = `${total}/${ud.UnplayedItemCount}`;
        let seen = this.watchedCache.get(i.Id);
        if (seen?.at !== at) { seen = { at, ...(await this.watchedOf(api, i.Id)) }; if (this.api !== api) return; this.watchedCache.set(i.Id, seen); }
        if (seen.all) queries.push({ key: i.Id, ids, movie, watched: seen.watched });
      }
      const found = await ani.checkFinished(queries);
      if (this.api !== api || ani.completing) return;
      ani.finished = found;
      this.notify();
    } catch { /* AniList or the server can't be read now: tried again with the next refresh */ } finally { this.finding = false; }
  }

  /** After My List / Not for me / watched changes: taste again (cheap) and screens refresh. */
  tasteChanged() {
    this.reco.rebuild();
    this.dataChanged();
  }

  // MARK: Shortcuts used everywhere

  async toggleFavorite(item: Item) {
    if (!this.api) return;
    const on = !item.UserData?.IsFavorite;
    try {
      await this.api.setFavorite(item.Id, on);
      item.UserData = { ...(item.UserData ?? {}), IsFavorite: on };
      this.toast(on ? "Added to favorites" : "Removed from favorites", "success");
      this.dataChanged();
    } catch (e) {
      this.fail(e);
    }
  }

  async togglePlayed(item: Item) {
    if (!this.api) return;
    const on = !item.UserData?.Played;
    try {
      await this.api.setPlayed(item.Id, on);
      item.UserData = { ...(item.UserData ?? {}), Played: on, PlaybackPositionTicks: 0 };
      this.toast(on ? "Marked as watched" : "Marked as unwatched", "success");
      this.dataChanged();
      if (on) void this.watchedSomething(item);
    } catch (e) {
      this.fail(e);
    }
  }
}

export function applyTheme(theme: Settings["theme"]) {
  const root = document.documentElement;
  if (theme === "system") root.removeAttribute("data-theme");
  else root.setAttribute("data-theme", theme);
}
