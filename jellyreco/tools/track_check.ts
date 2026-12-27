// The sound track and subtitle a video starts with, on the cases the iPhone app is checked with too
// (tools/track_cases.json is the same file in both). node tools/track_check.ts
import { readFileSync } from "node:fs";
import { chooseTracks, handPicks, rememberPick } from "../src/core/tracks.ts";

const cases = JSON.parse(readFileSync(new URL("track_cases.json", import.meta.url), "utf8"));
let failed = 0;
const check = (what: string, got: unknown, want: unknown) => {
  const ok = JSON.stringify(got) === JSON.stringify(want);
  console.log(ok ? "ok  " : "FAIL", what, ok ? "" : `got ${JSON.stringify(got)}, expected ${JSON.stringify(want)}`);
  if (!ok) { failed++; console.log(`::error::track choice: ${what}`); }
};
const flat = (x: { audio?: number; sub?: number }) => [x.audio ?? null, x.sub ?? -1];
for (const c of cases) check(c.name, flat(chooseTracks(c.streams, c.server, c.picked, c.config, c.hand)), flat(c.want));

const config = { AudioLanguagePreference: "jpn", PlayDefaultAudioTrack: false };
rememberPick("someone", "show", config, { audio: { language: "eng" } });
rememberPick("someone", "show", config, { sub: { language: null, off: true } });
check("a pick is kept for its show", handPicks("someone", "show", config), { audio: { language: "eng" }, sub: { language: null, off: true } });
check("not for another show", handPicks("someone", "other", config), {});
check("not for another account", handPicks("ana", "show", config), {});
check("not once the language setting changed", handPicks("someone", "show", { ...config, AudioLanguagePreference: "ger" }).audio, undefined);
check("not with Remember off", handPicks("someone", "show", { ...config, RememberAudioSelections: false }).audio, undefined);
for (let i = 0; i < 400; i++) rememberPick("someone", `s${i}`, config, { audio: { language: "eng" } });
check("old ones make room", [handPicks("someone", "show", config), handPicks("someone", "s399", config)], [{}, { audio: { language: "eng" } }]);
process.exit(failed ? 1 : 0);
