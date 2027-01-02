// The player: picks what to play, asks Jellyfin for the stream, drives mpv, maps tracks between
// Jellyfin and mpv, reports progress, skips intros/credits (Media Segments), and plays the next
// episode. mpv plays every container/codec FFmpeg knows, so the file is played as stored
// (direct play) unless a lower quality is chosen, which asks the server to transcode.

import { airPlayProfile, getTvBridge, NEEDS_PAIRING, TvEngine, tvSubtitle, type TvDevice, type TvStatus } from "./airplay";
import { invoke } from "@tauri-apps/api/core";
import { ApiError, appFetch, type Jellyfin } from "./api";
import { type Engine, type EngineEvent, getEngine } from "./engine";
import { DEFAULT_SETTINGS, STILL_WATCHING, SUBTITLE_COLORS, subtitleFont, type Settings, type SubtitleStyle } from "./settings";
import type { Chapter, Item, MediaSegment, MediaSource, MediaStream, TrickplayInfo, UserConfiguration } from "./types";
import { isSpecialsSeason, rewatching, secondsToTicks, startEpisode, throughLastEpisode, ticksToSeconds } from "./types";
import { mergeSegments, SKIP_DB_TYPES, skipDbSegments, skipLookup } from "./skipdb";
import { aniListLibrary } from "./anilist";
import { supToMatroska } from "./pgs";
import { chooseTracks, handPicks, pickOf, rememberPick } from "./tracks";

export interface MpvTrack {
  id: number;
  type: "video" | "audio" | "sub";
  title?: string;
  lang?: string;
  codec?: string;
  external?: boolean;
  "external-filename"?: string;
  default?: boolean;
  forced?: boolean;
  selected?: boolean;
  "ff-index"?: number;
  "src-id"?: number;
  "demux-channel-count"?: number;
  "demux-w"?: number;
  "demux-h"?: number;
  "hearing-impaired"?: boolean;
}

export interface TrackOption {
  key: string; // stable key for the UI
  label: string;
  detail?: string;
  /** mpv's track id (null = off). */
  mpvId: number | null;
  /** Jellyfin MediaStream.Index (reported back to the server). */
  jfIndex: number | null;
  /** External subtitle not loaded into mpv yet. */
  pendingUrl?: string;
  /** Drawn into the picture by the server (converted video): changing it starts the stream again. */
  burned?: boolean;
  selected: boolean;
}

export type PlayMethod = "DirectPlay" | "DirectStream" | "Transcode";

export interface PlayerState {
  active: boolean;
  item: Item | null;
  queue: Item[];
  index: number;
  loading: boolean;
  error: string | null;
  paused: boolean;
  buffering: boolean;
  bufferingPercent: number;
  position: number; // seconds
  duration: number;
  cachedUntil: number; // seconds of demuxer cache ahead
  volume: number;
  muted: boolean;
  speed: number;
  subDelay: number;
  audioDelay: number;
  subScale: number;
  subPos: number;
  aspect: string; // "-1" auto, "16:9", ...
  videoFit: Settings["videoFit"];
  zoom: number;
  tracks: MpvTrack[];
  audioOptions: TrackOption[];
  subOptions: TrackOption[];
  secondarySid: number | null;
  chapters: Chapter[];
  segments: MediaSegment[];
  activeSegment: MediaSegment | null;
  trickplay: { info: TrickplayInfo; mediaSourceId: string } | null;
  mediaSource: MediaSource | null;
  playMethod: PlayMethod;
  maxBitrate: number;
  playSessionId: string | null;
  upNext: Item | null;
  upNextCountdown: number | null;
  ended: boolean;
  isAudio: boolean;
  hwdec: string;
  videoCodec: string;
  stats: Record<string, string>;
  repeat: "none" | "one" | "all";
  shuffle: boolean;
  abLoop: [number | null, number | null];
  /** "Are you still watching?" is on screen; nothing plays on until it's answered. */
  stillWatching: boolean;
  /** A theme video plays behind the page (nothing else is playing). */
  themeVideo: boolean;
  /** The Apple TV this plays on (or is about to). */
  airPlay: { id: string; name: string; connecting: boolean } | null;
}

const OBSERVED = [
  "pause", "time-pos", "duration", "paused-for-cache", "cache-buffering-state", "demuxer-cache-time", "volume", "mute", "speed",
  "track-list", "aid", "sid", "secondary-sid", "sub-delay", "audio-delay", "hwdec-current", "current-tracks/video/codec",
  "sub-scale", "sub-pos", "video-aspect-override", "video-zoom", "display-fps", "container-fps",
];

/** Does this video judder on this display without smooth motion? Each frame is held for a whole
 *  number of refreshes, so unless refresh ÷ frame rate is (close to) a whole number, frames alternate
 *  between two lengths: 23.976 fps on 165 Hz is 6.88 refreshes a frame (7, 7, 7, 7, 7, 7, 7, 6…, a
 *  6 ms hitch every ~8 frames); on 60 Hz it's 2.5 (3:2 pulldown). 144 Hz (6.006) and 120 Hz don't. */
export function judders(displayFps: number, videoFps: number): boolean {
  if (!(displayFps > 0 && videoFps > 0)) return false;
  const ratio = displayFps / videoFps;
  if (ratio < 1) return false; // more frames than refreshes: frames have to be dropped either way
  return Math.abs(ratio - Math.round(ratio)) > 0.02;
}

/** Milliseconds between two redraws of the position: 1/2400 of the length, at most 1/10 s. */
export function barInterval(duration: number): number {
  return duration > 0 ? Math.min(100, Math.max(4, duration / 2.4)) : 100;
}

export function smoothMotionOn(mode: Settings["smoothMotion"], displayFps: number, videoFps: number): boolean {
  return mode === "on" || (mode === "auto" && judders(displayFps, videoFps));
}

const initial = (settings: Settings): PlayerState => ({
  active: false, item: null, queue: [], index: 0, loading: false, error: null, paused: false, buffering: false, bufferingPercent: 0,
  position: 0, duration: 0, cachedUntil: 0, volume: settings.volume, muted: false, speed: settings.defaultSpeed, subDelay: 0, audioDelay: 0,
  subScale: 1, subPos: 100, aspect: "-1", videoFit: settings.videoFit, zoom: 0, tracks: [], audioOptions: [], subOptions: [], secondarySid: null,
  chapters: [], segments: [], activeSegment: null, trickplay: null, mediaSource: null, playMethod: "DirectPlay", maxBitrate: 0,
  playSessionId: null, upNext: null, upNextCountdown: null, ended: false, isAudio: false, hwdec: "", videoCodec: "", stats: {},
  repeat: "none", shuffle: false, abLoop: [null, null], stillWatching: false, themeVideo: false, airPlay: null,
});

export interface PlayOptions {
  /** Continue where you left off (unless Settings say to start over). */
  resume?: boolean;
  startSeconds?: number;
  mediaSourceId?: string;
  audioIndex?: number;
  subtitleIndex?: number;
  /** The tracks above were picked by hand (on the title's page), not kept from a restarted stream. */
  byHand?: boolean;
  /** Play these items in order, starting at `startIndex`. */
  queue?: Item[];
  startIndex?: number;
  shuffle?: boolean;
}

/** The Up next card comes up this long before the end of an episode (as on the iPhone). */
const UP_NEXT_LEAD_SECONDS = 30;

/** What the title in the player opens: an episode's show, a movie itself. A file from this computer has no page. */
export function titlePage(item: Item): Item | null {
  if (item.Id.startsWith("local:")) return null;
  return item.Type === "Episode" && item.SeriesId ? { Id: item.SeriesId, Type: "Series", Name: item.SeriesName ?? undefined } : item;
}

export class PlayerController {
  state: PlayerState;
  private listeners = new Set<() => void>();
  private tv = new TvEngine(getEngine());
  private engine: Engine = this.tv;
  private started = false;
  private unsub: (() => void) | null = null;
  private progressTimer: ReturnType<typeof setInterval> | null = null;
  private countdownTimer: ReturnType<typeof setInterval> | null = null;
  /** The Up next card counts down to the end of the file (not its own countdown). */
  private countdownUntilEnd = false;
  /** Local subtitle copies (pgs.ts) the current file uses: removed when it ends. */
  private tempSubs: string[] = [];
  private skippedSegments = new Set<string>();
  private seriesCache = new Map<string, { series: Item; animeLibrary: boolean }>();   // by series (or movie) ID
  private reportedStart = false;
  private loadToken = 0;
  /** Counts what was asked to play: only the newest may report that it failed. */
  private asked = 0;
  /** What the current title was opened with, for Try again. */
  private openedWith: PlayOptions = {};
  private pendingStart: { audio?: number; sub?: number } = {};
  /** The quality picked in the player, for this session (null: what Settings say; 0: original). */
  private chosenBitrate: number | null = null;
  /** The account's settings on the server (languages, subtitle mode), read again for every video. */
  private account: UserConfiguration | null = null;
  private upNextDismissed = false;

  /** SyncPlay: while in a group, play/pause/seek go through the server. */
  sync: { pause(): Promise<unknown>; unpause(): Promise<unknown>; seek(s: number): Promise<unknown>; buffering(): void; ready(): void } | null = null;
  onDataChanged: (() => void) | null = null;
  /** The server knows how far this was watched. */
  onWatched: ((item: Item) => void) | null = null;
  onError: ((msg: string) => void) | null = null;
  /** Your account's settings, as the server has them now. */
  onAccount: ((config: UserConfiguration) => void) | null = null;
  /** A video is playing (keep the screen on) or not (paused, stopped, music). */
  onKeepAwake: ((on: boolean) => void) | null = null;
  private awake = false;

