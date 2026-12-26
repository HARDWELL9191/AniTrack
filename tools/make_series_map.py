#!/usr/bin/env python3
"""The built-in copy of which AniList entries are seasons of one show, used until the app has fetched the
current list itself (series.ts / AnimeSeries.swift build the same text from the same list).
python3 tools/make_series_map.py <output.ts | output.swift> [downloaded list]
Text: "series:anilist,anilist,-anilist;…", first season first: series = the show's IMDb id, else its TVDB (v)
or TMDB (m) id, then its other ids ("tt1|v2|m3"); minus = one of the series' specials (season 0).
Movies: "Mtt1|n2:anilist" (n = TMDB movie id)."""
import json, re, sys, time, urllib.request
URL = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json"
out = sys.argv[1]
data = json.load(open(sys.argv[2]) if len(sys.argv) > 2 else urllib.request.urlopen(URL, timeout=120))
rows, seen, by_tvdb, by_tmdb, movies = [], set(), {}, {}, []
for e in data:
    a, t, s, o = e.get("anilist_id"), e.get("themoviedb_id"), e.get("season") or {}, e.get("episode_offset") or {}
    tmdb = t.get("tv") if isinstance(t, dict) else None
    tvdb = e.get("tvdb_id")
    if not isinstance(a, int) or a in seen: continue
    imdb = next((i for i in e.get("imdb_id") or [] if re.fullmatch(r"tt\d+", i)), None)
    if e.get("type") == "MOVIE":
        films = [m for m in (t.get("movie") if isinstance(t, dict) else None) or [] if isinstance(m, int)]
        if imdb or films: seen.add(a); movies.append((a, imdb, films))
        continue
    if not (tvdb or tmdb): continue
    seen.add(a)
    season, offset = (s.get("tvdb"), o.get("tvdb")) if tvdb else (s.get("tmdb"), o.get("tmdb"))
    series_type = e.get("type") in ("TV", "ONA")
    rows.append((a, imdb, tvdb, tmdb, season == 0, (0 if series_type else 1, season if isinstance(season, int) else 999, offset or 0)))
    if imdb and season != 0 and series_type:
        if tvdb: by_tvdb.setdefault(tvdb, imdb)
        if tmdb: by_tmdb.setdefault(tmdb, imdb)
series, names = {}, {}
for a, imdb, tvdb, tmdb, special, order in rows:
    shared = by_tvdb.get(tvdb) or by_tmdb.get(tmdb)
    key = (shared or imdb if special else imdb or shared) or (f"v{tvdb}" if tvdb else f"m{tmdb}")
    series.setdefault(key, []).append((order, -a if special else a))
    if not special:
        for n in ([f"v{tvdb}"] if tvdb else []) + ([f"m{tmdb}"] if tmdb else []):
            if n != key and n not in names.setdefault(key, []): names[key].append(n)
assert len(seen) > 5000, "this isn't the whole list"
text = ";".join(f"{'|'.join([k] + names.get(k, []))}:{','.join(str(a) for _, a in sorted(v, key=lambda x: x[0]))}" for k, v in series.items())
text += "".join(f";M{'|'.join(([imdb] if imdb else []) + [f'n{m}' for m in films])}:{a}" for a, imdb, films in movies)
note, now = "Made by tools/make_series_map.py from Fribb/anime-lists. Not edited by hand.", int(time.time())
if out.endswith(".ts"): body = f"// {note}\nexport const BUILT_IN_AT = {now};\nexport const BUILT_IN_SERIES = \"{text}\";\n"
else: body = f"// {note}\nenum AnimeSeriesData {{\n    static let at: Double = {now}\n    static let text = \"{text}\"\n}}\n"
open(out, "w").write(body)
print(len(seen), "entries,", len(series), "series,", len(body) // 1024, "KB")
