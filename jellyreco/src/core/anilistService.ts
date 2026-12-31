// For You on the Anime / Anime Movies libraries runs on your AniList account, the same way as the
// iPhone app (JellyReco/AniList/AniListService.swift) and AniReco:
//   picks          learned from your AniList list (see anilist.ts), never anything on your server
//   Add to My List your AniList Planning list (every season of the show)
//   Not for me     a private, hidden "Not for me" custom list on AniList (the one AniReco uses)
//   Already seen   Completed on AniList, then "How did you like it?"
// The AniList login belongs to the Jellyfin account it was made in and is kept with this PC's
// sign-ins (Windows: DPAPI, Linux: the desktop keyring).

import { keep } from "./keep";
import type { TasteKind } from "./reco";
import { anilistIdsOf, refreshSeries, seriesOf } from "./series";
import {
  type AgeRating, type AniListLibrary, AniListClient, AniListOwnedIndex, type AnimeCategory, type EntryLite, FEATURED, type ListEntry, type ListStatus,
  type Media, type Recommendation, type RecommendationResult, type TitleLanguage, type Viewer, allTitles, anilistTitle, availableEpisodes, categoryId,
  fingerprint, groupSeasons, groupShows, isAuthError, isLaterSeason, isMovieMedia, isSeasonMedia, kitsuRatings, languageFromOption, ListFranchises, ListMatcher, recommend, SeasonRoots, seasonChain,
  type ServerTaste, type ShowRow,
} from "./anilist";
import { Queries } from "./anilistQueries";
import type { ExternalPick } from "./discovery";
import { embed } from "./reco";
import type { ExternalTitle } from "./titles";
import { isAnime, titleId, titleKey } from "./titles";
import type { Item } from "./types";

/** What the service needs from the app. */
export interface AniListHost {
  notify(): void;
  toast(text: string, tone?: "info" | "error" | "success"): void;
  /** "<server id>|<user id>" of the signed-in Jellyfin account, or null. */
  accountKey(): string | null;
  token(accountKey: string): string | null;
  saveToken(accountKey: string, token: string | null): Promise<void>;
  settings(): { hideChinese: boolean; includeUnreleased: boolean; titleLanguage: string; useAI: boolean };
  /** Everything on the server (movies and shows), and the library read to make sure it's there. */
  owned(): Item[];
  ensureLibrary(): Promise<void>;
  /** What you did with the titles on your server (weight as in For You's taste). */
  taste(): { item: Item; weight: number; kind: TasteKind }[];
  /** Your AniList list was read (the one-time move of old anime entries can run). */
  listRefreshed(): void;
}

/** A title finished on the server, for AniList. */
export interface FinishedQuery { key: string; ids: number[]; movie: boolean; /** Regular episodes watched (no specials). */ watched: number }
/** A show (every season that is over) or movie you finished on the server. */
export interface FinishedShow { key: string; main: Media; seasons: Media[] }

const WRITE_SPACING = 2100; // AniList is strict about request rates: writes go ~2 s apart
const NOT_FOR_ME = "Not for me";
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
const load = <T,>(key: string): T | null => { try { const raw = localStorage.getItem(key); return raw ? (JSON.parse(raw) as T) : null; } catch { return null; } };
const save = (key: string, value: unknown) => { keep(key, JSON.stringify(value)); };

export const feedKey = (library: AniListLibrary, category: AnimeCategory | null) => `${library}|${category ? categoryId(category) : "any"}`;

export class AniListService {
  readonly client = new AniListClient();
  viewer: Viewer | null = null;
  entries: ListEntry[] = [];
  listLoadedOnce = false;
  loadingList = false;
  listError: string | null = null;
  loggingIn = false;
  feeds = new Map<string, RecommendationResult>();
  building = new Set<string>();
  loadingMore = new Set<string>();
  errors = new Map<string, string>();
  categories: AnimeCategory[] = [];
  /** Shows marked Not for me (AniList ids), and their details for the Not for me page. */
  dismissed = new Set<number>();
  notForMeMedia = new Map<number, Media>();
  /** Kitsu age ratings by AniList id. */
  ages = new Map<number, AgeRating>();
  /** "How did you like it?" after Already seen. */
  ratePrompt: Media | null = null;
  /** The same after finishing something on the server (shown once the player is closed). */
  finishedPrompt: Media | null = null;
  /** What you finished on the server (as far as AniList misses something about it). */
  finished: FinishedShow[] = [];
  /** "Mark Completed" running: done / total. */
  completing: { done: number; total: number } | null = null;
  private serverTaste: ServerTaste[] = [];
  private mediaCache: Map<number, Media> | null = null;
  private freshMedia = new Map<number, { at: number; media: Media }>();

  private host: AniListHost;
  private account: string | null = null;
  private byMedia = new Map<number, ListEntry>();
  private franchises = new ListFranchises();
  private notForMeEntries = new Map<number, number>(); // mediaId → AniList entry id
  private pendingNotForMe = new Set<number>();
  private notForMeLoadedFor: number | null = null;
  private notForMeListReady = false;
  private notForMeSyncing = false;
  private loadTask: Promise<void> | null = null;
  private generating = new Map<string, Promise<void>>();
  private moreTasks = new Map<string, Promise<void>>();
  private forceRebuild = new Set<string>();
  private showSync: Promise<void> = Promise.resolve();
  private titleCache = new Map<string, ExternalTitle>();
  private ownedCache: { from: Item[]; index: AniListOwnedIndex<Item> } | null = null;
  private ageRequested = new Set<number>();
  private agePending = new Map<number, number | null>();
  private ageTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(host: AniListHost) { this.host = host; }

  private changed() { this.host.notify(); }
  get loggedIn() { return !!this.client.token; }

  private grouped: ((statuses: ListStatus[]) => ShowRow[]) | null = null;
  readonly matcher = new ListMatcher();

