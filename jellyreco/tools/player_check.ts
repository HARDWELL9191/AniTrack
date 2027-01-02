// The app's own player (src/core/player.ts) against a real Jellyfin server and a real mpv: resuming,
// seeking, sound tracks and subtitles, played as stored and converted by the server, what the server
// remembers, the next episode, "Are you still watching?", music volume, theme songs and the settings
// for converted video.
// The test film gets brighter from start to end, so a picture shows which second it really is.
// npx vite build --ssr tools/player_check.ts --outDir <dir> && node <dir>/player_check.js <server> <user> <password>
import { execFileSync, spawn } from "node:child_process";
import { connect, type Socket } from "node:net";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Jellyfin } from "../src/core/api";
import { type Engine, type EngineEvent, setEngine } from "../src/core/engine";
import { NEEDS_PAIRING, setTvBridge, type TvStatus } from "../src/core/airplay";
import { PlayerController, titlePage } from "../src/core/player";
import { DEFAULT_SETTINGS, type Settings } from "../src/core/settings";
import { type Item, throughLastEpisode } from "../src/core/types";

const [server, user, password, filmFile, mpvLog] = process.argv.slice(2);
const dir = mkdtempSync(join(tmpdir(), "player-check-"));
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
let failed = 0;
const check = (ok: boolean, what: string) => { console.log(ok ? "ok  " : "FAIL", what); if (!ok) { failed++; console.log(`::error::player check: ${what}`); } };

class RealMpv implements Engine {
  private sock!: Socket; private id = 0; private wait = new Map<number, (r: any) => void>(); private fns = new Set<(e: EngineEvent) => void>();
  private proc: ReturnType<typeof spawn> | null = null;
  kill() { this.proc?.kill("SIGKILL"); }
  opened: string[] = [];
  sets: Record<string, string> = {};
  async info() { return { available: true, detail: "" }; }
  async start(options: Record<string, string>, observe: string[]) {
    const path = join(dir, "mpv.sock");
    const skip = ["wid", "vo", "ao", "gpu-api", "gpu-context", "hwdec"];
    const known = new Set(execFileSync("mpv", ["--no-config", "--list-options"], { encoding: "utf8", maxBuffer: 1e8 }).split("\n").map((l) => l.trim().split(/\s/)[0].replace(/^--/, "")));
    const args = Object.entries(options).filter(([k]) => !skip.includes(k) && known.has(k)).map(([k, v]) => `--${k}=${v}`);
    this.proc = spawn("mpv", ["--no-config", ...args, "--idle=yes", "--vo=null", "--ao=null", "--no-terminal", ...(mpvLog ? [`--log-file=${mpvLog}`] : []), `--input-ipc-server=${path}`], { stdio: "ignore" });
    for (let i = 0; i < 50; i++) { await sleep(100); if (await new Promise<boolean>((ok) => { this.sock = connect(path, () => ok(true)); this.sock.on("error", () => ok(false)); })) break; }
    let buf = "";
    this.sock.on("data", (d) => { buf += d; let n; while ((n = buf.indexOf("\n")) >= 0) { this.line(JSON.parse(buf.slice(0, n))); buf = buf.slice(n + 1); } });
    for (const [i, o] of observe.entries()) await this.send(["observe_property_string", i + 1, o]);
  }
  private line(m: any) {
    if (m.request_id) { this.wait.get(m.request_id)?.(m); this.wait.delete(m.request_id); return; }
    const e: any = m.event === "property-change" ? { type: "property", name: m.name, value: m.data ?? null } : { type: m.event, reason: m.reason, error: m.file_error };
    for (const f of this.fns) f(e);
  }
  private send(command: unknown[]): Promise<any> { const id = ++this.id; return new Promise((r) => { this.wait.set(id, r); this.sock.write(JSON.stringify({ command, request_id: id }) + "\n"); }); }
  async command(args: string[]) { if (args[0] === "loadfile") this.opened.push(args[1]); const r = await this.send(args); if (r.error !== "success") throw new Error(`${args.join(" ")}: ${r.error}`); }
  async set(n: string, v: string) { this.sets[n] = v; const r = await this.send(["set_property_string", n, v]); if (r.error !== "success") throw new Error(`${n}=${v}: ${r.error}`); }
  async get(n: string) { return (await this.send(["get_property_string", n])).data ?? null; }
  async destroy() { this.sock.end(); }
  onEvent(f: (e: EngineEvent) => void) { this.fns.add(f); return () => void this.fns.delete(f); }
  /** The second of the film the picture on screen belongs to (from its brightness). */
  async second(length: number) {
    const f = join(dir, `${++this.id}.png`);
    // (Right after a start or seek there may be no picture yet.)
    for (let i = 0; ; i++) { try { await this.command(["screenshot-to-file", f, "video"]); break; } catch (e) { if (i > 40) throw e; await sleep(250); } }
    const raw = execFileSync("ffmpeg", ["-v", "error", "-i", f, "-vf", "scale=1:1:flags=area,format=gray", "-f", "rawvideo", "-"]);
    return ((raw[0] - this.black) / (this.white - this.black)) * length;
  }
  // How the brightness reads back depends on the FFmpeg here: measured on two known seconds of the file.
  private black = 0; private white = 255;
  async calibrate(file: string, length: number) {
    const at = async (s: number) => {
      await this.set("pause", "yes"); await this.set("start", String(s)); await this.command(["loadfile", file, "replace"]);
      for (let i = 0; i < 40; i++) { await sleep(250); if (Math.abs(Number(await this.get("time-pos")) - s) < 1) break; }
      await sleep(500);
      return (await this.second(255)) + 0;
    };
    const a = await at(50), b = await at(250), per = (b - a) / 200;
    this.black = a - per * 50; this.white = this.black + per * length;
    await this.command(["stop"]);
    console.log(`     brightness: black ${this.black.toFixed(1)}, white ${this.white.toFixed(1)}`);
  }
}

