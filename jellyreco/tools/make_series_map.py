#!/usr/bin/env python3
"""The built-in copy of which AniList entries are seasons of one show, used until the app has fetched the
current list itself (series.ts / AnimeSeries.swift build the same text from the same list).
python3 tools/make_series_map.py <output.ts | output.swift> [downloaded list]
Text: "series:anilist,anilist,-anilist;…": series = the show's IMDb id, else its TVDB (v) or TMDB (m) id;
minus = one of the series' specials (season 0)."""
import json, re, sys, time, urllib.request
URL = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json"
out = sys.argv[1]
data = json.load(open(sys.argv[2]) if len(sys.argv) > 2 else urllib.request.urlopen(URL, timeout=120))
rows, seen, by_tvdb, by_tmdb = [], set(), {}, {}
for e in data:
    a, t, s = e.get("anilist_id"), e.get("themoviedb_id"), e.get("season") or {}
    tmdb = t.get("tv") if isinstance(t, dict) else None
    tvdb = e.get("tvdb_id")
    if not isinstance(a, int) or a in seen or e.get("type") == "MOVIE" or not (tvdb or tmdb): continue
    seen.add(a)
    imdb = next((i for i in e.get("imdb_id") or [] if re.fullmatch(r"tt\d+", i)), None)
    special = (s.get("tvdb") if tvdb else s.get("tmdb")) == 0
    rows.append((a, imdb, tvdb, tmdb, special))
    if imdb and not special and e.get("type") in ("TV", "ONA"):
        if tvdb: by_tvdb.setdefault(tvdb, imdb)
        if tmdb: by_tmdb.setdefault(tmdb, imdb)
series = {}
for a, imdb, tvdb, tmdb, special in rows:
    shared = by_tvdb.get(tvdb) or by_tmdb.get(tmdb)
    key = (shared or imdb if special else imdb or shared) or (f"v{tvdb}" if tvdb else f"m{tmdb}")
    series.setdefault(key, []).append(-a if special else a)
assert len(seen) > 5000, "this isn't the whole list"
text = ";".join(f"{k}:{','.join(map(str, v))}" for k, v in series.items())
note, now = "Made by tools/make_series_map.py from Fribb/anime-lists. Not edited by hand.", int(time.time())
if out.endswith(".ts"): body = f"// {note}\nexport const BUILT_IN_AT = {now};\nexport const BUILT_IN_SERIES = \"{text}\";\n"
else: body = f"// {note}\nenum AnimeSeriesData {{\n    static let at: Double = {now}\n    static let text = \"{text}\"\n}}\n"
open(out, "w").write(body)
print(len(seen), "entries,", len(series), "series,", len(body) // 1024, "KB")