  /** Your list as shows, not seasons (AniReco's Lists). */
  shows(statuses: ListStatus[]): ShowRow[] {
    if (!this.grouped) this.grouped = groupShows(this.entries);
    return this.grouped(statuses);
  }
  private ratedShows: { from: ListEntry[]; ids: Set<number> } | null = null;
  /** Does this show have a score of yours? One on any of its seasons counts. */
  hasMyScore(m: Media): boolean {
    if (this.ratedShows?.from !== this.entries) {
      const scored = new Set(this.entries.filter((e) => (e.score ?? 0) > 0).map((e) => e.mediaId));
      const ids = new Set(scored);
      for (const show of groupSeasons(this.entries.map((e) => e.media))) if (show.some((x) => scored.has(x.id))) for (const x of show) ids.add(x.id);
      this.ratedShows = { from: this.entries, ids };
    }
    return this.ratedShows.ids.has(m.id);
  }
  private turnedDownShows: { from: ListEntry[]; dismissed: string; shows: Media[][]; ids: Set<number>; franchises: ListFranchises; taste: ListEntry[] } | null = null;
  /** The shows on Not for me: marking one season marks the whole show, whatever list its other seasons are on. */
  private get turnedDown() {
    const dismissed = [...this.dismissed].join();
    if (this.turnedDownShows?.from !== this.entries || this.turnedDownShows.dismissed !== dismissed) {
      const media = [...this.dismissed].filter((id) => !this.entry(id)).map((id) => this.notForMeMedia.get(id)).filter((m): m is Media => !!m);
      const shows = groupSeasons([...this.entries.map((e) => e.media), ...media]).filter((g) => g.some((m) => this.dismissed.has(m.id)));
      // Movies and specials aren't seasons of anything: each is its own.
      const grouped = new Set(shows.flat().map((m) => m.id));
      for (const id of this.dismissed) { const m = grouped.has(id) ? null : this.notForMeMedia.get(id) ?? this.entry(id)?.media; if (m) shows.push([m]); }
      const ids = new Set([...this.dismissed, ...shows.flat().map((m) => m.id)]);
      const taste = this.entries.some((e) => ids.has(e.mediaId)) ? this.entries.filter((e) => !ids.has(e.mediaId)) : this.entries;
      this.turnedDownShows = { from: this.entries, dismissed, shows, ids, franchises: new ListFranchises(shows.flat()), taste };
    }
    return this.turnedDownShows;
  }
  /** Is this show (any of its seasons) on Not for me? */
  isNotForMe(id: number) { return this.turnedDown.ids.has(id) || this.dismissedSeasons(id).length > 0; }
  /** The show's seasons that are on Not for me themselves (AniList has one entry per season). */
  private dismissedSeasons(id: number, media = this.mediaOf(id)): number[] {
    const { shows, ids } = this.turnedDown;
    let show = shows.find((g) => g.some((m) => m.id === id));
    // A season that's on none of your lists: does it belong to one of them?
    if (!show && media && !ids.has(id)) show = groupSeasons([...shows.flat(), media]).find((g) => g.some((m) => m.id === id));
    return show ? show.map((m) => m.id).filter((x) => this.dismissed.has(x)) : this.dismissed.has(id) ? [id] : [];
  }
  showCount(status: ListStatus) { return this.shows([status]).length; }
  /** Match % against your AniList list, for any anime. */
  private titleMedia = new Map<number, Media>();
  /** The AniList show behind a title (its match needs the full entry); saved titles are fetched once. */
  mediaOf(id: number): Media | undefined { return this.entry(id)?.media ?? this.titleMedia.get(id); }
  match(m: Media) { return this.matcher.match(this.tasteEntries, m); }

  private setEntries(list: ListEntry[]) {
    this.grouped = null; this.turnedDownShows = null;
    this.entries = list;
    this.byMedia = new Map();
    for (const e of list) if (!this.byMedia.has(e.mediaId)) this.byMedia.set(e.mediaId, e);
    this.franchises = new ListFranchises(list.map((e) => e.media));
  }

  get language(): TitleLanguage {
    const chosen = this.host.settings().titleLanguage;
    return chosen === "english" || chosen === "romaji" || chosen === "native" ? chosen : languageFromOption(this.viewer?.options?.titleLanguage);
  }

  /** Your list as picks learn from it: something you watched and marked Not for me isn't a show you liked. */
  private get tasteEntries() { return this.turnedDown.taste; }

  private cacheKey(kind: string) { return `anilist-${kind}-${this.viewer?.id ?? 0}`; }

  // MARK: Account

  /** The Jellyfin account in use: its own AniList login. */
  syncAccount() {
    const key = this.host.accountKey();
    if (key === this.account) return;
    this.clear();
    this.account = key;
    const token = key ? this.host.token(key) : null;
    if (token) { this.client.token = token; this.loadAccount(); }
    this.changed();
  }

  loadAccount() {
    if (!this.loggedIn || this.loadTask) return this.loadTask ?? Promise.resolve();
    const task = this.reloadAll().finally(() => { if (this.loadTask === task) this.loadTask = null; });
    this.loadTask = task;
    return task;
  }

  async reloadAll() {
    if (!this.viewer && this.account) {
      const cached = load<Viewer>(`anilist-viewer-${this.account}`);
      if (cached) { this.viewer = cached; this.loadNotForMe(); }
    }
    if (!this.entries.length && this.viewer) { const cached = load<ListEntry[]>(this.cacheKey("list")); if (cached?.length) this.setEntries(cached); }
    this.changed();
    await this.loadViewer();
    await this.refreshList();
  }

  async logIn(token: string) {
    const trimmed = token.trim();
    this.syncAccount();
    if (!trimmed || !this.account) return;
    const account = this.account;
    await this.host.saveToken(account, trimmed);
    this.clear();
    this.account = account;
    this.client.token = trimmed;
    this.loggingIn = true;
    this.changed();
    try { await this.reloadAll(); } finally { this.loggingIn = false; this.changed(); }
    if (this.viewer) this.host.toast(`Logged in to AniList as ${this.viewer.name}`, "success");
  }

  async logOut() {
    if (this.account) await this.host.saveToken(this.account, null);
    const account = this.account;
    this.clear();
    this.account = account;
    this.changed();
  }

  private clear() {
    this.client.token = null;
    this.viewer = null;
    this.setEntries([]);
    this.listLoadedOnce = false; this.loadingList = false; this.listError = null;
    this.feeds.clear(); this.building.clear(); this.loadingMore.clear(); this.errors.clear(); this.forceRebuild.clear();
    this.generating.clear(); this.moreTasks.clear();
    this.dismissed = new Set(); this.notForMeMedia = new Map(); this.notForMeEntries = new Map(); this.pendingNotForMe = new Set();
    this.notForMeLoadedFor = null; this.notForMeListReady = false;
    this.titleCache.clear();
    this.ratePrompt = null; this.finishedPrompt = null; this.finished = []; this.freshMedia.clear(); this.completing = null; this.serverTaste = [];
    this.loadTask = null;
  }

  private async loadViewer() {
    if (!this.loggedIn) return;
    try {
      const data = await this.client.run<{ Viewer: Viewer }>(Queries.viewer, {}, !this.viewer);
      if (!this.loggedIn) return;
      if (this.viewer?.id !== data.Viewer.id) this.notForMeLoadedFor = null;
      this.viewer = data.Viewer;
      if (this.account) save(`anilist-viewer-${this.account}`, data.Viewer);
      this.loadNotForMe();
    } catch (e) {
      if (isAuthError(e)) { this.host.toast("Your AniList login expired. Log in again in Settings → For You.", "error"); await this.logOut(); }
      else if (!this.viewer) this.listError = `Couldn't reach AniList: ${(e as Error).message}`;
    }
    this.changed();
  }

  private async checkSeries() { if (await refreshSeries()) { this.grouped = null; this.turnedDownShows = null; this.changed(); } }

  async refreshList() {
    // Which seasons belong together (IMDb ids), checked online along with your list.
    void this.checkSeries();
    const userId = this.viewer?.id;
    if (!this.loggedIn || !userId) { this.listLoadedOnce = true; this.changed(); return; }
    this.loadingList = true;
    this.changed();
    try {
      type Group = { name?: string | null; isCustomList?: boolean | null; entries?: ListEntry[] | null };
      const data = await this.client.run<{ MediaListCollection: { lists?: Group[] | null } | null }>(Queries.listCollection, { userId });
      if (this.viewer?.id !== userId) return;
      const groups = data.MediaListCollection?.lists ?? [];
      const notForMe = new Map<number, number>();
      for (const g of groups) if (g.isCustomList && g.name === NOT_FOR_ME) for (const e of g.entries ?? []) { notForMe.set(e.mediaId, e.id); this.notForMeMedia.set(e.mediaId, e.media); }
      const seen = new Set<number>();
      const result: ListEntry[] = [];
      for (const g of groups) if (!g.isCustomList) for (const e of g.entries ?? []) if (!seen.has(e.id)) { seen.add(e.id); result.push(e); }
      // Not for me and watched: on both. Only Not for me: not on your lists.
      // (Turned down while on Planning, and AniList doesn't know yet: neither.)
      this.loadNotForMe();
      this.setEntries(result.filter((e) => e.status !== "PLANNING" || (notForMe.get(e.mediaId) !== e.id && !this.pendingNotForMe.has(e.mediaId))));
      this.listError = null;
      save(this.cacheKey("list"), this.entries);
      this.mergeNotForMe(notForMe);
      this.removeKnownFromFeeds();
      setTimeout(() => this.host.listRefreshed(), 0);
    } catch (e) {
      if (isAuthError(e)) { this.host.toast("Your AniList login expired. Log in again in Settings → For You.", "error"); await this.logOut(); }
      else this.listError = `Couldn't read your AniList list: ${(e as Error).message}`;
    } finally {
      this.loadingList = false;
      this.listLoadedOnce = true;
      this.changed();
    }
  }