  private getApi: () => Jellyfin | null;
  private getSettings: () => Settings;
  // Smooth motion: on when the setting says so, or (automatic) when this video judders on this display.
  private displayFps = 0;
  private videoFps = 0;
  private smooth = false;
  private get wantSmooth() { return smoothMotionOn(this.getSettings().smoothMotion, this.displayFps, this.videoFps); }
  /** Asks mpv for the display's and the video's frame rates. mpv announces the display's rate once,
   *  when its video output starts with the player (before the page listens) and again only if it
   *  changes (another monitor), so waiting for that announcement left Automatic seeing 0 Hz and off. */
  private async readMotionRates() {
    const get = async (n: string) => Number(await this.engine.get(n).catch(() => null)) || 0;
    const [display, container, estimated] = await Promise.all([get("display-fps"), get("container-fps"), get("estimated-vf-fps")]);
    if (display > 0) this.displayFps = display;
    if (container > 0 || estimated > 0) this.videoFps = container || estimated;
    await this.applyMotion();
  }
  private async applyMotion() {
    const want = this.wantSmooth;
    if (want === this.smooth || !this.started) return;
    this.smooth = want;
    for (const [k, v] of Object.entries(motionOptions(want))) await this.engine.set(k, v).catch(() => {});
  }
  constructor(getApi: () => Jellyfin | null, getSettings: () => Settings) {
    this.getApi = getApi;
    this.getSettings = getSettings;
    this.state = initial(getSettings());
  }

  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => void this.listeners.delete(fn);
  };
  version = 0;
  /** The page shows the position now (controls up, music playing): off, it redraws once a second. */
  private timeShown = true;
  setTimeShown(on: boolean) {
    if (on === this.timeShown) return;
    this.timeShown = on;
    if (on) this.emit();
  }
  private emit() {
    this.version++;
    for (const fn of this.listeners) fn();
  }
  private patch(p: Partial<PlayerState>) {
    this.state = { ...this.state, ...p };
    // The screen stays on while a video plays, like mpv does on its own window (Windows); on
    // Linux the app has to ask the desktop itself (keep_awake.rs). Not while "Are you still watching?"
    // waits for an answer: nobody may be there.
    const st = this.state;
    const awake = st.active && !st.paused && !st.ended && !st.stillWatching && !st.isAudio && !st.error;
    if (awake !== this.awake) { this.awake = awake; this.onKeepAwake?.(awake); }
    this.emit();
  }

  private get api(): Jellyfin {
    const api = this.getApi();
    if (!api) throw new Error("Not signed in.");
    return api;
  }

  // MARK: What to play

  /** Plays any item: folders, series, seasons, albums and playlists play their contents. */
  async playItem(item: Item, opts: PlayOptions = {}) {
    try {
      const { queue, index } = opts.queue ? { queue: opts.queue, index: opts.startIndex ?? 0 } : await this.resolveQueue(item, opts.shuffle);
      // (Also when another device asks for a title that's gone: no spinner without an end.)
      if (!queue[index]) throw new Error("There's nothing to play here.");
      let q = queue;
      if (opts.shuffle && opts.queue) q = shuffled(queue);
      await this.start(q, index, { ...opts, byHand: true });
    } catch (e) {
      this.fail(e);
    }
  }

  private async resolveQueue(item: Item, shuffle?: boolean): Promise<{ queue: Item[]; index: number }> {
    const api = this.api;
    const fields = ["MediaSources", "Chapters", "Trickplay", "PrimaryImageAspectRatio", "Overview"];
    switch (item.Type) {
      case "Series": {
        if (shuffle) {
          const r = await api.items({ parentId: item.Id, recursive: true, includeItemTypes: ["Episode"], sortBy: ["Random"], limit: 300, fields });
          return { queue: r.Items, index: 0 };
        }
        const all = await api.episodes(item.Id, { limit: 2000 });
        const eps = all.Items.filter((e) => e.LocationType !== "Virtual");
        // Next up: the first episode not watched (resuming a started one first).
        const [next, seasons] = await Promise.all([
          api.nextUp({ seriesId: item.Id, limit: 1, enableResumable: true, disableFirstEpisode: false }).catch(() => null),
          api.seasons(item.Id).catch(() => null),
        ]);
        // Where you were, else Season 1; specials only once the seasons are watched.
        const specials = new Set((seasons?.Items ?? []).filter(isSpecialsSeason).map((s) => s.Id));
        const start = startEpisode(eps, next?.Items[0], specials);
        const index = Math.max(0, start ? eps.findIndex((e) => e.Id === start.Id) : 0);
        return { queue: throughLastEpisode(eps, index, specials), index };
      }
      case "Season": {
        const r = await api.episodes(item.SeriesId ?? item.ParentId ?? "", { seasonId: item.Id, limit: 2000 });
        const eps = r.Items.filter((e) => e.LocationType !== "Virtual");
        if (shuffle) return { queue: shuffled(eps), index: 0 };
        const again = rewatching(eps);
        const index = again ? eps.indexOf(again) : Math.max(0, eps.findIndex((e) => !e.UserData?.Played));
        return { queue: eps, index };
      }
      case "Episode": {
        // The whole series around it, for next/previous.
        if (item.SeriesId) {
          const [r, seasons] = await Promise.all([
            api.episodes(item.SeriesId, { limit: 2000 }).catch(() => null),
            api.seasons(item.SeriesId).catch(() => null),
          ]);
          const specials = new Set((seasons?.Items ?? []).filter(isSpecialsSeason).map((s) => s.Id));
          const eps = r?.Items.filter((e) => e.LocationType !== "Virtual") ?? [];
          const index = eps.findIndex((e) => e.Id === item.Id);
          if (index >= 0) return { queue: throughLastEpisode(eps, index, specials), index };
        }
        return { queue: [item], index: 0 };
      }
      case "Playlist": {
        const r = await api.get<{ Items: Item[] }>(`/Playlists/${item.Id}/Items`, { userId: api.userId, fields });
        return { queue: shuffle ? shuffled(r.Items) : r.Items, index: 0 };
      }
      case "MusicAlbum": {
        const r = await api.items({ parentId: item.Id, includeItemTypes: ["Audio"], sortBy: ["ParentIndexNumber", "IndexNumber", "SortName"], fields });
        return { queue: shuffle ? shuffled(r.Items) : r.Items, index: 0 };
      }
      case "MusicArtist": {
        const r = await api.items({ artistIds: [item.Id], recursive: true, includeItemTypes: ["Audio"], sortBy: shuffle ? ["Random"] : ["Album", "ParentIndexNumber", "IndexNumber"], limit: 500, fields });
        return { queue: r.Items, index: 0 };
      }
      case "MusicGenre":
      case "Genre": {
        const r = await api.items({ genreIds: [item.Id], recursive: true, includeItemTypes: ["Audio", "Movie", "Episode"], sortBy: ["Random"], limit: 200, fields });
        return { queue: r.Items, index: 0 };
      }
      case "BoxSet":
      case "Folder":
      case "CollectionFolder":
      case "PhotoAlbum": {
        const r = await api.items({ parentId: item.Id, recursive: true, isFolder: false, mediaTypes: ["Video", "Audio"], sortBy: shuffle ? ["Random"] : ["SortName"], limit: 500, fields });
        return { queue: r.Items, index: 0 };
      }
      default:
        return { queue: [item], index: 0 };
    }
  }

  async playNow(items: Item[], startIndex = 0) {
    await this.start(items, startIndex, {});
  }

  /** Adds to the queue, right after what's playing or at its end (or plays, if nothing is playing).
   *  An episode is just that episode, not its show. */
  async enqueue(items: Item[], next = false) {
    const parts = await Promise.all(items.map((i) => (i.Type === "Episode" ? { queue: [i], index: 0 } : this.resolveQueue(i))));
    const queue = parts.flatMap((x) => x.queue);
    if (!queue.length) throw new Error("There's nothing to play here.");
    if (!this.state.active) return this.start(queue, parts[0].index, {});
    const q = [...this.state.queue];
    if (next) q.splice(this.state.index + 1, 0, ...queue);
    else q.push(...queue);
    this.patch({ queue: q });
    await this.findUpNext();
  }

  // MARK: Starting

  private async ensureEngine() {
    if (this.started) return;
    const s = this.getSettings();
    await this.engine.start(mpvOptions(s), OBSERVED);
    this.unsub?.(); // mpv had shut down by itself: not a second time
    this.unsub = this.engine.onEvent((e) => this.onEngine(e));
    this.started = true;
  }

  private async start(queue: Item[], index: number, opts: PlayOptions) {
    const asked = ++this.asked;
    const prev = this.state;
    const hadTheme = !!this.theme;
    this.theme = null;
    this.themeWanted = null;
    this.afterAsking = null;
    this.chosenBitrate = null;
    this.watchedInARow.clear();
    this.sessionStart = this.lastInput = Date.now();
    if (prev.active && prev.item) await this.reportStop();
    this.patch({
      ...initial(this.getSettings()), active: true, loading: true, queue, index, repeat: prev.repeat, shuffle: prev.shuffle,
      volume: prev.active ? prev.volume : this.getSettings().volume, muted: prev.muted,
    });
    try {
      await this.ensureEngine();
      if (hadTheme) {
        await this.engine.command(["stop"]).catch(() => {});
        await this.engine.set("panscan", "0").catch(() => {});
      }
      const intros = await this.introsFor(queue[index], opts);
      if (intros.length) {
        // They play first; the title itself then starts with what was chosen for it (audio, version…).
        this.afterIntros = { id: queue[index].Id, opts };
        this.patch({ queue: [...queue.slice(0, index), ...intros, ...queue.slice(index)] });
        // An intro that can't be opened doesn't hold up the title.
        await this.open(index, {}).catch(() => (asked === this.asked ? this.open(index + intros.length, { startSeconds: 0 }) : undefined));
      } else await this.open(index, opts);
    } catch (e) {
      await this.couldNotOpen(e, asked);
    }
  }

  /** Opens a title of the queue; if that fails, the player says why and offers Try again. */
  private async load(index: number, opts: PlayOptions = {}): Promise<void> {
    const asked = ++this.asked;
    try { await this.open(index, opts); } catch (e) { await this.couldNotOpen(e, asked); }
  }

  private async couldNotOpen(e: unknown, asked: number) {
    // Something else was started (or the player closed) meanwhile: that failure is no longer news.
    if (asked !== this.asked || !this.state.active) return;
    this.fail(e);
    await this.engine.command(["stop"]).catch(() => {}); // the video before it doesn't play on underneath
  }

  /** Try again after a failure: the same title, version and tracks, from where it was. */
  async retry() {
    const st = this.state;
    await this.load(st.index, { ...this.openedWith, byHand: false, ...(st.position > 1 ? { startSeconds: st.position } : {}) });
  }

  private async open(index: number, opts: PlayOptions = {}): Promise<void> {
    const token = ++this.loadToken;
    // A local file needs no server (it plays even before signing in).
    const api = this.getApi();
    const s = this.getSettings();
    const base = this.state.queue[index];
    if (!base) return;
    if (this.afterIntros?.id === base.Id) { opts = { ...this.afterIntros.opts, ...opts, queue: undefined }; this.afterIntros = null; }
    this.openedWith = { ...opts, queue: undefined };
    if (base.Type === "Episode") this.watchedInARow.add(base.Id);
    this.clearUpNext();
    // The previous episode's "next" (often this very episode) must not carry over: on the last
    // episode nothing comes next and no pop-up may appear.
    if (this.state.upNext) this.patch({ upNext: null });
    this.skippedSegments.clear();
    this.reportedStart = false;
    this.upNextDismissed = false;
    // A file opened with the app from this PC: mpv plays it directly, nothing goes to the server.
    if (base.Id.startsWith("local:")) {
      this.patch({ index, item: base, loading: true, error: null, ended: false, position: 0, duration: 0, tracks: [], audioOptions: [], subOptions: [], chapters: [], segments: [], trickplay: null, activeSegment: null, mediaSource: null, playMethod: "DirectPlay", isAudio: false });
      await this.engine.set("start", "none");
      await this.engine.set("aid", "auto").catch(() => {});
      await this.engine.set("sid", "auto").catch(() => {});
      await this.engine.set("pause", "no");
      await this.engine.command(["loadfile", base.Path ?? base.Id.slice(6), "replace"]);
      return;
    }
    if (!api) throw new Error("Not signed in.");
    this.patch({ index, item: base, loading: true, error: null, ended: false, stillWatching: false, position: 0, duration: ticksToSeconds(base.RunTimeTicks), tracks: [], audioOptions: [], subOptions: [], chapters: [], segments: [], trickplay: null, activeSegment: null, stats: {}, abLoop: [null, null] });

    // The item's details and the server's stream decision are fetched together when where to start
    // is already known (no "Resume?" question), instead of one after the other.
    const music = base.MediaType === "Audio" || base.Type === "Audio" || base.Type === "AudioBook";
    const maxBitrate = this.chosenBitrate !== null && !music ? this.chosenBitrate : (music ? (this.isRemote() ? s.maxMusicBitrate : 0) : this.isRemote() ? s.maxBitrateRemote : s.maxBitrateLocal);
    const fetchInfo = (startSeconds: number) => api.playbackInfo(base.Id, {
      StartTimeTicks: secondsToTicks(startSeconds),
      MediaSourceId: opts.mediaSourceId,
      AudioStreamIndex: opts.audioIndex,
      SubtitleStreamIndex: opts.subtitleIndex,
      MaxStreamingBitrate: maxBitrate || undefined,
      // With a limit, the server still hands over files that are within it as they are.
      EnableDirectPlay: true,
      EnableDirectStream: true,
      EnableTranscoding: true,
      AllowVideoStreamCopy: true,
      AllowAudioStreamCopy: true,
      AutoOpenLiveStream: true,
      AlwaysBurnInSubtitleWhenTranscoding: s.burnInWhenTranscoding,
      DeviceProfile: deviceProfile(maxBitrate, s),
    });
    const knownSaved = base.UserData ? ticksToSeconds(base.UserData.PlaybackPositionTicks) : null;
    const knownStart = opts.startSeconds !== undefined ? opts.startSeconds
      : !opts.resume ? 0
      : knownSaved === null ? null
      : knownSaved <= 5 ? 0
      : s.resumeBehavior === "start" ? 0
      : knownSaved;
    const early = knownStart !== null ? fetchInfo(knownStart) : null;
    early?.catch(() => {});
    const [item, account] = await Promise.all([api.itemFull(base.Id).catch(() => base), api.me().catch(() => null)]);
    if (token !== this.loadToken) return;
    if (account?.Configuration) { this.account = account.Configuration; this.onAccount?.(this.account); }
    const isAudio = item.MediaType === "Audio" || item.Type === "Audio" || item.Type === "AudioBook";

    // Where to start.
    let start = opts.startSeconds ?? 0;
    const saved = ticksToSeconds(item.UserData?.PlaybackPositionTicks);
    // Where you left off, without asking (as on the iPhone); "Start over" in Settings plays from the start.
    if (opts.startSeconds === undefined && opts.resume && saved > 5 && s.resumeBehavior !== "start") start = saved;

    // Direct play first (the file as stored, decoded by mpv). Remuxing (direct stream) and then
    // transcoding are fallbacks only, for when the server can't hand over the file as is, or when a
    // lower quality is chosen on purpose.
    const info = early && knownStart === start ? await early : await fetchInfo(start);
    if (token !== this.loadToken) return;
    if (info.ErrorCode) throw new Error(info.ErrorCode === "NotAllowed" ? "Your account isn't allowed to play this." : info.ErrorCode === "RateLimitExceeded" ? "The server's streaming limit was reached." : "The server couldn't find a way to stream this.");
    const source = (opts.mediaSourceId && info.MediaSources.find((m) => m.Id === opts.mediaSourceId)) || info.MediaSources[0];
    if (!source) throw new Error("This item has no playable file.");

    let url: string;
    let method: PlayMethod;
    if (source.Protocol === "Http" && source.Path && source.IsRemote && !maxBitrate) {
      method = "DirectPlay";
      url = source.Path; // a remote URL (e.g. .strm) mpv opens itself
    } else if (source.SupportsDirectPlay) {
      method = "DirectPlay";
      url = api.staticStreamUrl(item.Id, source.Id ?? item.Id, info.PlaySessionId, source.Container, isAudio);
    } else if (source.SupportsDirectStream && !maxBitrate) {
      method = "DirectStream";
      url = api.staticStreamUrl(item.Id, source.Id ?? item.Id, info.PlaySessionId, source.Container, isAudio);
    } else if (source.TranscodingUrl) {
      method = "Transcode";
      url = api.server + source.TranscodingUrl + (/[?&](ApiKey|api_key)=/.test(source.TranscodingUrl) ? "" : `&ApiKey=${encodeURIComponent(api.token ?? "")}`);
    } else {
      throw new Error("The server offered no way to play this file.");
    }
    if (source.LiveStreamId && method !== "Transcode" && url.includes("/stream")) url += `&LiveStreamId=${encodeURIComponent(source.LiveStreamId)}`;

    if (opts.byHand && !isAudio) this.rememberTracks(item, source.MediaStreams ?? [], opts.audioIndex, opts.subtitleIndex);
    const trickplay = pickTrickplay(item, source.Id ?? item.Id);
    if (method === "Transcode" && !isAudio && opts.audioIndex === undefined) {
      // The server puts one audio track (and a burned-in subtitle) into a converted video: the ones you
      // chose last (or set in Settings) have to be asked for.
      const want = this.wantedTracks(source.MediaStreams ?? [], { audio: source.DefaultAudioStreamIndex ?? undefined, sub: opts.subtitleIndex ?? source.DefaultSubtitleStreamIndex ?? undefined }, opts, item);
      if (want.audio !== undefined && (want.audio !== source.DefaultAudioStreamIndex || (want.sub ?? -1) !== (opts.subtitleIndex ?? source.DefaultSubtitleStreamIndex ?? -1)))
        return this.open(index, { ...opts, byHand: false, startSeconds: start, audioIndex: want.audio, subtitleIndex: want.sub ?? -1 });
    }
    this.chosenTracks = { audioIndex: opts.audioIndex, subtitleIndex: opts.subtitleIndex };
    this.pendingStart = { audio: opts.audioIndex ?? source.DefaultAudioStreamIndex ?? undefined, sub: opts.subtitleIndex ?? source.DefaultSubtitleStreamIndex ?? undefined };
    this.patch({
      item, mediaSource: source, playMethod: method, playSessionId: info.PlaySessionId ?? null, chapters: item.Chapters ?? [], isAudio,
      trickplay: s.trickplay ? trickplay : null, maxBitrate,
    });

    // A converted video is an HLS stream of the whole title (the server ignores the start time for
    // those): it's opened at the start position like a file. Only a plain converted stream (music)
    // begins at the start position by itself.
    const cut = method === "Transcode" && (source.TranscodingSubProtocol ?? "").toLowerCase() !== "hls" && !/\.m3u8/i.test(source.TranscodingUrl ?? "");
    const startAt = cut ? 0 : start;
    const gain = isAudio ? await this.musicGain(api, item) : 0;
    if (token !== this.loadToken) return;
    await this.engine.set("start", startAt > 0 ? String(startAt) : "none");
    const headers = source.RequiredHttpHeaders ? Object.entries(source.RequiredHttpHeaders).map(([k, v]) => `${k}: ${v}`) : [];
    await this.engine.set("http-header-fields", headers.join(","));
    await this.engine.set("force-media-title", mediaTitle(item));
    await this.engine.set("volume-gain", String(gain)).catch(() => {});
    if (token !== this.loadToken) return;
    await this.presetTracks(source, method, isAudio, opts);
    // mpv keeps "paused" from the last video: a new one always starts playing (on the TV: over there, not here).
    await this.engine.set("pause", this.tvDevice ? "yes" : "no");
    if (token !== this.loadToken) return; // closed, or something else chosen, meanwhile
    this.firstPicture = new Promise((r) => { this.pictureShown = r; });
    await this.engine.command(["loadfile", url, "replace"]);
    this.transcodeOffset = cut ? start : 0;
    this.transcoded = method === "Transcode" ? { audio: this.pendingStart.audio, sub: this.pendingStart.sub } : {};
    if (method !== "DirectPlay") this.onError?.(method === "Transcode" ? "This file is being transcoded by the server (it couldn't be direct played)." : "This file is being remuxed by the server (it couldn't be direct played).");

    // Segments (intro/credits) and next episode, in the background.
    void this.loadSegments(api, item, token);
  }

  /** The server's media segments; what it has none of comes from the open skip databases. */
  private async loadSegments(api: Jellyfin, item: Item, token: number) {
    const server = await api.segments(item.Id).then((r) => r.Items ?? []).catch(() => [] as MediaSegment[]);
    if (token !== this.loadToken) return;
    this.patch({ segments: server });
    const s = this.getSettings();
    if (!s.skipDatabase || (item.Type !== "Episode" && item.Type !== "Movie")) return;
    const have = new Set(server.map((x) => x.Type));
    const wanted = SKIP_DB_TYPES.filter((t) => !have.has(t) && (s.segmentActions[t] ?? "none") !== "none");
    if (!wanted.length) return;
    try {
      // The series (for its provider IDs) and whether it sits in an Anime / Anime Movies library.
      const ownerId = item.Type === "Episode" ? item.SeriesId : item.Id;
      if (!ownerId) return;
      let owner = this.seriesCache.get(ownerId);
      if (!owner) {
        const [series, ancestors] = await Promise.all([
          item.Type === "Episode" ? api.item(ownerId) : Promise.resolve(item),
          api.ancestors(ownerId).catch(() => [] as Item[]),
        ]);
        owner = { series, animeLibrary: ancestors.some((a) => aniListLibrary(a.Name) !== null) };
        if (this.seriesCache.size >= 50) this.seriesCache.clear();
        this.seriesCache.set(ownerId, owner);
      }
      const lookup = skipLookup(item, item.Type === "Episode" ? owner.series : null, owner.animeLibrary);
      if (!lookup) return;
      const found = await skipDbSegments(lookup, wanted);
      if (token === this.loadToken && found.length) this.patch({ segments: mergeSegments(server, found) });
    } catch { /* no times from the databases: the server's stay */ }
  }

  private lastTimeEmit = 0;
  private timeEmitTimer: ReturnType<typeof setTimeout> | undefined;

  /** Transcoded streams start at 0 where the file is at `transcodeOffset`. */
  private transcodeOffset = 0;

  private isRemote(): boolean {
    try {
      const host = new URL(this.api.server).hostname;
      return !(host === "localhost" || /^(127\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)/.test(host) || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa"));
    } catch {
      return false;
    }
  }

  // MARK: Engine events

  private onEngine(e: EngineEvent) {
    // A theme song is no playback: no progress, no controls, nothing told to the server.
    if (this.theme && !this.state.active) {
      if (e.type === "end-file" && (e.reason === "eof" || e.reason === "error")) void this.nextTheme();
      else if (e.type === "file-loaded" && this.theme.video) this.patch({ themeVideo: true });
      else if (e.type === "shutdown") this.started = false;
      return;
    }
    switch (e.type) {
      case "property": this.onProperty(e.name, e.value); break;
      case "file-loaded": void this.onFileLoaded(); void this.readMotionRates(); break;
      case "playback-restart": this.pictureShown(); this.patch({ loading: false, buffering: false }); this.sync?.ready(); void this.readMotionRates(); break;
      case "end-file": this.removeTempSubs(); void this.onEndFile(e.reason, e.error); break;
      case "shutdown": this.started = false; break;
      default: break;
    }
  }

  private onProperty(name: string, value: string | null) {
    const num = (v: string | null, d = 0) => (v === null || v === "" ? d : Number(v));
    const flag = (v: string | null) => v === "yes" || v === "true";
    switch (name) {
      case "pause": this.patch({ paused: flag(value) }); this.scheduleProgress(); break;
      case "time-pos": {
        const pos = num(value) + this.transcodeOffset;
        this.state = { ...this.state, position: pos };
        const segment = this.state.activeSegment;
        this.onTime(pos);
        if (segment !== this.state.activeSegment) this.emit(); // the skip button, at once
        // mpv reports the position every video frame. The controls redraw as often as the bar can visibly
        // move (half a pixel at a time on a wide bar: 10 times a second for a film, more for a short
        // song), and with no position on screen it's only kept up to date.
        const now = performance.now(), every = this.timeShown ? barInterval(this.state.duration) : 1000;
        if (now - this.lastTimeEmit >= every) { this.lastTimeEmit = now; this.emit(); }
        else if (this.timeShown && !this.timeEmitTimer) this.timeEmitTimer = setTimeout(() => { this.timeEmitTimer = undefined; this.lastTimeEmit = performance.now(); this.emit(); }, every);
        break;
      }
      case "duration": if (value !== null) this.patch({ duration: num(value) + this.transcodeOffset }); break;
      case "paused-for-cache": this.patch({ buffering: flag(value) }); if (flag(value)) this.sync?.buffering(); else this.sync?.ready(); break;
      case "cache-buffering-state": this.patch({ bufferingPercent: num(value) }); break;
      case "demuxer-cache-time": this.state = { ...this.state, cachedUntil: num(value) + this.transcodeOffset }; break;
      case "volume": this.patch({ volume: num(value, 100) }); break;
      case "mute": this.patch({ muted: flag(value) }); break;
      case "speed": this.patch({ speed: num(value, 1) }); break;
      case "sub-delay": this.patch({ subDelay: num(value) }); break;
      case "audio-delay": this.patch({ audioDelay: num(value) }); break;
      case "sub-scale": this.patch({ subScale: num(value, 1) }); break;
      case "sub-pos": this.patch({ subPos: num(value, 100) }); break;
      case "video-aspect-override": this.patch({ aspect: value ?? "-1" }); break;
      case "video-zoom": this.patch({ zoom: num(value) }); break;
      case "hwdec-current": this.patch({ hwdec: value ?? "" }); break;
      case "display-fps": this.displayFps = num(value); void this.applyMotion(); break;
      case "container-fps": this.videoFps = num(value); void this.applyMotion(); break;
      case "current-tracks/video/codec": this.patch({ videoCodec: value ?? "" }); break;
      case "track-list": {
        let tracks: MpvTrack[] = [];
        try { tracks = value ? JSON.parse(value) : []; } catch { tracks = []; }
        this.state = { ...this.state, tracks };
        this.rebuildTrackOptions();
        break;
      }
      case "aid":
      case "sid": this.rebuildTrackOptions(); break;
      case "secondary-sid": this.patch({ secondarySid: value && value !== "no" ? Number(value) : null }); break;
      default: break;
    }
  }

  private async onFileLoaded() {
    const api = this.getApi();
    const s = this.state;
    if (!s.item) return;
    this.patch({ loading: false, error: null });
    if (s.item.Id.startsWith("local:")) { this.rebuildTrackOptions(); return; }
    if (!api) return;
    const token = this.loadToken;
    await this.engine.set("volume", String(this.state.volume)).catch(() => {});
    await this.engine.set("speed", String(this.getSettings().defaultSpeed)).catch(() => {});
    this.applyFit(this.state.videoFit);
    // A subtitle the server can't deliver is no reason to stop here: the title plays, and your place is kept.
    await this.applyStartTracks().catch((e) => {
      console.error("tracks", e);
      if (token === this.loadToken && this.state.active) this.onError?.("Couldn't load the subtitles. You can pick them again in the player.");
    });
    if (token !== this.loadToken || !this.state.active) return;
    if (!this.reportedStart) {
      this.reportedStart = true;
      void api.reportStart(this.progressBody()).catch(() => {});
      this.onDataChanged?.();
    }
    this.scheduleProgress();
    void this.findUpNext();
    // The next episode follows to the TV this one was on.
    if (this.tvDevice) void this.playOnTv(this.tvDevice).catch(() => {});
  }

  /** The tracks picked for this very title (on its page, or before a restart of the stream). */
  private chosenTracks: PlayOptions = {};

  /** The tracks a title starts with (see tracks.ts). */
  private wantedTracks(streams: MediaStream[], server: { audio?: number; sub?: number }, opts: PlayOptions, item = this.state.item): { audio?: number; sub?: number } {
    const picks = item ? handPicks(this.getApi()?.userId, item.SeriesId ?? item.Id, this.account) : {};
    return chooseTracks(streams, server, { audio: opts.audioIndex, sub: opts.subtitleIndex }, this.account, picks);
  }

  /** Tracks you picked by hand go on through the show. */
  private rememberTracks(item: Item | null, streams: MediaStream[], audio?: number, sub?: number) {
    if (!item) return;
    const find = (type: string, index: number) => streams.find((x) => x.Type === type && x.Index === index);
    const sound = audio !== undefined ? find("Audio", audio) : undefined, text = sub !== undefined ? find("Subtitle", sub) : undefined;
    const pick = { ...(sound && { audio: pickOf(sound) }), ...((text || sub === -1) && { sub: pickOf(text) }) };
    if (Object.keys(pick).length) rememberPick(this.getApi()?.userId, item.SeriesId ?? item.Id, this.account, pick);
  }

  /** mpv opens the file with the right sound track and subtitle already on. Turned on only after it
   *  opened, an embedded subtitle makes mpv read again from 10 seconds earlier (to catch lines that
   *  are already on screen), and a resumed video then started those 10 seconds early. */
  private async presetTracks(source: MediaSource, method: PlayMethod, isAudio: boolean, opts: PlayOptions) {
    let aid = "auto", sid = "no";
    if (method !== "Transcode" && !isAudio) {
      const streams = source.MediaStreams ?? [], want = this.wantedTracks(streams, this.pendingStart, opts);
      const place = (type: string, index: number | undefined) => streams.filter((x) => x.Type === type && !x.IsExternal).sort((a, b) => a.Index - b.Index).findIndex((x) => x.Index === index) + 1;
      aid = String(place("Audio", want.audio) || "auto");
      sid = String(place("Subtitle", want.sub) || "no");
    }
    await this.engine.set("aid", aid).catch(() => {});
    await this.engine.set("sid", sid).catch(() => {});
  }

  /** Resolves when the file that's opening shows its first picture. */
  private firstPicture: Promise<void> = Promise.resolve();
  private pictureShown = () => {};

  private async applyStartTracks() {
    const st = this.state;
    const streams = st.mediaSource?.MediaStreams ?? [];
    // The file has fewer sound tracks than the server lists: any is better than none.
    if (!st.isAudio && (await this.engine.get("aid").catch(() => null)) === "no") await this.engine.set("aid", "auto").catch(() => {});
    const { audio, sub } = this.wantedTracks(streams, this.pendingStart, this.chosenTracks);
    if (st.playMethod !== "Transcode") {
      if (audio !== undefined && audio >= 0) await this.selectAudioByIndex(audio, false);
      if (sub === undefined) return;
      // (mpv forgets the preset when the last file had other tracks: then only once the picture is there.)
      const stream = streams.find((x) => x.Index === sub && x.Type === "Subtitle"), token = this.loadToken;
      const id = stream && !stream.IsExternal ? this.mpvTrackFor(stream, "sub")?.id : undefined;
      if (id !== undefined && (await this.engine.get("sid").catch(() => null)) !== String(id)) {
        await Promise.race([this.firstPicture, new Promise((r) => setTimeout(r, 4000))]);
        if (token !== this.loadToken) return;
      }
      await this.selectSubByIndex(sub, false);
    } else if (sub !== undefined && streams.some((x) => x.Index === sub && x.Type === "Subtitle" && x.DeliveryMethod === "External")) {
      // A converted video carries no subtitles: the server sends them next to it.
      await this.selectSubByIndex(sub, false);
    }
  }

  private async onEndFile(reason: string, error?: string) {
    const st = this.state;
    if (!st.active) return;
    // No sound device (unplugged headphones, no audio server): mpv still plays the picture, and
    // only says so when the file ends. That's the end of the video, not a failure.
    const noSound = reason === "error" && !st.isAudio && /audio output/i.test(error ?? "");
    if (noSound) this.onError?.("No sound device was available, so the video played without sound.");
    // An intro that can't be played doesn't hold up the title.
    if (reason === "error" && this.afterIntros) reason = "eof";
    if (reason === "error" && !noSound) {
      this.fail(new Error(error ? `Playback failed: ${error}` : "Playback failed."));
      return;
    }
    if (noSound) reason = "eof";
    if (reason !== "eof") return; // replaced by another file or stopped by us
    void this.reportStop(); // reads what it reports right away; the next one needn't wait for the server
    if (st.repeat === "one") return this.load(st.index, { startSeconds: 0 });
    const s = this.getSettings();
    const isEpisode = st.item?.Type === "Episode";
    const hasNext = st.index < st.queue.length - 1;
    if (hasNext && (!isEpisode || s.autoNext !== "off")) {
      if (this.askStillWatching(st.queue[st.index + 1], () => this.load(st.index + 1, { startSeconds: 0 }))) return;
      // The title after its intros keeps its own start (see afterIntros).
      return this.load(st.index + 1, this.afterIntros ? {} : { startSeconds: 0 });
    }
    if (!hasNext && st.repeat === "all" && st.queue.length) return this.load(0, { startSeconds: 0 });
    this.patch({ ended: true, paused: true });
    this.close();
  }

  // MARK: Time-based work: segments and up next

  private onTime(pos: number) {
    const st = this.state;
    const s = this.getSettings();
    // A-B loop
    const [a, b] = st.abLoop;
    if (a !== null && b !== null && pos >= b) void this.seek(a);
    // Media segments
    const seg = st.segments.find((x) => pos >= ticksToSeconds(x.StartTicks) && pos < ticksToSeconds(x.EndTicks) - 0.5) ?? null;
    // Credits that run to the end: the "Next episode" pop-up is there for them, once, and no skip button.
    const offered = seg && seg.Id === this.creditsToEnd()?.Id ? null : seg;
    if (offered?.Id !== st.activeSegment?.Id) this.state = { ...this.state, activeSegment: offered };
    if (seg && !this.skippedSegments.has(seg.Id)) {
      const action = s.segmentActions[seg.Type] ?? "none";
      if (action === "skip" || (action === "skipOnce" && !this.skippedSegments.has(`type:${seg.Type}`))) {
        this.skippedSegments.add(seg.Id);
        this.skippedSegments.add(`type:${seg.Type}`);
        void this.skipSegment(seg, true);
      }
    }
    this.updateUpNext(pos);
  }

  /**
   * Up next, the same as on the iPhone:
   * - Credits that run to the end of the file ("At the credits"): at their start, 30 s unless you set
   *   another countdown (or what's left of the episode), then the next episode. No skip button.
   * - Otherwise 30 s before the end, or once credits with more of the episode after them (anime: a
   *   scene or the preview after the ending song) are over if that's later. The card then counts
   *   down to the end of the file and the next episode starts when this one ends, so nothing is cut.
   * Going back before that point (a seek) takes the card away again without counting as a Cancel.
   */
  private updateUpNext(pos: number) {
    const st = this.state;
    const s = this.getSettings();
    const eligible = !!st.upNext && st.item?.Type === "Episode" && s.autoNext !== "off" && s.upNextCard && st.duration > 0;
    const at = eligible ? this.upNextShowsAt() : null;
    if (this.countdownUntilEnd) {
      if (at === null || pos < at - 1) { this.clearUpNext(); return; }
      const left = Math.max(0, Math.ceil((st.duration - pos) / Math.max(0.25, st.speed || 1)));
      if (left !== st.upNextCountdown) this.patch({ upNextCountdown: left });
      return;
    }
    const credits = this.creditsToEnd();
    if (this.countdownTimer && (!credits || pos < ticksToSeconds(credits.StartTicks) - 1)) this.clearUpNext(); // back before the credits: it comes again when they do
    if (!eligible || this.upNextDismissed || st.upNextCountdown !== null || st.stillWatching) return;
    if (credits) {
      if (pos >= ticksToSeconds(credits.StartTicks) && st.duration - pos > 0.5) this.startCountdown();
      return;
    }
    if (at !== null && pos >= at && st.duration - pos > 0.5) {
      this.countdownUntilEnd = true;
      this.patch({ upNextCountdown: Math.max(0, Math.ceil((st.duration - pos) / Math.max(0.25, st.speed || 1))) });
    }
  }

  /** Credits with nothing of the episode after them, when the pop-up takes you on from there. */
  private creditsToEnd(): MediaSegment | undefined {
    const st = this.state, s = this.getSettings();
    if (!st.upNext || st.item?.Type !== "Episode" || s.autoNext !== "smart" || !s.upNextCard || !(st.duration > 0)) return undefined;
    return st.segments.find((x) => x.Type === "Outro" && st.duration - ticksToSeconds(x.EndTicks) <= 5 && ticksToSeconds(x.EndTicks) > ticksToSeconds(x.StartTicks));
  }

  /** When the counting-to-the-end card comes up (null: credits that run to the end handle it). */
  private upNextShowsAt(): number | null {
    const st = this.state;
    const s = this.getSettings();
    const outros = st.segments.filter((x) => x.Type === "Outro" && ticksToSeconds(x.EndTicks) > ticksToSeconds(x.StartTicks));
    if (s.autoNext === "smart" && outros.some((x) => st.duration - ticksToSeconds(x.EndTicks) <= 5)) return null;
    // Credits only hold the card back while they can be skipped (their action isn't "Never").
    const skippable = s.autoNext === "smart" && (s.segmentActions.Outro ?? "none") !== "none";
    const creditsEnd = skippable ? Math.max(0, ...outros.map((x) => ticksToSeconds(x.EndTicks))) : 0;
    return Math.max(creditsEnd, st.duration - UP_NEXT_LEAD_SECONDS);
  }

  /** Skipping these goes to the next episode: credits with nothing after them. */
  leadsToNext(seg: MediaSegment) { return seg.Type === "Outro" && this.state.duration - ticksToSeconds(seg.EndTicks) <= 5 && !!this.state.upNext; }

  async skipSegment(seg: MediaSegment, auto = false) {
    const end = ticksToSeconds(seg.EndTicks);
    this.skippedSegments.add(seg.Id);
    // Credits running to the end: go straight to the next episode.
    // (Skipped by themselves with autoplay off: only to the end of this one.)
    if (this.leadsToNext(seg) && !(auto && this.getSettings().autoNext === "off")) {
      if (auto && this.askStillWatching(this.state.upNext, () => this.next())) { await this.engine.set("pause", "yes"); return; }
      return this.next();
    }
    await this.seek(Math.min(end, this.state.duration - 0.5));
  }

  private async findUpNext() {
    const st = this.state;
    const token = this.loadToken;
    const item = st.item;
    const next = st.queue[st.index + 1] ?? null;
    if (next && next.Id !== item?.Id) { this.patch({ upNext: next }); return; }
    this.patch({ upNext: null });
    if (item?.Type === "Episode" && item.SeriesId) {
      try {
        const r = await this.api.episodes(item.SeriesId, { adjacentTo: item.Id, limit: 3 });
        // A late answer for an episode that's no longer playing is dropped.
        if (token !== this.loadToken || this.state.item?.Id !== item.Id) return;
        // Something was put after it meanwhile (Play next, shuffle): that's next.
        if (this.state.queue[this.state.index + 1]) return;
        const i = r.Items.findIndex((e) => e.Id === item.Id);
        const after = i >= 0 ? r.Items[i + 1] : undefined;
        if (after && after.Id !== item.Id && after.LocationType !== "Virtual") {
          this.patch({ queue: [...this.state.queue, after], upNext: after });
        }
      } catch { /* no next */ }
    }
  }

  private secondsToEnd() { const st = this.state; return Math.max(0, Math.ceil((st.duration - st.position) / Math.max(0.25, st.speed || 1))); }

  private startCountdown() {
    // "Are you still watching?" comes instead of the pop-up, as on the iPhone.
    if (this.askStillWatching(this.state.upNext, () => this.next())) { void this.engine.set("pause", "yes"); return; }
    this.patch({ upNextCountdown: Math.min(this.getSettings().creditsCountdown, this.secondsToEnd()) });
    this.countdownTimer = setInterval(() => {
      if (this.state.paused) return;
      // Short credits: never more than what's left of the episode.
      const left = this.secondsToEnd(), c = Math.max(0, Math.min((this.state.upNextCountdown ?? 0) - 1, left));
      if (c > 0 || left <= 1) { this.patch({ upNextCountdown: c }); return; } // at the very end, the end of the file starts it
      this.clearUpNext();
      void this.next();
    }, 1000);
  }

  private clearUpNext() {
    if (this.countdownTimer) clearInterval(this.countdownTimer);
    this.countdownTimer = null;
    this.countdownUntilEnd = false;
    if (this.state.upNextCountdown !== null) this.patch({ upNextCountdown: null });
  }

  dismissUpNext() {
    this.upNextDismissed = true;
    this.clearUpNext();
  }

  // MARK: Still watching?

  private watchedInARow = new Set<string>();
  private sessionStart = 0;
  private lastInput = 0;
  private afterAsking: (() => Promise<unknown>) | null = null;
  /** The mouse or a key was used (the UI says so). */
  touched() { this.lastInput = Date.now(); }

  /** Jellyfin's rule: the session is long enough, and that long without input or that many episodes. */
  private askStillWatching(next: Item | null | undefined, go: () => Promise<unknown>): boolean {
    const rule = STILL_WATCHING[this.getSettings().stillWatching] ?? STILL_WATCHING.disabled;
    if (next?.Type !== "Episode" || !Number.isFinite(rule.count)) return false;
    const now = Date.now(), limit = rule.minutes * 60_000;
    if (now - this.sessionStart < limit || (now - this.lastInput < limit && this.watchedInARow.size < rule.count)) return false;
    this.afterAsking = go;
    this.patch({ stillWatching: true });
    return true;
  }
  async keepWatching() {
    const go = this.afterAsking;
    this.afterAsking = null;
    this.watchedInARow.clear();
    this.sessionStart = this.lastInput = Date.now();
    this.patch({ stillWatching: false });
    await go?.();
  }

  // MARK: Intros, music volume, theme songs

  /** What the server put into the converted stream. */
  private transcoded: { audio?: number; sub?: number } = {};
  private afterIntros: { id: string; opts: PlayOptions } | null = null;

  /** What the server plays before a title (cinema mode): only when it starts from the beginning. */
  private async introsFor(item: Item | undefined, opts: PlayOptions): Promise<Item[]> {
    this.afterIntros = null;
    const s = this.getSettings(), api = this.getApi();
    if (!item || !api || !s.cinemaMode || this.sync || opts.startSeconds !== undefined || item.Id.startsWith("local:")) return [];
    if (!["Movie", "Episode", "Video", "MusicVideo"].includes(item.Type)) return [];
    if (opts.resume && s.resumeBehavior !== "start" && ticksToSeconds(item.UserData?.PlaybackPositionTicks) > 5) return [];
    const r = await api.intros(item.Id).catch(() => null);
    return (r?.Items ?? []).filter((i) => i.Id && i.Id !== item.Id);
  }

  /** The gain (dB) that brings a song to the usual volume, as measured by the server. */
  private async musicGain(api: Jellyfin, item: Item): Promise<number> {
    const mode = this.getSettings().musicGain;
    if (mode === "off") return 0;
    const album = async () => (item.AlbumId ? (await api.item(item.AlbumId).catch(() => null))?.NormalizationGain : null) ?? null;
    const own = item.NormalizationGain ?? null;
    const gain = mode === "album" ? (await album()) ?? own : own ?? (await album());
    return gain === null ? 0 : Math.max(-60, Math.min(12, gain));
  }

  private theme: { owner: string; items: Item[]; at: number; video: boolean } | null = null;
  private themeWanted: string | null = null;

  /** A details page is open: its theme song or video plays (when turned on), once through. */
  async playThemeOf(itemId: string) {
    const s = this.getSettings(), api = this.getApi();
    if (!api || this.state.active || !(s.enableThemeSongs || s.enableThemeVideos)) return;
    this.themeWanted = itemId;
    const media = await api.themeMedia(itemId).catch(() => null);
    if (!media || this.themeWanted !== itemId || this.state.active) return;
    const video = s.enableThemeVideos && !!media.ThemeVideosResult?.Items?.length;
    const found = video ? media.ThemeVideosResult : s.enableThemeSongs ? media.ThemeSongsResult : undefined;
    const items = shuffled(found?.Items ?? []), owner = found?.OwnerId ?? itemId;
    // An episode's page has its show's theme: it keeps playing from one to the other.
    if (this.theme?.owner === owner && items.length) return;
    if (!items.length) return this.stopTheme();
    try {
      await this.ensureEngine();
      if (this.state.active || this.themeWanted !== itemId) return;
      if (this.theme) this.patch({ themeVideo: false });
      this.theme = { owner, items, at: -1, video };
      await this.nextTheme();
    } catch { this.theme = null; }
  }

  private async nextTheme() {
    const t = this.theme, api = this.getApi();
    const item = t?.items[++t.at];
    if (!t || !api || !item) { this.theme = null; if (this.state.themeVideo) this.patch({ themeVideo: false }); return; }
    const set = (k: string, v: string) => this.engine.set(k, v).catch(() => {});
    await set("start", "none"); await set("http-header-fields", ""); await set("volume-gain", "0"); await set("speed", "1");
    await set("volume", String(Math.min(100, this.getSettings().volume))); await set("panscan", "1"); await set("aid", "auto"); await set("sid", "no"); await set("pause", "no");
    if (this.theme !== t || this.state.active) return;
    await this.engine.command(["loadfile", api.staticStreamUrl(item.Id, item.Id, null, item.Container ?? null, !t.video), "replace"]);
  }

  /** The details page closed (or something else starts playing). */
  async stopTheme() {
    this.themeWanted = null;
    if (!this.theme) return;
    this.theme = null;
    if (this.state.themeVideo) this.patch({ themeVideo: false });
    if (!this.state.active) await this.engine.command(["stop"]).catch(() => {});
  }

  // MARK: Progress reports

  private progressBody(extra: Record<string, unknown> = {}) {
    const st = this.state;
    return {
      ItemId: st.item?.Id,
      MediaSourceId: st.mediaSource?.Id,
      PlaySessionId: st.playSessionId,
      PositionTicks: secondsToTicks(st.position),
      IsPaused: st.paused,
      IsMuted: st.muted,
      VolumeLevel: Math.round(Math.min(100, st.volume)),
      PlaybackRate: st.speed,
      AudioStreamIndex: this.currentAudioIndex(),
      SubtitleStreamIndex: this.currentSubIndex(),
      PlayMethod: st.playMethod,
      CanSeek: true,
      LiveStreamId: st.mediaSource?.LiveStreamId ?? undefined,
      RepeatMode: st.repeat === "one" ? "RepeatOne" : st.repeat === "all" ? "RepeatAll" : "RepeatNone",
      PlaybackOrder: st.shuffle ? "Shuffle" : "Default",
      NowPlayingQueue: st.queue.slice(0, 100).map((q) => ({ Id: q.Id, PlaylistItemId: q.PlaylistItemId ?? q.Id })),
      ...extra,
    };
  }

  private scheduleProgress() {
    if (this.progressTimer) clearInterval(this.progressTimer);
    if (!this.state.active) return;
    this.reportProgress();
    this.progressTimer = setInterval(() => this.reportProgress(), 10_000);
  }

  private reportProgress(event?: string) {
    const api = this.getApi();
    if (!api || !this.state.item || !this.reportedStart || this.state.item.Id.startsWith("local:")) return;
    void api.reportProgress(this.progressBody(event ? { EventName: event } : {})).catch(() => {});
  }

  private async reportStop() {
    const api = this.getApi();
    const st = this.state;
    if (this.progressTimer) clearInterval(this.progressTimer);
    this.progressTimer = null;
    if (!api || !st.item || !this.reportedStart) return;
    this.reportedStart = false;
    try {
      await api.reportStopped({
        ItemId: st.item.Id, MediaSourceId: st.mediaSource?.Id, PlaySessionId: st.playSessionId,
        PositionTicks: secondsToTicks(st.position), LiveStreamId: st.mediaSource?.LiveStreamId ?? undefined,
        NowPlayingQueue: st.queue.slice(0, 100).map((q) => ({ Id: q.Id, PlaylistItemId: q.PlaylistItemId ?? q.Id })),
      });
      if (st.playMethod === "Transcode" && st.playSessionId) await api.stopEncoding(st.playSessionId).catch(() => {});
      if (st.mediaSource?.LiveStreamId) await api.closeLiveStream(st.mediaSource.LiveStreamId).catch(() => {});
    } catch { /* best effort */ }
    this.onDataChanged?.();
    // Near the end (the server decides whether that counts as watched).
    if (st.duration > 0 && st.position / st.duration > 0.75) this.onWatched?.(st.item);
  }

  // MARK: Controls

  async togglePause() {
    if (this.sync) { await (this.state.paused ? this.sync.unpause() : this.sync.pause()); return; }
    await this.engine.command(["cycle", "pause"]);
  }
  async setPaused(p: boolean) { await this.engine.set("pause", p ? "yes" : "no"); }

  async seek(seconds: number) {
    if (this.sync) { await this.sync.seek(seconds); return; }
    return this.seekLocal(seconds);
  }

  /** Seeks this player only (SyncPlay commands land here). */
  async seekLocal(seconds: number) {
    const st = this.state;
    const target = Math.max(0, Math.min(seconds, st.duration || seconds));
    if (this.transcodeOffset > 0) {
      // This stream only covers what the server encoded: seeking far restarts it at the new point.
      const local = target - this.transcodeOffset;
      if (local < 0 || target > st.position + 60) {
        return this.load(st.index, { startSeconds: target, mediaSourceId: st.mediaSource?.Id ?? undefined, audioIndex: this.currentAudioIndex() ?? undefined, subtitleIndex: this.currentSubIndex() ?? undefined });
      }
      await this.engine.command(["seek", String(local), "absolute+exact"]);
    } else await this.engine.command(["seek", String(target), "absolute+exact"]);
    this.state = { ...this.state, position: target };
    this.emit();
    this.reportProgress("TimeUpdate");
  }

  async seekBy(delta: number) {
    // (Watching together: the whole group moves, like with the timeline.)
    if (this.sync || this.state.playMethod === "Transcode") return this.seek(this.state.position + delta);
    await this.engine.command(["seek", String(delta), "relative+exact"]);
  }

  async frameStep(forward: boolean) { await this.engine.command([forward ? "frame-step" : "frame-back-step"]); }
  async setVolume(v: number) { await this.engine.set("volume", String(Math.max(0, Math.min(v, this.getSettings().volumeBoostMax)))); if (this.state.muted) await this.engine.set("mute", "no"); }
  async toggleMute() { await this.engine.command(["cycle", "mute"]); }
  async setSpeed(v: number) { await this.engine.set("speed", String(v)); }
  async setSubDelay(v: number) { await this.engine.set("sub-delay", v.toFixed(3)); }
  async setAudioDelay(v: number) { await this.engine.set("audio-delay", v.toFixed(3)); }
  // (A second subtitle has its own size since mpv 0.42.)
  async setSubScale(v: number) { for (const p of ["sub-scale", "secondary-sub-scale"]) await this.engine.set(p, v.toFixed(2)); }
  async setSubPos(v: number) { await this.engine.set("sub-pos", String(Math.round(v))); }
  async setAspect(v: string) { await this.engine.set("video-aspect-override", v); }
  async setZoom(v: number) { await this.engine.set("video-zoom", v.toFixed(2)); }
  async screenshot(withSubs: boolean) {
    await this.engine.command(["screenshot", withSubs ? "subtitles" : "video"]);
  }
  async cycleRepeat() {
    const order: PlayerState["repeat"][] = ["none", "all", "one"];
    this.patch({ repeat: order[(order.indexOf(this.state.repeat) + 1) % order.length] });
  }
  toggleShuffle() {
    const st = this.state;
    if (!st.shuffle) {
      const rest = shuffled(st.queue.filter((_, i) => i !== st.index));
      this.patch({ shuffle: true, queue: [st.queue[st.index], ...rest], index: 0 });
    } else this.patch({ shuffle: false });
    void this.findUpNext();
  }
  setAbLoop() {
    const [a, b] = this.state.abLoop;
    const pos = this.state.position;
    if (a === null) this.patch({ abLoop: [pos, null] });
    else if (b === null) this.patch({ abLoop: [a, Math.max(pos, a + 1)] });
    else this.patch({ abLoop: [null, null] });
  }

  applyFit(fit: Settings["videoFit"]) {
    this.patch({ videoFit: fit });
    // contain: letterbox; cover: crop to fill (panscan); stretch: ignore aspect.
    void this.engine.set("panscan", fit === "cover" ? "1.0" : "0.0");
    void this.engine.set("keepaspect", fit === "stretch" ? "no" : "yes");
    // Picture subtitles (PGS) are placed on the picture: with a 16:9 film filling an ultrawide screen they were cut
    // off with it. This places them on the window instead (mpv's own setting; text subtitles always are).
    void this.engine.set("stretch-image-subs-to-screen", fit === "cover" ? "yes" : "no");
  }

  async next() {
    const st = this.state;
    this.clearUpNext();
    if (st.index < st.queue.length - 1) {
      void this.reportStop(); // reads what it reports right away; the next item needn't wait for the server
      await this.load(st.index + 1, { startSeconds: 0 });
    } else if (st.repeat === "all" && st.queue.length) {
      void this.reportStop();
      await this.load(0, { startSeconds: 0 });
    }
  }

  async previous() {
    const st = this.state;
    if (st.position > 5 || st.index === 0) return this.seek(0);
    void this.reportStop();
    await this.load(st.index - 1, { startSeconds: 0 });
  }

  /** Another title of the queue, from where you left it. */
  async jumpTo(index: number) {
    if (index < 0 || index >= this.state.queue.length) return;
    void this.reportStop();
    await this.load(index, { resume: true });
  }

  /** Plays another version (e.g. 4K vs 1080p) from the same spot. */
  async switchVersion(mediaSourceId: string) {
    const st = this.state;
    await this.reportStop();
    await this.load(st.index, { startSeconds: st.position, mediaSourceId });
  }

  /** A deliberately lower quality (the server transcodes); 0 goes back to direct play. */
  async setQuality(maxBitrate: number) {
    const st = this.state;
    this.chosenBitrate = maxBitrate;
    this.state = { ...this.state, maxBitrate };
    await this.reportStop();
    await this.load(st.index, { startSeconds: st.position, mediaSourceId: st.mediaSource?.Id ?? undefined, audioIndex: this.currentAudioIndex() ?? undefined, subtitleIndex: this.currentSubIndex() ?? undefined });
  }

  // MARK: Tracks

  private streams(type: MediaStream["Type"]): MediaStream[] {
    return (this.state.mediaSource?.MediaStreams ?? []).filter((s) => s.Type === type);
  }

  /** mpv's track for a Jellyfin stream: embedded streams match by container index. */
  private mpvTrackFor(stream: MediaStream, type: MpvTrack["type"]): MpvTrack | undefined {
    const tracks = this.state.tracks.filter((t) => t.type === type);
    // In a converted video every subtitle comes from its own address.
    if (stream.IsExternal || (type === "sub" && this.state.playMethod === "Transcode")) {
      return tracks.find((t) => t.external && (t["external-filename"]?.includes(`/Subtitles/${stream.Index}/`) || t["external-filename"]?.endsWith(`-s${stream.Index}.mks`)));
    }
    // Jellyfin numbers the subtitle files next to a video too, before the video's own streams: the
    // number inside the file is what's left without them. (Taken as it was, picking English could
    // play the track after it.)
    const all = this.state.mediaSource?.MediaStreams ?? [];
    const inFile = stream.Index - all.filter((s) => s.IsExternal && s.Index < stream.Index).length;
    const byIndex = tracks.find((t) => !t.external && t["ff-index"] === inFile);
    if (byIndex) return byIndex;
    // Fallback: the n-th embedded stream of this type.
    const embedded = this.streams(stream.Type).filter((s) => !s.IsExternal);
    const n = embedded.findIndex((s) => s.Index === stream.Index);
    return tracks.filter((t) => !t.external)[n];
  }

  private currentAudioIndex(): number | null {
    if (this.state.playMethod === "Transcode") return this.transcoded.audio ?? null;
    const sel = this.state.tracks.find((t) => t.type === "audio" && t.selected);
    if (!sel) return null;
    const s = this.streams("Audio").find((x) => this.mpvTrackFor(x, "audio")?.id === sel.id);
    return s?.Index ?? null;
  }

  private currentSubIndex(): number | null {
    if (this.state.playMethod === "Transcode") return this.state.subOptions.find((o) => o.selected)?.jfIndex ?? -1;
    const sel = this.state.tracks.find((t) => t.type === "sub" && t.selected && t.id !== this.state.secondarySid);
    if (!sel) return -1;
    const s = this.streams("Subtitle").find((x) => this.mpvTrackFor(x, "sub")?.id === sel.id);
    return s?.Index ?? -1;
  }

  private rebuildTrackOptions() {
    const st = this.state;
    const audio: TrackOption[] = [];
    const subs: TrackOption[] = [{ key: "off", label: "Off", mpvId: null, jfIndex: -1, selected: !st.tracks.some((t) => t.type === "sub" && t.selected && t.id !== st.secondarySid) }];
    const usedAudio = new Set<number>();
    const usedSubs = new Set<number>();
    const api = this.getApi();

    if (st.playMethod !== "Transcode") {
      for (const s of this.streams("Audio")) {
        const t = this.mpvTrackFor(s, "audio");
        if (t) usedAudio.add(t.id);
        audio.push({ key: `jf-a-${s.Index}`, label: s.DisplayTitle ?? s.Language ?? `Track ${s.Index}`, detail: s.Title && s.DisplayTitle?.includes(s.Title) ? undefined : s.Title ?? undefined, mpvId: t?.id ?? null, jfIndex: s.Index, selected: !!t?.selected });
      }
      for (const s of this.streams("Subtitle")) {
        const t = this.mpvTrackFor(s, "sub");
        if (t) usedSubs.add(t.id);
        let pendingUrl: string | undefined;
        if (!t && s.IsExternal && api && st.item && st.mediaSource?.Id) {
          const fmt = externalFormat(s);
          pendingUrl = s.DeliveryUrl && !s.IsExternalUrl ? api.server + s.DeliveryUrl : api.subtitleUrl(st.item.Id, st.mediaSource.Id, s.Index, fmt);
          if (pendingUrl && !pendingUrl.includes("ApiKey=") && !pendingUrl.includes("api_key=")) pendingUrl += `${pendingUrl.includes("?") ? "&" : "?"}ApiKey=${encodeURIComponent(api.token ?? "")}`;
        }
        subs.push({ key: `jf-s-${s.Index}`, label: s.DisplayTitle ?? s.Language ?? `Track ${s.Index}`, detail: [s.IsExternal ? "External" : null, s.Title].filter(Boolean).join(" · ") || undefined, mpvId: t?.id ?? null, jfIndex: s.Index, pendingUrl, selected: !!t?.selected && t.id !== st.secondarySid });
      }
    }
    else {
      // A converted video carries one audio track and, when burned in, one subtitle: choosing another
      // starts it again with that one. Text subtitles come next to it.
      const { audio: a, sub: b } = this.transcoded;
      for (const s of this.streams("Audio")) audio.push({ key: `jf-a-${s.Index}`, label: s.DisplayTitle ?? s.Language ?? `Track ${s.Index}`, detail: s.Title && s.DisplayTitle?.includes(s.Title) ? undefined : s.Title ?? undefined, mpvId: null, jfIndex: s.Index, selected: s.Index === a });
      if (audio.length) for (const t of st.tracks) if (t.type === "audio") usedAudio.add(t.id);
      const loaded = st.tracks.find((t) => t.type === "sub" && t.selected && t.id !== st.secondarySid);
      for (const s of this.streams("Subtitle")) {
        const burned = s.DeliveryMethod === "Encode";
        const t = burned ? undefined : this.mpvTrackFor(s, "sub");
        if (t) usedSubs.add(t.id);
        const url = !burned && !t && api && s.DeliveryUrl ? api.server + s.DeliveryUrl + (/[?&](ApiKey|api_key)=/.test(s.DeliveryUrl) ? "" : `${s.DeliveryUrl.includes("?") ? "&" : "?"}ApiKey=${encodeURIComponent(api.token ?? "")}`) : undefined;
        subs.push({ key: `jf-s-${s.Index}`, label: s.DisplayTitle ?? s.Language ?? `Track ${s.Index}`, detail: [burned ? "Burned in by the server" : null, s.Title].filter(Boolean).join(" · ") || undefined, mpvId: t?.id ?? null, jfIndex: s.Index, pendingUrl: url, burned: burned || (!t && !url), selected: burned ? s.Index === b && !loaded : !!t && t.id === loaded?.id });
      }
      subs[0].selected = !subs.slice(1).some((x) => x.selected);
    }
    // Tracks mpv found that Jellyfin didn't list (or a transcode's own tracks).
    for (const t of st.tracks) {
      if (t.type === "audio" && !usedAudio.has(t.id)) audio.push({ key: `mpv-a-${t.id}`, label: [t.title, t.lang, t.codec].filter(Boolean).join(" · ") || `Audio ${t.id}`, mpvId: t.id, jfIndex: null, selected: !!t.selected });
      if (t.type === "sub" && !usedSubs.has(t.id)) subs.push({ key: `mpv-s-${t.id}`, label: [t.title, t.lang, t.codec].filter(Boolean).join(" · ") || `Subtitle ${t.id}`, mpvId: t.id, jfIndex: null, selected: !!t.selected && t.id !== st.secondarySid });
    }
    this.patch({ audioOptions: audio, subOptions: subs });
  }

  async selectAudio(opt: TrackOption, byHand = true) {
    if (byHand && opt.jfIndex !== null && !this.state.isAudio) this.rememberTracks(this.state.item, this.streams("Audio"), opt.jfIndex);
    if (this.state.playMethod === "Transcode" && opt.jfIndex !== null) {
      // The transcode carries one audio track: restart it with the other one.
      const st = this.state;
      return this.load(st.index, { startSeconds: st.position, mediaSourceId: st.mediaSource?.Id ?? undefined, audioIndex: opt.jfIndex, subtitleIndex: this.currentSubIndex() ?? undefined });
    }
    if (opt.mpvId !== null) await this.engine.set("aid", String(opt.mpvId));
    this.reportProgress("AudioTrackChange");
    if (this.tv.on && this.tvDevice && opt.jfIndex !== null) await this.playOnTv(this.tvDevice, { audio: opt.jfIndex }).catch(() => {});
  }

  async selectSub(opt: TrackOption, secondary = false, byHand = true) {
    if (byHand && !secondary && opt.jfIndex !== null) this.rememberTracks(this.state.item, this.streams("Subtitle"), undefined, opt.jfIndex);
    const prop = secondary ? "secondary-sid" : "sid";
    const st = this.state, burnedNow = st.playMethod === "Transcode" && st.subOptions.some((o) => o.burned && o.selected);
    if (!secondary && st.playMethod === "Transcode" && (opt.burned || burnedNow)) {
      // Part of the picture: the server has to draw it, or leave it out.
      return this.load(st.index, { startSeconds: st.position, mediaSourceId: st.mediaSource?.Id ?? undefined, audioIndex: this.transcoded.audio, subtitleIndex: opt.jfIndex ?? -1 });
    }
    if (opt.mpvId === null && !opt.pendingUrl) {
      await this.engine.set(prop, "no");
    } else if (opt.mpvId !== null) {
      await this.engine.set(prop, String(opt.mpvId));
    } else if (opt.pendingUrl) {
      const s = this.streams("Subtitle").find((x) => x.Index === opt.jfIndex);
      const source = s && externalFormat(s) === "sup" ? await this.pgsAsMatroska(opt.pendingUrl, s.Index) : opt.pendingUrl;
      await this.engine.command(["sub-add", source, secondary ? "auto" : "select", s?.DisplayTitle ?? s?.Title ?? "External", s?.Language ?? ""]);
      if (secondary) {
        const t = await this.engine.get("track-list");
        const list: MpvTrack[] = t ? JSON.parse(t) : [];
        const added = list.filter((x) => x.type === "sub" && x.external).pop();
        if (added) await this.engine.set("secondary-sid", String(added.id));
      }
    }
    this.reportProgress("SubtitleTrackChange");
    if (this.tv.on && this.tvDevice && !secondary) await this.playOnTv(this.tvDevice, { sub: opt.jfIndex ?? -1 }).catch(() => {});
  }

  private async selectAudioByIndex(index: number, report = true) {
    const opt = this.state.audioOptions.find((o) => o.jfIndex === index);
    if (opt) await this.selectAudio(opt, false);
    else {
      const s = this.streams("Audio").find((x) => x.Index === index);
      const t = s && this.mpvTrackFor(s, "audio");
      if (t) await this.engine.set("aid", String(t.id));
    }
    if (report) this.reportProgress("AudioTrackChange");
  }

  private async selectSubByIndex(index: number, report = true) {
    if (index < 0) { await this.engine.set("sid", "no"); return; }
    this.rebuildTrackOptions();
    const opt = this.state.subOptions.find((o) => o.jfIndex === index);
    if (opt) await this.selectSub(opt, false, false);
    if (report) this.reportProgress("SubtitleTrackChange");
  }

  /**
   * An external PGS file (.sup) as a local Matroska copy (see pgs.ts: a plain .sup shows the wrong
   * line after a seek). Falls back to the server's .sup if anything goes wrong.
   */
  private async pgsAsMatroska(url: string, index: number): Promise<string> {
    try {
      const res = await appFetch(url);
      if (!res.ok) return url;
      const mks = supToMatroska(new Uint8Array(await res.arrayBuffer()));
      if (!mks) return url;
      let bin = "";
      for (let i = 0; i < mks.length; i += 0x8000) bin += String.fromCharCode(...mks.subarray(i, i + 0x8000));
      const id = (this.state.mediaSource?.Id ?? this.state.item?.Id ?? "sub").replace(/[^A-Za-z0-9]/g, "");
      const path = await invoke<string>("save_subtitle", { name: `${id}-${Date.now()}-s${index}.mks`, data: btoa(bin) });
      this.tempSubs.push(path);
      return path;
    } catch {
      return url;
    }
  }

  /** Deletes the local subtitle copies once the episode they belong to has ended (or was stopped). */
  private removeTempSubs() {
    for (const path of this.tempSubs.splice(0)) void invoke("delete_subtitle", { path }).catch(() => {});
  }

  /** Loads a subtitle file from disk (drag & drop or the menu). */
  async addSubtitleFile(path: string) {
    await this.engine.command(["sub-add", path, "select"]);
  }

  // MARK: AirPlay (airplay.ts)

  private tvDevice: Pick<TvDevice, "id" | "name"> | null = null;
  private tvSession = 0;
  private tvStream: string | null = null; // the server's stream for the TV (its play session)
  private tvStart: ReturnType<typeof setTimeout> | undefined;
  private tvUnsub: (() => void) | null = null;

  /** Whether what plays can go to a TV: a video from the server that isn't live. */
  get canAirPlay(): boolean {
    const st = this.state;
    return !!getTvBridge() && st.active && !st.isAudio && !!st.item && !st.item.Id.startsWith("local:") && !!st.mediaSource && !st.mediaSource.LiveStreamId;
  }

  /** Plays the current title on this TV, from where it is. Fails with NEEDS_PAIRING when the TV wants a PIN first. */
  async playOnTv(device: Pick<TvDevice, "id" | "name">, tracks: { audio?: number; sub?: number } = {}) {
    const bridge = getTvBridge(), st = this.state, source = st.mediaSource;
    if (!bridge || !st.item || !source || !this.canAirPlay) { this.forgetTv(); return; }
    this.tvUnsub ??= bridge.onStatus((s) => this.onTv(s));
    const session = ++this.tvSession, token = this.loadToken, wasOn = this.tv.on, paused = st.paused && wasOn;
    const stale = () => session !== this.tvSession || token !== this.loadToken || !this.state.active;
    this.tvDevice = device;
    this.patch({ airPlay: { id: device.id, name: device.name, connecting: true } });
    try {
      const audio = tracks.audio ?? this.currentAudioIndex() ?? source.DefaultAudioStreamIndex ?? undefined;
      const sub = tvSubtitle(source.MediaStreams ?? [], tracks.sub ?? this.currentSubIndex() ?? -1);
      const info = await this.api.playbackInfo(st.item.Id, {
        MaxStreamingBitrate: 400_000_000, StartTimeTicks: 0, AudioStreamIndex: audio, SubtitleStreamIndex: sub.index, MaxAudioChannels: 8, MediaSourceId: source.Id,
        EnableDirectPlay: false, EnableDirectStream: true, EnableTranscoding: true, AllowVideoStreamCopy: true, AllowAudioStreamCopy: true,
        AutoOpenLiveStream: false, AlwaysBurnInSubtitleWhenTranscoding: sub.drawnIn, DeviceProfile: airPlayProfile(!sub.drawnIn),
      });
      if (stale()) return;
      const path = info.MediaSources[0]?.TranscodingUrl;
      if (!path) throw new Error("Your Jellyfin account isn't allowed to convert videos, which AirPlay needs. Turn it on for this user in the server's dashboard.");
      const url = this.api.server + path + (/[?&](ApiKey|api_key)=/.test(path) ? "" : `&ApiKey=${encodeURIComponent(this.api.token ?? "")}`);
      this.endTvStream();
      this.tvStream = info.PlaySessionId ?? null;
      const position = this.state.position;
      await this.tv.handOver(position);
      clearTimeout(this.tvStart);
      await bridge.play(device.id, url, position, session);
      if (stale()) return;
      if (paused) await bridge.pause(true).catch(() => {});
      this.tvStart = setTimeout(() => { if (session === this.tvSession) void this.leaveTv(false, `${device.name} didn't start the video. It gets it straight from your Jellyfin server: can it reach ${this.api.server}?`); }, 60_000);
    } catch (e) {
      if (stale()) return;
      const why = e instanceof Error ? e.message : String(e);
      await this.leaveTv(!wasOn && !st.paused, why === NEEDS_PAIRING ? undefined : why);
      throw new Error(why);
    }
  }

  /** Back to this PC, from where the TV is. */
  async leaveTv(play = true, why?: string) {
    const on = this.tv.on;
    this.forgetTv();
    if (on) await this.tv.takeBack(play && this.state.active);
    if (why) this.onError?.(why);
  }

  private forgetTv() {
    if (!this.tvDevice && !this.state.airPlay) return;
    this.tvDevice = null;
    this.tvSession++;
    clearTimeout(this.tvStart);
    void getTvBridge()?.stop().catch(() => {});
    this.endTvStream();
    this.patch({ airPlay: null, buffering: false });
  }

  private endTvStream() {
    const id = this.tvStream;
    this.tvStream = null;
    if (id) void this.getApi()?.stopEncoding(id).catch(() => {});
  }

  private onTv(s: TvStatus) {
    const st = this.state;
    if (s.session !== this.tvSession || !this.tv.on || !st.airPlay) return;
    if (s.state === "stopped") {
      const length = s.duration || st.duration, at = s.position ?? st.position;
      if (!s.error && length > 0 && at > length - 15) {
        // Over: the next episode (or closing) as after any video. The TV stays chosen.
        this.tv.on = false;
        this.endTvStream();
        this.tv.emit({ type: "end-file", reason: "eof" });
      } else void this.leaveTv(false, s.error ?? undefined);
      return;
    }
    const playing = s.state === "playing" || s.state === "paused";
    if (playing) clearTimeout(this.tvStart);
    if (playing && st.airPlay.connecting) this.patch({ airPlay: { ...st.airPlay, connecting: false } });
    if (st.buffering !== !playing) this.patch({ buffering: !playing });
    this.tv.follow(s);
  }

  // MARK: Stats for nerds

  async refreshStats() {
    const names = [
      "current-tracks/video/codec", "current-tracks/video/decoder-desc", "hwdec-current", "video-params/w", "video-params/h", "video-params/pixelformat", "video-params/colormatrix",
      "video-params/primaries", "video-params/gamma", "video-params/sig-peak", "video-out-params/w", "video-out-params/h",
      "container-fps", "estimated-vf-fps", "display-fps", "video-bitrate", "audio-bitrate", "current-tracks/audio/codec", "current-tracks/audio/decoder-desc", "audio-params/samplerate",
      "audio-params/channel-count", "audio-params/hr-channels", "current-ao", "current-vo", "frame-drop-count", "decoder-frame-drop-count",
      "vo-delayed-frame-count", "interpolation", "video-sync", "mistimed-frame-count", "estimated-display-fps", "vsync-jitter", "vsync-ratio", "display-names", "current-gpu-context", "d3d11-flip", "swapchain-depth", "demuxer-cache-duration", "cache-speed", "file-format", "file-size", "avsync", "mpv-version", "ffmpeg-version",
    ];
    const out: Record<string, string> = {};
    await Promise.all(names.map(async (n) => {
      const v = await this.engine.get(n).catch(() => null);
      if (v !== null && v !== "") out[n] = v;
    }));
    this.patch({ stats: out });
  }

  // MARK: Ending

  /** Stops playback and leaves the player. */
  async close() {
    const st = this.state;
    if (!st.active) return;
    this.clearUpNext();
    this.loadToken++;
    this.asked++;
    this.forgetTv();
    await this.reportStop();
    await this.engine.command(["stop"]).catch(() => {});
    this.patch({ ...initial(this.getSettings()), active: false, repeat: st.repeat, volume: st.volume, muted: st.muted });
    this.onDataChanged?.();
  }

  /** Called when the app quits or the user signs out. */
  async shutdown() {
    await this.close();
    this.removeTempSubs();
    this.unsub?.();
    this.unsub = null;
    if (this.started) await this.engine.destroy().catch(() => {});
    this.started = false;
  }

  /** Settings that apply live (quality scalers, hwdec, subtitle style...). */
  async applySettings(s: Settings) {
    if (!this.started) return;
    this.smooth = this.wantSmooth;
    const opts = liveOptions(s, this.smooth);
    // The player's own Size slider changes sub-scale for this video: only a new Size in Settings
    // (not another setting) puts it back.
    if (opts["sub-scale"] === this.appliedSubScale) { delete opts["sub-scale"]; delete opts["secondary-sub-scale"]; }
    else this.appliedSubScale = opts["sub-scale"];
    for (const [k, v] of Object.entries(opts)) await this.engine.set(k, v).catch(() => {});
  }
  private appliedSubScale: string | undefined;

  private fail(e: unknown) {
    const msg = e instanceof ApiError ? e.message : e instanceof Error ? e.message : String(e);
    this.patch({ error: msg, loading: false });
    this.onError?.(msg);
  }
}

