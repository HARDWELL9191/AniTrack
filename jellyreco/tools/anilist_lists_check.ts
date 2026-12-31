// "Not for me", Planning and removing from it, against a pretend AniList that keeps a list like the real
// one: a show is one thing: whatever you do counts for all its seasons. Watched and Not for me is on both lists.
// npx vite build --ssr tools/anilist_lists_check.ts --outDir <dir> && node <dir>/anilist_lists_check.js
import { type Media, setAniListFetch } from "../src/core/anilist";
import { Queries } from "../src/core/anilistQueries";
import { type AniListHost, AniListService } from "../src/core/anilistService";
import { setSeriesFetch } from "../src/core/series";

const kept = new Map<string, string>();
(globalThis as any).localStorage = { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v), removeItem: (k: string) => void kept.delete(k), key: (i: number) => [...kept.keys()][i] ?? null, get length() { return kept.size; } };
// The app waits about two seconds between two writes; here it needn't.
const wait = setTimeout;
(globalThis as any).setTimeout = (f: () => void, ms?: number) => wait(f, Math.min(ms ?? 0, 15));
// (The clock keeps up with that, or it would all be one busy minute to the app, which spaces its requests out.)
const begun = Date.now(), clock = Date.now.bind(Date);
Date.now = () => begun + (clock() - begun) * 4000;
const pause = (ms: number) => new Promise((r) => wait(r, ms));

let failed = 0;
const check = (ok: boolean, what: string) => { console.log(ok ? "ok  " : "FAIL", what); if (!ok) { failed++; console.log(`::error::list check: ${what}`); } };

const season = (id: number, title: string, prequel?: number, sequel?: number): Media => ({
  id, title: { romaji: title, english: title, native: title }, format: "TV", episodes: 12, status: "FINISHED", type: "ANIME", genres: ["Drama"], tags: [], synonyms: [],
  relations: { edges: [...(prequel ? [{ relationType: "PREQUEL", node: { id: prequel, type: "ANIME", format: "TV", episodes: 12 } }] : []), ...(sequel ? [{ relationType: "SEQUEL", node: { id: sequel, type: "ANIME", format: "TV", episodes: 12 } }] : [])] },
} as unknown as Media);
const media = new Map([season(1, "Quiet Harbor", undefined, 2), season(2, "Quiet Harbor Season 2", 1, 3), season(3, "Quiet Harbor Season 3", 2), season(10, "Paper Lanterns"), season(11, "Glass Orchard"), { ...season(20, "Night Ferry"), format: "MOVIE", episodes: 1 } as Media].map((m) => [m.id, m]));

interface Row { id: number; mediaId: number; status: string; score: number; progress: number; hidden: boolean; lists: string[] }
let rows: Row[] = [];
let lists = ["Mine"], down = false, slow = 0, nextId = 100;
const put = (mediaId: number, status: string, score = 0, progress = 0) => rows.push({ id: nextId++, mediaId, status, score, progress, hidden: false, lists: [] });
const answer = (query: string, v: any): any => {
  const entry = (r: Row) => ({ id: r.id, mediaId: r.mediaId, status: r.status, score: r.score, progress: r.progress, updatedAt: 1, createdAt: 1, media: media.get(r.mediaId) });
  if (query === Queries.viewer) return { Viewer: { id: 7, name: "tester" } };
  if (query === Queries.listCollection) return { MediaListCollection: { lists: [{ name: "All", isCustomList: false, entries: rows.filter((r) => !r.hidden).map(entry) }, { name: "Not for me", isCustomList: true, entries: rows.filter((r) => r.lists.includes("Not for me")).map(entry) }] } };
  if (query === Queries.mediaByIds) return { Page: { media: v.ids.map((i: number) => media.get(i)).filter(Boolean) } };
  if (query === Queries.listOptions) return { Viewer: { mediaListOptions: { animeList: { customLists: lists } } } };
  if (query === Queries.updateCustomLists) { lists = v.lists; return { UpdateUser: { mediaListOptions: { animeList: { customLists: lists } } } }; }
  if (query === Queries.entryState) { const r = rows.find((x) => x.id === v.id)!; return { MediaList: { id: r.id, status: r.status, hiddenFromStatusLists: r.hidden, customLists: lists.map((name) => ({ name, enabled: r.lists.includes(name) })) } }; }
  if (query === Queries.deleteEntry) { rows = rows.filter((r) => r.id !== v.id); return { DeleteMediaListEntry: { deleted: true } }; }
  if (query === Queries.saveNotForMe || query === Queries.saveEntry) {
    let r = rows.find((x) => x.mediaId === v.mediaId);
    if (!r) { put(v.mediaId, "PLANNING"); r = rows[rows.length - 1]; }
    if (query === Queries.saveNotForMe) { r.status = "PLANNING"; r.hidden = true; r.lists = v.lists; }
    else { if (v.status) r.status = v.status; if (v.customLists) r.lists = v.customLists; if (v.hiddenFromStatusLists != null) r.hidden = v.hiddenFromStatusLists; if (v.progress != null) r.progress = v.progress; if (v.scoreRaw != null) r.score = v.scoreRaw; }
    return { SaveMediaListEntry: entry(r) };
  }
  return { Page: { media: [] } };
};
setSeriesFetch(async () => { throw new Error("offline"); });
setAniListFetch(async (_, init) => {
  const { query, variables } = JSON.parse(String(init?.body));
  if (slow) await pause(slow);
  if (down) throw new Error("offline");
  return new Response(JSON.stringify({ data: answer(query, variables) }), { status: 200 });
});

