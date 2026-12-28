// App and player settings, kept in this browser profile (per install). Server-side user settings
// (audio/subtitle language, subtitle mode, autoplay next episode...) live in the user's Jellyfin
// configuration and are edited in Settings → Playback, like jellyfin-web.

import { keep } from "./keep.ts";
import type { SegmentType } from "./types";

export type SegmentAction = "none" | "ask" | "skipOnce" | "skip";
export type AutoNext = "off" | "smart" | "always";
export type VideoFit = "contain" | "cover" | "stretch";
export type AiHardware = "auto" | "npu" | "gpu" | "cpu";
export type SmoothMotion = "auto" | "on" | "off";
export type Hwdec = "auto-safe" | "d3d11va" | "d3d11va-copy" | "vaapi" | "vaapi-copy" | "nvdec" | "nvdec-copy" | "vulkan" | "no";
export type ToneMapping = "auto" | "bt.2390" | "spline" | "hable" | "mobius" | "reinhard" | "clip";
export type Upscaler = "default" | "ewa_lanczossharp" | "spline36" | "lanczos" | "bilinear";
export type Theme = "system" | "dark" | "light";

export type SubtitleColor = "white" | "yellow" | "cyan" | "green";
export type SubtitleBackground = "outline" | "shadow" | "box";
export type SubtitleASSMode = "no" | "scale" | "force" | "forcefonts" | "strip";

/** The same subtitle options as the iPhone app, plus a font and the distance from the bottom. These are
 *  the PC's own: never read from or written to the iPhone's settings. */
export interface SubtitleStyle {
  /** Size, 0.6–2 (mpv sub-scale on a 52 px base, as on the iPhone). */
  size: number;
  color: SubtitleColor;
  background: SubtitleBackground;
  bold: boolean;
  /** Outline thickness for plain text subtitles (with the Outline background). */
  outline: number;
  /** Styled (ASS) subtitles: keep their styling, keep it with your size, force your style,
   *  force it but keep each style's font, or plain text. */
  assMode: SubtitleASSMode;
  font: string;
  marginY: number;
}

export const SUBTITLE_COLORS: Record<SubtitleColor, string> = { white: "FFFFFF", yellow: "FFEB3B", cyan: "4DD0E1", green: "81C784" };
const ASS_MODES: SubtitleASSMode[] = ["no", "scale", "force", "forcefonts", "strip"];

/** The subtitle fonts to choose from. Linux has none of Windows' fonts, and the subtitle renderer then
 *  mixes whatever it finds (digits and "!" from one font, smaller, and letters from another), so the
 *  AppImage brings its own (resources/fonts). The saved name stays the Windows one, as your settings
 *  follow you between PCs: each shows its own counterpart. */
export const SUBTITLE_FONTS = ["Segoe UI", "Arial", "Verdana", "Tahoma", "Trebuchet MS", "Georgia", "Times New Roman", "Consolas", "Bahnschrift", "Yu Gothic UI", "Meiryo UI"];
const LINUX_FONTS: Record<string, string> = {
  "Segoe UI": "Inter", "Arial": "Liberation Sans", "Verdana": "DejaVu Sans", "Times New Roman": "Liberation Serif", "Consolas": "Liberation Mono",
};
const LINUX_LIKE: Record<string, string> = { "Tahoma": "Verdana", "Georgia": "Times New Roman" };
const onLinux = () => typeof document !== "undefined" && document.documentElement.classList.contains("platform-linux");

/** What's in the Font list here: the saved name and the name to show. */
export function subtitleFontChoices(linux = onLinux()): { value: string; label: string }[] {
  return linux ? Object.entries(LINUX_FONTS).map(([value, label]) => ({ value, label })) : SUBTITLE_FONTS.map((f) => ({ value: f, label: f }));
}
/** The entry of that list a saved font belongs to. */
export function subtitleFontChoice(font: string, linux = onLinux()): string {
  return !linux || font in LINUX_FONTS ? font : LINUX_LIKE[font] ?? "Segoe UI";
}
/** The font subtitles are drawn with here. */
export function subtitleFont(font: string, linux = onLinux()): string {
  return linux ? LINUX_FONTS[subtitleFontChoice(font, true)] : font;
}