// MARK: Helpers

function shuffled<T>(a: T[]): T[] {
  const b = [...a];
  for (let i = b.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [b[i], b[j]] = [b[j], b[i]];
  }
  return b;
}

function mediaTitle(i: Item): string {
  if (i.Type === "Episode") return `${i.SeriesName ?? ""} S${i.ParentIndexNumber ?? 0}E${i.IndexNumber ?? 0} ${i.Name ?? ""}`.trim();
  return i.Name ?? "JellyReco";
}

function externalFormat(s: MediaStream): string {
  const c = (s.Codec ?? "").toLowerCase();
  if (c === "subrip" || c === "srt") return "srt";
  if (c === "ass" || c === "ssa") return c;
  if (c === "webvtt" || c === "vtt") return "vtt";
  if (c === "pgssub" || c === "pgs" || c === "sup") return "sup";
  if (c === "dvdsub" || c === "vobsub" || c === "sub") return "sub";
  if (c === "ttml") return "ttml";
  return c || "srt";
}

/** The highest-resolution trickplay set for this version, if the server generated one. */
export function pickTrickplay(item: Item, mediaSourceId: string): { info: TrickplayInfo; mediaSourceId: string } | null {
  const sets = item.Trickplay?.[mediaSourceId] ?? (item.Trickplay ? Object.values(item.Trickplay)[0] : undefined);
  if (!sets) return null;
  const infos = Object.values(sets).sort((a, b) => b.Width - a.Width);
  const info = infos.find((i) => i.Width <= 480) ?? infos[infos.length - 1];
  return info ? { info, mediaSourceId: item.Trickplay?.[mediaSourceId] ? mediaSourceId : Object.keys(item.Trickplay ?? {})[0] } : null;
}

