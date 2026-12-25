// Which AniList entries are seasons of one show, by the show's IMDb id (else TVDB, TMDB), from the open anime
// ID list (Fribb/anime-lists). A sequel has its own id, so it's another show. The list is checked online with
// every refresh of your AniList list and downloaded only when it changed; the built-in copy is for offline.
// The same logic as the iPhone apps' AnimeSeries.swift.
import { BUILT_IN_AT, BUILT_IN_SERIES } from "./animeSeries.ts";

type FetchFn = (url: string, init?: RequestInit) => Promise<Response>;
let fetchImpl: FetchFn = (url, init) => fetch(url, init);
export const setSeriesFetch = (f: FetchFn) => (fetchImpl = f);

const LIST = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json";
const KEY = "anime-series.v1";
const CHECK_EVERY = 60 * 60_000;

interface Saved { at: number; etag: string; text: string }
interface Series { series: string; special: boolean }
let map: Map<number, Series> | null = null;
let saved: Saved | null = null;
let lastCheck = 0;
let checking: Promise<boolean> | null = null;

function parse(text: string): Map<number, Series> {
  const m = new Map<number, Series>();
  for (const part of text.split(";")) {
    const [series, ids] = part.split(":");
    for (const x of ids?.split(",") ?? []) m.set(Math.abs(Number(x)), { series, special: x[0] === "-" });
  }
  return m;
}

/** The list as "series:anilist,-anilist;…" (minus: one of the series' specials); null when it isn't the list. */
export function buildSeries(list: unknown): string | null {
  if (!Array.isArray(list)) return null;
  const id = (v: unknown) => (typeof v === "number" && Number.isSafeInteger(v) && v > 0 ? v : 0);
  const rows: { a: number; imdb: string; tvdb: number; tmdb: number; special: boolean }[] = [];
  const seen = new Set<number>(), byTvdb = new Map<number, string>(), byTmdb = new Map<number, string>();
  for (const e of list) {
    if (!e || typeof e !== "object") continue;
    const a = id(e.anilist_id), tvdb = id(e.tvdb_id), tmdb = id(e.themoviedb_id?.tv);
    if (!a || seen.has(a) || e.type === "MOVIE" || !(tvdb || tmdb)) continue;
    seen.add(a);
    const imdb = (Array.isArray(e.imdb_id) ? e.imdb_id : []).find((x: unknown) => typeof x === "string" && /^tt\d+$/.test(x)) ?? "";
    const special = (tvdb ? e.season?.tvdb : e.season?.tmdb) === 0;
    rows.push({ a, imdb, tvdb, tmdb, special });
    if (imdb && !special && (e.type === "TV" || e.type === "ONA")) {
      if (tvdb && !byTvdb.has(tvdb)) byTvdb.set(tvdb, imdb);
      if (tmdb && !byTmdb.has(tmdb)) byTmdb.set(tmdb, imdb);
    }
  }
  if (rows.length < 5000) return null;
  const series = new Map<string, number[]>();
  for (const r of rows) {
    const shared = byTvdb.get(r.tvdb) || byTmdb.get(r.tmdb) || "";
    const key = (r.special ? shared || r.imdb : r.imdb || shared) || (r.tvdb ? `v${r.tvdb}` : `m${r.tmdb}`);
    const ids = series.get(key);
    if (ids) ids.push(r.special ? -r.a : r.a); else series.set(key, [r.special ? -r.a : r.a]);
  }
  return [...series].map(([k, v]) => `${k}:${v.join(",")}`).join(";");
}

function load(): Map<number, Series> {
  if (map) return map;
  try {
    const s = JSON.parse(localStorage.getItem(KEY) ?? "null") as Saved | null;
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
      try { localStorage.setItem(KEY, JSON.stringify(saved)); } catch { /* full: fetched again next time */ }
      return changed;
    } catch { return false; /* offline: what's there stays */ } finally { clearTimeout(timer); checking = null; }
  })();
  return checking;
}
