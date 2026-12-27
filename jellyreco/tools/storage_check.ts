// My List, Not for me and Already seen when the iPhone changes them too: a pretend server, this app's
// own storage code. Run: node tools/storage_check.ts
import { AccountStorage } from "../src/core/storage.ts";
import type { ExternalTitle } from "../src/core/titles.ts";

type Rec = Record<string, string>;
function server(custom: Rec) {
  let prefs = { Id: "x", CustomPrefs: custom } as { CustomPrefs: Rec }, failRead = false, failWrite = false;
  return {
    userId: "u", failRead() { failRead = true; }, failWrite() { failWrite = true; }, state: () => prefs.CustomPrefs,
    phone(key: string, change: (l: unknown[]) => unknown[]) { prefs = { ...prefs, CustomPrefs: { ...prefs.CustomPrefs, [key]: JSON.stringify(change(JSON.parse(prefs.CustomPrefs[key] ?? "[]"))) } }; },
    async get(_: string, q: { client: string }) { if (q.client !== "jellyreco") return {}; if (failRead) { failRead = false; throw new Error("timeout"); } return structuredClone(prefs); },
    async post(_: string, b: { CustomPrefs: Rec }, q: { client: string }) { if (failWrite) { failWrite = false; throw new Error("timeout"); } if (q.client === "jellyreco") prefs = structuredClone(b); },
  };
}
const film = (n: number): ExternalTitle => ({ source: "tmdbMovie", sourceId: n, title: `T${n}`, overview: "", genres: [], tags: [], isAdult: false });
const names = (s: ReturnType<typeof server>, key = "mylist") => JSON.parse(s.state()[key] ?? "[]").map((e: { name?: string; title?: string; odd?: string }) => e.name ?? e.title ?? e.odd).join();
const start = (): Rec => ({ mylist: JSON.stringify([{ serverId: "a", name: "A", addedAt: 1, later: 7 }, { odd: "new-kind" }, { serverId: "b", name: "B", addedAt: 1 }]), notforme: JSON.stringify([film(1)]), tmdbkey: "KEY", settings: '{"x":1}' });
let bad = 0;
const check = (what: string, got: unknown, want: unknown) => { const ok = String(got) === String(want); if (!ok) bad++; console.log(`${ok ? "ok  " : "FAIL"} ${what}: ${got}${ok ? "" : ` (wanted ${want})`}`); };
const pcOf = async (s: ReturnType<typeof server>) => { const pc = new AccountStorage(s as never); await pc.load(); return pc; };
const C = { Id: "c", Type: "Movie", Name: "C" };

{ const s = server(start()), pc = await pcOf(s);
  s.phone("mylist", (l) => [{ serverId: "p", name: "Phone", addedAt: 2 }, ...l]);
  await pc.toggleServer(C);
  check("added on the iPhone and on the PC, unreadable entry kept", names(s), "C,Phone,A,new-kind,B");
  check("the PC shows the iPhone's too", pc.myList.map((e) => e.name).join(), "C,Phone,A,B");
  check("fields this version doesn't know stay", JSON.parse(s.state().mylist)[2].later, 7);
  s.phone("mylist", (l) => l.filter((e) => (e as { name?: string }).name !== "A"));
  await pc.toggleServer({ ...C, Id: "b" });
  check("removed on each side", names(s), "C,Phone,new-kind"); }
{ const s = server(start()), pc = await pcOf(s);
  s.failRead();
  check("a save whose read fails says so", await pc.saveTmdbKey("NEW").then(() => "saved", () => "refused"), "refused");
  check("and leaves everything as it was", JSON.stringify(s.state()), JSON.stringify(start())); }
{ const s = server(start()), pc = await pcOf(s);
  s.failWrite();
  await pc.toggleServer(C).catch(() => {});
  s.phone("mylist", (l) => [{ serverId: "p", name: "Phone", addedAt: 2 }, ...l]);
  await pc.load(); await pc.saveTmdbKey("KEY");
  check("a failed save goes with the next refresh", names(s), "C,Phone,A,new-kind,B"); }
{ const s = server(start()), pc = await pcOf(s);
  s.phone("notforme", (l) => [film(9), ...l]);
  await Promise.all([pc.markNotForMe(film(2)), pc.markNotForMe(film(3)), pc.toggleTitle(film(1)), pc.markSeen(film(4))]);
  check("Not for me: several at once, with the iPhone's", names(s, "notforme"), "T3,T2,T9");
  check("moved to My List", names(s), "T1,A,new-kind,B"); check("Already seen", names(s, "seenelsewhere"), "T4");
  await pc.markNotForMe(film(9), false); check("the iPhone's taken off here", names(s, "notforme"), "T3,T2"); }
{ const s = server({ ...start(), wishlist: JSON.stringify([film(5)]) }), pc = await pcOf(s); await pc.saveTmdbKey("K");
  check("old wishlist folded in", `${names(s)} ${s.state().wishlist}`, "A,new-kind,B,T5 []"); }
if (bad) { console.error(`::error::${bad} list checks failed`); process.exit(1); }
console.log("::notice::Lists changed on the iPhone and the PC at the same time: nothing lost");