/** Everything direct plays (an empty container/codec list means "anything" in Jellyfin's
 * ContainerHelper) with no bitrate cap (Jellyfin's default is 8 Mbps). The transcoding profiles
 * are only the fallback, or used for files above a chosen limit. */
export function deviceProfile(maxBitrate = 0, s: Settings = DEFAULT_SETTINGS) {
  const cap = maxBitrate || 2_000_000_000;
  const subs = ["srt", "subrip", "ass", "ssa", "vtt", "webvtt", "ttml", "smi", "microdvd", "mpl2", "sub", "pgs", "pgssub", "sup", "dvdsub", "vobsub", "dvbsub", "dvb_subtitle", "xsub"];
  const channels = { auto: "8", mono: "1", stereo: "2", "5.1": "6", "7.1": "8" }[s.audioChannels] ?? "8";
  // -1: this screen, in real pixels (its longer side, as Jellyfin counts it).
  const screenWidth = typeof window === "undefined" ? 0 : Math.round(Math.max(window.screen.width, window.screen.height) * (window.devicePixelRatio || 1));
  const width = s.maxVideoWidth < 0 ? screenWidth : s.maxVideoWidth;
  const widthRule = width > 0 ? [{ Condition: "LessThanEqual", Property: "Width", Value: String(width), IsRequired: false }] : [];
  const first = (codec: string, all: string[]) => (codec ? [codec, ...all.filter((c) => c !== codec)] : all).join(",");
  // The server only puts these into fMP4 segments.
  const fmp4 = s.transcodeFmp4 || s.transcodeVideoCodec === "av1" || s.transcodeAudioCodec === "opus" || s.transcodeAudioCodec === "flac";
  return {
    Name: "JellyReco (mpv)",
    MaxStreamingBitrate: cap,
    MaxStaticBitrate: cap,
    MaxStaticMusicBitrate: cap,
    MusicStreamingTranscodingBitrate: maxBitrate ? Math.min(maxBitrate, 320_000) : 320_000,
    DirectPlayProfiles: [{ Type: "Video" }, { Type: "Audio" }, { Type: "Photo" }],
    TranscodingProfiles: [
      {
        Container: fmp4 ? "mp4" : "ts", Type: "Video", Protocol: "hls", Context: "Streaming",
        VideoCodec: first(s.transcodeVideoCodec, ["hevc", "h264"]), AudioCodec: first(s.transcodeAudioCodec, ["aac", "ac3", "eac3", "mp3", "opus", "flac"]),
        MaxAudioChannels: channels, BreakOnNonKeyFrames: true, MinSegments: 1, SegmentLength: s.shortSegments ? 1 : 6, CopyTimestamps: false, EnableSubtitlesInManifest: false,
        EnableAudioVbrEncoding: !s.constantAudioBitrate, Conditions: widthRule,
      },
      { Container: "mp3", Type: "Audio", Protocol: "http", Context: "Streaming", AudioCodec: "mp3", MaxAudioChannels: "2", EnableAudioVbrEncoding: !s.constantAudioBitrate },
    ],
    ContainerProfiles: [],
    CodecProfiles: s.limitResolution && widthRule.length ? [{ Type: "Video", Conditions: widthRule }] : [],
    SubtitleProfiles: [...subs.map((f) => ({ Format: f, Method: "Embed" })), ...subs.map((f) => ({ Format: f, Method: "External" }))],
  };
}