/** A saved style (also one from before the iPhone's options) as today's style. */
export function normalizeSubStyle(raw: unknown): SubtitleStyle {
  const o = (raw && typeof raw === "object" ? raw : {}) as Record<string, unknown>;
  const d = DEFAULT_SUB_STYLE;
  const num = (v: unknown, lo: number, hi: number, fb: number) => (typeof v === "number" && Number.isFinite(v) ? Math.min(hi, Math.max(lo, v)) : fb);
  const assMode = ASS_MODES.includes(o.assMode as SubtitleASSMode) ? (o.assMode as SubtitleASSMode)
    : ASS_MODES.includes(o.assOverride as SubtitleASSMode) ? (o.assOverride as SubtitleASSMode) : d.assMode;
  return {
    size: num(o.size, 0.6, 2, d.size),
    color: (o.color as string) in SUBTITLE_COLORS ? (o.color as SubtitleColor) : d.color,
    background: o.background === "outline" || o.background === "shadow" || o.background === "box" ? o.background : d.background,
    bold: typeof o.bold === "boolean" ? o.bold : d.bold,
    outline: num(o.outline, 0, 6, d.outline),
    assMode,
    font: typeof o.font === "string" && o.font ? o.font : d.font,
    marginY: num(o.marginY, 0, 150, d.marginY),
  };
}

export interface Settings {
  // Appearance
  theme: Theme;
  /** The app's icon on this computer's taskbar and in the app: the dark or the light design. */
  appIcon: "dark" | "light";
  showBackdrops: boolean;
  blurUnwatched: boolean;
  homeSections: HomeSection[];
  libraryCardSize: number;
  hideWatchedInLatest: boolean;
  enableThemeSongs: boolean;
  enableThemeVideos: boolean;
  /** Next up: shows not watched for this many days drop off (0 = never). */
  nextUpMaxDays: number;
  /** Next up also suggests episodes of shows you've finished and started again. */
  nextUpRewatching: boolean;
  /** Next up and Continue watching show the episode's own picture (off: the show's). */
  episodeImages: boolean;
  /** Which page a library opens on, by library id ("" / missing = the one you had open last). */
  landing: Record<string, string>;
  slideshowSeconds: number;

