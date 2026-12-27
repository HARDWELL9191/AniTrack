// Your JellyReco data, saved on the Jellyfin server in your account's private JellyReco storage
// (DisplayPreferences "jellyreco-lists", client "jellyreco"), shared with the iPhone app:
//   mylist          My List: titles on your server and For You picks you don't have yet
//   notforme        For You picks you passed on
//   seenelsewhere   For You picks you've already seen somewhere else
//   tmdbkey         your TMDB key (entered once, on either device)
//   settings        the iPhone's settings; the ones both apps have are kept in step (see SHARED)
//   windowssettings this PC app's own settings
// For titles on your server, Not for me is Jellyfin's own thumbs-down (UserData.Likes = false).
//
// Every save reads the record first and changes only its own keys; in a list, only what was added or
// removed here since it was last read. So the phone and the PC never overwrite each other's changes.
// If the record can't be read, nothing is written.

import type { Jellyfin } from "./api";
import { encodeEntry, entryId, type ExternalTitle, externalTitle, listEntryForServer, listEntryForTitle, type MyListEntry, myListEntry, slim, titleId } from "./titles.ts";

export const STORAGE_ID = "jellyreco-lists";
export const STORAGE_CLIENT = "jellyreco";
/** Where the first Windows builds kept their lists (moved over once). */
const OLD_CLIENT = "JellyReco";

export type ExternalListName = "notforme" | "seenelsewhere";

interface DisplayPreferencesDto {
  Id?: string;
  CustomPrefs?: Record<string, string | null>;
  [key: string]: unknown;
}

function parse(raw: string | null | undefined): unknown {
  if (!raw) return null;
  try { return JSON.parse(raw); } catch { return null; }
}
const listOf = (raw: string | null | undefined): unknown[] => { const v = parse(raw); return Array.isArray(v) ? v : []; };
const titlesOf = (raw: string | null | undefined) => listOf(raw).map(externalTitle).filter((t): t is ExternalTitle => !!t);
const entriesOf = (raw: string | null | undefined) => listOf(raw).map(myListEntry).filter((e): e is MyListEntry => !!e);

/** This PC's changes since `base` (added here, removed here) on top of the server's copy, as on the
 *  iPhone: what another device added stays, also what this version can't read (`id` null). */
function merge<L, S>(local: L[], base: L[], server: S[], idOf: (x: L) => string, serverId: (x: S) => string | null, write: (x: L) => S): S[] {
  const baseIds = new Set(base.map(idOf)), localIds = new Set(local.map(idOf));
  const top: S[] = [], bottom: S[] = [], added = new Set<string>();
  let pastKnown = false;
  for (const x of local) {
    const id = idOf(x);
    if (baseIds.has(id)) { pastKnown = true; continue; }
    if (added.has(id)) continue;
    added.add(id);
    (pastKnown ? bottom : top).push(write(x));
  }
  const kept = server.filter((x) => { const id = serverId(x); return id === null || (!added.has(id) && !(baseIds.has(id) && !localIds.has(id))); });
  return [...top, ...kept, ...bottom];
}
const mergeEntries = (local: MyListEntry[], base: MyListEntry[], server: unknown[]) =>
  merge<MyListEntry, unknown>(local, base, server, entryId, (x) => { const e = myListEntry(x); return e && entryId(e); }, encodeEntry);
const mergeTitles = (local: ExternalTitle[], base: ExternalTitle[], server: unknown[]) =>
  merge<ExternalTitle, unknown>(local, base, server, titleId, (x) => { const t = externalTitle(x); return t && titleId(t); }, slim);

export class AccountStorage {
  myList: MyListEntry[] = [];
  notForMe: ExternalTitle[] = [];
  seenElsewhere: ExternalTitle[] = [];
  tmdbKey = "";
  /** The iPhone's settings JSON (shared keys are read from and written into it). */
  phoneSettings: Record<string, unknown> | null = null;
  /** This app's own settings (null until loaded or if none saved yet). */
  windowsSettings: Record<string, unknown> | null = null;
  loaded = false;
  /** Your lists and settings were read for the first time (also when that only worked later on). */
  onFirstLoad: (() => void) | null = null;
  /** The lists as last read from or saved to the server: what changed here since is worked out against them. */
  private base = { mylist: [] as MyListEntry[], notforme: [] as ExternalTitle[], seenelsewhere: [] as ExternalTitle[] };
  private queue: Promise<void> = Promise.resolve();
  private api: Jellyfin;
  constructor(api: Jellyfin) { this.api = api; }