/** mpv's start-up options (rendering, decoding, caching, subtitles). */
export function mpvOptions(s: Settings): Record<string, string> {
  return {
    // Not a standalone mpv: no config files, no OSC, no keyboard (the app handles input).
    config: "no",
    "load-scripts": "no",
    osc: "no",
    "input-default-bindings": "no",
    "input-vo-keyboard": "no",
    "input-cursor": "no",
    "cursor-autohide": "no",
    "osd-level": "0",
    "keep-open": "no",
    idle: "yes",
    "force-window": "yes",
    ytdl: "no",
    terminal: "no",
    "msg-level": "all=warn",
    // Network + cache
    cache: "yes",
    "cache-secs": String(s.cacheSeconds),
    "demuxer-max-bytes": "400MiB",
    "demuxer-max-back-bytes": "150MiB",
    "demuxer-readahead-secs": "30",
    "network-timeout": "60",
    "stream-buffer-size": "4MiB",
    "force-seekable": "yes",
    // Starting (resume) lands on the nearest keyframe, so it starts at once instead of decoding up to
    // the exact second first; seeking with the controls is still exact ("+exact" on those seeks).
    "hr-seek": "no",
    // Decode every frame on an exact jump. mpv otherwise skips those the file marks as not needed; some films mark
    // frames others do need, and the picture then stood still until the next keyframe, seconds later.
    "hr-seek-framedrop": "no",
    // Subtitles: embedded fonts (ASS in MKV) are used automatically.
    "embeddedfonts": "yes",
    "sub-auto": "no",
    "sub-fix-timing": "no",
    "screenshot-format": "png",
    "screenshot-template": "JellyReco-%F-%P",
    ...(s.screenshotFolder ? { "screenshot-dir": s.screenshotFolder } : {}),
    ...liveOptions(s),
  };
}