  // Player
  hwdec: Hwdec;
  highQuality: boolean; // vo=gpu-next with high-quality scalers
  upscaler: Upscaler;
  deband: boolean;
  toneMapping: ToneMapping;
  hdrPeakDetect: boolean;
  /** Windows: present video with DXGI's flip model, which lets Windows hand fullscreen video straight
   *  to the display (HDR passthrough), but also lets FreeSync / G-Sync take over once nothing covers
   *  the video, and films then stutter (turn FreeSync off for JellyReco in the driver). Off: classic
   *  (bitblt) presentation, composited at the display's steady refresh rate (no HDR passthrough). */
  videoFlipModel: boolean;
  videoFit: VideoFit;
  /** Smooth motion (mpv interpolation): "auto" turns it on when the display's refresh rate isn't a
   *  whole multiple of the video's frame rate (24 fps on 60 / 165 Hz), where frames would otherwise
   *  be shown for uneven lengths of time (judder). */
  smoothMotion: SmoothMotion;
  defaultSpeed: number;
  volume: number;
  volumeBoostMax: number; // mpv volume-max
  audioNormalize: boolean;
  audioPassthrough: boolean; // spdif for AC3/DTS/E-AC3/TrueHD
  audioChannels: "auto" | "mono" | "stereo" | "5.1" | "7.1";
  /** Music at an even volume, from the gain the server measured: per song, per album, or off. */
  musicGain: "track" | "album" | "off";
  /** The server's intros (trailers, pre-rolls) before a movie or episode. */
  cinemaMode: boolean;
  /** "Are you still watching?" after this many episodes in a row (Jellyfin's own steps). */
  stillWatching: StillWatching;
  audioDevice: string;
  cacheSeconds: number;
  maxBitrateLocal: number; // 0 = original (direct play)
  maxBitrateRemote: number;
  maxMusicBitrate: number; // over the internet; 0 = original
  // Only when the server converts a video (this computer)
  maxVideoWidth: number; // 0 = automatic, -1 = this screen
  limitResolution: boolean; // also convert files that are larger than that
  transcodeVideoCodec: "" | "h264" | "hevc" | "av1";
  transcodeAudioCodec: "" | "aac" | "ac3" | "eac3" | "mp3" | "opus" | "flac";
  transcodeFmp4: boolean;
  shortSegments: boolean;
  constantAudioBitrate: boolean;
  burnInWhenTranscoding: boolean;
  seekShort: number; // seconds (arrow keys): forward
  seekBack: number; // back
  /** The "Up next" card near the end (off: the next episode just follows). */
  upNextCard: boolean;
  seekLong: number; // seconds (J/L, Shift+arrows)
  autoNext: AutoNext;
  creditsCountdown: number; // seconds the "Next episode" pop-up counts when the credits run to the end
  segmentActions: Record<SegmentType, SegmentAction>;
  /** Intro / recap / credits times from the open skip databases when the server has none. */
  skipDatabase: boolean;
  subtitleStyle: SubtitleStyle;
  trickplay: boolean;
  /** Where a started video plays from: where you left off (default, like the iPhone) or the start. */
  resumeBehavior: "resume" | "start";
  screenshotFolder: string;
  showClock: boolean;
  remainingTime: boolean;
  doubleClickFullscreen: boolean;
  wheelVolume: boolean;
  startFullscreen: boolean;

  // For You
  useOnDeviceAI: boolean;
  /** Which hardware runs the on-device AI on this PC (Automatic: NPU, then graphics card, then processor). */
  aiHardware: AiHardware;
  /** First dropdown: a library id, "all", or "" = the library named "Anime" (else all). */
  forYouLibrary: string;
  /** Shows and movies you're partway through count as liked (the iPhone's "includeWatchingAsLiked"). */
  includeWatchingAsLiked: boolean;
  /** What's on the server counts as your kind of thing, also unwatched. null: only for the server's
   *  administrator (who chose what's on it), not for the other people using it. */
  learnFromLibrary: boolean | null;
  /** Your TMDB API key (v3) or read access token (v4): For You's outside source. */
  tmdbKey: string;

  // For You on the Anime / Anime Movies libraries: AniList (shared with the iPhone)
  /** Your AniList API client's id (its redirect URL is jellyreco://auth, the iPhone's). */
  anilistClientId: string;
  anilistHideChinese: boolean;
  anilistIncludeUnreleased: boolean;
  /** An anime finished on the server (every season; specials don't count) is marked Completed on AniList. */
  anilistMarkFinished: boolean;
  /** "english", "romaji", "native", or "" = the title language set on your AniList account. */
  anilistTitleLanguage: string;
}

export type StillWatching = "disabled" | "short" | "default" | "long" | "veryLong";
/** Jellyfin's steps: episodes in a row, and minutes since you last touched anything. */
export const STILL_WATCHING: Record<StillWatching, { count: number; minutes: number; label: string }> = {
  disabled: { count: Infinity, minutes: Infinity, label: "Never" },
  short: { count: 2, minutes: 60, label: "After 2 episodes or 1 hour" },
  default: { count: 3, minutes: 90, label: "After 3 episodes or 1.5 hours" },
  long: { count: 5, minutes: 150, label: "After 5 episodes or 2.5 hours" },
  veryLong: { count: 8, minutes: 240, label: "After 8 episodes or 4 hours" },
};