  // MARK: Your list

  entry(mediaId: number) { return this.byMedia.get(mediaId); }
  isPlanned(mediaId: number) { return this.entry(mediaId)?.status === "PLANNING"; }


  titleOf(m: Media) { return anilistTitle(m, this.language).title; }

  /** An AniList show shaped like a For You title (cached per language). */
  title(m: Media): ExternalTitle {
    if (this.titleMedia.size > 3000) this.titleMedia.clear();
    this.titleMedia.set(m.id, m);
    const key = `${this.language}:${m.id}`;
    let t = this.titleCache.get(key);
    if (!t) { if (this.titleCache.size > 3000) this.titleCache.clear(); t = anilistTitle(m, this.language); this.titleCache.set(key, t); }
    return t;
  }

  // MARK: Your server

  ownedIndex(): AniListOwnedIndex<Item> {
    const items = this.host.owned();
    if (this.ownedCache?.from === items) return this.ownedCache.index;
    const index = new AniListOwnedIndex<Item>(items);
    if (items.length) this.ownedCache = { from: items, index };
    return index;
  }


  // MARK: Picks

  private stillWanted(m: Media, library: AniListLibrary, owned: AniListOwnedIndex<Item>) {
    const s = this.host.settings();
    if (this.entry(m.id) || this.franchises.contains(m) || this.turnedDown.ids.has(m.id) || this.turnedDown.franchises.contains(m)) return false;
    if (s.hideChinese && m.countryOfOrigin === "CN") return false;
    if (library === "movies" ? !isMovieMedia(m) : isMovieMedia(m) || isLaterSeason(m)) return false;
    if (!s.includeUnreleased && m.status === "NOT_YET_RELEASED") return false;
    return !owned.contains(m);
  }

  picks(library: AniListLibrary, category: AnimeCategory | null): Recommendation[] {
    const owned = this.ownedIndex();
    return (this.feeds.get(feedKey(library, category))?.picks ?? []).filter((p) => !this.saving.has(p.media.id) && this.stillWanted(p.media, library, owned));
  }

  /** Picks you planned or watched, while AniList saves that. */
  private saving = new Set<number>();

  /** Takes a pick off the page at once, so you never wait for AniList. If it isn't saved, the pick is back in its place. */
  async handlePick(id: number, save: () => Promise<boolean>): Promise<boolean> {
    if (this.saving.has(id)) return false;
    this.saving.add(id);
    this.changed();
    try { return await save(); } finally { this.saving.delete(id); this.changed(); }
  }

  /** The picks shaped like For You's TMDB picks (same cards and sheets). */
  externalPicks(library: AniListLibrary, category: AnimeCategory | null): ExternalPick[] {
    return this.picks(library, category).map((p) => ({ title: this.title(p.media), score: p.score, match: p.match, because: p.because, highlights: p.highlights }));
  }

  private options(library: AniListLibrary, category: AnimeCategory | null) {
    const s = this.host.settings();
    return {
      hideChinese: s.hideChinese, includeUnreleased: s.includeUnreleased, dismissed: this.turnedDown.ids, titleLanguage: this.language,
      useAI: s.useAI, category, movies: library === "movies", owned: this.ownedIndex(), embed, server: this.serverTaste,
    };
  }

  /** Saved picks are reused unless your list changed or they're over 3 days old (AniReco's rule). */
  generate(library: AniListLibrary, category: AnimeCategory | null, force = false): Promise<void> {
    const key = feedKey(library, category);
    const running = this.generating.get(key);
    if (running && !force) return running;
    const task = (running ?? Promise.resolve()).then(() => this.performGenerate(library, category, force)).finally(() => {
      if (this.generating.get(key) === task) this.generating.delete(key);
    });
    this.generating.set(key, task);
    return task;
  }

  private async performGenerate(library: AniListLibrary, category: AnimeCategory | null, force: boolean) {
    const key = feedKey(library, category);
    if (!this.loggedIn) return;
    if (!this.viewer || !this.listLoadedOnce) await (this.loadTask ?? this.loadAccount());
    if (!this.viewer) { this.errors.set(key, this.listError ?? "Couldn't reach AniList. Refresh to try again."); this.changed(); return; }
    // What's on your server (never picked, but part of your taste) comes with the library read.
    await this.host.ensureLibrary().catch(() => {});
    await this.loadServerTaste().catch(() => {});
    if (!this.entries.length && !this.serverTaste.length) {
      this.errors.set(key, this.listError ?? "Your AniList list is empty. Add and rate a few shows on AniList first.");
      this.changed();
      return;
    }
    const options = this.options(library, category);
    const print = fingerprint(this.tasteEntries, options);
    const mustRebuild = force || this.forceRebuild.has(key);
    this.forceRebuild.delete(key);
    if (!mustRebuild) {
      if (!this.feeds.has(key)) { const saved = load<RecommendationResult>(this.cacheKey(`feed-${key}`)); if (saved?.picks?.length) { this.feeds.set(key, saved); this.changed(); } }
      const current = this.feeds.get(key);
      if (current?.picks.length) {
        const age = Date.now() - current.generatedAt;
        if ((current.fingerprint === print && age < 3 * 86_400_000) || age < 86_400_000) return;
      }
    }
    this.building.add(key);
    this.errors.delete(key);
    this.changed();
    const account = this.viewer.id;
    let found: Recommendation[] = [];
    try {
      const { picks, usedAI } = await recommend(this.tasteEntries, this.client, options);
      if (this.viewer?.id !== account) return;
      const owned = this.ownedIndex();
      found = picks.filter((p) => this.stillWanted(p.media, library, owned));
      const result: RecommendationResult = { picks: found, generatedAt: Date.now(), fingerprint: print, usedAI, round: 1, exhausted: false };
      this.feeds.set(key, result);
      save(this.cacheKey(`feed-${key}`), result);
    } catch (e) {
      this.errors.set(key, (e as Error).message);
      return;
    } finally {
      this.building.delete(key);
      this.changed();
    }
    // A thin first round (small list, narrow category, much already on your server): top up.
    if (found.length < 10) await this.loadMore(library, category);
  }

  /** The next round, when you reach the end (AniReco's endless feed). */
  loadMore(library: AniListLibrary, category: AnimeCategory | null): Promise<void> {
    const key = feedKey(library, category);
    const running = this.moreTasks.get(key);
    if (running) return running;
    const task = this.performLoadMore(library, category).finally(() => { if (this.moreTasks.get(key) === task) this.moreTasks.delete(key); });
    this.moreTasks.set(key, task);
    return task;
  }