/** Smooth motion: frames timed to the display's refreshes (display-resample: the video runs at most
 *  a hair faster or slower, with the audio resampled to match) and, where a frame's display time
 *  falls between refreshes, blended into the next only for that one refresh (tscale=oversample, mpv's
 *  "smoothmotion": no soap-opera effect, no blur). Off: frames follow the audio clock as they are. */
export function motionOptions(on: boolean): Record<string, string> {
  return on
    ? { "video-sync": "display-resample", interpolation: "yes", tscale: "oversample" }
    : { "video-sync": "audio", interpolation: "no" };
}

/** Options that can change while playing. */
export function liveOptions(s: Settings, smooth = s.smoothMotion === "on"): Record<string, string> {
  const st = s.subtitleStyle;
  const hq = s.highQuality;
  const o: Record<string, string> = {
    vo: "gpu-next",
    "gpu-api": "d3d11",
    "gpu-context": "d3d11",
    hwdec: s.hwdec === "vulkan" ? "vulkan-copy" : s.hwdec,
    "hwdec-codecs": "all",
    "volume-max": String(s.volumeBoostMax),
    "audio-channels": s.audioChannels === "auto" ? "auto-safe" : s.audioChannels,
    "audio-device": s.audioDevice || "auto",
    "audio-spdif": s.audioPassthrough ? "ac3,dts,eac3,truehd,dts-hd" : "",
    af: s.audioNormalize ? "lavfi=[dynaudnorm=f=250:g=31:p=0.5]" : "",
    scale: hq ? (s.upscaler === "default" ? "spline36" : s.upscaler) : "bilinear",
    dscale: hq ? "mitchell" : "bilinear",
    cscale: hq ? "spline36" : "bilinear",
    deband: s.deband ? "yes" : "no",
    dither: hq ? "fruit" : "no",
    "tone-mapping": s.toneMapping,
    "hdr-compute-peak": s.hdrPeakDetect ? "yes" : "no",
    "target-colorspace-hint": "yes",
    // Picture subtitles (PGS) of HDR discs: white instead of gray (a newer mpv than 0.42.0; older ones ignore it).
    "image-subs-hdr-peak": "sdr",
    // Flip model by default (HDR passthrough). With it, once the controls hide and nothing covers the
    // video, Windows promotes it to independent flip and FreeSync / G-Sync, if on for JellyReco,
    // drive the display from the player's presents (films stutter): bitblt is the setting for that.
    // mpv recreates its output when this changes. (Linux: ignored.)
    "d3d11-flip": s.videoFlipModel ? "yes" : "no",
    ...motionOptions(smooth),
    ...subtitleOptions(st),
  };
  return o;
}