// What plays through: specials after the last regular episode don't count ("s…" = a special).
{
  const show = (...ids: string[]) => ids.map((Id) => ({ Id, Type: "Episode", ParentIndexNumber: Id[0] === "s" ? 0 : 1 }));
  const through = (index: number, ...ids: string[]) => throughLastEpisode(show(...ids), index).map((e) => e.Id).join(" ");
  check(through(1, "e1", "e2", "s1", "s2") === "e1 e2", "the last episode is the end, specials after it don't count");
  check(through(0, "e1", "s1", "e2", "s2") === "e1 s1 e2", "a special between episodes stays");
  check(through(2, "e1", "e2", "s1", "s2") === "e1 e2 s1 s2", "from a special it goes on to the next ones");
  check(throughLastEpisode([{ Id: "e1", Type: "Episode", SeasonId: "1" }, { Id: "ncop", Type: "Episode", SeasonId: "0" }], 0, new Set(["0"])).length === 1, "one without a number counts as a special by its season");
}

const mpv = new RealMpv();
process.on("exit", () => { try { mpv.kill(); } catch { /* gone */ } });
setEngine(mpv);
let settings: Settings = { ...structuredClone(DEFAULT_SETTINGS), skipDatabase: false };
const api = new Jellyfin(server, "player-check", "CI");
const signedIn = await api.authenticate(user, password);
api.token = signedIn.AccessToken ?? null; api.userId = signedIn.User?.Id ?? null;
const p = new PlayerController(() => api, () => settings);
let screenKeptOn = false;
p.onKeepAwake = (on) => { screenKeptOn = on; };
p.onError = (m) => console.log("     note:", m);
const until = async (what: string, ok: () => boolean, seconds = 60) => { for (let i = 0; i < seconds * 10; i++) { if (ok()) return true; await sleep(100); } check(false, `timed out: ${what} (at ${p.state.position}, ${p.state.playMethod}, error ${JSON.stringify(p.state.error)})`); return false; };
const playing = () => until("playing", () => !p.state.loading && p.state.tracks.length > 0 && p.state.position > 0);
const near = (a: number, b: number, by: number) => Math.abs(a - b) <= by;
const find = async (q: Record<string, unknown>) => (await api.items({ recursive: true, sortBy: ["SortName"], ...q } as never)).Items;
const film = (await find({ includeItemTypes: ["Movie"] }))[0], L = 300;
const savedAt = async (i: Item) => ((await api.itemFull(i.Id)).UserData?.PlaybackPositionTicks ?? 0) / 1e7;
const label = (list: { label: string; selected: boolean }[]) => list.find((x) => x.selected)?.label ?? "none";

async function watch(name: string, set: Partial<Settings>, method: string) {
  console.log(`\n${name}`);
  try {
  if (process.env.ONLY && !name.startsWith(process.env.ONLY)) return;
  settings = { ...settings, ...set };
  mpv.opened.length = 0;
  await p.playItem(film, { startSeconds: 100 });
  if (!(await playing())) return;
  await sleep(1500);
  check(p.state.playMethod === method, `${p.state.playMethod} (expected ${method})`);
  let s = await mpv.second(L);
  check(near(p.state.position, 101, 5), `starts at 100 s: the clock says ${p.state.position.toFixed(1)}`);
  check(near(s, p.state.position, 6), `and the picture is from second ${s.toFixed(1)}`);
  check(near(p.state.duration, L, 2), `length ${p.state.duration.toFixed(1)}`);
  check(p.state.audioOptions.length === 2, `both sound tracks offered: ${p.state.audioOptions.map((a) => a.label).join(" | ")}`);
  check(p.state.subOptions.length === 3, `subtitles offered: ${p.state.subOptions.map((a) => a.label).join(" | ")}`);
  const loads = mpv.opened.length;
  await p.seek(250); await sleep(6000); s = await mpv.second(L);
  check(near(p.state.position, 254, 8) && near(s, p.state.position, 6), `seek forward to 250: clock ${p.state.position.toFixed(1)}, picture ${s.toFixed(1)}`);
  await p.seek(30); await sleep(6000); s = await mpv.second(L);
  check(near(p.state.position, 34, 8) && near(s, p.state.position, 6), `seek back to 30: clock ${p.state.position.toFixed(1)}, picture ${s.toFixed(1)}`);
  check(mpv.opened.length === loads, "seeking doesn't start the stream again");
  const other = p.state.audioOptions.find((a) => !a.selected);
  if (other) {
    await p.selectAudio(other); await sleep(5000); await playing();
    check(label(p.state.audioOptions) === other.label, `sound switched to ${label(p.state.audioOptions)}`);
    if (method === "DirectPlay") { const lang = await mpv.get("current-tracks/audio/lang"); check(!!lang && other.label.toLowerCase().startsWith(lang === "jpn" ? "japanese" : "english"), `it really is that one (${lang})`); }
    check(near(p.state.position, 40, 12), `and it goes on at ${p.state.position.toFixed(1)}`);
  }
  const sub = p.state.subOptions.find((o) => o.jfIndex !== -1 && !o.selected);
  if (sub) {
    await p.selectSub(sub); await sleep(5000); await playing();
    check(label(p.state.subOptions) === sub.label, `subtitles switched to ${label(p.state.subOptions)}`);
    const text = await mpv.get("sub-text");
    if (!sub.burned) check(!!text && new RegExp(`${Math.floor(p.state.position / 10) * 10}`).test(text), `the right line shows: "${text}" at ${p.state.position.toFixed(1)}`);
  }
  await p.seek(180); await sleep(5000);
  const at = p.state.position;
  await p.close(); await sleep(1500);
  const kept = await savedAt(film);
  check(near(kept, at, 5), `the server remembers ${kept.toFixed(1)} (stopped at ${at.toFixed(1)})`);
  await p.playItem(await api.itemFull(film.Id), { resume: true });
  if (await playing()) {
    await sleep(1500); s = await mpv.second(L);
    check(near(p.state.position, kept, 6) && near(s, p.state.position, 6), `continues at ${p.state.position.toFixed(1)}, picture ${s.toFixed(1)}`);
  }
  await p.close(); await sleep(500);
  } catch (e) { check(false, `${name}: ${e}`); await p.close(); }
}