export type HomeSection = "resume" | "resumeAudio" | "resumeBook" | "recordings" | "librariesSmall" | "nextUp" | "forYouRow" | "watchLater" | "latest" | "favorites" | "libraries" | "liveTv" | "none";

export const ALL_HOME_SECTIONS: { id: HomeSection; label: string }[] = [
  { id: "resume", label: "Continue watching" },
  { id: "resumeAudio", label: "Continue listening" },
  { id: "resumeBook", label: "Continue reading" },
  { id: "nextUp", label: "Next up" },
  { id: "forYouRow", label: "Picked for you" },
  { id: "watchLater", label: "My List" },
  { id: "latest", label: "Latest in each library" },
  { id: "favorites", label: "Favorites" },
  { id: "libraries", label: "My media" },
  { id: "librariesSmall", label: "My media (small)" },
  { id: "liveTv", label: "On now (Live TV)" },
  { id: "recordings", label: "Active recordings" },
];

export const DEFAULT_SUB_STYLE: SubtitleStyle = {
  size: 1,
  color: "white",
  background: "outline",
  bold: true,
  outline: 3,
  assMode: "scale",
  font: "Segoe UI",
  marginY: 34,
};

export const DEFAULT_SETTINGS: Settings = {
  theme: "system",
  appIcon: "dark",
  showBackdrops: true,
  blurUnwatched: false,
  homeSections: ["resume", "resumeAudio", "resumeBook", "nextUp", "forYouRow", "watchLater", "libraries", "latest", "favorites"],
  libraryCardSize: 168,
  hideWatchedInLatest: false,
  enableThemeSongs: false,
  enableThemeVideos: false,
  nextUpMaxDays: 0,
  nextUpRewatching: false,
  episodeImages: true,
  landing: {},
  slideshowSeconds: 5,

  hwdec: "auto-safe",
  highQuality: true,
  upscaler: "ewa_lanczossharp",
  deband: true,
  toneMapping: "auto",
  videoFlipModel: true,
  hdrPeakDetect: true,
  videoFit: "contain",
  smoothMotion: "auto",
  defaultSpeed: 1,
  volume: 100,
  volumeBoostMax: 150,
  audioNormalize: false,
  audioPassthrough: false,
  audioChannels: "auto",
  musicGain: "track",
  cinemaMode: true,
  stillWatching: "disabled",
  audioDevice: "auto",
  cacheSeconds: 120,
  maxBitrateLocal: 0,
  maxBitrateRemote: 0,
  maxMusicBitrate: 0,
  maxVideoWidth: 0,
  limitResolution: false,
  transcodeVideoCodec: "",
  transcodeAudioCodec: "",
  transcodeFmp4: false,
  shortSegments: false,
  constantAudioBitrate: false,
  burnInWhenTranscoding: false,
  seekShort: 10,
  seekBack: 0, // 0 = the same as forward
  upNextCard: true,
  seekLong: 30,
  autoNext: "smart",
  creditsCountdown: 30,
  segmentActions: { Intro: "ask", Outro: "ask", Recap: "ask", Preview: "ask", Commercial: "skip", Unknown: "none" },
  skipDatabase: true,
  subtitleStyle: DEFAULT_SUB_STYLE,
  trickplay: true,
  resumeBehavior: "resume",
  screenshotFolder: "",
  showClock: true,
  remainingTime: false,
  doubleClickFullscreen: true,
  wheelVolume: true,
  startFullscreen: false,

  useOnDeviceAI: true,
  aiHardware: "auto",
  forYouLibrary: "",
  includeWatchingAsLiked: true,
  learnFromLibrary: null,
  tmdbKey: "",

  anilistClientId: "",
  anilistHideChinese: true,
  anilistIncludeUnreleased: false,
  anilistMarkFinished: true,
  anilistTitleLanguage: "",
};

const KEY = "settings-v1";

