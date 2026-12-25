#!/usr/bin/env python3
"""Which AniList entries are seasons of one show (a sequel with its own series is another show):
the TVDB series of every entry in the open anime ID list (Fribb/anime-lists), written into the app.
Run again now and then (new shows): python3 tools/make_series_map.py <output.ts | output.swift>
Text: "series:anilist,anilist,-anilist;…"; minus = listed under the series' specials (season 0)."""
import json, sys, urllib.request, collections
URL = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json"
out = sys.argv[1]
data = json.load(open(sys.argv[2]) if len(sys.argv) > 2 else urllib.request.urlopen(URL, timeout=120))
series, seen = collections.defaultdict(list), set()
for e in data:
    a, t = e.get("anilist_id"), e.get("themoviedb_id")
    tmdb = t.get("tv") if isinstance(t, dict) else None
    tvdb = e.get("tvdb_id")
    if not isinstance(a, int) or a in seen or e.get("type") == "MOVIE" or not (tvdb or tmdb): continue
    seen.add(a)
    s = e.get("season") or {}
    season = s.get("tvdb") if tvdb else s.get("tmdb")
    series[str(tvdb) if tvdb else f"9{tmdb:09d}"].append(-a if season == 0 else a)
assert len(seen) > 5000, "this isn't the whole list"
text = ";".join(f"{k}:{','.join(map(str, sorted(v, key=abs)))}" for k, v in sorted(series.items(), key=lambda x: int(x[0])))
note = "Made by tools/make_series_map.py from Fribb/anime-lists (TVDB series of AniList entries). Not edited by hand."
if out.endswith(".ts"): body = f"// {note}\nexport const ANIME_SERIES = \"{text}\";\n"
else: body = f"// {note}\nenum AnimeSeriesData {{\n    static let text = \"{text}\"\n}}\n"
open(out, "w").write(body)
print(len(seen), "entries,", len(series), "series,", len(body) // 1024, "KB")
