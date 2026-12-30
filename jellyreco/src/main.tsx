// Entry point: connects the app to Windows (Tauri): HTTP without browser limits, mpv, the
// on-device AI, encrypted sign-ins, and the server's WebSocket.

import { createRoot } from "react-dom/client";
import { invoke, isTauri } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { fetch as tauriFetch } from "@tauri-apps/plugin-http";
import { type AiAvailable, type EngineStatus, getEmbedder, setEmbedder } from "./core/ai";
import { setTvBridge, type TvStatus } from "./core/airplay";
import { setCertificateCheck, setFetch } from "./core/api";
import { type EngineEvent, type EngineInfo, setEngine } from "./core/engine";
import { AppModel, type TokenStore } from "./core/model";
import { PlayerController } from "./core/player";
import { startSocket, stopSocket } from "./core/socket";
import { setTmdbFetch } from "./core/tmdb";
import { setSkipDbFetch } from "./core/skipdb";
import { setAniSkipFetch } from "./core/aniskip";
import { setAniListFetch } from "./core/anilist";
import { setSeriesFetch } from "./core/series";
import { App } from "./ui/app";
import { installCopy } from "./ui/copy";
import { Provider, ui } from "./ui/state";
import "@fontsource-variable/inter";
import "./styles.css";

const native = isTauri();

// Windows (WebView2) and Linux (WebKitGTK) differ in a few details: the font (Segoe UI isn't on
// Linux, so Inter stands in), and WebKit can't bend the backdrop through an SVG lens.
{
  const forced = new URLSearchParams(location.search).get("platform");
  const ua = navigator.userAgent;
  const platform = forced ?? (/Windows/.test(ua) ? "windows" : /Linux|X11/.test(ua) ? "linux" : "other");
  document.documentElement.classList.add(`platform-${platform}`);
}

if (native) {
  setFetch((url, init) => tauriFetch(url, init) as never);
  setCertificateCheck((url) => invoke<string | null>("certificate_problem", { url }));
  setTmdbFetch((url, init) => tauriFetch(url, init) as never);
  setAniListFetch((url, init) => tauriFetch(url, init) as never);
  setSeriesFetch((url, init) => tauriFetch(url, init) as never);
  setSkipDbFetch((url, init) => tauriFetch(url, init) as never);
  setAniSkipFetch((url, init) => tauriFetch(url, init) as never);

  const toVectors = (raw: Record<string, number[]>) => new Map(Object.entries(raw).map(([k, v]) => [Number(k), Float32Array.from(v)]));
  // The hardware choice reaches the engine before anything is embedded.
  let hardware: Promise<unknown> = Promise.resolve();
  setEmbedder({
    status: () => invoke<EngineStatus>("ai_status"),
    cached: async (ids) => (ids.length ? toVectors(await invoke("ai_cached", { ids })) : new Map()),
    vectors: async (items) => {
      if (!items.length) return new Map();
      await hardware.catch(() => {});
      return toVectors(await invoke("ai_vectors", { items }));
    },
    available: () => invoke<AiAvailable>("ai_available"),
    setHardware: (h) => { const next = hardware.catch(() => {}).then(() => invoke<void>("ai_set_hardware", { hardware: h })); hardware = next; return next; },
    start: async () => { await hardware.catch(() => {}); return invoke<EngineStatus>("ai_start"); },
  });

  const handlers = new Set<(e: EngineEvent) => void>();
  void listen<EngineEvent>("mpv", (e) => { for (const h of handlers) h(e.payload); });
  setEngine({
    info: () => invoke<EngineInfo>("mpv_info"),
    start: (options, observe) => invoke("mpv_start", { options, observe }),
    command: (args) => invoke("mpv_command", { args }),
    set: (name, value) => invoke("mpv_set", { name, value }),
    get: (name) => invoke<string | null>("mpv_get", { name }),
    destroy: () => invoke("mpv_destroy"),
    onEvent: (fn) => { handlers.add(fn); return () => void handlers.delete(fn); },
  });
}