await (p as any).ensureEngine();
await mpv.calibrate(filmFile, L);
const none: Partial<Settings> = { maxBitrateLocal: 0, maxBitrateRemote: 0, maxVideoWidth: 0, limitResolution: false, transcodeFmp4: false, shortSegments: false, transcodeVideoCodec: "", burnInWhenTranscoding: false };
const cap = (n: number): Partial<Settings> => ({ ...none, maxBitrateLocal: n, maxBitrateRemote: n });
await watch("As stored", none, "DirectPlay");
await watch("Limit above the file: still as stored", cap(20_000_000), "DirectPlay");
await watch("Limit below the file: converted", cap(1_000_000), "Transcode");
await watch("Converted, 1-second segments", { ...cap(1_000_000), shortSegments: true }, "Transcode");
await watch("Converted, fMP4", { ...cap(1_000_000), transcodeFmp4: true }, "Transcode");
await watch("Converted because of its size", { ...none, maxVideoWidth: 320, limitResolution: true }, "Transcode");
await watch("Larger than the limit, but not to be converted", { ...none, maxVideoWidth: 320 }, "DirectPlay");
await watch("Converted, subtitles burned in", { ...cap(1_000_000), burnInWhenTranscoding: true }, "Transcode");

console.log("\nA show");
settings = { ...settings, ...none, stillWatching: "short" };
const shows = await find({ includeItemTypes: ["Series"] }), show = shows.find((x) => x.Name?.startsWith("Counting"))!, eps = await find({ parentId: show.Id, includeItemTypes: ["Episode"] });
// The theme song, on the show's page and then its episode's.
settings = { ...settings, enableThemeSongs: true };
mpv.opened.length = 0;
await p.playThemeOf(show.Id); await sleep(2500);
check(mpv.opened.length === 1 && !p.state.active, `theme song plays (${mpv.opened.length} opened), without the player showing`);
await p.playThemeOf(eps[0].Id); await sleep(1500);
check(mpv.opened.length === 1, "and goes on on the episode's page");
await p.playItem(eps[0], { startSeconds: 0 }); await playing();
check(p.state.active && p.state.item?.Id === eps[0].Id && (await mpv.get("panscan"))?.startsWith("0") === true, "starting the episode takes over");
p.applyFit("cover"); await sleep(300);
check((await mpv.get("stretch-image-subs-to-screen")) === "yes", "Fill keeps picture subtitles on the screen");
p.applyFit("contain"); await sleep(300);
check((await mpv.get("stretch-image-subs-to-screen")) === "no", "and Fit has them on the picture again");
check((await mpv.get("hr-seek-framedrop")) === "no", "an exact jump decodes every frame (some films mark needed ones as not needed)");
await p.seek(p.state.duration - 2);
check(await until("episode 2", () => p.state.item?.Id === eps[1].Id && p.state.position > 0, 30), "the next episode follows");
// Two episodes and an hour without touching anything.
(p as any).sessionStart = (p as any).lastInput = Date.now() - 2 * 3600_000;
await p.seek(p.state.duration - 2);
check(await until("the question", () => p.state.stillWatching, 30) && p.state.item?.Id === eps[1].Id, "\"Are you still watching?\" comes instead of episode 3");
await sleep(500);
check(!screenKeptOn, "while it waits for an answer, the screen may turn off");
await p.keepWatching();
check(await until("episode 3", () => p.state.item?.Id === eps[2].Id && p.state.position > 0, 30) && !p.state.stillWatching, "\"Keep watching\" plays episode 3");
check(screenKeptOn, "a playing video keeps the screen on");
await p.togglePause(); await sleep(700);
check(!screenKeptOn, "a paused one doesn't");
await p.close(); await sleep(300);
check(!screenKeptOn, "nor a closed player");