  private read(client = STORAGE_CLIENT) {
    return this.api.get<DisplayPreferencesDto>(`/DisplayPreferences/${STORAGE_ID}`, { userId: this.api.userId, client });
  }

  private apply(custom: Record<string, string | null>) {
    // A change made here that isn't saved yet goes on top of what the server has.
    const list = entriesOf(custom.mylist);
    this.myList = mergeEntries(this.myList, this.base.mylist, list).map(myListEntry).filter((e): e is MyListEntry => !!e);
    this.base.mylist = list;
    // Older iPhone builds kept For You picks in "wishlist": they belong on My List.
    for (const t of titlesOf(custom.wishlist)) if (!this.hasTitle(t)) this.myList.push(listEntryForTitle(t));
    const out = titlesOf(custom.notforme), seen = titlesOf(custom.seenelsewhere);
    this.notForMe = mergeTitles(this.notForMe, this.base.notforme, out) as ExternalTitle[];
    this.seenElsewhere = mergeTitles(this.seenElsewhere, this.base.seenelsewhere, seen) as ExternalTitle[];
    this.base.notforme = out;
    this.base.seenelsewhere = seen;
    this.tmdbKey = (custom.tmdbkey ?? "").trim();
    const phone = parse(custom.settings);
    this.phoneSettings = phone && typeof phone === "object" && !Array.isArray(phone) ? (phone as Record<string, unknown>) : null;
    const win = parse(custom.windowssettings);
    this.windowsSettings = win && typeof win === "object" && !Array.isArray(win) ? (win as Record<string, unknown>) : null;
  }

  async load() {
    // In line with the saves: an answer from before a save must not put the old lists back.
    const job = this.queue.catch(() => {}).then(async () => this.apply((await this.read())?.CustomPrefs ?? {}));
    this.queue = job;
    await job;
    // Changes a failed save left behind (and picks from the old "wishlist"): saved now.
    const listIds = (l: MyListEntry[]) => l.map(entryId).sort().join(), titleIds = (l: ExternalTitle[]) => l.map(titleId).sort().join();
    if (listIds(this.myList) !== listIds(this.base.mylist)) void this.saveMyList().catch(() => {});
    if (titleIds(this.notForMe) !== titleIds(this.base.notforme)) void this.saveTitles("notforme").catch(() => {});
    if (titleIds(this.seenElsewhere) !== titleIds(this.base.seenelsewhere)) void this.saveTitles("seenelsewhere").catch(() => {});
    if (this.loaded) return;
    await this.migrateOldWindowsLists().catch(() => {});
    this.loaded = true;
    this.onFirstLoad?.();
  }

  /** Read-modify-write of only the keys this change touches (queued, one at a time). Without a fresh
   *  read nothing is written: Jellyfin replaces the whole record, so everything else in it would go. */
  private save(change: (custom: Record<string, string | null>) => void, saved?: () => void): Promise<void> {
    const job = this.queue.catch(() => {}).then(async () => {
      const prefs = await this.read();
      if (!prefs || typeof prefs !== "object") throw new Error("The server didn't send your lists.");
      const custom: Record<string, string | null> = { ...(prefs.CustomPrefs ?? {}) };
      change(custom);
      const body: DisplayPreferencesDto = {
        ...prefs,
        Id: (prefs.Id as string) ?? STORAGE_ID,
        Client: STORAGE_CLIENT,
        SortBy: (prefs.SortBy as string) ?? "SortName",
        SortOrder: (prefs.SortOrder as string) ?? "Ascending",
        ScrollDirection: (prefs.ScrollDirection as string) ?? "Horizontal",
        ShowBackdrop: (prefs.ShowBackdrop as boolean) ?? true,
        ShowSidebar: (prefs.ShowSidebar as boolean) ?? false,
        RememberIndexing: (prefs.RememberIndexing as boolean) ?? false,
        RememberSorting: (prefs.RememberSorting as boolean) ?? false,
        PrimaryImageWidth: (prefs.PrimaryImageWidth as number) ?? 0,
        PrimaryImageHeight: (prefs.PrimaryImageHeight as number) ?? 0,
        CustomPrefs: custom,
      };
      await this.api.post(`/DisplayPreferences/${STORAGE_ID}`, body, { userId: this.api.userId, client: STORAGE_CLIENT });
      saved?.();
    });
    this.queue = job;
    return job;
  }