  private async performLoadMore(library: AniListLibrary, category: AnimeCategory | null) {
    const key = feedKey(library, category);
    const start = this.feeds.get(key);
    if (!start || start.exhausted || this.building.has(key)) return;
    this.loadingMore.add(key);
    this.changed();
    const options = this.options(library, category);
    const account = this.viewer?.id;
    const shown = new Set(start.picks.map((p) => p.media.id));
    let round = start.round, empty = 0, failed = false;
    let added: Recommendation[] = [], usedAI = false;
    try {
      while (empty < 3) {
        round++;
        try {
          const r = await recommend(this.tasteEntries, this.client.background, options, round, shown);
          if (this.viewer?.id !== account) return;
          const fresh = r.picks.filter((p) => !shown.has(p.media.id));
          if (!fresh.length) { empty++; continue; }
          added = fresh; usedAI = r.usedAI;
          for (const p of fresh) shown.add(p.media.id);
          break;
        } catch (e) {
          this.errors.set(key, (e as Error).message);
          failed = true;
          break;
        }
      }
      const latest = this.feeds.get(key);
      if (!latest || latest.generatedAt !== start.generatedAt) return;
      const present = new Set(latest.picks.map((p) => p.media.id));
      const owned = this.ownedIndex();
      const next: RecommendationResult = {
        ...latest,
        picks: [...latest.picks, ...added.filter((p) => !present.has(p.media.id) && this.stillWanted(p.media, library, owned))],
        round: Math.max(latest.round, round),
        usedAI: latest.usedAI || usedAI,
        exhausted: !failed && empty >= 3,
      };
      this.feeds.set(key, next);
      save(this.cacheKey(`feed-${key}`), next);
    } finally {
      this.loadingMore.delete(key);
      this.changed();
    }
  }

  private removeFromFeeds(mediaId: number) {
    for (const [key, feed] of this.feeds) {
      if (!feed.picks.some((p) => p.media.id === mediaId)) continue;
      const next = { ...feed, picks: feed.picks.filter((p) => p.media.id !== mediaId) };
      this.feeds.set(key, next);
      save(this.cacheKey(`feed-${key}`), next);
    }
  }

  private removeKnownFromFeeds() {
    for (const [key, feed] of this.feeds) {
      const keep = feed.picks.filter((p) => !this.entry(p.media.id) && !this.franchises.contains(p.media) && !this.turnedDown.ids.has(p.media.id) && !this.turnedDown.franchises.contains(p.media));
      if (keep.length === feed.picks.length) continue;
      const next = { ...feed, picks: keep };
      this.feeds.set(key, next);
      save(this.cacheKey(`feed-${key}`), next);
    }
  }

  /** Pick settings changed: every feed is rebuilt on its next visit. */
  invalidatePicks() {
    for (const key of this.feeds.keys()) this.forceRebuild.add(key);
    this.forceRebuild.add(feedKey("shows", null)); this.forceRebuild.add(feedKey("movies", null));
    this.feeds.clear();
    this.changed();
  }

  /** AniList's genres and tags (featured first), loaded once a week. */
  async loadCategories() {
    if (this.categories.length) return;
    const saved = load<{ categories: AnimeCategory[]; savedAt: number }>("anilist-categories");
    if (saved?.categories?.length && Date.now() - saved.savedAt < 7 * 86_400_000) { this.categories = saved.categories; this.changed(); return; }
    try {
      const data = await this.client.run<{ GenreCollection?: string[] | null; MediaTagCollection?: { name: string; isAdult?: boolean | null; isGeneralSpoiler?: boolean | null }[] | null }>(Queries.categories, {}, false);
      const all: AnimeCategory[] = [
        ...(data.GenreCollection ?? []).map((name) => ({ name, kind: "genre" as const })),
        ...(data.MediaTagCollection ?? []).filter((x) => !x.isAdult && !x.isGeneralSpoiler).map((x) => ({ name: x.name, kind: "tag" as const })),
      ];
      const known = new Set(all.map(categoryId));
      const featured = FEATURED.filter((c) => known.has(categoryId(c)));
      const featuredIds = new Set(featured.map(categoryId));
      const rest = all.filter((c) => !featuredIds.has(categoryId(c))).sort((a, b) => a.name.localeCompare(b.name));
      this.categories = [...featured, ...rest];
      save("anilist-categories", { categories: this.categories, savedAt: Date.now() });
    } catch { this.categories = FEATURED; }
    this.changed();
  }

  // MARK: Writing to your AniList

  private async writeEntry(media: Media, status: ListStatus, progress?: number | null, scoreRaw?: number | null, client = this.client): Promise<EntryLite> {
    const vars: Record<string, unknown> = { mediaId: media.id, status };
    if (progress != null) vars.progress = Math.max(0, progress);
    if (scoreRaw != null) vars.scoreRaw = Math.min(100, Math.max(0, scoreRaw));
    this.loadNotForMe();
    // Not for me until now, the same AniList entry: planned moves it to Planning; watched puts it on that
    // list as well (you watched it and didn't like it: it's on both).
    const notForMe = this.notForMeEntries.get(media.id), planned = status === "PLANNING";
    if (notForMe !== undefined && !this.entry(media.id)) { vars.private = false; vars.hiddenFromStatusLists = false; }
    if (notForMe !== undefined && planned) vars.customLists = (await this.stateOf(notForMe)).lists;
    const saved = (await client.run<{ SaveMediaListEntry: EntryLite }>(Queries.saveEntry, vars)).SaveMediaListEntry;
    if (planned && this.dismissed.has(media.id)) {
      this.notForMeEntries.delete(media.id); this.pendingNotForMe.delete(media.id); this.dismissed.delete(media.id);
      this.saveNotForMe();
    }
    return saved;
  }

  private apply(saved: EntryLite, media: Media, status: ListStatus, list: ListEntry[]) {
    const now = Math.floor(Date.now() / 1000);
    const i = list.findIndex((e) => e.mediaId === media.id);
    const next: ListEntry = { ...(i >= 0 ? list[i] : { id: saved.id, mediaId: media.id, media, createdAt: now }), status: saved.status ?? status, progress: saved.progress, score: saved.score, updatedAt: saved.updatedAt ?? now } as ListEntry;
    if (i >= 0) list[i] = next; else list.push(next);
  }

  private async saveEntry(media: Media, status: ListStatus, progress?: number | null, scoreRaw?: number | null) {
    const saved = await this.writeEntry(media, status, progress, scoreRaw);
    const list = [...this.entries];
    this.apply(saved, media, status, list);
    this.setEntries(list);
    this.removeKnownFromFeeds();
    this.changed();
    return saved;
  }

  /** "Add to My List": the show (every season) goes on your AniList Planning list. */
  async planToWatch(media: Media): Promise<boolean> {
    const watched = this.dismissedSeasons(media.id, media).filter((id) => id !== media.id && this.entry(id));
    try {
      await this.saveEntry(media, "PLANNING");
      for (const id of watched) await this.undoSeason(id); // planned again: the show leaves Not for me
      this.removeFromFeeds(media.id);
      this.updateOtherSeasons(media, { kind: "planned" });
      return true;
    } catch (e) { this.host.toast(`Couldn't add ${this.titleOf(media)} to your AniList: ${(e as Error).message}`, "error"); return false; }
  }

  /** "Already seen": Completed on AniList (your score stays), then "How did you like it?". */
  async markCompleted(media: Media, askRating = true): Promise<boolean> {
    const existing = this.entry(media.id);
    try {
      await this.saveEntry(media, "COMPLETED", media.episodes ?? availableEpisodes(media) ?? existing?.progress ?? null);
      if (askRating && !(existing?.score ?? 0)) this.ratePrompt = media;
      this.removeFromFeeds(media.id);
      this.updateOtherSeasons(media, { kind: "watched" });
      this.changed();
      return true;
    } catch (e) { this.host.toast(`Couldn't mark ${this.titleOf(media)} as watched on your AniList: ${(e as Error).message}`, "error"); return false; }
  }

  // MARK: Your server's anime: taste, and what you finished

