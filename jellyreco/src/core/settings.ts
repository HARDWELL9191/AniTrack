// App and player settings, kept in this browser profile (per install). Server-side user settings
// (audio/subtitle language, subtitle mode, autoplay next episode...) live in the user's Jellyfin
// configuration and are edited in Settings → Playback, like jellyfin-web.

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

/** The iPhone's subtitle settings (same names and values, shared through the server), plus the
 *  PC's own font and distance from the bottom. */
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
  showRatings: boolean;
  hideWatchedInLatest: boolean;
  enableThemeSongs: boolean;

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
  audioChannels: "auto" | "stereo" | "5.1" | "7.1";
  audioDevice: string;
  cacheSeconds: number;
  maxBitrateLocal: number; // 0 = original (direct play)
  maxBitrateRemote: number;
  seekShort: number; // seconds (arrow keys)
  seekLong: number; // seconds (J/L, Shift+arrows)
  autoNext: AutoNext;
  upNextSeconds: number; // countdown before the next episode
  segmentActions: Record<SegmentType, SegmentAction>;
  /** Intro / recap / credits times from the open skip databases when the server has none. */
  skipDatabase: boolean;
  rememberAudio: boolean;
  rememberSubs: boolean;
  preferredAudioLang: string; // ISO 639-2, overrides the server setting when set
  preferredSubLang: string;
  subtitleStyle: SubtitleStyle;
  trickplay: boolean;
  /** Where a started video plays from: where you left off (default, like the iPhone) or the start. */
  resumeBehavior: "resume" | "start";
  pauseOnMinimize: boolean;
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
  forYouCategory: string; // second dropdown: "" = all categories
  forYouMinRating: number;
  /** Shows and movies you're partway through count as liked (the iPhone's "includeWatchingAsLiked"). */
  includeWatchingAsLiked: boolean; // TMDB rating floor (0 = any)
  /** Your TMDB API key (v3) or read access token (v4): For You's outside source. */
  tmdbKey: string;

  // For You on the Anime / Anime Movies libraries: AniList (shared with the iPhone)
  /** Your AniList API client's id (its redirect URL is jellyreco://auth, the iPhone's). */
  anilistClientId: string;
  anilistHideChinese: boolean;
  anilistIncludeUnreleased: boolean;
  /** "english", "romaji", "native", or "" = the title language set on your AniList account. */
  anilistTitleLanguage: string;
}

export type HomeSection = "resume" | "nextUp" | "forYouRow" | "watchLater" | "latest" | "favorites" | "libraries" | "liveTv" | "none";

export const ALL_HOME_SECTIONS: { id: HomeSection; label: string }[] = [
  { id: "resume", label: "Continue watching" },
  { id: "nextUp", label: "Next up" },
  { id: "forYouRow", label: "Picked for you" },
  { id: "watchLater", label: "My List" },
  { id: "latest", label: "Latest in each library" },
  { id: "favorites", label: "Favorites" },
  { id: "libraries", label: "My media" },
  { id: "liveTv", label: "On now (Live TV)" },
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
  homeSections: ["resume", "nextUp", "forYouRow", "watchLater", "libraries", "latest", "favorites"],
  libraryCardSize: 168,
  showRatings: true,
  hideWatchedInLatest: false,
  enableThemeSongs: false,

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
  audioDevice: "auto",
  cacheSeconds: 120,
  maxBitrateLocal: 0,
  maxBitrateRemote: 0,
  seekShort: 10,
  seekLong: 30,
  autoNext: "smart",
  upNextSeconds: 10,
  segmentActions: { Intro: "ask", Outro: "ask", Recap: "ask", Preview: "ask", Commercial: "skip", Unknown: "none" },
  skipDatabase: true,
  rememberAudio: true,
  rememberSubs: true,
  preferredAudioLang: "",
  preferredSubLang: "",
  subtitleStyle: DEFAULT_SUB_STYLE,
  trickplay: true,
  resumeBehavior: "resume",
  pauseOnMinimize: false,
  screenshotFolder: "",
  showClock: true,
  remainingTime: false,
  doubleClickFullscreen: true,
  wheelVolume: true,
  startFullscreen: false,

  useOnDeviceAI: true,
  aiHardware: "auto",
  forYouLibrary: "",
  forYouCategory: "",
  forYouMinRating: 0,
  includeWatchingAsLiked: true,
  tmdbKey: "",

  anilistClientId: "",
  anilistHideChinese: true,
  anilistIncludeUnreleased: false,
  anilistTitleLanguage: "",
};

const KEY = "settings-v1";

/** Settings that belong to this PC, not your account: they never sync through the server. */
export const DEVICE_KEYS: (keyof Settings)[] = ["audioDevice", "screenshotFolder", "hwdec", "startFullscreen", "videoFlipModel", "aiHardware"];