  // The iPhone keeps at most 1000 My List entries and 1500 titles per list.
  private async saveMyList() {
    let sent: MyListEntry[] = [], saved: MyListEntry[] = [];
    await this.save((c) => {
      sent = this.myList;
      const all = mergeEntries(sent, this.base.mylist, listOf(c.mylist)).slice(0, 1000);
      c.mylist = JSON.stringify(all);
      if (c.wishlist && c.wishlist !== "[]") c.wishlist = "[]";
      saved = all.map(myListEntry).filter((e): e is MyListEntry => !!e);
    }, () => {
      // What's saved shows here too (other devices' additions), with anything changed here meanwhile on top.
      this.base.mylist = saved;
      this.myList = merge<MyListEntry, MyListEntry>(this.myList, sent, saved, entryId, entryId, (x) => x);
    });
  }
  private async saveTitles(list: ExternalListName) {
    const get = () => (list === "notforme" ? this.notForMe : this.seenElsewhere);
    let sent: ExternalTitle[] = [], saved: ExternalTitle[] = [];
    await this.save((c) => {
      sent = get();
      const all = mergeTitles(sent, this.base[list], listOf(c[list])).slice(0, 1500);
      c[list] = JSON.stringify(all);
      saved = all.map(externalTitle).filter((t): t is ExternalTitle => !!t);
    }, () => {
      this.base[list] = saved;
      const now = merge<ExternalTitle, ExternalTitle>(get(), sent, saved, titleId, titleId, (x) => x);
      if (list === "notforme") this.notForMe = now; else this.seenElsewhere = now;
    });
  }

  // MARK: My List

  /** Episodes and seasons go on My List as their show (like the iPhone). */
  static listId(item: { Id: string; Type?: string; SeriesId?: string | null }) {
    return item.Type === "Episode" || item.Type === "Season" ? (item.SeriesId ?? item.Id) : item.Id;
  }
  hasServer(id: string) { return this.myList.some((e) => e.serverId === id); }
  hasTitle(t: ExternalTitle) { const id = titleId(t); return this.myList.some((e) => e.external && titleId(e.external) === id); }

  async toggleServer(item: { Id: string; Type?: string; SeriesId?: string | null; Name?: string | null; SeriesName?: string | null }) {
    const id = AccountStorage.listId(item);
    if (this.hasServer(id)) this.myList = this.myList.filter((e) => e.serverId !== id);
    else this.myList = [listEntryForServer(id, item.Type === "Episode" || item.Type === "Season" ? item.SeriesName ?? item.Name : item.Name), ...this.myList];
    await this.saveMyList();
  }

  async toggleTitle(t: ExternalTitle) {
    const id = titleId(t);
    if (this.hasTitle(t)) {
      this.myList = this.myList.filter((e) => !(e.external && titleId(e.external) === id));
      await this.saveMyList();
      return;
    }
    this.myList = [listEntryForTitle(t), ...this.myList];
    const wasOut = this.notForMe.some((x) => titleId(x) === id), wasSeen = this.seenElsewhere.some((x) => titleId(x) === id);
    this.notForMe = this.notForMe.filter((x) => titleId(x) !== id);
    this.seenElsewhere = this.seenElsewhere.filter((x) => titleId(x) !== id);
    if (wasOut) await this.saveTitles("notforme");
    if (wasSeen) await this.saveTitles("seenelsewhere");
    await this.saveMyList();
  }

  async removeEntries(ids: Set<string>, key: (e: MyListEntry) => string) {
    const before = this.myList.length;
    this.myList = this.myList.filter((e) => !ids.has(key(e)));
    if (this.myList.length !== before) await this.saveMyList();
  }

  // MARK: Not for me / Already seen (titles you don't have)

  isHidden(t: ExternalTitle) {
    const id = titleId(t);
    return this.hasTitle(t) || this.notForMe.some((x) => titleId(x) === id) || this.seenElsewhere.some((x) => titleId(x) === id);
  }
  /** Every title For You never shows: on My List, Not for me or Already seen. */
  hiddenIds(): Set<string> {
    return new Set([...this.myList.flatMap((e) => (e.external ? [titleId(e.external)] : [])), ...this.notForMe.map(titleId), ...this.seenElsewhere.map(titleId)]);
  }

  async markNotForMe(t: ExternalTitle, on = true) {
    const id = titleId(t);
    this.notForMe = this.notForMe.filter((x) => titleId(x) !== id);
    if (on) {
      this.notForMe = [slim(t), ...this.notForMe];
      if (this.hasTitle(t)) { this.myList = this.myList.filter((e) => !(e.external && titleId(e.external) === id)); await this.saveMyList(); }
    }
    await this.saveTitles("notforme");
  }