if (native) {
  setTvBridge({
    devices: () => invoke("airplay_devices"),
    pairStart: (id) => invoke("airplay_pair_start", { id }),
    pairFinish: (pin) => invoke("airplay_pair_finish", { pin }),
    play: (id, url, position, session) => invoke("airplay_play", { id, url, position, session }),
    pause: (paused) => invoke("airplay_pause", { paused }),
    seek: (seconds) => invoke("airplay_seek", { seconds }),
    stop: () => invoke("airplay_stop"),
    onStatus: (fn) => { let off: (() => void) | undefined; void listen<TvStatus>("airplay", (e) => fn(e.payload)).then((u) => (off = u)); return () => off?.(); },
  });
}

// Browser preview only: a pretend engine so the player can be looked at (stripped from builds).
if (!native && import.meta.env.DEV && new URLSearchParams(location.search).has("mockplayer")) {
  const { mockEngine } = await import("./dev/mockEngine");
  setEngine(mockEngine());
}

// One save after the other: the newest is the one that stays.
let saving: Promise<void> = Promise.resolve();
const store: TokenStore = native
  ? { load: () => invoke<string | null>("accounts_load"), save: (data) => (saving = saving.catch(() => {}).then(() => invoke("accounts_save", { data }))) }
  : {
      // Browser preview only (development): kept in this browser.
      load: async () => localStorage.getItem("dev-accounts"),
      save: async (d) => (d ? localStorage.setItem("dev-accounts", d) : localStorage.removeItem("dev-accounts")),
    };

const deviceName = native ? await invoke<string>("device_name").catch(() => "Windows") : "Browser";
const model = new AppModel(store, `JellyReco on ${deviceName}`);
const player = new PlayerController(() => model.api, () => model.settings);
model.player = player;
void getEmbedder().setHardware?.(model.settings.aiHardware).catch(() => {});
player.onError = (msg) => model.toast(msg, "error");
player.onDataChanged = () => model.dataChanged();
player.onAccount = (config) => model.followAccount(config);
player.onWatched = (item) => void model.watchedSomething(item);
// Linux: ask the desktop to keep the screen on while a video plays (Windows: mpv does it).
player.onKeepAwake = (on) => {
  if (!native) return;
  void import("@tauri-apps/api/core").then(({ invoke }) => invoke<string[]>("keep_awake", { on })).catch((e) => console.warn("keep_awake:", e));
};
(window as unknown as { jellyreco: AppModel }).jellyreco = model;

// The server's WebSocket follows the signed-in account.
let socketFor = "";
model.subscribe(() => {
  const key = model.api && model.user ? `${model.api.server}|${model.user.Id}|${model.api.token}` : "";
  if (key === socketFor) return;
  socketFor = key;
  if (!key) { stopSocket(); return; }
  startSocket(model.api!, {
    player: () => model.player,
    dataChanged: () => model.dataChanged(),
    // New files scanned in: Anime lists / My List move them to "On your server", For You drops them.
    libraryChanged: () => void model.reco.ensure(true).then(() => model.dataChanged()).catch(() => {}),
    toast: (t) => model.toast(t),
    message: (header, text) => model.toast(`${header}: ${text}`),
    connected: () => void model.reconnected(),
    goHome: () => { ui.popToRoot(model.tab); model.tab = "home"; model.notify(); },
  });
});