console.log("\nLanguages from the Jellyfin account, from episode to episode");
{
  const dubs = (await find({ includeItemTypes: ["Episode"] })).filter((e) => e.SeriesId !== show.Id).sort((a, b) => a.IndexNumber! - b.IndexNumber!);
  console.log("     shows:", shows.map((x) => x.Name).join(" | "), "- episodes:", dubs.map((e) => `${e.SeriesName} ${e.IndexNumber}`).join(", "));
  const me = await api.me(), before = me.Configuration!;
  const account = (patch: Partial<typeof before>) => api.saveConfiguration({ ...before, ...patch });
  const heard = async () => `${await mpv.get("current-tracks/audio/lang") ?? "off"}/${await mpv.get("current-tracks/sub/lang") ?? "off"}`;
  const expect = async (n: number, want: string, why: string) => {
    if (!(await until(`episode ${n}`, () => p.state.item?.Id === dubs[n - 1].Id && !p.state.loading && p.state.position > 0, 30))) return;
    await sleep(2500);   // (a track that changes a moment later counts too)
    const got = await heard();
    check(got === want, `episode ${n} plays ${got} (expected ${want}): ${why}`);
  };
  const from = async (n: number) => { await p.playItem(dubs[n - 1], { startSeconds: 0 }); };
  await account({ AudioLanguagePreference: "jpn", PlayDefaultAudioTrack: false, SubtitleLanguagePreference: "eng", SubtitleMode: "Smart" });
  await from(1); await expect(1, "jpn/eng", "Japanese is set; Smart brings English subtitles");
  await p.next(); await expect(2, "jpn/eng", "Japanese in another place in the file");
  await p.next(); await expect(3, "eng/off", "no Japanese: English instead of the French default, and Smart needs no subtitle then");
  await p.next(); await expect(4, "ger/eng", "neither: the file's default");
  await p.next(); await expect(5, "jpn/eng", "back to Japanese: what played before by itself doesn't stick");
  const english = p.state.audioOptions.find((o) => o.label.startsWith("English"))!;
  await p.selectAudio(english); await sleep(500);
  await p.close(); await sleep(500);
  await from(2); await expect(2, "eng/off", "English chosen by hand goes on through the show");
  await p.close();
  await account({ AudioLanguagePreference: "jpn", PlayDefaultAudioTrack: false, SubtitleLanguagePreference: "eng", SubtitleMode: "Always", RememberAudioSelections: false, RememberSubtitleSelections: false });
  await from(3); await expect(3, "eng/eng", "changed on the server while the app is open: Always, also with English");
  await p.close();
  settings = { ...settings, maxVideoWidth: 160, limitResolution: true };
  await from(3); await playing();
  check(label(p.state.audioOptions).startsWith("English") && p.state.playMethod === "Transcode", `converted: ${p.state.playMethod}, sound ${label(p.state.audioOptions)}`);
  await p.close();
  const command = mpv.command.bind(mpv);
  let refused = 0;
  mpv.command = async (args: string[]) => { if (args[0] === "sub-add") { refused++; throw new Error("the server doesn't answer"); } return command(args); };
  await from(3); await playing();
  check(await until("the start is over", () => refused > 0 && (p as unknown as { reportedStart: boolean }).reportedStart, 15), "a subtitle that can't be loaded: it plays, and the server hears about it");
  mpv.command = command;
  await p.close();
  settings = { ...settings, ...none };
  await api.saveConfiguration(before);
}

console.log("\nThe title in the player");
check(titlePage({ Id: "e", Type: "Episode", SeriesId: "s", SeriesName: "Show" })?.Id === "s", "an episode's title opens its show");
check(titlePage({ Id: "m", Type: "Movie" })?.Id === "m", "a movie's title opens the movie");
check(titlePage({ Id: "local:/a.mkv", Type: "Video" }) === null, "a file from this computer has no page to open");

