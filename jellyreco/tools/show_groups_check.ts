// The lists' "one row per show" (groupSeasons in src/core/anilist.ts) and "Plan to watch adds every season"
// on live AniList data: seasons with their own names are one show, sequels are their own.
// node tools/show_groups_check.ts [wide]
import { AniListClient, groupSeasons, isSeasonMedia, type Media, seasonChain, setAniListStorage } from "../src/core/anilist.ts";
import { refreshSeries, SERIES_KEY } from "../src/core/series.ts";
import { Queries } from "../src/core/anilistQueries.ts";
const memory = new Map<string, string>();
setAniListStorage({ get: (k) => memory.get(k) ?? null, set: (k, v) => void memory.set(k, v) });
const client = new AniListClient();
let failed = false;
const check = (ok: boolean, what: string) => { console.log(ok ? "ok:" : "FAIL:", what); if (!ok) failed = true; };
const name = (m: Media) => m.title.english ?? m.title.romaji;
// Each line is one show; all of them are on one made-up list together.
const shows: Record<string, number[]> = {
  "The Seven Deadly Sins": [20789, 21385, 99539, 108928, 116752],
  "Four Knights of the Apocalypse": [148862, 176292],
  "To Love Ru": [3455, 9181, 13663, 20995],
  "Naruto": [20], "Naruto Shippuden": [1735], "Boruto": [97938],
  "Dragon Ball": [223], "Dragon Ball Z": [813], "Dragon Ball GT": [225], "Dragon Ball Super": [21175],
  "Fairy Tail": [6702, 20626, 99749], "Fairy Tail: 100 Years Quest": [139095],
  "Sword Art Online": [11757, 20594, 100182, 108759, 114308], "Gun Gale Online": [100183, 167141],
  "Mushoku Tensei": [108465, 127720, 146065, 166873, 178789], "KonoSuba": [21202, 21699, 136804, 187924],
};
const ids = Object.values(shows).flat();
const media = (await client.run<{ Page: { media: Media[] } }>(Queries.mediaByIds, { ids, perPage: 50 })).Page.media;
check(media.length === ids.length, `loaded ${media.length} of ${ids.length}`);
const set = (x: number[]) => [...x].sort((a, b) => a - b).join();
// First with the built-in copy (offline), then with the list as it is online now.
for (const source of ["built-in", "online"]) {
  if (source === "online") {
    const store = new Map<string, string>();
    (globalThis as any).localStorage = { getItem: (k: string) => store.get(k) ?? null, setItem: (k: string, v: string) => void store.set(k, v) };
    let status = 0; const real = globalThis.fetch;
    globalThis.fetch = (async (u: any, i: any) => { try { const r = await real(u, i); status = r.status; return r; } catch (e) { status = 0; throw e; } }) as any;
    // The list's website being down for a moment is no fault of the app (it keeps the list it has): three
    // tries, then a warning. Any other answer that can't be used does fail.
    const down = () => status === 0 || status === 429 || status >= 500;
    const refresh = async () => { for (let i = 0; ; i++) { await refreshSeries(true); if (!down() || i === 2) return; await new Promise((r) => setTimeout(r, 20_000)); } };
    await refresh();
    const kept = JSON.parse(store.get(SERIES_KEY) ?? "null");
    if (down()) console.log(`::warning::The season list's website is down (HTTP ${status || "no answer"}): checked with the built-in list only`);
    else {
      check(!!kept?.etag && kept.text.length > 10_000, "the season list was fetched online and saved");
      await refresh();
      if (down()) console.log(`::warning::The season list's website went down during the check (HTTP ${status || "no answer"})`);
      else check(status === 304, `unchanged list isn't downloaded again (HTTP ${status})`);
    }
    globalThis.fetch = real;
  }
  const groups = groupSeasons(media);
  for (const [show, want] of Object.entries(shows)) {
    const g = groups.find((x) => x.some((m) => m.id === want[0])) ?? [];
    check(set(g.map((m) => m.id)) === set(want) && g[0]?.id === want[0], `${source}: ${show}, one row: ${g.map(name).join(" + ")}`);
  }
}
for (const id of [20789, 116752, 148862, 3455, 9181, 1735]) {
  const m = media.find((x) => x.id === id)!;
  const want = Object.values(shows).find((x) => x.includes(id))!;
  const added = (groupSeasons(await seasonChain(m, client)).find((g) => g.some((x) => x.id === id)) ?? []).map((x) => x.id);
  check(set(added) === set(want), `adding ${name(m)} adds its ${want.length} season(s) and no sequel`);
}
if (process.argv[2] === "wide") {
  const all = new Map(media.map((m) => [m.id, m]));
  for (const q of ["Fate", "Gundam", "JoJo", "Monogatari", "Shingeki no Kyojin", "Kimetsu no Yaiba", "Code Geass", "Tokyo Ghoul", "Date A Live", "High School DxD", "Digimon", "Pokemon", "Precure", "Haikyuu", "Danmachi", "Re:Zero", "Bleach", "Inuyasha", "Love Live", "Macross", "Yu-Gi-Oh", "Toaru", "Black Clover", "Tensei Shitara Slime", "Kono Subarashii", "Overlord", "Boku no Hero", "Jujutsu Kaisen", "Spice and Wolf", "Oshi no Ko"])
    try { for (const m of (await client.run<{ Page: { media: Media[] } }>(Queries.browseWithRelations, { page: 1, perPage: 40, search: q, sort: ["SEARCH_MATCH"], formatIn: ["TV", "TV_SHORT", "ONA"] })).Page.media.filter(isSeasonMedia)) all.set(m.id, m); } catch (e) { console.log("couldn't search", q, (e as Error).message); }
  console.log(`\n${all.size} entries, rows with several seasons:`); for (const g of groupSeasons([...all.values()])) if (g.length > 1) console.log(" -", g.map((m) => m.title.romaji).join("  +  "));
}
process.exit(failed ? 1 : 0);