const notes: string[] = [];
const host: AniListHost = {
  notify() {}, toast: (t) => void notes.push(t), accountKey: () => "s|u", token: () => "token", saveToken: async () => {},
  settings: () => ({ hideChinese: false, includeUnreleased: true, titleLanguage: "english", useAI: false }), owned: () => [], ensureLibrary: async () => {}, taste: () => [], listRefreshed() {},
};
const open = async () => { const s = new AniListService(host); s.syncAccount(); await s.loadAccount(); await pause(150); return s; };
const status = () => rows.map((r) => `${r.mediaId}:${[r.hidden ? "" : r.status + (r.score ? `/${r.score}` : ""), ...r.lists.map((l) => (l === "Not for me" ? "NOT" : l))].filter(Boolean).join("+")}`).sort().join(" ");
const m = (id: number) => media.get(id)!;

put(1, "COMPLETED", 90, 12); put(2, "PLANNING"); put(3, "PLANNING");
let s = await open();
check(await s.removeFromList(2), "removing a planned season says it worked"); await pause(400);
check(status() === "", `every season of the show goes, watched ones too (${status()})`);
put(1, "COMPLETED", 90, 12); put(2, "PLANNING"); put(3, "PLANNING"); await s.refreshList();
s.turnDown(m(2)); console.log("     " + "Not for me on a planned season of a show you watched"); await pause(500);
check(status() === "1:COMPLETED/90+NOT", `the show is on both: Completed with its score, and Not for me; no season stays planned (${status()})`);
s.title(m(2)); // (as its page does)
check(s.notForMeTitles.length === 1 && [1, 2].every((x) => s.isNotForMe(x)), "one show on Not for me, whichever season you look at");
await s.undoNotForMe(2); await pause(200);
check(status() === "1:COMPLETED/90" && !s.notForMeTitles.length, `undone from any season: the whole show (${status()})`);
put(2, "PLANNING"); put(3, "PLANNING"); await s.refreshList();
s.turnDown(m(1)); await pause(500);
check(status() === "1:COMPLETED/90+NOT", `the same from its watched season (${status()})`);
await s.undoNotForMe(1); await pause(200);
const hidden = (id: number) => { put(id, "PLANNING"); Object.assign(rows[rows.length - 1], { hidden: true, lists: ["Not for me"] }); };
hidden(2); hidden(3); await s.refreshList(); await pause(150);
check(s.notForMeTitles.length === 1 && s.notForMeTitles[0].id === 1 && s.isNotForMe(1), "seasons marked one by one before: one show on the page");
await s.undoNotForMe(1); await pause(300);
check(status() === "1:COMPLETED/90" && !s.notForMeTitles.length, `and one undo takes them all off (${status()})`);
hidden(3); await s.refreshList(); await pause(150);
check(await s.removeFromList(1), "removing a show that has a season on Not for me"); await pause(400);
check(status() === "" && !s.notForMeTitles.length, `off every list (${status()})`);
put(1, "COMPLETED", 90, 12); rows[0].lists = ["Not for me"]; await s.refreshList();
await s.planToWatch(m(2)); await pause(500);
check(status() === "1:COMPLETED/90 2:PLANNING 3:PLANNING" && !s.notForMeTitles.length, `planned again: the show leaves Not for me (${status()})`);
rows = rows.filter((r) => r.mediaId === 1); await s.refreshList();
s.turnDown(m(20)); await pause(300);
check(status() === "1:COMPLETED/90 20:NOT" && s.notForMeTitles.some((x) => x.id === 20), `a movie is on the page too (${status()})`);
await s.undoNotForMe(20); await pause(200);