console.log("\nAirPlay (everything but the TV itself)");
{
  const asked: { url: string; position: number; session: number }[] = [];
  let tell: (s: TvStatus) => void = () => {}, at = 0, paused = false, stopped = 0, refuse = "", clock: ReturnType<typeof setInterval> | undefined;
  const say = (state: string, error: string | null = null) => tell({ session: asked.at(-1)!.session, state, position: at, duration: p.state.duration, error });
  setTvBridge({
    devices: async () => [], pairStart: async () => {}, pairFinish: async () => {}, onStatus: (fn) => { tell = fn; return () => {}; },
    play: async (_id, url, position, session) => {
      if (refuse) throw refuse;
      asked.push({ url, position, session }); at = position; paused = false;
      clearInterval(clock); say("loading");
      clock = setInterval(() => { if (!paused) at += 0.25; say(paused ? "paused" : "playing"); }, 250);
    },
    pause: async (on) => { paused = on; }, seek: async (s) => { at = s; }, stop: async () => { stopped++; clearInterval(clock); },
  });
  const tv = { id: "tv", name: "Living Room" };
  const stream = async (url: string) => (await (await fetch(url)).text());
  await p.playItem(film, { startSeconds: 60 }); await playing();
  refuse = "PAIR";
  check(await p.playOnTv(tv).then(() => false, (e) => e.message === NEEDS_PAIRING) && !p.state.airPlay && !p.state.paused, "a TV that wants a PIN first: the page hears it, the film goes on here");
  refuse = "";
  await p.playOnTv(tv); await sleep(1500);
  const first = asked.at(-1)!, here = Number(await mpv.get("time-pos"));
  check(near(first.position, here, 1.5) && near(p.state.position, first.position + 1.5, 2) && !!p.state.airPlay && !p.state.airPlay.connecting && !p.state.paused, `it goes on there from ${first.position.toFixed(1)}: the clock says ${p.state.position.toFixed(1)}`);
  check((await mpv.get("pause")) === "yes", "and stands still here");
  check(/#EXTM3U/.test(await stream(first.url)) && /CODECS="(hvc1|avc1)/.test(await stream(first.url)), "the server has the stream the TV was given");
  await p.togglePause(); await sleep(600);
  check(paused && p.state.paused, "pause");
  await p.togglePause(); await sleep(600);
  check(!paused && !p.state.paused, "play");
  await p.seek(200); await sleep(600);
  check(near(at, 200.5, 1.5) && near(p.state.position, at, 1), `jump to 200: ${p.state.position.toFixed(1)}`);
  await p.seekBy(-30); await sleep(400);
  check(near(at, 171, 2), `and 30 back: ${at.toFixed(1)}`);
  const sub = p.state.subOptions.find((o) => !o.selected && (o.jfIndex ?? -1) >= 0)!; // (Off is -1)
  await p.selectSub(sub); await sleep(600);
  const second = asked.at(-1)!;
  check(second !== first && near(second.position, 171, 3) && second.url.includes(`SubtitleStreamIndex=${sub.jfIndex}`) && /SubtitleMethod=Encode/.test(second.url), `another subtitle (${sub.label}): a new stream from ${second.position.toFixed(1)}, with it in the picture (${/Subtitle\w+=\w+/g[Symbol.match](second.url)})`);
  check(/#EXTM3U/.test(await stream(second.url)), "which the server has too");
  await p.selectSub(p.state.subOptions.find((o) => o.key === "off")!); await sleep(600);
  check(asked.at(-1) !== second && near(asked.at(-1)!.position, second.position + 0.6, 2) && !/SubtitleStreamIndex=/.test(asked.at(-1)!.url), "subtitles off: a new stream without them");
  await p.leaveTv(); await sleep(1500);
  check(!p.state.airPlay && stopped > 0 && near(Number(await mpv.get("time-pos")), at, 4) && !p.state.paused, `back here from ${at.toFixed(1)}: ${Number(await mpv.get("time-pos")).toFixed(1)}`);
  await p.close();
  settings = { ...settings, stillWatching: "disabled" };
  await p.playItem(eps[0], { startSeconds: 0 }); await playing(); await p.playOnTv(tv); await sleep(600);
  const before = asked.length;
  at = p.state.duration - 0.5; clearInterval(clock); say("stopped");
  check(await until("episode 2 on the TV", () => p.state.item?.Id === eps[1].Id && asked.length > before && p.state.position > 0.5, 30) && (await mpv.get("pause")) === "yes", "the next episode follows, on the TV");
  clearInterval(clock); say("stopped", "The connection to the Apple TV was lost."); await sleep(800);
  check(!p.state.airPlay && p.state.active && p.state.paused, "the TV goes away: paused here, where it was");
  await p.close(); clearInterval(clock); setTvBridge(null);
  settings = { ...settings, ...none };
}

console.log("\nCinema mode");
const realIntros = api.intros.bind(api);
api.intros = async () => ({ Items: [eps[0]], TotalRecordCount: 1, StartIndex: 0 }) as never;   // (the test server has no intro plugin)
await p.playItem(film, {}); await playing();
check(p.state.item?.Id === eps[0].Id, "the intro plays first");
await p.next(); await sleep(500); await playing();
check(p.state.item?.Id === film.Id && p.state.position < 20, "then the film, from its start");
await p.close();
await p.playItem(film, { startSeconds: 100 }); await playing();
check(p.state.item?.Id === film.Id, "none when continuing in the middle");
await p.close();
api.intros = realIntros;

console.log("\nWatching something again");
{
  settings = { ...settings, ...none, stillWatching: "disabled", enableThemeSongs: false };
  const raw = api as any;
  console.log(`     Jellyfin ${(await raw.get("/System/Info/Public")).Version}`);
  // The server only remembers a place in videos of 5 minutes and more: these are a minute long.
  const config = await raw.get("/System/Configuration");
  await raw.post("/System/Configuration", { ...config, MinResumeDurationSeconds: 5 });
  for (const e of eps) await api.setPlayed(e.Id, true);
  const on = async (i: Item) => until(i.Name ?? "", () => p.state.item?.Id === i.Id && !p.state.loading && p.state.position > 0, 30);
  await p.playItem(eps[1], { startSeconds: 25 }); await on(eps[1]); await sleep(4000);
  const left = p.state.position; await p.close(); await sleep(2000);
  // Marked as watched, as Jellyfin 12 leaves it (older servers take the mark away at the start).
  const kept = (await api.itemFull(eps[1].Id)).UserData;
  console.log(`     after stopping: watched ${kept?.Played}, at ${((kept?.PlaybackPositionTicks ?? 0) / 1e7).toFixed(1)}`);
  await api.updateUserData(eps[1].Id, { Played: true, PlaybackPositionTicks: kept?.PlaybackPositionTicks });
  for (const [what, item] of [["the episode", eps[1]], ["Play on its show", show], ["Play on its season", (await api.seasons(show.Id)).Items[0]]] as [string, Item][]) {
    const now = await api.itemFull(item.Id);
    await p.playItem(now, { resume: true }); await on(eps[1]); await sleep(1000);
    check(p.state.item?.Id === eps[1].Id && near(p.state.position, left + 1, 5), `${what} goes on where it was stopped (${p.state.item?.Name} at ${p.state.position.toFixed(1)}, stopped at ${left.toFixed(1)}, watched ${now.UserData?.Played})`);
    await p.close(); await sleep(1500);
    await api.updateUserData(eps[1].Id, { Played: true, PlaybackPositionTicks: kept?.PlaybackPositionTicks });
  }
  await p.playItem(eps[1], { startSeconds: 58 }); await until("its end", () => p.state.item?.Id !== eps[1].Id || !p.state.active, 30); await p.close(); await sleep(2000);
  const done = (await api.itemFull(eps[1].Id)).UserData;
  check(!!done?.Played && !done.PlaybackPositionTicks, "watched to its end: from the beginning next time");
  for (const e of eps) await api.setPlayed(e.Id, false);
  await raw.post("/System/Configuration", config);
}

console.log("\nThe queue, quick choices and failures");
{
  settings = { ...settings, ...none, stillWatching: "disabled", enableThemeSongs: false };
  const at = (i: Item) => until(i.Name ?? "", () => p.state.item?.Id === i.Id && !p.state.loading && p.state.position > 0, 30);
  const mark = async (s: number) => { await p.playItem(film, { startSeconds: s }); await playing(); await sleep(1500); await p.close(); await sleep(1500); };
  await mark(120);
  // "Play next" while a show plays: it's what comes after, also on the Up Next card.
  await p.playItem(eps[0], { startSeconds: 0 }); await at(eps[0]); await sleep(1500);
  await p.enqueue([film], true);
  check(p.state.queue[p.state.index + 1]?.Id === film.Id && p.state.upNext?.Id === film.Id, `"Play next" is up next (${p.state.upNext?.Name})`);
  const long = p.state.queue.length;
  await p.enqueue([eps[2]]);
  check(p.state.queue.length === long + 1 && p.state.queue[long].Id === eps[2].Id, "an episode added to the queue is that episode, not its whole show");
  await p.jumpTo(p.state.index + 1); await at(film);
  check(near(p.state.position, 121, 6), `picked from the queue, the film goes on where it was (${p.state.position.toFixed(1)})`);
  // Two choices right after each other: the last one plays, and only that.
  await p.close(); await sleep(500);
  mpv.opened.length = 0;
  void p.playItem(eps[0], { startSeconds: 0 }); await sleep(30); await p.playItem(film, { startSeconds: 60 }); await at(film); await sleep(2500);
  check(p.state.item?.Id === film.Id && !p.state.error && mpv.opened[mpv.opened.length - 1].includes(film.Id.replace(/-/g, "")), "two quick choices: the last one plays");
  check(near(p.state.position, 63, 6), `at its own place (${p.state.position.toFixed(1)})`);
  // Closed while it's still being opened: nothing starts afterwards.
  await p.close(); await sleep(500);
  mpv.opened.length = 0;
  void p.playItem(eps[0], { startSeconds: 0 }); await sleep(30); await p.close(); await sleep(3000);
  check(!p.state.active && (await mpv.get("idle-active")) === "yes", "closed at once: nothing plays on unseen");
  // The server can't be asked for the next one: that's said, and the one before it doesn't play on.
  await p.playItem(film, { startSeconds: 100 }); await at(film);
  await p.enqueue([eps[1]], true);
  const ask = api.playbackInfo.bind(api);
  (api as any).playbackInfo = async () => { throw new Error("The server isn't answering."); };
  await p.next(); await sleep(1000);
  check(!!p.state.error && p.state.item?.Id === eps[1].Id && (await mpv.get("idle-active")) === "yes", `a title that can't be opened says so (${JSON.stringify(p.state.error)}) and nothing plays underneath`);
  (api as any).playbackInfo = ask;
  await p.retry(); await at(eps[1]);
  check(!p.state.error, "Try again plays it");
  await p.close();
  // Autoplay off, credits skipped by themselves: the episode ends, the next one doesn't start.
  settings = { ...settings, autoNext: "off", segmentActions: { ...settings.segmentActions, Outro: "skip" } };
  const segments = api.segments.bind(api);
  (api as any).segments = async (id: string) => ({ Items: id === eps[0].Id ? [{ Id: "credits", ItemId: id, Type: "Outro", StartTicks: 30e7, EndTicks: 60e7 }] : [] });
  mpv.opened.length = 0;
  await p.playItem(eps[0], { startSeconds: 20 }); await at(eps[0]); await sleep(1500);
  await p.seek(31);
  // At its end the player closes, as always with autoplay off.
  check(await until("the end of the episode", () => !p.state.active, 30), "autoplay off: the episode ends after its skipped credits");
  await sleep(2000);
  check(!p.state.active && !mpv.opened.some((u) => u.includes(eps[1].Id.replace(/-/g, "")) || u.includes(eps[1].Id)), "and the next one doesn't start");
  await p.close();
  settings = { ...settings, autoNext: "smart" };
  await p.playItem(eps[0], { startSeconds: 20 }); await at(eps[0]); await sleep(1500);
  await p.seek(31);
  check(await until("episode 2 after the credits", () => p.state.item?.Id === eps[1].Id && p.state.position > 0, 30), "with autoplay on they do");
  (api as any).segments = segments;
  // Watching together: the arrow keys move the group too.
  const group: number[] = [];
  p.sync = { pause: async () => {}, unpause: async () => {}, seek: async (s) => { group.push(s); }, buffering() {}, ready() {} };
  const here = p.state.position; await p.seekBy(10); p.sync = null;
  check(group.length === 1 && near(group[0], here + 10, 3), `skipping 10 s in a group asks the group (${group.map((x) => x.toFixed(1))})`);
  await p.close();
  // The "Next episode" pop-up, the same as on the iPhone (TracksHost in its UI tests).
  settings = { ...settings, segmentActions: { ...DEFAULT_SETTINGS.segmentActions, Outro: "ask" }, creditsCountdown: DEFAULT_SETTINGS.creditsCountdown };
  check(DEFAULT_SETTINGS.creditsCountdown === 30, "it counts 30 seconds");
  const through = async (from: number, to: number) => {
    (api as any).segments = async (id: string) => ({ Items: id === eps[0].Id ? [{ Id: "credits", ItemId: id, Type: "Outro", StartTicks: from * 1e7, EndTicks: to * 1e7 }] : [] });
    await p.playItem(eps[0], { startSeconds: from - 8 }); await at(eps[0]); await sleep(1500);
    await p.seek(from + 0.5);
    let cards = 0, up = false, skip = false, last = 0, offered: string | undefined;
    for (let i = 0; i < 900 && p.state.item?.Id === eps[0].Id && p.state.active; i++) {
      const now = p.state.upNextCountdown !== null;
      if (now && !up) { cards++; offered = p.state.upNext?.Id; }
      up = now;
      if (p.state.activeSegment) skip = true;
      last = Math.max(last, p.state.position);
      await sleep(100);
    }
    await at(eps[1]);
    const next = p.state.item?.Id === eps[1].Id && offered === eps[1].Id;
    await p.close();
    return { cards, skip, last, next };
  };
  const length = (eps[0].RunTimeTicks ?? 0) / 1e7;
  settings = { ...settings, creditsCountdown: 5 };
  const r1 = await through(length - 25, length);
  check(r1.cards === 1 && !r1.skip && r1.next && r1.last < length - 10, `credits to the end: one pop-up, no skip button, then the next episode (${JSON.stringify(r1)})`);
  settings = { ...settings, creditsCountdown: 30 };
  const r2 = await through(length - 7, length);
  check(r2.cards === 1 && !r2.skip && r2.next && r2.last > length - 3, `short credits: it counts what's left (${JSON.stringify(r2)})`);
  const r3 = await through(length - 20, length - 10);
  check(r3.cards === 1 && r3.skip && r3.next && r3.last > length - 3, `more after the credits: a skip button, and one pop-up before the end (${JSON.stringify(r3)})`);
  (api as any).segments = segments;
  settings = { ...settings, segmentActions: { ...DEFAULT_SETTINGS.segmentActions } };
}

console.log("\nMusic");
const song = (await find({ includeItemTypes: ["Audio"] }))[0];
if (song) {
  await p.playItem(song, {}); await playing();
  check(p.state.isAudio && p.state.playMethod === "DirectPlay", "a song plays as stored");
  const full = await api.itemFull(song.Id), gain = Number(mpv.sets["volume-gain"]);
  console.log(`     server's gain ${full.NormalizationGain ?? "none"}, player's ${gain}`);
  check(full.NormalizationGain == null || near(gain, Math.min(12, full.NormalizationGain), 0.1), "its volume follows the server's measurement");
  await p.close();
} else check(false, "no song on the test server");

console.log("\nThe server takes what the menus and editors send");
const tries = async (what: string, f: () => Promise<boolean>) => { try { check(await f(), what); } catch (e) { check(false, `${what}: ${e}`); } };
const count = async (q: Record<string, unknown>) => (await api.items({ recursive: true, ...q } as never)).TotalRecordCount;
const movies = { includeItemTypes: ["Movie"] };
await tries("filter SD / HD", async () => (await count({ ...movies, isHd: false })) === 1 && (await count({ ...movies, isHd: true })) === 0);
await tries("filter 3D, discs, extras", async () => (await count({ ...movies, is3D: true })) === 0 && (await count({ ...movies, videoTypes: ["Dvd", "BluRay"] })) === 0 && (await count({ ...movies, hasSpecialFeature: true })) === 0 && (await count({ ...movies, hasTrailer: true })) === 0);
await tries("filter by theme song", async () => (await count({ includeItemTypes: ["Series"], hasThemeSong: true })) === 1);
await tries("filter specials", async () => (await count({ includeItemTypes: ["Episode"], parentIndexNumber: 0 })) === 0 && (await count({ includeItemTypes: ["Episode"], parentIndexNumber: 1 })) === 8);
await tries("filter by audio language", async () => { const f = await api.filters(undefined, ["Movie"]); console.log("     languages offered:", JSON.stringify(f.AudioLanguages), JSON.stringify(f.SubtitleLanguages)); return !f.AudioLanguages?.length || ((await count({ ...movies, audioLanguages: ["jpn"] })) === 1 && (await count({ ...movies, audioLanguages: ["fre"] })) === 0); });
for (const sortBy of ["Artist", "SeriesSortName", "IndexNumber", "DateLastContentAdded", "SeriesDatePlayed"]) await tries(`sort by ${sortBy}`, async () => (await count({ includeItemTypes: ["Episode", "Audio"], sortBy: [sortBy, "SortName"] })) > 0);
await tries("Next up with its options", async () => { const all = await api.nextUpWith({ nextUpMaxDays: 0, nextUpRewatching: false }); const some = await api.nextUpWith({ nextUpMaxDays: 30, nextUpRewatching: true }); return Array.isArray(all.Items) && Array.isArray(some.Items); });
await tries("grouping options", async () => Array.isArray(await api.get("/UserViews/GroupingOptions", { userId: api.userId })));
await tries("playlist: create, rename, open to everyone", async () => {
  const { Id } = await api.post<{ Id: string }>("/Playlists", { Name: "One", Ids: [film.Id], UserId: api.userId, MediaType: "Video", IsPublic: false });
  await api.post(`/Playlists/${Id}`, { Name: "Two", IsPublic: true });
  return (await api.get<{ OpenAccess: boolean }>(`/Playlists/${Id}`)).OpenAccess === true && (await api.item(Id)).Name === "Two";
});
await tries("collection: add and remove", async () => {
  const { Id } = await api.post<{ Id: string }>("/Collections", undefined, { name: "Set", ids: [film.Id] });
  const before = await api.items({ parentId: Id });
  await api.del(`/Collections/${Id}/Items`, { ids: [film.Id] });
  return before.Items.length === 1 && (await api.items({ parentId: Id })).Items.length === 0;
});
await tries("subtitles: upload", async () => {
  await api.post(`/Videos/${film.Id}/Subtitles`, { Language: "fre", Format: "srt", IsForced: true, IsHearingImpaired: false, Data: btoa("1\n00:00:01,000 --> 00:00:05,000\nBonjour\n") });
  for (let i = 0; i < 20; i++) { await sleep(1000); if ((await api.itemFull(film.Id)).MediaStreams?.some((x) => x.Type === "Subtitle" && /^fr/.test(x.Language ?? "") && x.IsForced)) return true; }
  return false;
});
if (song) await tries("lyrics: upload, read, delete", async () => {
  const saved = await api.request<any>("POST", `/Audio/${song.Id}/Lyrics`, { query: { fileName: "a.lrc" }, body: "[00:01.00]La la\n[00:03.00]La", contentType: "text/plain" });
  const there = await api.lyricsBecome(song.Id, saved);
  const l = await api.lyrics(song.Id);
  await api.del(`/Audio/${song.Id}/Lyrics`);
  return there && l.Lyrics?.[0]?.Text === "La la" && await api.lyricsBecome(song.Id, null);
});
await tries("images: order of backdrops", async () => {
  const png = (c: string) => execFileSync("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", `color=${c}:s=320x180`, "-frames:v", "1", "-c:v", "png", "-f", "image2pipe", "-"]).toString("base64");
  for (const c of ["red", "blue"]) await api.request("POST", `/Items/${film.Id}/Images/Backdrop`, { body: png(c), contentType: "image/png" });
  const tags = async () => (await api.item(film.Id)).BackdropImageTags ?? [];
  const before = await tags();
  await api.post(`/Items/${film.Id}/Images/Backdrop/1/Index`, undefined, { newIndex: 0 });
  const after = await tags();
  console.log("     ", before.join(","), "->", after.join(","));
  return before.length >= 2 && after[0] === before[1] && after[1] === before[0];
});
// The iPhone's way (exact start, subtitle turned on once the file is open): it must not start early either.
await tries("exact start with a subtitle turned on after opening", async () => {
  await mpv.set("hr-seek", "default"); await mpv.set("sid", "no"); await mpv.set("start", "185"); await mpv.set("pause", "no");
  const first: number[] = [];
  const off = mpv.onEvent((e) => { if (e.type === "file-loaded") void mpv.set("sid", "1"); else if (e.type === "property" && e.name === "time-pos" && e.value) first.push(Number(e.value)); });
  await mpv.command(["loadfile", filmFile, "replace"]); await sleep(1500); off();
  await mpv.command(["stop"]); await mpv.set("hr-seek", "no");
  console.log(`     first positions: ${first.slice(0, 4).map((x) => x.toFixed(1)).join(", ")}`);
  return first.length > 0 && Math.min(...first) > 184;
});
await tries("Edit metadata saves", async () => {
  const { metadataBody } = await import("../src/ui/metadata");
  const full = await api.item(film.Id);
  await api.post(`/Items/${film.Id}`, { ...metadataBody(full as never), Name: "Ramp again", OfficialRating: "PG-13", Tags: ["test"] });
  const now = await api.item(film.Id);
  return now.Name === "Ramp again" && now.OfficialRating === "PG-13";
});
await mpv.command(["quit"]).catch(() => {});
console.log(failed ? `\n${failed} FAILED` : "\nall fine");
process.exit(failed ? 1 : 0);
