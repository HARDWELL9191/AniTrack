// What this PC has to remember (settings, list changes that still have to go out) in the web view's
// storage, which has a fixed size. When it's full, copies of things that can be fetched again make room:
// without that a changed setting looked saved and was back to the old one after a restart.

/** Copies of what's on the internet or is worked out again: picks, seasons, ids, ratings, skip times. */
const COPIES = ["reco-ext-", "anilist-season-roots", "anilist-kitsu-ratings", "anime-series", "skipdb.", "tmdb-idmap"];

/** Saves a text for good. False: not possible even with room made (storage blocked). */
export function keep(key: string, text: string, storage: Storage | undefined = globalThis.localStorage): boolean {
  if (!storage) return false;
  try { storage.setItem(key, text); return true; } catch { /* full: below */ }
  try {
    const keys = Array.from({ length: storage.length }, (_, i) => storage.key(i) ?? "");
    for (const k of keys) if (k !== key && COPIES.some((c) => k.startsWith(c))) storage.removeItem(k);
    storage.setItem(key, text);
    return true;
  } catch { return false; }
}