/** Your synced settings (everything but the per-device ones and the TMDB key, which has its own slot). */
export function syncedPart(s: Settings): Record<string, unknown> {
  const out: Record<string, unknown> = { ...s };
  for (const k of DEVICE_KEYS) delete out[k];
  delete out.tmdbKey;
  return out;
}

// MARK: Settings shared with the iPhone app (its names and values, in its settings JSON)

/** What this PC writes into the iPhone's settings: only settings both apps have. */
export function sharedPart(s: Settings): Record<string, unknown> {
  return {
    appearance: s.theme,
    useOnDeviceAI: s.useOnDeviceAI,
    recoSource: s.forYouLibrary,
    includeWatchingAsLiked: s.includeWatchingAsLiked,
    // Never an empty client ID over the one the iPhone has.
    ...(s.anilistClientId.trim() ? { anilistClientId: s.anilistClientId.trim() } : {}),
    anilistHideChinese: s.anilistHideChinese,
    anilistIncludeUnreleased: s.anilistIncludeUnreleased,
    anilistTitleLanguage: s.anilistTitleLanguage,
    jumpBackward: s.seekShort,
    jumpForward: s.seekShort,
    defaultSpeed: s.defaultSpeed,
    autoSkipIntro: s.segmentActions.Intro === "skip",
    autoSkipRecap: s.segmentActions.Recap === "skip",
    autoSkipOutro: s.segmentActions.Outro === "skip",
    onlineSkipDatabase: s.skipDatabase,
    subtitleSize: s.subtitleStyle.size,
    subtitleColor: s.subtitleStyle.color,
    subtitleBackground: s.subtitleStyle.background,
    subtitleBold: s.subtitleStyle.bold,
    subtitleOutlineSize: s.subtitleStyle.outline,
    subtitleASSMode: s.subtitleStyle.assMode,
    overrideASSStyles: s.subtitleStyle.assMode === "force" || s.subtitleStyle.assMode === "forcefonts",
  };
}

/** The iPhone's values for the shared settings, on top of this PC's. */
export function applyShared(s: Settings, phone: Record<string, unknown> | null): Settings {
  if (!phone) return s;
  const out: Settings = { ...s, segmentActions: { ...s.segmentActions } };
  if (phone.appearance === "system" || phone.appearance === "light" || phone.appearance === "dark") out.theme = phone.appearance;
  if (typeof phone.useOnDeviceAI === "boolean") out.useOnDeviceAI = phone.useOnDeviceAI;
  if (typeof phone.recoSource === "string") out.forYouLibrary = phone.recoSource;
  if (typeof phone.includeWatchingAsLiked === "boolean") out.includeWatchingAsLiked = phone.includeWatchingAsLiked;
  if (typeof phone.anilistClientId === "string" && phone.anilistClientId.trim()) out.anilistClientId = phone.anilistClientId.trim();
  if (typeof phone.anilistHideChinese === "boolean") out.anilistHideChinese = phone.anilistHideChinese;
  if (typeof phone.anilistIncludeUnreleased === "boolean") out.anilistIncludeUnreleased = phone.anilistIncludeUnreleased;
  if (phone.anilistTitleLanguage === "" || phone.anilistTitleLanguage === "english" || phone.anilistTitleLanguage === "romaji" || phone.anilistTitleLanguage === "native") out.anilistTitleLanguage = phone.anilistTitleLanguage;
  if (typeof phone.jumpForward === "number" && phone.jumpForward > 0) out.seekShort = phone.jumpForward;
  if (typeof phone.defaultSpeed === "number" && phone.defaultSpeed > 0) out.defaultSpeed = phone.defaultSpeed;
  const seg = (k: "Intro" | "Recap" | "Outro", v: unknown) => {
    if (v === true) out.segmentActions[k] = "skip";
    else if (v === false && out.segmentActions[k] === "skip") out.segmentActions[k] = "ask";
  };
  seg("Intro", phone.autoSkipIntro); seg("Recap", phone.autoSkipRecap); seg("Outro", phone.autoSkipOutro);
  if (typeof phone.onlineSkipDatabase === "boolean") out.skipDatabase = phone.onlineSkipDatabase;
  // Subtitles: the iPhone's settings (this PC keeps its own font and distance from the bottom).
  const st = { ...out.subtitleStyle };
  if (typeof phone.subtitleSize === "number") st.size = phone.subtitleSize;
  if (typeof phone.subtitleColor === "string") st.color = phone.subtitleColor as SubtitleColor;
  if (typeof phone.subtitleBackground === "string") st.background = phone.subtitleBackground as SubtitleBackground;
  if (typeof phone.subtitleBold === "boolean") st.bold = phone.subtitleBold;
  if (typeof phone.subtitleOutlineSize === "number") st.outline = phone.subtitleOutlineSize;
  if (typeof phone.subtitleASSMode === "string") st.assMode = phone.subtitleASSMode as SubtitleASSMode;
  out.subtitleStyle = normalizeSubStyle(st);
  return out;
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
  try { localStorage.setItem(KEY, JSON.stringify(s)); } catch { /* storage full or blocked */ }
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
