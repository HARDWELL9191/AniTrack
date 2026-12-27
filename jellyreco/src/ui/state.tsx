// Shared UI state: the model hook, per-tab page stacks, sheets, the right-click menu and the player.

import { createContext, type ReactNode, useContext, useEffect, useRef, useSyncExternalStore } from "react";
import type { AppModel, Tab } from "../core/model";
import type { Media } from "../core/anilist";
import type { ExternalTitle } from "../core/titles";
import type { Item } from "../core/types";

export const ModelContext = createContext<AppModel | null>(null);

/** False for a page that's kept but not shown: another tab, a page opened over it, or a video on top. */
export const PageShown = createContext(true);

/** The app model; the component re-renders whenever it changes (on a page that isn't shown: once it is again). */
export function useModel(): AppModel {
  const model = useContext(ModelContext)!;
  const shown = useContext(PageShown), seen = useRef(model.version);
  if (shown) seen.current = model.version;
  useSyncExternalStore(model.subscribe, () => (shown ? model.version : seen.current));
  return model;
}
const onVisibility = (fn: () => void) => { document.addEventListener("visibilitychange", fn); return () => document.removeEventListener("visibilitychange", fn); };
/** This page is on screen (and the window isn't minimized). */
export function usePageShown(): boolean {
  const visible = useSyncExternalStore(onVisibility, () => !document.hidden);
  return useContext(PageShown) && visible;
}
/** Runs `load` now and every `ms`, only while the page is on screen; again at once when it comes back. */
export function usePoll(load: () => unknown, ms: number, deps: unknown[] = []) {
  const shown = usePageShown();
  const latest = useRef(load);
  latest.current = load;
  useEffect(() => {
    if (!shown) return;
    void latest.current();
    const t = setInterval(() => void latest.current(), ms);
    return () => clearInterval(t);
  }, [shown, ms, ...deps]); // eslint-disable-line react-hooks/exhaustive-deps
}

export type Route =
  | { kind: "item"; id: string; hint?: Item }
  | { kind: "library"; id: string; name: string; collectionType?: string | null }
  | { kind: "browse"; title: string; query: Record<string, unknown>; icon?: string }
  | { kind: "person"; id: string }
  | { kind: "genre"; name: string; id?: string; parentId?: string | null; types?: string[] }
  | { kind: "studio"; name: string; id?: string }
  | { kind: "dashboard"; page: string; arg?: string }

  | { kind: "animeLists" }
  | { kind: "movieList" }
  | { kind: "showList" }
  | { kind: "notForMe" };

export type Sheet =
  | { kind: "mediaInfo"; item: Item }
  | { kind: "editMetadata"; item: Item }
  | { kind: "editImages"; item: Item }
  | { kind: "identify"; item: Item }
  | { kind: "subtitles"; item: Item }
  | { kind: "refresh"; item: Item }
  | { kind: "editPlaylist"; item: Item }
  | { kind: "editLyrics"; item: Item }
  | { kind: "editTimer"; id: string; series: boolean }
  | { kind: "addToPlaylist"; items: Item[] }
  | { kind: "addToCollection"; items: Item[] }

  | { kind: "quickConnectApprove" }
  | { kind: "syncPlay" }
  | { kind: "remoteControl" }

  | { kind: "why"; item: Item; because: string[]; highlights: string[] }
  | { kind: "tmdb"; item: ExternalTitle }
  | { kind: "anilistRate"; media: Media; finished?: boolean }
  | { kind: "rateFinished" }
  | { kind: "slideshow"; photos: Item[]; start: number }
  | { kind: "confirm"; title: string; text: string; danger?: boolean; confirmLabel?: string; run: () => void | Promise<void> }
  | { kind: "prompt"; title: string; label: string; initial?: string; confirmLabel?: string; run: (value: string) => void | Promise<void> };

/** A menu entry for something that isn't a server item (a For You pick). */
export interface MenuAction { label: string; icon?: string; danger?: boolean; run: () => void }
export interface MenuRequest { x: number; y: number; button?: HTMLElement; item: Item; context?: "resume" | "playlist" | "queue" | "collection"; playlistId?: string; actions?: MenuAction[] }

class UIStore {
  version = 0;
  stacks: Record<Tab, Route[]> = { home: [], forYou: [], search: [], favorites: [], library: [], animeLists: [], movieList: [], showList: [], notForMe: [], settings: [], dashboard: [] };
  sheets: Sheet[] = [];
  menu: MenuRequest | null = null;
  private listeners = new Set<() => void>();

  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => void this.listeners.delete(fn);
  };
  private changed() {
    this.version++;
    for (const fn of this.listeners) fn();
  }
  push(tab: Tab, route: Route) {
    this.stacks = { ...this.stacks, [tab]: [...this.stacks[tab], route] };
    this.menu = null;
    this.changed();
  }
  replace(tab: Tab, route: Route) {
    this.stacks = { ...this.stacks, [tab]: [...this.stacks[tab].slice(0, -1), route] };
    this.changed();
  }
  pop(tab: Tab) {
    this.stacks = { ...this.stacks, [tab]: this.stacks[tab].slice(0, -1) };
    this.changed();
  }
  popToRoot(tab: Tab) {
    this.stacks = { ...this.stacks, [tab]: [] };
    this.changed();
  }
  /** Another account: none of the last one's pages (called while the app is drawn: nobody is told). */
  forget() {
    this.stacks = Object.fromEntries(Object.keys(this.stacks).map((k) => [k, []])) as unknown as Record<Tab, Route[]>;
    this.sheets = [];
    this.menu = null;
  }
  openSheet(s: Sheet) {
    this.sheets = [...this.sheets, s];
    this.menu = null;
    this.changed();
  }
  closeSheet() {
    this.sheets = this.sheets.slice(0, -1);
    this.changed();
  }
  showMenu(m: MenuRequest | null) {
    this.menu = m;
    this.changed();
  }
}

export const ui = new UIStore();

export function useUI() {
  useSyncExternalStore(ui.subscribe, () => ui.version);
  return ui;
}

/** Opens a page in the tab you're on. */
export function useNavigate() {
  const model = useContext(ModelContext)!;
  return (route: Route) => ui.push(model.tab, route);
}

export function Provider({ model, children }: { model: AppModel; children: ReactNode }) {
  return <ModelContext.Provider value={model}>{children}</ModelContext.Provider>;
}

/** Where an item opens: folders and people get their own pages, the rest the details page. */
export function routeFor(item: Item): Route {
  switch (item.Type) {
    case "Person": return { kind: "person", id: item.Id };
    case "Genre":
    case "MusicGenre": return { kind: "genre", name: item.Name ?? "", id: item.Id };
    case "Studio": return { kind: "studio", name: item.Name ?? "", id: item.Id };
    case "CollectionFolder":
    case "UserView": return { kind: "library", id: item.Id, name: item.Name ?? "", collectionType: item.CollectionType };
    case "Folder": return { kind: "library", id: item.Id, name: item.Name ?? "", collectionType: "folders" };
    default: return { kind: "item", id: item.Id, hint: item };
  }
}