  async markSeen(t: ExternalTitle, on = true) {
    const id = titleId(t);
    this.seenElsewhere = this.seenElsewhere.filter((x) => titleId(x) !== id);
    if (on) {
      this.seenElsewhere = [slim(t), ...this.seenElsewhere];
      if (this.hasTitle(t)) { this.myList = this.myList.filter((e) => !(e.external && titleId(e.external) === id)); await this.saveMyList(); }
    }
    await this.saveTitles("seenelsewhere");
  }

  async clear(list: ExternalListName) {
    if (list === "notforme") this.notForMe = []; else this.seenElsewhere = [];
    await this.saveTitles(list);
  }

  // MARK: TMDB key and settings

  async saveTmdbKey(key: string) { this.tmdbKey = key.trim(); const k = this.tmdbKey; await this.save((c) => { c.tmdbkey = k; }); }

  /** Saves this app's settings and the shared ones into the iPhone's settings (keeping its others). */
  async saveSettings(windows: Record<string, unknown>, shared: Record<string, unknown>) {
    this.windowsSettings = windows;
    await this.save((c) => {
      c.windowssettings = JSON.stringify(windows);
      const phone = parse(c.settings);
      const merged = { ...(phone && typeof phone === "object" && !Array.isArray(phone) ? (phone as Record<string, unknown>) : {}), ...shared };
      c.settings = JSON.stringify(merged);
      this.phoneSettings = merged;
    });
  }

  // MARK: Moving the first Windows builds' lists over (once)

  private async migrateOldWindowsLists() {
    const old = await this.read(OLD_CLIENT).catch(() => null);
    const c = old?.CustomPrefs;
    if (!c || c.movedToShared === "1") return;
    type OldEntry = { id: string; title?: string; poster?: string | null; year?: number | null; genres?: string[]; overview?: string };
    const oldList = (k: string) => (Array.isArray(parse(c[k])) ? (parse(c[k]) as OldEntry[]).filter((e) => typeof e?.id === "string") : []);
    const toTitle = (e: OldEntry): ExternalTitle | null => {
      const m = /^tmdb:(tv|movie):(\d+)$/.exec(e.id);
      if (!m) return null;
      return externalTitle({
        source: m[1] === "tv" ? "tmdbTV" : "tmdbMovie", sourceId: Number(m[2]), title: e.title ?? "Untitled", overview: e.overview ?? "",
        genres: e.genres ?? [], tags: [], isAdult: false, year: e.year ?? undefined,
        posterURL: e.poster ? `https://image.tmdb.org/t/p/w500${e.poster}` : undefined,
      });
    };
    let changedList = false, changedOut = false, changedSeen = false;
    for (const e of oldList("watchLater")) {
      const t = toTitle(e);
      if (t) { if (!this.hasTitle(t)) { this.myList.push(listEntryForTitle(t)); changedList = true; } }
      else if (!this.hasServer(e.id)) { this.myList.push(listEntryForServer(e.id, e.title)); changedList = true; }
    }
    for (const e of oldList("notForMe")) { const t = toTitle(e); if (t && !this.notForMe.some((x) => titleId(x) === titleId(t))) { this.notForMe.push(t); changedOut = true; } }
    for (const e of oldList("seen")) { const t = toTitle(e); if (t && !this.seenElsewhere.some((x) => titleId(x) === titleId(t))) { this.seenElsewhere.push(t); changedSeen = true; } }
    const oldSettings = parse(c.settings) as Record<string, unknown> | null;
    if (oldSettings && typeof oldSettings === "object") {
      if (!this.tmdbKey && typeof oldSettings.tmdbKey === "string" && oldSettings.tmdbKey.trim()) await this.saveTmdbKey(oldSettings.tmdbKey);
      if (!this.windowsSettings) { this.windowsSettings = oldSettings; await this.save((cc) => { cc.windowssettings = JSON.stringify(oldSettings); }); }
    }
    if (changedList) await this.saveMyList();
    if (changedOut) await this.saveTitles("notforme");
    if (changedSeen) await this.saveTitles("seenelsewhere");
    // Mark the old record as moved (its contents stay, as a backup).
    await this.api.post(`/DisplayPreferences/${STORAGE_ID}`, { ...old, Client: OLD_CLIENT, CustomPrefs: { ...c, movedToShared: "1" } }, { userId: this.api.userId, client: OLD_CLIENT });
  }
}

/** "Not for me" for a title on your server: thumbs-down on the server (Undo clears it). */
export function setNotForMe(api: Jellyfin, id: string, on: boolean) {
  return api.setLikes(id, on ? false : null);
}