/** Settings that belong to this PC, not your account: they never sync through the server. */
export const DEVICE_KEYS: (keyof Settings)[] = ["audioDevice", "screenshotFolder", "hwdec", "startFullscreen", "videoFlipModel", "aiHardware",
  "maxVideoWidth", "limitResolution", "transcodeVideoCodec", "transcodeAudioCodec", "transcodeFmp4", "shortSegments", "constantAudioBitrate", "burnInWhenTranscoding"];

/** Continue listening used to be part of Continue watching, and is its own row now: people who had that
 *  row keep both. (`saved` is what was stored, before today's defaults were filled in.) */
function withNewRows(saved: Record<string, unknown>, sections: HomeSection[]): HomeSection[] {
  if ("nextUpMaxDays" in saved || !Array.isArray(sections)) return sections;
  const i = sections.indexOf("resume");
  const add = (["resumeAudio", "resumeBook"] as HomeSection[]).filter((x) => !sections.includes(x));
  return i < 0 ? sections : [...sections.slice(0, i + 1), ...add, ...sections.slice(i + 1)];
}

/** Your synced settings (everything but the per-device ones and the TMDB key, which has its own slot). */
export function syncedPart(s: Settings): Record<string, unknown> {
  const out: Record<string, unknown> = { ...s };
  for (const k of DEVICE_KEYS) delete out[k];
  delete out.tmdbKey;
  return out;
}

// MARK: Settings shared with the iPhone app (its names and values, in its settings JSON)

/** What this PC writes into the iPhone's settings: only what decides For You's picks, so both apps show
 *  the same ones. Theme, playback (skip buttons, speed, auto skip) and subtitles are each device's own. */
export function sharedPart(s: Settings): Record<string, unknown> {
  return {
    useOnDeviceAI: s.useOnDeviceAI,
    recoSource: s.forYouLibrary,
    includeWatchingAsLiked: s.includeWatchingAsLiked,
    ...(s.learnFromLibrary === null ? {} : { learnFromLibrary: s.learnFromLibrary }),
    // Never an empty client ID over the one the iPhone has.
    ...(s.anilistClientId.trim() ? { anilistClientId: s.anilistClientId.trim() } : {}),
    anilistHideChinese: s.anilistHideChinese,
    anilistIncludeUnreleased: s.anilistIncludeUnreleased,
    anilistMarkFinished: s.anilistMarkFinished,
    anilistTitleLanguage: s.anilistTitleLanguage,
  };
}

/** The iPhone's values for the shared settings, on top of this PC's. */
export function applyShared(s: Settings, phone: Record<string, unknown> | null): Settings {
  if (!phone) return s;
  const out: Settings = { ...s };
  if (typeof phone.useOnDeviceAI === "boolean") out.useOnDeviceAI = phone.useOnDeviceAI;
  if (typeof phone.recoSource === "string") out.forYouLibrary = phone.recoSource;
  if (typeof phone.includeWatchingAsLiked === "boolean") out.includeWatchingAsLiked = phone.includeWatchingAsLiked;
  if (typeof phone.learnFromLibrary === "boolean") out.learnFromLibrary = phone.learnFromLibrary;
  if (typeof phone.anilistMarkFinished === "boolean") out.anilistMarkFinished = phone.anilistMarkFinished;
  if (typeof phone.anilistClientId === "string" && phone.anilistClientId.trim()) out.anilistClientId = phone.anilistClientId.trim();
  if (typeof phone.anilistHideChinese === "boolean") out.anilistHideChinese = phone.anilistHideChinese;
  if (typeof phone.anilistIncludeUnreleased === "boolean") out.anilistIncludeUnreleased = phone.anilistIncludeUnreleased;
  if (phone.anilistTitleLanguage === "" || phone.anilistTitleLanguage === "english" || phone.anilistTitleLanguage === "romaji" || phone.anilistTitleLanguage === "native") out.anilistTitleLanguage = phone.anilistTitleLanguage;
  return out;
}