  /** AniList entries by id: from your list, from this PC, else from AniList. Throws when AniList can't be read. */
  async mediaFor(ids: number[], fresh = false): Promise<Map<number, Media>> {
    if (!this.mediaCache) this.mediaCache = new Map((load<Media[]>("anilist-server-media") ?? []).map((m) => [m.id, m]));
    const out = new Map<number, Media>();
    const missing: number[] = [];
    for (const id of new Set(ids)) {
      // Whether a season is still airing has to be current: those are kept for an hour only.
      const kept = this.freshMedia.get(id);
      const m = this.entry(id)?.media ?? (fresh ? (kept && Date.now() - kept.at < 3_600_000 ? kept.media : undefined) : this.mediaCache.get(id));
      if (m) out.set(id, m); else missing.push(id);
    }
    for (let i = 0; i < missing.length; i += 50) {
      const batch = missing.slice(i, i + 50);
      const data = await this.client.run<{ Page: { media: Media[] } }>(Queries.mediaByIds, { ids: batch, perPage: 50 });
      for (const m of data.Page.media) { out.set(m.id, m); this.mediaCache.set(m.id, m); this.freshMedia.set(m.id, { at: Date.now(), media: m }); }
      if (i + 50 < missing.length) await sleep(700);
    }
    return out;
  }

  /** The anime on your server your AniList says nothing about yet, one vote per show (your AniList always wins). */
  private async loadServerTaste() {
    const account = this.viewer?.id;
    const wanted: { id: number; weight: number; kind: "liked" | "server" }[] = [];
    for (const t of this.host.taste()) {
      if (t.kind === "planned") continue;
      const ids = anilistIdsOf(t.item);
      if (!ids.length || ids.some((id) => this.dismissed.has(id))) continue;
      const mine = ids.flatMap((id) => this.entry(id) ?? []);
      if (mine.some((e) => e.status !== "PLANNING" || (e.score ?? 0) > 0) || (mine.length && t.kind === "server")) continue;
      // Finished here = an unrated Completed on AniList.
      wanted.push({ id: mine[0]?.mediaId ?? ids[0], weight: t.kind === "liked" ? Math.max(-1, t.weight * 0.7) : Math.min(0.3, t.weight), kind: t.kind });
    }
    const most = wanted.sort((a, b) => Math.abs(b.weight) - Math.abs(a.weight)).slice(0, 400);
    const media = await this.mediaFor(most.map((x) => x.id));
    if (this.viewer?.id !== account) return;
    const seen = new Set<number>();
    this.serverTaste = most.flatMap((x) => { const m = media.get(x.id); if (!m || seen.has(x.id)) return []; seen.add(x.id); return [{ media: m, weight: x.weight, kind: x.kind }]; });
    save("anilist-server-media", this.serverTaste.filter((x) => !this.entry(x.media.id)).map((x) => ({ ...x.media, description: (x.media.description ?? "").slice(0, 600) })));
  }

  /** Which of these you really finished: every season that is over, going by AniList. A show with a
   *  season you don't have isn't finished; one that's still airing doesn't matter yet. Throws when AniList can't be read. */
  async checkFinished(queries: FinishedQuery[]): Promise<FinishedShow[]> {
    await this.checkSeries();
    const known = await this.mediaFor(queries.flatMap((q) => q.ids), true);
    // The seasons linked to them that the season list doesn't have yet.
    for (let round = 0; round < 6; round++) {
      const more = new Set<number>();
      for (const m of known.values()) for (const e of m.relations?.edges ?? [])
        if ((e.relationType === "PREQUEL" || e.relationType === "SEQUEL") && e.node && (e.node.type ?? "ANIME") === "ANIME" && !known.has(e.node.id)) more.add(e.node.id);
      if (!more.size) break;
      const found = await this.mediaFor([...more], true);
      if (!found.size) break;
      for (const [id, m] of found) known.set(id, m);
    }
    const groups = groupSeasons([...known.values()]);
    const linked = (m: Media) => (m.relations?.edges ?? []).some((e) => (e.relationType === "PREQUEL" || e.relationType === "SEQUEL") && (e.node?.type ?? "ANIME") === "ANIME");
    const out: FinishedShow[] = [];
    for (const q of queries) {
      if (q.ids.some((id) => this.dismissed.has(id))) continue;
      const mine = q.ids.flatMap((id) => known.get(id) ?? []);
      let seasons: Media[];
      if (q.movie) seasons = mine.filter(isMovieMedia).slice(0, 1);
      else {
        const first = mine.find(isSeasonMedia);
        if (!first) continue;
        // Specials (Signs of Holy War) don't count. A re-cut of the show stands on its own (no prequel or sequel): not a season you'd have to watch.
        seasons = (groups.find((g) => g.some((m) => m.id === first.id)) ?? [first]).filter((m) => m.id === first.id || (linked(m) && !seriesOf(m.id)?.special));
        // A new season (airing or announced) doesn't undo or hold up the show: it's its own AniList entry,
        // and follows once it's over and you've watched it.
        const airing = seasons.filter((m) => m.status === "RELEASING" || m.status === "HIATUS").reduce((n, m) => n + (availableEpisodes(m) ?? m.episodes ?? 0), 0);
        seasons = seasons.filter((m) => m.status === "FINISHED");
        if (!seasons.length) continue;
        if (seasons.some((m) => !m.episodes)) continue;
        // Counted over the show, since servers number seasons their own way. A few episodes may be
        // counted differently, but never a whole season.
        const total = seasons.reduce((n, m) => n + (m.episodes ?? 0), 0);
        const slack = Math.min(3, Math.floor(total * 0.04), Math.min(...seasons.map((m) => m.episodes ?? 0)) - 1);
        if (q.watched < total - Math.max(0, slack)) continue;
        if (airing && q.watched > total + airing + 3) continue; // more episodes than the show has: not the same show
      }
      if (seasons.length) out.push({ key: q.key, main: seasons[0], seasons });
    }
    return out;
  }

  /** The seasons that aren't Completed on AniList yet. */
  openSeasons(f: FinishedShow) { return f.seasons.filter((m) => this.entry(m.id)?.status !== "COMPLETED"); }
  isRated(f: FinishedShow) { return f.seasons.some((m) => (this.entry(m.id)?.score ?? 0) > 0); }
  isListed(f: FinishedShow) { return f.seasons.some((m) => !!this.entry(m.id)); }
  /** Finished on the server, but not Completed or not rated on AniList: what's on your lists first. */
  get toRate(): FinishedShow[] {
    const open = this.finished.filter((f) => this.openSeasons(f).length || !this.isRated(f));
    return [...open.filter((f) => this.isListed(f)), ...open.filter((f) => !this.isListed(f))];
  }

  /** You just finished this: Completed on AniList, then "How did you like it?". */
  async markFinished(f: FinishedShow) {
    if (!this.finished.some((x) => x.key === f.key)) this.finished = [...this.finished, f];
    const [first, ...rest] = this.openSeasons(f);
    if (!first) return;
    const unrated = !this.isRated(f); // a show you rated keeps that rating, a new season doesn't ask again
    await this.saveEntry(first, "COMPLETED", first.episodes ?? 1);
    this.host.toast(`${this.titleOf(f.main)}: Completed on AniList`, "success");
    if (unrated) this.finishedPrompt = first;
    this.changed();
    const account = this.viewer?.id;
    this.showSync = this.showSync.then(async () => {
      let failed = false;
      for (const m of rest) {
        await sleep(WRITE_SPACING);
        if (this.viewer?.id !== account) return;
        try { await this.saveEntry(m, "COMPLETED", m.episodes ?? 1); } catch { failed = true; }
      }
      if (failed) this.host.toast(`Couldn't update every season of ${this.titleOf(f.main)} on AniList. It's under Rate what you finished.`, "error");
    }).catch(() => {});
  }