// Battery saver on: the AI part pauses (checked every half minute).
if (native) {
  const check = () => void invoke<boolean>("power_saver").then((on) => { model.powerSaver = on; }).catch(() => {});
  check();
  setInterval(check, 30_000);
  // KDE: adaptive sync off for JellyReco from the start (Settings > Playback switches it). Once per
  // computer, so switching it off there lasts.
  if (document.documentElement.classList.contains("platform-linux") && !localStorage.getItem("kde-adaptive-sync-set")) {
    void invoke<boolean | null>("kde_adaptive_sync_off", { on: true })
      .then((off) => { if (off !== null) localStorage.setItem("kde-adaptive-sync-set", "1"); })
      .catch((e) => console.warn("KDE adaptive sync:", e));
  }
  // A video file opened with the app (or dropped on the exe): play it with mpv directly.
  void listen<string>("open-file", (e) => void playLocalFile(e.payload));
  // The file the app was started with ("Open with JellyReco" when it wasn't running yet).
  void invoke<string | null>("launch_file").then((p) => { if (p) setTimeout(() => void playLocalFile(p), 300); }).catch(() => {});
}

async function playLocalFile(path: string) {
  try {
    await player.playNow([{ Id: `local:${path}`, Name: path.split(/[\\/]/).pop() ?? path, Type: "Video", MediaType: "Video", Path: path }], 0);
  } catch (e) {
    model.fail(e);
  }
}

// Liquid Glass: the light on a glass control follows the pointer (CSS reads --mx/--my).
const GLASS = ".glass-button, .round-button, .dropdown-button, .segmented button, .tabbar button";
let lit: HTMLElement | null = null;
let litRect: DOMRect | null = null;
let pointer: PointerEvent | null = null;
let frame = 0;
// Once per frame at most, and the control's position is measured only when the pointer enters it
// (measuring on every move forces a layout each time).
// Linux with a video playing: off. There every repaint of the page is also composited with the
// video underneath, so a glow redrawn on each mouse move delayed hover feedback in the player.
const linux = document.documentElement.classList.contains("platform-linux");
window.addEventListener("pointermove", (e) => {
  if (linux && document.documentElement.classList.contains("video-mode")) return;
  pointer = e;
  if (frame) return;
  frame = requestAnimationFrame(() => {
    frame = 0;
    const ev = pointer;
    if (!ev) return;
    const el = (ev.target as HTMLElement | null)?.closest?.(GLASS) as HTMLElement | null;
    if (lit && lit !== el) { lit.style.removeProperty("--mx"); lit.style.removeProperty("--my"); }
    if (el !== lit) litRect = el ? el.getBoundingClientRect() : null;
    lit = el;
    if (!el || !litRect) return;
    el.style.setProperty("--mx", `${ev.clientX - litRect.left}px`);
    el.style.setProperty("--my", `${ev.clientY - litRect.top}px`);
  });
}, { passive: true });
// Scrolling moves the controls: measure again next time.
window.addEventListener("scroll", () => { litRect = null; lit = null; }, { passive: true, capture: true });

installCopy();
// No browser right-click menu (the app has its own) and no Ctrl+wheel page zoom.
window.addEventListener("contextmenu", (e) => {
  const t = e.target as HTMLElement;
  if (!t.closest("input, textarea, pre, .log")) e.preventDefault();
});
window.addEventListener("wheel", (e) => { if (e.ctrlKey) e.preventDefault(); }, { passive: false });
window.addEventListener("beforeunload", () => { void player.shutdown(); });

createRoot(document.getElementById("root")!).render(
  <Provider model={model}>
    <App />
  </Provider>,
);

void model.bootstrap();

// Windows: a newer JellyReco on GitHub? Shortly after start (and every 6 hours while it runs).
{
  const look = () => void import("./core/updater").then(async ({ checkForUpdate, installUpdate, updatesSupported }) => {
    if (!updatesSupported()) return;
    const update = await checkForUpdate();
    if (!update) return;
    model.notify();
    model.toast(`JellyReco ${update.version} is out`, "info", {
      label: "Update",
      run: () => { model.toast(`Downloading JellyReco ${update.version}…`); void installUpdate(update).catch((e) => model.fail(e, "Update")); },
    });
  }).catch((e) => console.warn("update check:", e));
  setTimeout(look, 8_000);
  setInterval(look, 6 * 3600_000);
}
