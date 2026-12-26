// Which AniList entries are seasons of one show, by the show's IMDb id (else TVDB, TMDB), from the open anime
// ID list (Fribb/anime-lists). A sequel has its own id, so it's another show. The list is checked online with
// every refresh of your AniList list and downloaded only when it changed; the built-in copy is for offline.
// The same logic as the iPhone apps' AnimeSeries.swift.
import { BUILT_IN_AT, BUILT_IN_SERIES } from "./animeSeries.ts";

type FetchFn = (url: string, init?: RequestInit) => Promise<Response>;
let fetchImpl: FetchFn = (url, init) => fetch(url, init);
export const setSeriesFetch = (f: FetchFn) => (fetchImpl = f);

const LIST = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json";
export const SERIES_KEY = "anime-series.v2";
const CHECK_EVERY = 60 * 60_000;

interface Saved { at: number; etag: string; text: string }
interface Series { series: string; special: boolean }
let map: Map<number, Series> | null = null;
/** Server ids → AniList ids: "tt…", "v" + TVDB, "m" + TMDB show; movies "Mtt…", "Mn" + TMDB movie. */
let names = new Map<string, number[]>();
let saved: Saved | null = null;
let lastCheck = 0;
let checking: Promise<boolean> | null = null;

function parse(text: string): Map<number, Series> {
  const m = new Map<number, Series>();
  names = new Map();
  const film = new Map<string, number[]>();
  for (const part of text.split(";")) {
    const [head, tail] = part.split(":");
    const ids = (tail ?? "").split(",").map(Number).filter((x) => x);
    if (head[0] === "M") {
      for (const n of head.slice(1).split("|")) film.set(`M${n}`, [...(film.get(`M${n}`) ?? []), ...ids]);
      continue;
    }
    const keys = head.split("|");
    for (const id of ids) m.set(Math.abs(id), { series: keys[0], special: id < 0 });
    const regular = ids.filter((id) => id > 0);
    if (regular.length) for (const n of keys) if (!names.has(n)) names.set(n, regular);
  }
  // An id shared by several films names none of them.
  for (const [n, ids] of film) if (ids.length === 1) names.set(n, ids);
  return m;
}

/** The AniList entries of a server title by its IMDb / TVDB / TMDB ids: a show's seasons (first season
 *  first, no specials), or the one movie. Empty when it isn't anime or isn't in the list. */
export function anilistIdsOf(item: { Type?: string | null; ProviderIds?: Record<string, string | null | undefined> | null }): number[] {
  load();
  const id = (name: string) => { for (const [k, v] of Object.entries(item.ProviderIds ?? {})) if (k.toLowerCase() === name && v) return v.trim(); return ""; };
  const movie = item.Type === "Movie";
  if (!movie && item.Type !== "Series") return [];
  const keys = movie ? [`M${id("imdb")}`, `Mn${id("tmdb")}`] : [id("imdb"), `v${id("tvdb")}`, `m${id("tmdb")}`];
  for (const k of keys) { const hit = names.get(k); if (hit) return hit; }
  return [];
}