  /** "Rate what you finished": Completed, with your score where you gave one (1–10). */
  async completeAll(choices: { show: FinishedShow; score: number | null }[]) {
    if (this.completing || !choices.length) return;
    const account = this.viewer?.id;
    this.completing = { done: 0, total: choices.length };
    this.changed();
    const failed: string[] = [];
    try {
      for (const { show, score } of choices) {
        for (const m of show.seasons) {
          if (this.viewer?.id !== account) return;
          const e = this.entry(m.id);
          const rate = score && !(e?.score ?? 0) ? score * 10 : null;
          if (e?.status === "COMPLETED" && rate === null) continue;
          try { await this.saveEntry(m, "COMPLETED", e?.status === "COMPLETED" ? null : m.episodes ?? 1, rate); }
          catch { if (!failed.includes(show.key)) failed.push(show.key); }
          await sleep(WRITE_SPACING);
        }
        if (this.viewer?.id !== account) return;
        this.completing = { done: this.completing!.done + 1, total: choices.length };
        this.changed();
      }
    } finally {
      if (this.viewer?.id === account) {
        this.completing = null;
        if (failed.length) this.host.toast(`${failed.length} couldn't be saved on AniList. They're still on the list: try again.`, "error");
        else this.host.toast(`${choices.length} ${choices.length === 1 ? "title" : "titles"} updated on AniList`, "success");
        this.changed();
      }
    }
  }

  /** Off your AniList list with every season of the show, watched ones and their scores too: a show is one thing
   *  here (as AniReco's Remove). */
  async removeFromList(mediaId: number): Promise<boolean> {
    const entry = this.entry(mediaId);
    if (!entry) return false;
    const onlyNotForMe = this.dismissedSeasons(mediaId).filter((id) => !this.entry(id));
    this.setEntries(this.entries.filter((e) => e.id !== entry.id));
    this.changed();
    try {
      await this.client.run(Queries.deleteEntry, { id: entry.id });
      this.gone([mediaId]);
      this.updateOtherSeasons(entry.media, { kind: "removed", whole: true });
      for (const id of onlyNotForMe) await this.undoSeason(id);
      return true;
    } catch (e) {
      if (!this.entries.some((x) => x.id === entry.id)) this.setEntries([...this.entries, entry]);
      this.host.toast(`Couldn't update your AniList: ${(e as Error).message}`, "error");
      this.changed();
      return false;
    }
  }

  /** Taken off your list: off Not for me too, no leftovers (on AniList it was one entry). */
  private gone(ids: number[]) {
    if (!ids.some((id) => this.dismissed.has(id))) return;
    for (const id of ids) { this.dismissed.delete(id); this.notForMeEntries.delete(id); this.pendingNotForMe.delete(id); }
    this.saveNotForMe();
  }

  /** The score from "How did you like it?" (1–10), for this show and its unscored seasons. */
  async rate(media: Media, value: number): Promise<boolean> {
    try {
      await this.saveEntry(media, this.entry(media.id)?.status ?? "COMPLETED", null, value * 10);
      this.updateOtherSeasons(media, { kind: "scored", score: value * 10 });
      return true;
    } catch (e) { this.host.toast(`Couldn't save the score on AniList: ${(e as Error).message}`, "error"); return false; }
  }

  /** AniList keeps one entry per season; the app treats a show as one (as AniReco does). */
  private updateOtherSeasons(media: Media, change: { kind: "planned" | "watched" } | { kind: "removed"; whole: boolean } | { kind: "scored"; score: number }) {
    if (!this.loggedIn || !isSeasonMedia(media)) return;
    const account = this.viewer?.id, client = this.client.background;
    this.showSync = this.showSync.then(async () => {
      if (this.viewer?.id !== account) return;
      const [chain] = await Promise.all([seasonChain(media, client), this.checkSeries()]);
      // The same seasons the lists show as one row (a sequel is another show).
      const show = new Set(groupSeasons(chain).find((g) => g.some((m) => m.id === media.id))?.map((m) => m.id));
      const seasons = chain.filter((s) => s.id !== media.id && isSeasonMedia(s) && show.has(s.id));
      let failed = false;
      const written: [EntryLite, Media, ListStatus][] = [];
      const removed = new Set<number>();
      const removedEntries = new Map<number, ListEntry>();
      if (change.kind === "removed") {
        for (const s of seasons) { const e = this.entry(s.id); if (e && (change.whole || e.status === "PLANNING")) removedEntries.set(s.id, e); }
        const ids = new Set([...removedEntries.values()].map((e) => e.id));
        if (ids.size) { this.setEntries(this.entries.filter((e) => !ids.has(e.id))); this.changed(); }
      }
      for (const s of seasons) {
        if (this.viewer?.id !== account) break;
        const current = this.entry(s.id);
        const write = async (status: ListStatus, progress?: number | null, score?: number | null) => { written.push([await this.writeEntry(s, status, progress, score, client), s, status]); };
        try {
          let wrote = true;
          if (change.kind === "planned") { if (!current) await write("PLANNING"); else wrote = false; }
          else if (change.kind === "watched") {
            if (current?.status === "COMPLETED") wrote = false;
            else if (s.status === "NOT_YET_RELEASED") { if (!current) await write("PLANNING"); else wrote = false; }
            else if (s.status === "RELEASING") await write("CURRENT", Math.max(availableEpisodes(s) ?? current?.progress ?? 0, current?.progress ?? 0));
            else await write("COMPLETED", s.episodes ?? current?.progress ?? null);
          } else if (change.kind === "removed") {
            const gone = removedEntries.get(s.id);
            if (gone) { await client.run(Queries.deleteEntry, { id: gone.id }); removed.add(gone.id); } else wrote = false;
          } else if (change.kind === "scored" && current && !(current.score ?? 0) && change.score > 0) await write(current.status, null, change.score);
          else wrote = false;
          if (wrote) await sleep(WRITE_SPACING);
        } catch { failed = true; }
      }
      if ((written.length || removed.size) && this.viewer?.id === account) {
        const list = [...this.entries];
        for (const [saved, s, status] of written) this.apply(saved, s, status, list);
        this.setEntries(list.filter((e) => !removed.has(e.id)));
        this.gone([...removedEntries].filter(([, e]) => removed.has(e.id)).map(([id]) => id));
        this.removeKnownFromFeeds();
        this.changed();
      }
      if (failed && change.kind === "removed" && this.viewer?.id === account) await this.refreshList();
      if (failed) this.host.toast(`Couldn't update every season of ${this.titleOf(media)} on AniList. Try again in a moment.`, "error");
    }).catch(() => {});
  }

  // MARK: Not for me, synced through AniList (the same private list AniReco and the iPhone use)

  private loadNotForMe() {
    const id = this.viewer?.id;
    if (!id || this.notForMeLoadedFor === id) return;
    this.notForMeLoadedFor = id;
    const saved = load<{ entries: [number, number][]; pending: number[] }>(this.cacheKey("notforme-state"));
    this.notForMeEntries = new Map(saved?.entries ?? []);
    this.pendingNotForMe = new Set(saved?.pending ?? []);
    this.dismissed = new Set([...this.notForMeEntries.keys(), ...this.pendingNotForMe]);
    for (const m of load<Media[]>(this.cacheKey("notforme-media")) ?? []) if (!this.notForMeMedia.has(m.id)) this.notForMeMedia.set(m.id, m);
  }

