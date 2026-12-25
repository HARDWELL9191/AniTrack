// The lists' "one row per show" (groupSeasons in src/core/anilist.ts) and "Plan to watch adds every season"
// on live AniList data: The Seven Deadly Sins and To Love Ru are one show each, different shows stay apart.
// node tools/show_groups_check.ts
import { AniListClient, groupSeasons, isSeasonMedia, type Media, seasonChain, setAniListStorage } from "../src/core/anilist.ts";
import { Queries } from "../src/core/anilistQueries.ts";
const memory = new Map<string, string>();
setAniListStorage({ get: (k) => memory.get(k) ?? null, set: (k, v) => void memory.set(k, v) });
const client = new AniListClient();
let failed = false;
const name = (m: Media) => m.title.english ?? m.title.romaji;
const search = async (q: string) => (await client.run<{ Page: { media: Media[] } }>(Queries.browseWithRelations, { page: 1, perPage: 40, search: q, sort: ["SEARCH_MATCH"], formatIn: ["TV", "TV_SHORT", "ONA"] })).Page.media.filter(isSeasonMedia);
const all = new Map<number, Media>();
const one = async (q: string, romaji: string[]) => {
  const found = await search(q); found.forEach((m) => all.set(m.id, m));
  const want = romaji.map((r) => found.find((m) => (m.title.romaji ?? "").toLowerCase() === r.toLowerCase()));
  if (want.some((m) => !m)) { console.log(`FAIL: ${q}: not found:`, romaji.filter((_, i) => !want[i]), "in", found.map((m) => m.title.romaji)); failed = true; return; }
  const groups = groupSeasons(want as Media[]);
  const ok = groups.length === 1 && groups[0][0].id === want[0]!.id;
  console.log(ok ? "ok:" : "FAIL:", `${q} is one row:`, groups.map((g) => g.map(name).join(" + ")).join(" || ")); if (!ok) failed = true;
  for (const m of want as Media[]) {
    const chain = await seasonChain(m, client);
    const show = groupSeasons(chain).find((g) => g.some((x) => x.id === m.id)) ?? [];
    const all = want.every((w) => show.some((x) => x.id === w!.id));
    console.log(all ? "ok:" : "FAIL:", `adding ${name(m)} adds every season (${show.length})`); if (!all) failed = true;
  }
};
await one("Nanatsu no Taizai", ["Nanatsu no Taizai", "Nanatsu no Taizai: Imashime no Fukkatsu", "Nanatsu no Taizai: Kamigami no Gekirin", "Nanatsu no Taizai: Funnu no Shinpan"]);
await one("To LOVE-Ru", ["To LOVE-Ru", "Motto To LOVE-Ru", "To LOVE-Ru Darkness", "To LOVE-Ru Darkness 2nd"]);
if (process.argv[2] === "wide") {
  for (const q of ["Fate", "Gundam", "Dragon Ball", "Naruto", "Boruto", "Mushoku Tensei", "Sword Art Online", "JoJo", "Monogatari", "Shingeki no Kyojin", "Kimetsu no Yaiba", "Code Geass", "Tokyo Ghoul", "Date A Live", "High School DxD", "Fairy Tail", "Digimon", "Pokemon", "Precure", "Haikyuu", "Danmachi", "Re:Zero", "Bleach", "Inuyasha", "Love Live", "Macross", "Yu-Gi-Oh", "Toaru", "Black Clover", "Tensei Shitara Slime"])
    try { for (const m of await search(q)) all.set(m.id, m); } catch (e) { console.log("couldn't search", q, (e as Error).message); }
  const groups = groupSeasons([...all.values()]).filter((g) => g.length > 1);
  console.log(`\n${all.size} entries, rows with several seasons:`); for (const g of groups) console.log(" -", g.map((m) => m.title.romaji).join("  +  "));
}
process.exit(failed ? 1 : 0);
