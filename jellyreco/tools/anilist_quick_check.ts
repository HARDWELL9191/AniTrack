// Adding shows quickly in For You, against a pretend AniList with the real one's limit: 30 requests a minute,
// then a minute of "too many requests" (docs.anilist.co/guide/rate-limiting), and a connection that drops.
// Time runs 40 times faster here.
// npx vite build --ssr tools/anilist_quick_check.ts --outDir <dir> && node <dir>/anilist_quick_check.js
import { type Media, setAniListFetch } from "../src/core/anilist";
import { Queries } from "../src/core/anilistQueries";
import { type AniListHost, AniListService } from "../src/core/anilistService";
import { setSeriesFetch } from "../src/core/series";

const kept = new Map<string, string>();
(globalThis as any).localStorage = { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v), removeItem: (k: string) => void kept.delete(k), key: (i: number) => [...kept.keys()][i] ?? null, get length() { return kept.size; } };
const SPEED = 40, wait = setTimeout, begun = Date.now(), clock = Date.now.bind(Date);
(globalThis as any).setTimeout = (f: () => void, ms?: number) => wait(f, (ms ?? 0) / SPEED);
Date.now = () => begun + (clock() - begun) * SPEED;
const pause = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

let failed = 0;
const check = (ok: boolean, what: string) => { console.log(ok ? "ok  " : "FAIL", what); if (!ok) { failed++; console.log(`::error::quick adding: ${what}`); } };

// Every show has three seasons: id, id + 1, id + 2.
const title = (id: number) => `Show ${String.fromCharCode(65 + Math.floor(id / 10) % 26)}${String.fromCharCode(97 + Math.floor(id / 260) % 26)}${Math.floor(id / 10)}x${id % 10 > 1 ? ` Season ${id % 10}` : ""}`;
const media = (id: number): Media => {
  const n = id % 10, edge = (relationType: string, to: number) => ({ relationType, node: { id: to, type: "ANIME", format: "TV", episodes: 12, title: { romaji: title(to), english: title(to) } } });
  return { id, title: { romaji: title(id), english: title(id), native: title(id) }, format: "TV", episodes: 12, status: "FINISHED", type: "ANIME", averageScore: 80, popularity: 9000, genres: ["Drama"], tags: [], synonyms: [],
    relations: { edges: [...(n > 1 ? [edge("PREQUEL", id - 1)] : []), ...(n < 3 ? [edge("SEQUEL", id + 1)] : [])] } } as unknown as Media;
};

interface Row { id: number; mediaId: number; status: string; score: number; progress: number }
const rows: Row[] = [];
let nextId = 100, sent: number[] = [], locked = 0, refused = 0, saves = 0;
let drop: (query: string) => "before" | "after" | null = () => null;
const answer = (q: string, v: any): any => {
  const entry = (r: Row) => ({ ...r, updatedAt: 1, createdAt: 1, media: media(r.mediaId) });
  if (q === Queries.viewer) return { Viewer: { id: 7, name: "tester" } };
  if (q === Queries.listCollection) return { MediaListCollection: { lists: [{ name: "All", isCustomList: false, entries: rows.map(entry) }] } };
  if (q === Queries.mediaByIds) return { Page: { media: v.ids.map(media) } };
  if (q === Queries.seedRecommendations) return { Page: { media: v.ids.map((id: number) => ({ id, recommendations: { nodes: [0, 1, 2].map((k) => ({ rating: 50 - k, mediaRecommendation: media((id - 1) * 10 + 5000 * v.recsPage + k * 10 + 1) })) } })) } };
  if (q === Queries.saveEntry) {
    saves++;
    let r = rows.find((x) => x.mediaId === v.mediaId);
    if (!r) rows.push(r = { id: nextId++, mediaId: v.mediaId, status: "PLANNING", score: 0, progress: 0 });
    if (v.status) r.status = v.status;
    return { SaveMediaListEntry: entry(r) };
  }
  return { Page: { media: [] } };
};
setSeriesFetch(async () => { throw new Error("offline"); });
setAniListFetch(async (_, init) => {
  const { query, variables } = JSON.parse(String(init?.body));
  await pause(250);
  const now = Date.now();
  if (now < locked || (sent = sent.filter((t) => now - t < 60_000)).length >= 30) {
    if (now >= locked) locked = now + 60_000;
    refused++;
    return new Response(JSON.stringify({ data: null, errors: [{ message: "Too Many Requests.", status: 429 }] }), { status: 429, headers: { "Retry-After": String(Math.ceil((locked - now) / 1000)) } });
  }
  sent.push(now);
  const how = drop(query);
  if (how === "before") throw new Error("The network connection was lost.");
  const data = answer(query, variables);
  if (how === "after") throw new Error("The network connection was lost.");
  return new Response(JSON.stringify({ data }), { status: 200 });
});