/** The countdown used to be 10 s (`upNextSeconds`): one you chose yourself carries over, the old default doesn't. */
function countdown(saved: Record<string, unknown>, otherwise: number): number {
  const n = saved.creditsCountdown ?? (saved.upNextSeconds === 10 ? undefined : saved.upNextSeconds);
  return typeof n === "number" && n >= 3 && n <= 30 ? n : otherwise;
}

/** Server settings on top of this PC's (the server wins, except per-device keys). */
export function mergeServerSettings(local: Settings, server: Record<string, unknown> | null): Settings {
  if (!server) return local;
  const merged = { ...local } as Record<string, unknown>;
  for (const [k, v] of Object.entries(server)) {
    if ((DEVICE_KEYS as string[]).includes(k) || !(k in DEFAULT_SETTINGS) || v === undefined) continue;
    merged[k] = v;
  }
  const m = merged as unknown as Settings;
  return {
    ...m,
    creditsCountdown: countdown(server, local.creditsCountdown),
    homeSections: "homeSections" in server ? withNewRows(server, m.homeSections) : m.homeSections,
    landing: m.landing && typeof m.landing === "object" ? m.landing : {},
    resumeBehavior: m.resumeBehavior === "start" ? "start" : "resume",   // the old "ask" choice resumes
    segmentActions: { ...DEFAULT_SETTINGS.segmentActions, ...(m.segmentActions ?? {}) },
    subtitleStyle: normalizeSubStyle(m.subtitleStyle),
  };
}

export function loadSettings(): Settings {
  try {
    const raw = localStorage.getItem(KEY);
    if (!raw) return structuredClone(DEFAULT_SETTINGS);
    const saved = JSON.parse(raw) as Partial<Settings>;
    return {
      ...structuredClone(DEFAULT_SETTINGS),
      ...saved,
      creditsCountdown: countdown(saved as Record<string, unknown>, DEFAULT_SETTINGS.creditsCountdown),
      ...(saved.homeSections ? { homeSections: withNewRows(saved as Record<string, unknown>, saved.homeSections) } : {}),
      resumeBehavior: saved.resumeBehavior === "start" ? "start" : "resume",   // the old "ask" choice resumes
      // The old on/off "Motion interpolation" toggle: on stays on, off (the default) becomes automatic.
      smoothMotion: saved.smoothMotion ?? ((saved as { interpolation?: boolean }).interpolation ? "on" : "auto"),
      segmentActions: { ...DEFAULT_SETTINGS.segmentActions, ...(saved.segmentActions ?? {}) },
      subtitleStyle: normalizeSubStyle(saved.subtitleStyle),
    };
  } catch {
    return structuredClone(DEFAULT_SETTINGS);
  }
}

export function saveSettings(s: Settings) {
  keep(KEY, JSON.stringify(s));
}

export const BITRATES: { value: number; label: string }[] = [
  { value: 0, label: "Original (direct play)" },
  { value: 120_000_000, label: "120 Mbps (4K)" },
  { value: 80_000_000, label: "80 Mbps (4K)" },
  { value: 60_000_000, label: "60 Mbps (4K)" },
  { value: 40_000_000, label: "40 Mbps (1080p)" },
  { value: 20_000_000, label: "20 Mbps (1080p)" },
  { value: 15_000_000, label: "15 Mbps (1080p)" },
  { value: 10_000_000, label: "10 Mbps (1080p)" },
  { value: 8_000_000, label: "8 Mbps (720p)" },
  { value: 6_000_000, label: "6 Mbps (720p)" },
  { value: 4_000_000, label: "4 Mbps (720p)" },
  { value: 3_000_000, label: "3 Mbps (480p)" },
  { value: 1_500_000, label: "1.5 Mbps (480p)" },
  { value: 720_000, label: "720 kbps (360p)" },
];

export const SPEEDS = [0.25, 0.5, 0.75, 1, 1.1, 1.25, 1.5, 1.75, 2, 2.5, 3];