/**
 * The iPhone's subtitle look for mpv (PlaybackController.configuration): a 52 px base scaled by
 * Size, the text colour, then Outline (black outline of the chosen thickness and a slight shadow),
 * Drop shadow (thin outline, deep shadow) or Dark box (translucent black box). mpv's colours are
 * #AARRGGBB, alpha first. Styled (ASS) subtitles follow the Styled subtitles setting; "Force my style,
 * keep fonts" (the iPhone's own libmpv patch) is done here with mpv's style overrides: your colour,
 * outline and weight on every style, each with its own font and place.
 */
export function subtitleOptions(st: SubtitleStyle): Record<string, string> {
  const rgb = SUBTITLE_COLORS[st.color] ?? "FFFFFF";
  // mpv has one colour for the box and the shadow (sub-shadow-color is an alias of sub-back-color):
  // transparent would remove the shadow. This is mpv's default, which the iPhone uses.
  const SHADOW = "#AF000000";
  const o: Record<string, string> = {
    "sub-font": subtitleFont(st.font),
    "sub-font-size": "52",
    "sub-scale": st.size.toFixed(2),
    "secondary-sub-scale": st.size.toFixed(2),
    "sub-color": `#FF${rgb}`,
    "sub-bold": st.bold ? "yes" : "no",
    "sub-border-color": "#FF000000",
    "sub-margin-y": String(Math.round(st.marginY)),
    "sub-ass-override": st.assMode === "forcefonts" ? "scale" : st.assMode,
    "sub-ass-style-overrides": "",
  };
  if (st.background === "box") {
    Object.assign(o, { "sub-border-style": "background-box", "sub-back-color": "#99000000", "sub-border-size": "3", "sub-shadow-offset": "0" });
  } else if (st.background === "shadow") {
    Object.assign(o, { "sub-border-style": "outline-and-shadow", "sub-back-color": SHADOW, "sub-border-size": "1", "sub-shadow-offset": "3" });
  } else {
    Object.assign(o, { "sub-border-style": "outline-and-shadow", "sub-back-color": SHADOW, "sub-border-size": String(st.outline), "sub-shadow-offset": "1" });
  }
  if (st.assMode === "forcefonts") {
    // ASS colours are &HAABBGGRR (alpha 00 = solid).
    const bgr = rgb.slice(4, 6) + rgb.slice(2, 4) + rgb.slice(0, 2);
    const box = st.background === "box";
    o["sub-ass-style-overrides"] = [
      `PrimaryColour=&H00${bgr}`, "OutlineColour=&H00000000", `BackColour=${box ? "&H66000000" : "&H50000000"}`,
      `Bold=${st.bold ? -1 : 0}`, `BorderStyle=${box ? 3 : 1}`,
      `Outline=${box ? 3 : st.background === "shadow" ? 1 : st.outline}`, `Shadow=${box ? 0 : st.background === "shadow" ? 3 : 1}`,
    ].join(",");
  }
  return o;
}