  private saveNotForMe() {
    if (!this.viewer || this.notForMeLoadedFor !== this.viewer.id) return;
    save(this.cacheKey("notforme-state"), { entries: [...this.notForMeEntries], pending: [...this.pendingNotForMe] });
    save(this.cacheKey("notforme-media"), [...this.dismissed].map((id) => this.notForMeMedia.get(id)).filter((m): m is Media => !!m));
  }

  private mergeNotForMe(remote: Map<number, number>) {
    this.loadNotForMe();
    for (const id of remote.keys()) this.pendingNotForMe.delete(id);
    this.notForMeEntries = remote;
    this.dismissed = new Set([...remote.keys(), ...this.pendingNotForMe]);
    this.saveNotForMe();
    void this.syncNotForMe();
  }

  /** "Not for me" on any anime, for the whole show: every planned season leaves Planning; what you watched stays
   *  on its list as well, with its score. On AniList the show's first season (as the lists show it) carries it. */
  turnDown(media: Media) {
    const show = groupSeasons([...this.entries.map((e) => e.media).filter((m) => m.id !== media.id), media]).find((g) => g.some((m) => m.id === media.id));
    const first = show?.[0] ?? media, entry = this.entry(first.id);
    const planned = (show ?? [media]).some((x) => this.isPlanned(x.id));
    if (entry?.status === "PLANNING") this.setEntries(this.entries.filter((e) => e.id !== entry.id));
    if (planned) this.updateOtherSeasons(first, { kind: "removed", whole: false });
    this.removeFromFeeds(media.id);
    this.dismiss(first);
  }

  /** "Not for me" on a pick: off every feed now, onto AniList's private list in the background. */
  private dismiss(media: Media) {
    this.loadNotForMe();
    if (!this.notForMeMedia.has(media.id)) this.notForMeMedia.set(media.id, media);
    this.dismissed.add(media.id);
    if (!this.notForMeEntries.has(media.id)) this.pendingNotForMe.add(media.id);
    this.saveNotForMe();
    this.removeFromFeeds(media.id);
    this.changed();
    void this.syncNotForMe();
  }

  /** The show (every season) can be picked again. */
  async undoNotForMe(mediaId: number) { for (const id of this.dismissedSeasons(mediaId)) await this.undoSeason(id); }

  private async undoSeason(mediaId: number) {
    this.loadNotForMe();
    this.dismissed.delete(mediaId);
    this.pendingNotForMe.delete(mediaId);
    this.saveNotForMe();
    this.changed();
    const entryId = this.notForMeEntries.get(mediaId);
    if (entryId === undefined) return;
    try {
      const now = await this.stateOf(entryId);
      // Watched too: it only leaves Not for me, and stays on your list with its score.
      if (now.onlyNotForMe) await this.client.run(Queries.deleteEntry, { id: entryId });
      else await this.client.run(Queries.saveEntry, { mediaId, customLists: now.lists });
      this.notForMeEntries.delete(mediaId);
      this.saveNotForMe();
    } catch {
      this.dismissed.add(mediaId);
      this.saveNotForMe();
      this.host.toast("Couldn't update AniList. Try again in a moment.", "error");
    }
    this.changed();
  }

  /** An entry as it is on AniList now: its other custom lists, and whether it's there for Not for me alone. */
  private async stateOf(id: number): Promise<{ lists: string[]; onlyNotForMe: boolean }> {
    type State = { status?: string | null; hiddenFromStatusLists?: boolean | null; customLists?: { name: string; enabled: boolean }[] | null };
    const s = (await this.client.run<{ MediaList: State | null }>(Queries.entryState, { id })).MediaList;
    if (!s) throw new Error("AniList didn't say which lists it's on.");
    return { lists: (s.customLists ?? []).filter((l) => l.enabled && l.name !== NOT_FOR_ME).map((l) => l.name), onlyNotForMe: s.status === "PLANNING" && s.hiddenFromStatusLists === true };
  }

  /** The Not for me shows, one title each (its first season), for the Not for me page. */
  get notForMeTitles(): Media[] { return this.turnedDown.shows.map((g) => g[0]).sort((a, b) => b.id - a.id); }

  private async syncNotForMe() {
    if (!this.loggedIn || !this.pendingNotForMe.size || this.notForMeSyncing) return;
    this.notForMeSyncing = true;
    const account = this.viewer?.id, client = this.client.background;
    try {
      if (!(await this.ensureNotForMeList())) return;
      // One at a time until none is left (also what you turn down meanwhile).
      for (let first = true; this.viewer?.id === account; first = false) {
        const mediaId = this.pendingNotForMe.values().next().value;
        if (mediaId === undefined) break;
        if (!this.dismissed.has(mediaId)) { this.pendingNotForMe.delete(mediaId); continue; }
        if (!first) { await sleep(WRITE_SPACING); if (this.viewer?.id !== account || !this.pendingNotForMe.has(mediaId)) continue; }
        try {
          // On your list (watched…): it keeps its place, its score and its other custom lists.
          const mine = this.entry(mediaId);
          const saved = (await (mine
            ? client.run<{ SaveMediaListEntry: { id: number; mediaId: number } }>(Queries.saveEntry, { mediaId, customLists: [...(await this.stateOf(mine.id)).lists, NOT_FOR_ME] })
            : client.run<{ SaveMediaListEntry: { id: number; mediaId: number } }>(Queries.saveNotForMe, { mediaId, lists: [NOT_FOR_ME] }))).SaveMediaListEntry;
          if (this.viewer?.id !== account) return;
          this.pendingNotForMe.delete(mediaId);
          this.notForMeEntries.set(saved.mediaId, saved.id);
          if (this.dismissed.has(mediaId)) { this.saveNotForMe(); continue; }
          // Undone, or planned again, while it went up: AniList gets that too.
          const back = this.entry(mediaId);
          await sleep(WRITE_SPACING);
          if (back?.status === "PLANNING") await this.saveEntry(back.media, back.status, back.progress); else await this.undoSeason(mediaId);
        } catch { break; } // offline or rate limited: the rest goes up on the next refresh
      }
      if (this.viewer?.id === account) this.saveNotForMe();
    } finally {
      this.notForMeSyncing = false;
      if (this.viewer?.id !== account) void this.syncNotForMe();
    }
  }

  /** Adds "Not for me" to your AniList custom lists, keeping every list you already have. */
  private async ensureNotForMeList() {
    if (this.notForMeListReady) return true;
    type Opts = { mediaListOptions?: { animeList?: { customLists?: string[] | null } | null } | null } | null;
    const data = await this.client.run<{ Viewer: Opts }>(Queries.listOptions).catch(() => null);
    const current = data?.Viewer?.mediaListOptions?.animeList?.customLists;
    if (!current) return false; // couldn't read your lists: never risk overwriting them
    if (current.includes(NOT_FOR_ME)) { this.notForMeListReady = true; return true; }
    const updated = await this.client.run<{ UpdateUser: Opts }>(Queries.updateCustomLists, { lists: [...current, NOT_FOR_ME] }).catch(() => null);
    if (!updated?.UpdateUser?.mediaListOptions?.animeList?.customLists?.includes(NOT_FOR_ME)) return false;
    this.notForMeListReady = true;
    await sleep(WRITE_SPACING);
    return true;
  }

  // MARK: Details

  /** One show by AniList id (from your list, Not for me, the feeds, or AniList). */
  async media(id: number): Promise<Media | null> {
    const known = this.entry(id)?.media ?? this.notForMeMedia.get(id) ?? [...this.feeds.values()].flatMap((f) => f.picks).find((p) => p.media.id === id)?.media;
    if (known) return known;
    const data = await this.client.run<{ Page: { media: Media[] } }>(Queries.mediaByIds, { ids: [id], perPage: 1 }).catch(() => null);
    return data?.Page.media[0] ?? null;
  }