check(await s.planToWatch(m(10)), "Plan to watch"); await pause(200);
check(status() === "10:PLANNING 1:COMPLETED/90", `it's on Planning (${status()})`);
s.turnDown(m(10)); console.log("     " + "Not for me on something you planned"); await pause(400);
check(status() === "10:NOT 1:COMPLETED/90" && !s.entry(10) && s.notForMeTitles.some((x) => x.id === 10), `it moves from Planning to Not for me (${status()})`);
await s.refreshList(); await pause(150);
check(!s.entry(10) && s.notForMeTitles.length === 1 && status() === "10:NOT 1:COMPLETED/90", "and stays there after a refresh");

rows.find((r) => r.mediaId === 1)!.lists = ["Mine"];
const before = s.match(m(11));
s.turnDown(m(1)); await pause(300);
check(status() === "10:NOT 1:COMPLETED/90+Mine+NOT", `watched, then Not for me: on both, with its score and your own lists (${status()})`);
check(before !== null && s.match(m(11)) === null, "and it no longer counts as a show you liked");
await s.refreshList(); await pause(150);
check(s.entry(1)?.status === "COMPLETED" && s.notForMeTitles.some((x) => x.id === 1), "and still on both after a refresh");
await s.rate(m(1), 3); await pause(200);
check(status() === "10:NOT 1:COMPLETED/30+Mine+NOT", `a new score keeps it on both (${status()})`);
await s.undoNotForMe(1); await pause(200);
check(status() === "10:NOT 1:COMPLETED/30+Mine" && s.entry(1)?.status === "COMPLETED", `taken off Not for me: still Completed, score kept (${status()})`);
await s.markCompleted(m(10), false); await pause(300);
check(status() === "10:COMPLETED+NOT 1:COMPLETED/30+Mine" && s.notForMeTitles.some((x) => x.id === 10), `Not for me, then Completed: on both (${status()})`);
await s.removeFromList(10); await pause(300);
check(status() === "1:COMPLETED/30+Mine" && !s.entry(10) && !s.notForMeTitles.length, `removed: off every list, no leftovers (${status()})`);
s.turnDown(m(10)); await pause(200);
await s.planToWatch(m(10)); await pause(200);
check(status() === "10:PLANNING 1:COMPLETED/30+Mine" && !s.notForMeTitles.length, `planned: it moves to Planning (${status()})`);
await s.markCompleted(m(10), false); await pause(200);
check(status() === "10:COMPLETED 1:COMPLETED/30+Mine", `planned, then Completed: it moves to Completed (${status()})`);

down = true;
s.turnDown(m(11)); console.log("     " + "Not for me without a connection"); await pause(200);
check(!status().includes("11:"), "AniList doesn't have it yet");
s = await open();
check(s.notForMeTitles.some((x) => x.id === 11), "it's remembered after a restart");
down = false; await s.reloadAll(); await pause(400);
check(status().includes("11:NOT"), `and goes up once AniList answers (${status()})`);

await s.undoNotForMe(11); await pause(200);
check(!status().includes("11:"), "undone: gone from AniList too");
slow = 40;
void s.turnDown(m(11)); await pause(60); await s.undoNotForMe(11); slow = 0; await pause(500);
check(!status().includes("11:") && !s.notForMeTitles.some((x) => x.id === 11), `undone while it was going up: gone as well (${status()})`);

down = true; notes.length = 0; put(11, "PLANNING"); down = false; await s.refreshList(); down = true;
check(!(await s.removeFromList(11)) && !!s.entry(11) && notes.length === 1, "removing without a connection: says so, and it's still on the list");
console.log(failed ? `\n${failed} FAILED` : "\nall fine");
process.exit(failed ? 1 : 0);
