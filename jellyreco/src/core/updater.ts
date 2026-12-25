// Updates on Windows: the app checks the "JellyReco PC (latest build)" release (described by
// latest.json on the repo's pc-updates branch), downloads the new installer, checks its signature against the key
// built into the app, installs it over this one (settings and sign-ins stay) and restarts.
// Linux AppImages already update through Gear Lever / AppImageUpdate (zsync), so they don't check.

import { isTauri } from "@tauri-apps/api/core";
import type { Update } from "@tauri-apps/plugin-updater";

export const updatesSupported = () => isTauri() && /Windows/.test(navigator.userAgent);

let found: Update | null = null;

/** The newer version, if there is one (null: up to date). */
export async function checkForUpdate(): Promise<Update | null> {
  if (!updatesSupported()) return null;
  const { check } = await import("@tauri-apps/plugin-updater");
  found = await check({ timeout: 20_000 });
  return found;
}

export const availableUpdate = () => found;

/** Downloads (progress 0–1), installs and restarts. On Windows the installer closes the app itself. */
export async function installUpdate(update: Update, progress?: (fraction: number | null) => void) {
  let total = 0, done = 0;
  await update.downloadAndInstall((ev) => {
    if (ev.event === "Started") total = ev.data.contentLength ?? 0;
    else if (ev.event === "Progress") { done += ev.data.chunkLength; progress?.(total ? done / total : null); }
    else progress?.(1);
  });
  const { relaunch } = await import("@tauri-apps/plugin-process");
  await relaunch();
}
