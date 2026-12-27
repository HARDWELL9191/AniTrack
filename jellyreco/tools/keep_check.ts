// When the web view's storage is full, settings and waiting list changes are still saved: copies make room.
import { keep } from "../src/core/keep.ts";

class Small implements Storage {
  private m = new Map<string, string>();
  [name: string]: unknown;
  private room: number;
  constructor(room: number) { this.room = room; }
  get length() { return this.m.size; }
  key(i: number) { return [...this.m.keys()][i] ?? null; }
  getItem(k: string) { return this.m.get(k) ?? null; }
  removeItem(k: string) { this.m.delete(k); }
  clear() { this.m.clear(); }
  setItem(k: string, v: string) {
    let used = k.length + v.length;
    for (const [a, b] of this.m) if (a !== k) used += a.length + b.length;
    if (used > this.room) throw new Error("QuotaExceededError");
    this.m.set(k, v);
  }
}
let bad = 0;
const check = (ok: boolean, what: string) => { console.log(`${ok ? "ok  " : "FAIL"} ${what}`); if (!ok) bad++; };

const s = new Small(200);
s.setItem("settings", "old");
s.setItem("anilist-queue-1", "waiting");
s.setItem("reco-ext-a-b-c", "x".repeat(100));
s.setItem("skipdb.animeIndex.v1", "y".repeat(30));
check(keep("settings", "n".repeat(100), s) && s.getItem("settings") === "n".repeat(100), "a setting is saved in a full storage");
check(s.getItem("reco-ext-a-b-c") === null && s.getItem("skipdb.animeIndex.v1") === null, "copies made room");
check(s.getItem("anilist-queue-1") === "waiting", "list changes that still have to go out stay");
check(!keep("settings", "n".repeat(500), s) && s.getItem("settings") === "n".repeat(100), "impossible: says so, the old one stays");
process.exit(bad ? 1 : 0);