const notes: string[] = [];
const host: AniListHost = {
  notify() {}, toast: (t) => void notes.push(t), accountKey: () => "s|u", token: () => "token", saveToken: async () => {},
  settings: () => ({ hideChinese: false, includeUnreleased: true, titleLanguage: "english", useAI: false }), owned: () => [], ensureLibrary: async () => {}, taste: () => [], listRefreshed() {},
};
for (let i = 1; i <= 30; i++) rows.push({ id: nextId++, mediaId: i * 10 + 1, status: "COMPLETED", score: 90, progress: 12 });
const s = new AniListService(host);
s.syncAccount(); await s.loadAccount();
await s.generate("shows", null);
console.log(`     For You is built: ${s.picks("shows", null).length} picks, ${sent.length} requests`);
await pause(70_000);

// Eight adds, a new one every three seconds, whether or not the last one is through.
const took: number[] = [], added: number[] = [], done: Promise<void>[] = [];
let gone = true;
for (let i = 0; i < 8; i++) {
  const pick = s.picks("shows", null).find((p) => !added.includes(p.media.id))!;
  added.push(pick.media.id);
  const at = Date.now();
  done.push(s.handlePick(pick.media.id, () => s.planToWatch(pick.media)).then((ok) => { took.push(ok ? (Date.now() - at) / 1000 : 999); }));
  if (s.picks("shows", null).some((p) => p.media.id === pick.media.id)) gone = false;
  void s.loadMore("shows", null);
  await pause(3000);
}
await Promise.all(done);
console.log(`     seconds until each was saved: ${took.map((t) => t.toFixed(1)).join(", ")}; "too many requests": ${refused}`);
check(gone, "a pick you add makes room for the next one at once");
check(Math.max(...took) < 5, "every show you add quickly is saved right away");
for (let i = 0; i < 400 && added.some((id) => ![0, 1, 2].every((n) => rows.some((r) => r.mediaId === id + n))); i++) await pause(1000);
check(added.every((id) => [0, 1, 2].every((n) => rows.some((r) => r.mediaId === id + n && r.status === "PLANNING"))), "and all their seasons follow");
check(refused === 0, `AniList never had to say "too many requests" (${refused})`);
check(!notes.length, `no error (${notes.join(" | ")})`);

await pause(70_000);
for (const how of ["before", "after"] as const) {
  const pick = s.picks("shows", null)[0].media;
  let left = 1;
  drop = (q) => (q === Queries.saveEntry && left-- > 0 ? how : null);
  const ok = await s.planToWatch(pick);
  check(ok && rows.filter((r) => r.mediaId === pick.id).length === 1, `the connection drops ${how} AniList saved it: tried again, on the list once (${ok ? "saved" : notes.at(-1)})`);
  drop = () => null;
  await pause(30_000);
}
const pick = s.picks("shows", null)[0].media, place = () => s.picks("shows", null).findIndex((p) => p.media.id === pick.id);
drop = (q) => (q === Queries.saveEntry ? "before" : null);
const saving = s.handlePick(pick.id, () => s.planToWatch(pick));
check(place() === -1, "no connection: the pick goes");
check(!(await saving) && place() === 0 && notes.length === 1 && notes[0].includes(title(pick.id)), `and is back in its place, with the reason (${notes.join(" | ")})`);
console.log(failed ? `\n${failed} FAILED` : "\nall fine");
process.exit(failed ? 1 : 0);
