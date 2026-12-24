import json, urllib.request, urllib.error, time
def get(u):
    r = urllib.request.Request(u, headers={"Accept": "application/json", "User-Agent": "Mozilla/5.0 JellyReco-check"})
    for _ in range(3):
        try:
            with urllib.request.urlopen(r, timeout=20) as x: return x.status, json.loads(x.read())
        except urllib.error.HTTPError as e:
            if e.code == 429: time.sleep(5); continue
            return e.code, e.read()[:120].decode("utf8", "replace")
        except Exception as e: return "ERR", str(e)
    return 429, ""
T = "types=op&types=ed&types=mixed-op&types=mixed-ed&types=recap"
def q(name, mal, ep, ln):
    s, b = get(f"https://api.aniskip.com/v2/skip-times/{mal}/{ep}?{T}&episodeLength={ln}")
    n = [f"{r['skipType']} {r['interval']['startTime']:.0f}-{r['interval']['endTime']:.0f} (len {r['episodeLength']:.0f})" for r in b.get("results", [])] if isinstance(b, dict) else b
    print(f"PROBE {name} mal={mal} ep={ep} len={ln}: {s} {n}"); time.sleep(0.6)
for ln in (0, 1420, 1440, 1475, 1500, 1770): q("ReZERO S2P2", 42203, 1, ln)
for ep in range(2, 13): q("ReZERO S2P2", 42203, ep, 0)
q("ReZERO S2P1", 39587, 1, 0); q("ReZERO S1", 31240, 2, 0)
q("Frieren", 52991, 1, 0); q("Frieren", 52991, 1, 1510.102); q("Frieren", 52991, 2, 0)
rows = get("https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json")[1]
for r in rows:
    if r.get("tvdb_id") == 305089 or r.get("mal_id") in (42203, 39587): print("PROBE LIST", json.dumps({k: r.get(k) for k in ("type", "mal_id", "tvdb_id", "season", "episode_offset")}))