  /** "More like this": AniList's fan recommendations, minus your list, Not for me and your server. */
  async moreLike(mediaId: number): Promise<ExternalTitle[]> {
    type D = { Media: { recommendations?: { nodes?: { mediaRecommendation?: Media | null }[] | null } | null } };
    const d = await this.client.run<D>(Queries.detail, { id: mediaId }).catch(() => null);
    const recs = (d?.Media.recommendations?.nodes ?? []).map((n) => n.mediaRecommendation).filter((m): m is Media => !!m);
    const collapsed = await SeasonRoots.collapse(recs, this.client);
    const owned = this.ownedIndex();
    const hideChinese = this.host.settings().hideChinese;
    return collapsed.filter((m) => m.id !== mediaId && !this.entry(m.id) && !this.franchises.contains(m) && !this.turnedDown.ids.has(m.id) && !this.turnedDown.franchises.contains(m)
      && m.isAdult !== true && !(hideChinese && m.countryOfOrigin === "CN") && !owned.contains(m)).map((m) => this.title(m));
  }

  /** Kitsu age rating for a cover (asked as covers appear, sent in batches). */
  requestAge(id: number, mal?: number | null) {
    if (this.ages.has(id) || this.ageRequested.has(id)) return;
    this.ageRequested.add(id);
    this.agePending.set(id, mal ?? null);
    if (this.ageTimer) return;
    this.ageTimer = setTimeout(() => void this.flushAges(), 250);
  }

  private async flushAges() {
    while (this.agePending.size) {
      const batch = [...this.agePending].slice(0, 30);
      for (const [id] of batch) this.agePending.delete(id);
      const { found, failed } = await kitsuRatings(batch.map(([id, mal]) => ({ id, mal })));
      for (const [id, r] of found) this.ages.set(id, r);
      if (found.size) this.changed();
      if (failed) { for (const [id] of batch) if (!found.has(id)) this.ageRequested.delete(id); for (const id of this.agePending.keys()) this.ageRequested.delete(id); this.agePending.clear(); }
    }
    this.ageTimer = null;
  }

  /** Anime by name (For You's search). `movies`: only movies, or only shows; null: both. */
  async search(query: string, movies: boolean | null): Promise<Media[]> {
    const data = await this.client.run<{ Page: { media: Media[] } }>(Queries.browse, { page: 1, perPage: 30, search: query, sort: ["SEARCH_MATCH"], isAdult: false });
    return data.Page.media.filter((m) => m.format !== "MUSIC" && (movies === null || isMovieMedia(m) === movies));
  }

  /** Best AniList match for a TMDB anime (moving old My List / Not for me entries over).
   *  null: AniList doesn't know it; throws when AniList couldn't be asked. `exact`: only by the same name. */
  async find(t: ExternalTitle, exact = false): Promise<Media | null> {
    const data = await this.client.run<{ Page: { media: Media[] } }>(Queries.browse, { page: 1, perPage: 10, search: t.title, sort: ["SEARCH_MATCH"] });
    const key = titleKey(t.title), original = t.originalTitle ? titleKey(t.originalTitle) : null;
    const movie = t.source === "tmdbMovie";
    const yearOK = (m: Media) => !t.year || !m.seasonYear || Math.abs(t.year - m.seasonYear) <= 1;
    const candidates = data.Page.media.filter((m) => isMovieMedia(m) === movie && m.format !== "MUSIC");
    return candidates.find((m) => yearOK(m) && allTitles(m).some((x) => { const k = titleKey(x); return k === key || k === original; })) ?? (exact ? null : candidates.find(yearOK) ?? null);
  }

  /** Anime you marked Already seen that are saved on the server (from before anime moved to AniList, or
   *  marked while AniList wasn't connected): Completed on AniList, then off the server's list. One you're
   *  watching, paused or dropped there keeps its place; one AniList doesn't know stays on the server. */
  async moveSeenToAniList(storage: { loaded: boolean; seenElsewhere: ExternalTitle[]; markSeen(t: ExternalTitle, on?: boolean): Promise<void> } | null): Promise<boolean> {
    if (this.migrating || !storage?.loaded || !this.loggedIn || !this.listLoadedOnce || !this.viewer || !this.account) return false;
    const unknownKey = `anilist-unknown-seen|${this.account}|${this.viewer.id}`;
    const unknown = new Set(load<string[]>(unknownKey) ?? []);
    const seen = storage.seenElsewhere.filter((t) => t.source !== "anilist" && isAnime(t) && !unknown.has(titleId(t)));
    if (!seen.length) return false;
    this.migrating = true;
    const viewer = this.viewer.id;
    let moved = false;
    try {
      for (const [i, t] of seen.entries()) {
        if (this.viewer?.id !== viewer) return moved;
        if (i > 0) await sleep(WRITE_SPACING);
        try {
          const m = await this.find(t, true);
          if (!m) { unknown.add(titleId(t)); save(unknownKey, [...unknown]); continue; }
          const status = this.entry(m.id)?.status;
          if ((!status || status === "PLANNING") && !(await this.markCompleted(m, false))) continue;
          await storage.markSeen(t, false);
          moved = true;
        } catch { /* AniList can't be reached: next time */ }
      }
      return moved;
    } finally {
      this.migrating = false;
      this.changed();
    }
  }

  /** Anime that were on My List / Not for me (saved on the server) before For You moved anime to
   *  AniList: added to AniList Planning / Not for me once, then taken off the server's lists.
   *  A title AniList doesn't know stays where it was. */
  private migrating = false;
  async migrateServerLists(storage: { loaded: boolean; myList: { external?: ExternalTitle | null }[]; notForMe: ExternalTitle[]; toggleTitle(t: ExternalTitle): Promise<void>; markNotForMe(t: ExternalTitle, on?: boolean): Promise<void> } | null): Promise<boolean> {
    if (this.migrating || !storage?.loaded || !this.loggedIn || !this.listLoadedOnce || !this.viewer || !this.account) return false;
    const doneKey = `anilist-moved-lists|${this.account}|${this.viewer.id}`;
    if (load<boolean>(doneKey)) return false;
    const toPlan = storage.myList.map((e) => e.external).filter((t): t is ExternalTitle => !!t && t.source !== "anilist" && isAnime(t));
    const toDismiss = storage.notForMe.filter((t) => t.source !== "anilist" && isAnime(t));
    if (!toPlan.length && !toDismiss.length) { save(doneKey, true); return false; }
    this.migrating = true;
    const viewer = this.viewer.id;
    let incomplete = false;
    let moved = false;
    try {
      for (const [i, t] of toPlan.entries()) {
        if (this.viewer?.id !== viewer) return moved;
        if (i > 0) await sleep(WRITE_SPACING);
        try {
          const m = await this.find(t);
          if (!m) continue;
          const ok = this.entry(m.id) ? true : await this.planToWatch(m);
          if (!ok) { incomplete = true; continue; }
          await storage.toggleTitle(t); // it's on My List: this takes it off the server's copy
          moved = true;
        } catch { incomplete = true; }
      }
      for (const [i, t] of toDismiss.entries()) {
        if (this.viewer?.id !== viewer) return moved;
        if (i > 0 || toPlan.length) await sleep(700);
        try {
          const m = await this.find(t);
          if (!m) continue;
          if (!this.entry(m.id)) this.dismiss(m);
          await storage.markNotForMe(t, false);
          moved = true;
        } catch { incomplete = true; }
      }
      if (!incomplete && this.viewer?.id === viewer) save(doneKey, true);
      return moved;
    } finally {
      this.migrating = false;
      this.changed();
    }
  }
}