/** The list as "series:anilist,-anilist;…" (see tools/make_series_map.py); null when it isn't the list. */
export function buildSeries(list: unknown): string | null {
  if (!Array.isArray(list)) return null;
  const id = (v: unknown) => (typeof v === "number" && Number.isSafeInteger(v) && v > 0 ? v : 0);
  const rows: { a: number; imdb: string; tvdb: number; tmdb: number; special: boolean; order: [number, number, number] }[] = [];
  const movies: string[] = [];
  const seen = new Set<number>(), byTvdb = new Map<number, string>(), byTmdb = new Map<number, string>();
  for (const e of list) {
    if (!e || typeof e !== "object") continue;
    const a = id(e.anilist_id), tvdb = id(e.tvdb_id), tmdb = id(e.themoviedb_id?.tv);
    if (!a || seen.has(a)) continue;
    const imdb: string = (Array.isArray(e.imdb_id) ? e.imdb_id : []).find((x: unknown) => typeof x === "string" && /^tt\d+$/.test(x)) ?? "";
    if (e.type === "MOVIE") {
      const films = (Array.isArray(e.themoviedb_id?.movie) ? e.themoviedb_id.movie : []).filter((x: unknown) => id(x)) as number[];
      if (imdb || films.length) { seen.add(a); movies.push(`;M${[...(imdb ? [imdb] : []), ...films.map((m) => `n${m}`)].join("|")}:${a}`); }
      continue;
    }
    if (!(tvdb || tmdb)) continue;
    seen.add(a);
    const season = tvdb ? e.season?.tvdb : e.season?.tmdb, offset = tvdb ? e.episode_offset?.tvdb : e.episode_offset?.tmdb;
    const seriesType = e.type === "TV" || e.type === "ONA";
    rows.push({ a, imdb, tvdb, tmdb, special: season === 0, order: [seriesType ? 0 : 1, Number.isInteger(season) ? season : 999, Number.isInteger(offset) ? offset : 0] });
    if (imdb && season !== 0 && seriesType) {
      if (tvdb && !byTvdb.has(tvdb)) byTvdb.set(tvdb, imdb);
      if (tmdb && !byTmdb.has(tmdb)) byTmdb.set(tmdb, imdb);
    }
  }
  if (rows.length < 5000) return null;
  const series = new Map<string, { ids: { id: number; order: number[] }[]; names: string[] }>();
  for (const r of rows) {
    const shared = byTvdb.get(r.tvdb) || byTmdb.get(r.tmdb) || "";
    const key = (r.special ? shared || r.imdb : r.imdb || shared) || (r.tvdb ? `v${r.tvdb}` : `m${r.tmdb}`);
    let s = series.get(key);
    if (!s) series.set(key, (s = { ids: [], names: [] }));
    s.ids.push({ id: r.special ? -r.a : r.a, order: r.order });
    if (!r.special) for (const n of [r.tvdb ? `v${r.tvdb}` : "", r.tmdb ? `m${r.tmdb}` : ""]) if (n && n !== key && !s.names.includes(n)) s.names.push(n);
  }
  return [...series].map(([k, v]) => `${[k, ...v.names].join("|")}:${v.ids.sort((x, y) => x.order[0] - y.order[0] || x.order[1] - y.order[1] || x.order[2] - y.order[2]).map((x) => x.id).join(",")}`).join(";") + movies.join("");
}

function load(): Map<number, Series> {
  if (map) return map;
  try {
    const s = JSON.parse(localStorage.getItem(SERIES_KEY) ?? "null") as Saved | null;
    // A new app version can bring a newer copy than the one saved last.
    if (s && typeof s.text === "string" && s.text.length > 10_000 && s.at > BUILT_IN_AT) saved = s;
  } catch { /* none saved */ }
  return (map = parse(saved?.text ?? BUILT_IN_SERIES));
}

export const seriesOf = (anilistId: number): Series | undefined => load().get(anilistId);

/** Checks the list online (at most once an hour). True when it changed. */
export function refreshSeries(force = false): Promise<boolean> {
  if (checking) return checking;
  if (!force && Date.now() - lastCheck < CHECK_EVERY) return Promise.resolve(false);
  load();
  checking = (async () => {
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), 30_000);
    try {
      const r = await fetchImpl(LIST, { signal: abort.signal, headers: saved?.etag ? { "If-None-Match": saved.etag } : {} });
      if (r.status === 304) { lastCheck = Date.now(); return false; }
      if (!r.ok) return false;
      const text = buildSeries(await r.json());
      if (!text) return false;
      lastCheck = Date.now();
      const changed = text !== (saved?.text ?? BUILT_IN_SERIES);
      saved = { at: Math.floor(Date.now() / 1000), etag: r.headers.get("ETag") ?? "", text };
      map = parse(text);
      try { localStorage.setItem(SERIES_KEY, JSON.stringify(saved)); } catch { /* full: fetched again next time */ }
      return changed;
    } catch { return false; /* offline: what's there stays */ } finally { clearTimeout(timer); checking = null; }
  })();
  return checking;
}
