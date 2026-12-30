// Building blocks shared by every screen (AniReco's cards, shelves, menus and sheets).

import { type CSSProperties, type HTMLAttributes, type InputHTMLAttributes, type ReactNode, useEffect, useLayoutEffect, useRef, useState, type MouseEvent as RMouseEvent, type PointerEvent as RPointerEvent } from "react";
import type { Jellyfin } from "../core/api";
import type { Item } from "../core/types";
import { itemSubtitle, itemTitle, playedPercent } from "./fmt";
import { ageBucket } from "../core/age";
import { Icon } from "./icons";
import { MatchBadge, ScoreBadge } from "./lists";
import { routeFor, ui, useModel, useNavigate } from "./state";

// MARK: Images

export type Shape = "poster" | "landscape" | "square" | "banner";
export type Picture = "" | "Primary" | "Thumb" | "Banner" | "Disc" | "Logo";
/** Width over height. */
export const aspectNumber = (s: Shape) => (s === "landscape" ? 16 / 9 : s === "square" ? 1 : s === "banner" ? 1000 / 185 : 2 / 3);
/** One kind of picture of an item; nothing when it has none (the tile then shows its icon). */
function pictureOf(api: Jellyfin, item: Item, kind: Exclude<Picture, "">, width: number): string | undefined {
  const w = Math.round(width * Math.min(window.devicePixelRatio || 1, 2)), tag = item.ImageTags?.[kind];
  if (tag) return api.image(item.Id, kind, { tag, maxWidth: w });
  return kind === "Primary" || kind === "Thumb" ? cardImage(api, item, kind === "Thumb" ? "landscape" : "poster", width) : undefined;
}

export function shapeFor(item: Item): Shape {
  switch (item.Type) {
    case "Episode":
    case "Video":
    case "MusicVideo":
    case "TvChannel":
    case "LiveTvChannel":
    case "Program":
    case "TvProgram":
    case "LiveTvProgram":
    case "Recording":
    case "CollectionFolder":
    case "UserView":
    case "Photo":
      return "landscape";
    case "Audio":
    case "MusicAlbum":
    case "MusicArtist":
    case "Playlist":
    case "PhotoAlbum":
    case "Genre":
    case "MusicGenre":
      return "square";
    default:
      return "poster";
  }
}

/** CSS aspect ratio for a card shape (grids size cards by width, so the height comes from this). */
export const aspectFor = (s: Shape) => (s === "landscape" ? "16 / 9" : s === "square" ? "1 / 1" : s === "banner" ? "1000 / 185" : "2 / 3");

/** The best image for a card of this shape (falls back to the series/album/parent images). */
export function cardImage(api: Jellyfin, item: Item, shape: Shape, width: number, showArt = false): string | undefined {
  const w = Math.round(width * Math.min(window.devicePixelRatio || 1, 2));
  const tags = item.ImageTags ?? {};
  if (shape === "landscape") {
    // The show's picture instead of the episode's own (Settings → Home), when it has one.
    if (item.Type === "Episode" && tags.Primary && !(showArt && (item.ParentThumbImageTag || item.ParentBackdropImageTags?.length))) return api.image(item.Id, "Primary", { tag: tags.Primary, maxWidth: w });
    if (tags.Thumb) return api.image(item.Id, "Thumb", { tag: tags.Thumb, maxWidth: w });
    if (item.ParentThumbItemId && item.ParentThumbImageTag) return api.image(item.ParentThumbItemId, "Thumb", { tag: item.ParentThumbImageTag, maxWidth: w });
    if (item.BackdropImageTags?.length) return api.image(item.Id, "Backdrop", { tag: item.BackdropImageTags[0], maxWidth: w });
    if (item.ParentBackdropItemId && item.ParentBackdropImageTags?.length) return api.image(item.ParentBackdropItemId, "Backdrop", { tag: item.ParentBackdropImageTags[0], maxWidth: w });
    if (tags.Primary) return api.image(item.Id, "Primary", { tag: tags.Primary, maxWidth: w });
    return undefined;
  }
  if (tags.Primary) return api.image(item.Id, "Primary", { tag: tags.Primary, maxWidth: w });
  if (item.Type === "Episode" && item.SeriesId && item.SeriesPrimaryImageTag) return api.image(item.SeriesId, "Primary", { tag: item.SeriesPrimaryImageTag, maxWidth: w });
  if (item.Type === "Season" && item.SeriesId && item.SeriesPrimaryImageTag) return api.image(item.SeriesId, "Primary", { tag: item.SeriesPrimaryImageTag, maxWidth: w });
  if (item.AlbumId && item.AlbumPrimaryImageTag) return api.image(item.AlbumId, "Primary", { tag: item.AlbumPrimaryImageTag, maxWidth: w });
  if (item.Type === "Person" || item.Type === "MusicArtist" || item.Type === "Genre" || item.Type === "Studio") return api.image(item.Id, "Primary", { maxWidth: w });
  // No poster: crop into a wide picture (the tile's object-fit: cover centers it).
  if (tags.Thumb) return api.image(item.Id, "Thumb", { tag: tags.Thumb, maxWidth: w * 2 });
  if (item.BackdropImageTags?.length) return api.image(item.Id, "Backdrop", { tag: item.BackdropImageTags[0], maxWidth: w * 2 });
  return undefined;
}

export function backdropUrl(api: Jellyfin, item: Item, width = 1920): string | undefined {
  if (item.BackdropImageTags?.length) return api.image(item.Id, "Backdrop", { tag: item.BackdropImageTags[0], maxWidth: width });
  if (item.ParentBackdropItemId && item.ParentBackdropImageTags?.length) return api.image(item.ParentBackdropItemId, "Backdrop", { tag: item.ParentBackdropImageTags[0], maxWidth: width });
  return undefined;
}

export function logoUrl(api: Jellyfin, item: Item, width = 600): string | undefined {
  if (item.ImageTags?.Logo) return api.image(item.Id, "Logo", { tag: item.ImageTags.Logo, maxWidth: width });
  if (item.ParentLogoItemId && item.ParentLogoImageTag) return api.image(item.ParentLogoItemId, "Logo", { tag: item.ParentLogoImageTag, maxWidth: width });
  return undefined;
}

const typeIcon: Partial<Record<string, string>> = {
  Movie: "film", Series: "tv", Season: "tv", Episode: "tv", MusicAlbum: "music", Audio: "music", MusicArtist: "music", Person: "person",
  BoxSet: "collection", Playlist: "playlist", Photo: "photo", PhotoAlbum: "photo", Book: "book", AudioBook: "book", TvChannel: "live",
  LiveTvChannel: "live", Folder: "folder", CollectionFolder: "folder", UserView: "folder",
};

export function Cover({ url, width, height, radius = 12, icon, className, style }: { url?: string; width: number | string; height: number | string; radius?: number; icon?: string; className?: string; style?: CSSProperties }) {
  // Which URL has loaded / failed (no reset effect: a cached image that loads before an effect
  // runs would otherwise stay invisible).
  const [loadedUrl, setLoadedUrl] = useState<string | null>(null);
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const failed = !!url && failedUrl === url;
  return (
    <div className={`cover ${className ?? ""}`} style={{ width, height, borderRadius: radius, ...style }}>
      {url && !failed ? (
        <img
          key={url}
          src={url}
          alt=""
          loading="lazy"
          decoding="async"
          draggable={false}
          className={loadedUrl === url ? "loaded" : ""}
          // Already complete (memory cache) when it mounts: show it right away.
          ref={(img) => { if (img && img.complete && img.naturalWidth > 0 && loadedUrl !== url) setLoadedUrl(url); }}
          onLoad={() => setLoadedUrl(url)}
          onError={() => setFailedUrl(url)}
        />
      ) : (
        <div className="cover-placeholder"><Icon name={icon ?? "film"} size={28} strokeWidth={1.5} /></div>
      )}
    </div>
  );
}

// MARK: Cards

function useItemMenu(item: Item, context?: "resume" | "playlist" | "queue" | "collection", playlistId?: string) {
  return (e: RMouseEvent) => {
    e.preventDefault();
    e.stopPropagation();
    ui.showMenu({ ...menuSpot(e), item, context, playlistId });
  };
}

export function WatchedBadge({ item }: { item: Item }) {
  const ud = item.UserData;
  if (!ud) return null;
  if (ud.Played) return <div className="card-status played"><Icon name="check" size={15} strokeWidth={2.6} /></div>;
  if (ud.UnplayedItemCount && (item.Type === "Series" || item.Type === "Season")) return <div className="card-status count">{ud.UnplayedItemCount}</div>;
  return null;
}

export function ProgressLine({ percent }: { percent: number }) {
  if (!(percent > 0 && percent < 100)) return null;
  return <div className="card-progress"><div style={{ width: `${percent}%` }} /></div>;
}

/** The age bubble (PG / 13+ / 17+ / 18+), black glass, as on the iPhone. */
export function AgeBubble({ rating }: { rating?: string | null }) {
  const label = ageBucket(rating);
  return label ? <span className="bubble bubble-age">{label}</span> : null;
}

/** The match % bubble, pink glass, as on the iPhone. */
export function MatchBubble({ value }: { value: number }) {
  return <span className="bubble bubble-match">{value}%</span>;
}

/** A cover card. Click opens it, the play button plays it, right-click opens the menu. Bubbles as on the iPhone: on every anime, show and movie
 *  poster the age (and favorite heart) top left, watched / unwatched count top right, match bottom
 *  left; on landscape stills (Continue watching, Next up) only the match, top left. `nowOnServer` adds My
 *  List's green cloud (a pick you've since added to the server) bottom right. */
export function ItemCard({ item, width, shape, onClick, subtitle, showPlay = true, context, playlistId, match: given, nowOnServer, showArt, picture, hideTitle, hideYear }: {
  item: Item; width?: number; shape?: Shape; onClick?: () => void; subtitle?: string | null; showPlay?: boolean;
  context?: "resume" | "playlist" | "queue" | "collection"; playlistId?: string; match?: number; nowOnServer?: boolean;
  /** The picture chosen in a library's View menu ("" or none: what fits the item). */
  picture?: Picture;
  hideTitle?: boolean;
  hideYear?: boolean;
  /** An episode's wide picture: the show's instead of its own. */
  showArt?: boolean;
}) {
  const model = useModel();
  const navigate = useNavigate();
  const onMenu = useItemMenu(item, context, playlistId);
  const match = given ?? model.reco.match(item) ?? undefined, rating = model.reco.rating(item);
  const s: Shape = picture ? ({ Primary: "poster", Thumb: "landscape", Banner: "banner", Disc: "square", Logo: "landscape" } as const)[picture] : shape ?? shapeFor(item);
  const wide = s === "landscape" || s === "banner";
  const w = width ?? (s === "banner" ? 420 : s === "landscape" ? 300 : s === "square" ? 170 : model.settings.libraryCardSize);
  const h = Math.round(w / aspectNumber(s));
  const api = model.api!;
  const playable = isPlayable(item);
  const percent = playedPercent(item);
  const blur = model.settings.blurUnwatched && item.Type === "Episode" && !item.UserData?.Played;
  return (
    <div className={`card ${wide ? "wide" : ""} ${picture === "Logo" || picture === "Disc" ? "whole" : ""}`} style={{ width: w, ["--ar" as string]: aspectFor(s) }} onContextMenu={onMenu}>
      <button className="card-cover" onClick={onClick ?? (() => navigate(routeFor(item)))} title={itemTitle(item)} aria-label={itemTitle(item)}>
        <Cover url={picture ? pictureOf(api, item, picture, w) : cardImage(api, item, s, w, showArt)} width={w} height={h} radius={s === "square" && (item.Type === "Person" || item.Type === "MusicArtist") ? w / 2 : 12} icon={typeIcon[item.Type]} style={blur ? { filter: "blur(10px)" } : undefined} />
        <WatchedBadge item={item} />
        {wide
          ? match !== undefined && <div className="card-badges"><MatchBubble value={match} /></div>
          : (ageBucket(rating) || (item.UserData?.IsFavorite)) && (
            <div className="card-badges">
              <AgeBubble rating={rating} />
              {item.UserData?.IsFavorite && <span className="glass-icon pink"><Icon name="heartFill" size={12} /></span>}
            </div>
          )}
        {!wide && match !== undefined && <div className="card-match"><MatchBubble value={match} /></div>}
        {nowOnServer && <div className="card-badge-br glass-icon green" title="New on your server"><Icon name="cloudCheckFill" size={16} /></div>}
        <ProgressLine percent={percent} />
        {showPlay && playable && (
          <span className="card-play" role="button" aria-label="Play" onClick={(e) => { e.stopPropagation(); void model.player?.playItem(item, { resume: true }); }}>
            <Icon name="playFill" size={20} />
          </span>
        )}
        <span className="card-more" role="button" aria-label="More" onClick={onMenu}><Icon name="more" size={18} /></span>
      </button>
      {/* The name always opens the details page (the cover may play, e.g. in Continue watching). */}
      {!hideTitle && <Press className="card-title card-title-link" onClick={() => navigate(routeFor(item))} title={itemTitle(item)}>{itemTitle(item)}</Press>}
      {!hideTitle && !hideYear && (subtitle ?? itemSubtitle(item)) && <div className="card-sub card-sub-link" onClick={() => navigate(routeFor(item))}>{subtitle ?? itemSubtitle(item)}</div>}
    </div>
  );
}

export function isPlayable(item: Item): boolean {
  if (item.Type === "Person" || item.Type === "Genre" || item.Type === "Studio" || item.Type === "MusicGenre" || item.Type === "Book" || item.Type === "Photo" || item.Type === "PhotoAlbum") return false;
  if (item.Type === "CollectionFolder" || item.Type === "UserView") return false;
  if (item.Type === "Program" || item.Type === "TvProgram" || item.Type === "LiveTvProgram") return !!item.ChannelId;
  return true;
}

/** A button whose text can be selected (browsers don't allow that inside a real <button>). */
export function Press({ onClick, children, ...rest }: HTMLAttributes<HTMLDivElement> & { onClick: () => void }) {
  return (
    <div role="button" tabIndex={0} {...rest} onClick={onClick}
      onKeyDown={(e) => { if (e.target === e.currentTarget && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); onClick(); } }}>{children}</div>
  );
}

/** List row: thumbnail, title, subtitle and trailing content. */
export function ItemRow({ item, subtitle, trailing, onClick, index, context, playlistId }: { item: Item; subtitle?: ReactNode; trailing?: ReactNode; onClick?: () => void; index?: number; context?: "resume" | "playlist" | "queue" | "collection"; playlistId?: string }) {
  const model = useModel();
  const navigate = useNavigate();
  const onMenu = useItemMenu(item, context, playlistId);
  const s = shapeFor(item);
  const w = s === "landscape" ? 128 : s === "square" ? 56 : 56;
  const h = s === "landscape" ? 72 : s === "square" ? 56 : 84;
  return (
    <Press className="row" onClick={onClick ?? (() => navigate(routeFor(item)))} onContextMenu={onMenu}>
      {index !== undefined && <span className="row-index tabular">{index}</span>}
      <Cover url={cardImage(model.api!, item, s, w)} width={w} height={h} radius={8} icon={typeIcon[item.Type]} />
      <div className="row-text">
        <div className="row-title">{itemTitle(item)}</div>
        <div className="row-sub">{subtitle ?? itemSubtitle(item)}</div>
        {(item.Type === "Movie" || item.Type === "Series") && <div className="row-badges"><ScoreBadge score={item.CommunityRating ? Math.round(item.CommunityRating * 10) : null} /><MatchBadge value={model.reco.match(item)} /><AgeBubble rating={item.OfficialRating} /></div>}
      </div>
      {item.UserData?.Played && <Icon name="checkCircle" size={18} className="row-played" />}
      {trailing}
      <span className="row-more" role="button" onClick={onMenu} aria-label="More"><Icon name="more" size={18} /></span>
    </Press>
  );
}

/** A slider in Apple's style: a slim capsule that fills up to the value. */
export function Range(props: InputHTMLAttributes<HTMLInputElement>) {
  const min = Number(props.min ?? 0), max = Number(props.max ?? 100), v = Number(props.value ?? min);
  const fill = `${Math.max(0, Math.min(100, ((v - min) / (max - min || 1)) * 100))}%`;
  return <input {...props} type="range" className={`lg-slider ${props.className ?? ""}`} style={{ ...props.style, ["--fill" as string]: fill }} />;
}

// MARK: Shelves and grids

/** A horizontal shelf of cards: a Liquid Glass scrollbar under the row (drag it, or click the
 *  track to page), arrow buttons, and the trackpad / Shift+wheel. */
export function Shelf({ title, action, children, icon, subtitle }: { title: ReactNode; action?: { label: string; run: () => void }; children: ReactNode; icon?: string; subtitle?: ReactNode }) {
  const scroller = useRef<HTMLDivElement>(null);
  const track = useRef<HTMLDivElement>(null);
  const thumb = useRef<HTMLDivElement>(null);
  const [edges, setEdges] = useState({ start: true, end: false, overflow: false });
  const frame = useRef(0);
  // The thumb moves with a transform set straight on the element (once per frame), so scrolling
  // never re-renders the shelf; React only hears about the ends (arrow buttons) and overflow.
  const update = () => {
    const el = scroller.current;
    if (!el) return;
    const max = el.scrollWidth - el.clientWidth;
    const start = el.scrollLeft < 4;
    const end = el.scrollLeft >= max - 4;
    const overflow = max > 4;
    setEdges((e) => (e.start === start && e.end === end && e.overflow === overflow ? e : { start, end, overflow }));
    const t = thumb.current, tr = track.current;
    if (t && tr && overflow) {
      const w = Math.max(44, (el.clientWidth / el.scrollWidth) * tr.clientWidth);
      t.style.width = `${w}px`;
      t.style.transform = `translateX(${(el.scrollLeft / max) * (tr.clientWidth - w)}px)`;
    }
  };
  const schedule = () => { if (!frame.current) frame.current = requestAnimationFrame(() => { frame.current = 0; update(); }); };
  useLayoutEffect(update);
  useEffect(() => {
    const el = scroller.current;
    if (!el) return;
    const ro = new ResizeObserver(schedule);
    ro.observe(el);
    if (el.firstElementChild) ro.observe(el.firstElementChild);
    return () => { ro.disconnect(); cancelAnimationFrame(frame.current); frame.current = 0; };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  // The arrows page by most of a row and land on a card's left edge (the row has no scroll
  // snapping: snapping re-aligned the row after you let go of the scrollbar, so it jumped).
  const move = (dir: number) => {
    const el = scroller.current;
    if (!el) return;
    const max = el.scrollWidth - el.clientWidth;
    const target = Math.min(max, Math.max(0, el.scrollLeft + dir * el.clientWidth * 0.85));
    const pad = parseFloat(getComputedStyle(el).paddingLeft) || 0;
    const starts = [...el.children].map((c) => (c as HTMLElement).offsetLeft - el.offsetLeft - pad);
    // The last card start at or before the target (forward), or at or after it (back).
    const aligned = dir > 0
      ? Math.max(el.scrollLeft + 1, ...starts.filter((x) => x <= target))
      : Math.min(el.scrollLeft - 1, ...starts.filter((x) => x >= target));
    el.scrollTo({ left: target >= max ? max : Math.min(max, Math.max(0, aligned)), behavior: "smooth" });
  };
  // Dragging the thumb: the row follows the pointer 1:1 (no smooth scrolling or snapping meanwhile).
  const drag = (e: RPointerEvent<HTMLDivElement>) => {
    const el = scroller.current, tr = track.current, t = thumb.current;
    if (!el || !tr || !t || e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    const startX = e.clientX, startLeft = el.scrollLeft;
    const ratio = (el.scrollWidth - el.clientWidth) / Math.max(1, tr.clientWidth - t.offsetWidth);
    t.setPointerCapture(e.pointerId);
    el.classList.add("dragging");
    const onMove = (ev: PointerEvent) => { el.scrollLeft = startLeft + (ev.clientX - startX) * ratio; };
    const onUp = () => {
      el.classList.remove("dragging"); // (smooth scrolling back on; the row stays where you let go)
      t.removeEventListener("pointermove", onMove);
      t.removeEventListener("pointerup", onUp);
      t.removeEventListener("pointercancel", onUp);
    };
    t.addEventListener("pointermove", onMove);
    t.addEventListener("pointerup", onUp);
    t.addEventListener("pointercancel", onUp);
  };
  // Clicking the track (beside the thumb) pages that way, like a Mac scrollbar.
  const page = (e: RPointerEvent<HTMLDivElement>) => {
    const t = thumb.current;
    if (!t || e.target !== e.currentTarget) return;
    move(e.clientX < t.getBoundingClientRect().left ? -1 : 1);
  };
  return (
    <section className="shelf">
      <header className="shelf-head">
        <h2>{icon && <Icon name={icon} size={18} />} {title}</h2>
        {subtitle && <span className="muted small">{subtitle}</span>}
        <div className="shelf-actions">
          {action && <button className="link-button" onClick={action.run}>{action.label}</button>}
          {edges.overflow && <>
            <button className="round-button" disabled={edges.start} onClick={() => move(-1)} aria-label="Back"><Icon name="chevronLeft" size={16} /></button>
            <button className="round-button" disabled={edges.end} onClick={() => move(1)} aria-label="Next"><Icon name="chevronRight" size={16} /></button>
          </>}
        </div>
      </header>
      <div className="shelf-row" ref={scroller} onScroll={schedule}>{children}</div>
      <div className={`shelf-scrollbar ${edges.overflow ? "" : "off"}`} ref={track} onPointerDown={page} aria-hidden="true">
        <div className="shelf-thumb" ref={thumb} onPointerDown={drag} />
      </div>
    </section>
  );
}

export function Grid({ children, min = 160, compact }: { children: ReactNode; min?: number; compact?: boolean }) {
  return <div className={compact ? "grid compact" : "grid"} style={{ gridTemplateColumns: `repeat(auto-fill, minmax(${min}px, 1fr))` }}>{children}</div>;
}

// MARK: Small pieces

export function Spinner({ label }: { label?: string }) {
  return (
    <div className="spinner-wrap">
      <span className="spinner" />
      {label && <span className="muted">{label}</span>}
    </div>
  );
}

export function Empty({ icon, title, text, children }: { icon: string; title: string; text?: string; children?: ReactNode }) {
  return (
    <div className="empty">
      <Icon name={icon} size={40} strokeWidth={1.4} />
      <h3>{title}</h3>
      {text && <p>{text}</p>}
      {children}
    </div>
  );
}

export function Chip({ text, tone, onClick }: { text: string; tone?: "accent" | "muted" | "danger"; onClick?: () => void }) {
  if (onClick) return <button className={`chip chip-button chip-${tone ?? "accent"}`} onClick={onClick}>{text}</button>;
  return <span className={`chip chip-${tone ?? "accent"}`}>{text}</span>;
}

export type DropItem<T> = { value: T; label: string; detail?: string; icon?: string; selected?: boolean; danger?: boolean; disabled?: boolean } | { section: string } | "divider";

/** The page (or dialog) this is on, as far as it's visible: without its own scroll bar. */
function pageBox(el: HTMLElement) {
  const page = el.closest<HTMLElement>(".modal-body, .scroll");
  if (!page) return undefined;
  const r = page.getBoundingClientRect();
  return { left: r.left, right: r.left + page.clientLeft + page.clientWidth, top: r.top, bottom: r.bottom };
}

/** For a menu that always opens under its button: how much room there is, after the page glides up as far
 *  as the menu needs (a page that's at its end gets the space it lacks until the menu closes). */
export function roomBelow(button: HTMLElement, height: number, gap = 8): number {
  const page = button.closest<HTMLElement>(".modal-body, .scroll"), box = pageBox(button), b = button.getBoundingClientRect();
  const bottom = Math.min(window.innerHeight, box?.bottom ?? window.innerHeight) - gap;
  const now = bottom - b.bottom - 6;
  if (!page || !box || now >= height || page.dataset.menuRoom) return Math.max(120, page?.dataset.menuRoom ? Math.max(now, Number(page.dataset.menuRoom)) : now);
  const move = Math.min(height - now, Math.max(0, b.top - box.top - gap)), left = page.scrollHeight - page.clientHeight - page.scrollTop;
  if (move > left) {
    const spacer = document.createElement("div");
    spacer.className = "menu-room"; page.append(spacer);
    // (A short page has empty space below it first.)
    const last = page.getBoundingClientRect().top + page.clientHeight - spacer.getBoundingClientRect().top;
    spacer.style.height = `${Math.ceil(Math.max(0, last) + move - left)}px`;
  }
  page.dataset.menuRoom = String(now + move);
  page.scrollBy({ top: move, behavior: "smooth" });
  return now + move;
}
/** The menu is closed: the space the page got for it goes again. */
export function closeRoom() {
  const page = document.querySelector<HTMLElement>("[data-menu-room]");
  if (!page) return;
  delete page.dataset.menuRoom;
  const spacer = page.querySelector<HTMLElement>(":scope > .menu-room");
  if (!spacer) return;
  const end = page.scrollHeight - spacer.offsetHeight - page.clientHeight;
  if (page.scrollTop > end) page.scrollTo({ top: end, behavior: "smooth" });
  setTimeout(() => spacer.remove(), 450);
}

/** Where an item's menu opens: under the button that was clicked, at the pointer for a right-click. */
export const menuSpot = (e: RMouseEvent): { x: number; y: number; button?: HTMLElement } =>
  ({ x: e.clientX, y: e.clientY, button: e.type === "click" ? (e.currentTarget as HTMLElement) : undefined });

/** Moves an open menu so all of it is visible: inside the window and the page it's on (which cuts off
 *  what sticks out), above its button when there's more room there, and scrolling if it's too long
 *  either way. Sizes come from the layout, so the opening animation doesn't change them. */
export function keepInside(menu: HTMLElement, button: HTMLElement, below_ = false, gap = 8) {
  menu.style.translate = ""; menu.style.maxHeight = ""; menu.style.top = ""; menu.style.bottom = ""; menu.style.maxWidth = "";
  const b = button.getBoundingClientRect(), page = pageBox(button);
  const box = {
    left: Math.max(0, page?.left ?? 0) + gap, right: Math.min(window.innerWidth, page?.right ?? window.innerWidth) - gap,
    top: Math.max(0, page?.top ?? 0) + gap, bottom: Math.min(window.innerHeight, page?.bottom ?? window.innerHeight) - gap,
  };
  const parent = (menu.offsetParent as HTMLElement | null)?.getBoundingClientRect();
  if (!parent) return;
  menu.style.maxWidth = `${box.right - box.left}px`;
  const height = menu.offsetHeight, below = below_ ? roomBelow(button, height, gap) : box.bottom - b.bottom - 6, above = b.top - box.top - 6;
  const up = below_ ? false : menu.classList.contains("up") ? !(above < height && below > above) : below < height && above > below;
  menu.style.top = up ? "auto" : `${b.bottom - parent.top + 6}px`;
  menu.style.bottom = up ? `${parent.bottom - b.top + 6}px` : "auto";
  const room = Math.max(120, up ? above : below);
  if (height > room) menu.style.maxHeight = `${room}px`;
  const left = parent.left + menu.offsetLeft, right = left + menu.offsetWidth;
  const dx = right > box.right ? Math.max(box.right - right, box.left - left) : left < box.left ? box.left - left : 0;
  if (dx) menu.style.translate = `${Math.round(dx)}px 0`;
}

/** A glass dropdown button with a menu (`below`: always under its button). */
export function Dropdown<T>({ label, icon, items, onPick, align = "right", compact, up, below, title, className }: {
  label: ReactNode; icon?: string; compact?: boolean; up?: boolean; below?: boolean; title?: string; className?: string;
  items: DropItem<T>[]; onPick: (v: T) => void; align?: "left" | "right";
}) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (!open) return;
    const place = () => { if (menu.current && ref.current) keepInside(menu.current, ref.current, below); };
    place();
    window.addEventListener("resize", place);
    return () => { window.removeEventListener("resize", place); if (below) closeRoom(); };
  }, [open, items.length, below]);
  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) setOpen(false); };
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape") { e.stopPropagation(); setOpen(false); } };
    window.addEventListener("mousedown", close);
    window.addEventListener("keydown", esc, true);
    return () => { window.removeEventListener("mousedown", close); window.removeEventListener("keydown", esc, true); };
  }, [open]);
  return (
    <div className={`dropdown ${className ?? ""}`} ref={ref}>
      <button className={`glass-button dropdown-button ${compact ? "icon-only" : ""}`} onClick={() => setOpen(!open)} aria-expanded={open} title={title}>
        {icon && <Icon name={icon} size={17} />}
        {label}
        {!compact && <Icon name="chevronDown" size={14} strokeWidth={2.4} />}
      </button>
      {open && (
        <div ref={menu} className={`menu dropdown-menu ${align} ${up ? "up" : ""}`}>
          {items.map((item, i) => {
            if (item === "divider") return <div key={i} className="menu-divider" />;
            if ("section" in item) return <div key={i} className="menu-section">{item.section}</div>;
            return (
              <button key={i} className={`menu-item ${item.danger ? "danger" : ""}`} disabled={item.disabled} onClick={() => { setOpen(false); onPick(item.value); }}>
                <span className="menu-icon">{item.selected ? <Icon name="check" size={16} /> : item.icon ? <Icon name={item.icon} size={16} /> : null}</span>
                <span className="menu-label">{item.label}{item.detail && <small>{item.detail}</small>}</span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}

/** The open dialogs, the top one last: Esc closes that one only. */
const dialogs: object[] = [];

export function Modal({ title, onClose, children, width = 560, actions, closeLabel = "Close" }: { title: ReactNode; onClose: () => void; children: ReactNode; width?: number; actions?: ReactNode; closeLabel?: string }) {
  const close = useRef(onClose);
  close.current = onClose;
  useEffect(() => {
    const me = {};
    dialogs.push(me);
    const esc = (e: KeyboardEvent) => { if (e.key === "Escape" && dialogs[dialogs.length - 1] === me) { e.stopImmediatePropagation(); close.current(); } };
    window.addEventListener("keydown", esc);
    return () => { window.removeEventListener("keydown", esc); dialogs.splice(dialogs.indexOf(me), 1); };
  }, []);
  return (
    <div className="modal-backdrop" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="modal" style={{ width }} role="dialog" aria-modal="true">
        <header className="modal-head">
          <button className="glass-button" onClick={onClose}>{closeLabel}</button>
          <h2>{title}</h2>
          <div className="modal-actions">{actions}</div>
        </header>
        <div className="modal-body">{children}</div>
      </div>
    </div>
  );
}

export function SearchField({ value, onChange, placeholder, autoFocus, onEnter }: { value: string; onChange: (v: string) => void; placeholder: string; autoFocus?: boolean; onEnter?: () => void }) {
  return (
    <label className="search-field">
      <Icon name="search" size={17} />
      <input value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} autoFocus={autoFocus} spellCheck={false}
        onKeyDown={(e) => { if (e.key === "Enter") onEnter?.(); }} />
      {value && <button className="search-clear" onClick={() => onChange("")} aria-label="Clear"><Icon name="x" size={14} /></button>}
    </label>
  );
}

export function PageHeader({ title, children, back, subtitle }: { title: ReactNode; children?: ReactNode; back?: () => void; subtitle?: ReactNode }) {
  return (
    <header className="page-head">
      {back && <button className="round-button back" onClick={back} aria-label="Back"><Icon name="chevronLeft" size={18} /></button>}
      <div className="page-title">
        <h1>{title}</h1>
        {subtitle && <div className="muted small">{subtitle}</div>}
      </div>
      <div className="page-head-actions">{children}</div>
    </header>
  );
}

/** "Refresh" in a page's header: reloads what the page shows (the icon spins until it's done). */
export function RefreshButton({ run, title = "Refresh", running }: { run: () => unknown; title?: string; running?: boolean }) {
  const [own, setBusy] = useState(false);
  const busy = own || !!running;
  const click = async () => {
    if (busy) return;
    setBusy(true);
    try { await run(); } finally { setBusy(false); }
  };
  return (
    <button className={`glass-button refresh-button${busy ? " busy" : ""}`} title={title} onClick={() => void click()} disabled={busy}>
      <Icon name="refresh" size={15} /> Refresh
    </button>
  );
}

/** Loads more when the end of a list scrolls into view. */
export function LoadMore({ onVisible, active }: { onVisible: () => void; active: boolean }) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const el = ref.current;
    if (!el || !active) return;
    const io = new IntersectionObserver((entries) => { if (entries.some((e) => e.isIntersecting)) onVisible(); }, { rootMargin: "600px" });
    io.observe(el);
    return () => io.disconnect();
  }, [onVisible, active]);
  return <div ref={ref} className="load-more" />;
}

export function Toggle({ checked, onChange, label, detail, disabled }: { checked: boolean; onChange: (v: boolean) => void; label: ReactNode; detail?: ReactNode; disabled?: boolean }) {
  return (
    <label className="toggle-row">
      <span className="toggle-text"><span>{label}</span>{detail && <small className="muted">{detail}</small>}</span>
      <input type="checkbox" className="switch" checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)} />
    </label>
  );
}

export function Segmented<T extends string | number>({ value, options, onChange }: { value: T; options: { value: T; label: string; icon?: string }[]; onChange: (v: T) => void }) {
  return (
    <div className="segmented">
      {options.map((o) => (
        <button key={String(o.value)} className={o.value === value ? "on" : ""} onClick={() => onChange(o.value)}>
          {o.icon && <Icon name={o.icon} size={14} />}{o.label}
        </button>
      ))}
    </div>
  );
}

export function Field({ label, children, hint }: { label: ReactNode; children: ReactNode; hint?: ReactNode }) {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
      {hint && <small className="muted">{hint}</small>}
    </label>
  );
}

export function Group({ title, children, actions }: { title?: ReactNode; children: ReactNode; actions?: ReactNode }) {
  return (
    <section className="group panel">
      {(title || actions) && <div className="group-head">{title && <div className="group-title">{title}</div>}{actions}</div>}
      {children}
    </section>
  );
}

/** Runs an async action and shows its error as a toast. */
export function useAction() {
  const model = useModel();
  const [busy, setBusy] = useState(false);
  const run = async (fn: () => Promise<unknown>, success?: string) => {
    setBusy(true);
    try {
      await fn();
      if (success) model.toast(success, "success");
      return true;
    } catch (e) {
      model.fail(e);
      return false;
    } finally {
      setBusy(false);
    }
  };
  return { busy, run };
}

/** Loads data with cancellation; reloads when deps change. */
export function useLoad<T>(load: (signal: AbortSignal) => Promise<T>, deps: unknown[]): { data: T | undefined; error: string | null; loading: boolean; reload: () => void; setData: (v: T) => void } {
  const [data, setData] = useState<T>();
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [nonce, setNonce] = useState(0);
  useEffect(() => {
    const ctrl = new AbortController();
    setLoading(true);
    setError(null);
    load(ctrl.signal)
      .then((v) => { if (!ctrl.signal.aborted) setData(v); })
      .catch((e) => { if (!ctrl.signal.aborted && e?.name !== "AbortError") setError(e?.message ?? String(e)); })
      .finally(() => { if (!ctrl.signal.aborted) setLoading(false); });
    return () => ctrl.abort();
  }, [...deps, nonce]); // eslint-disable-line react-hooks/exhaustive-deps
  return { data, error, loading, reload: () => setNonce((n) => n + 1), setData };
}

export function ErrorNote({ text, retry }: { text: string; retry?: () => void }) {
  return (
    <div className="empty">
      <Icon name="info" size={36} strokeWidth={1.5} />
      <h3>Couldn't load this</h3>
      <p>{text}</p>
      {retry && <button className="glass-button" onClick={retry}><Icon name="refresh" size={15} /> Try again</button>}
    </div>
  );
}

/** While something loads: the spinner, or what went wrong with "Try again" (it used to spin for good when the server didn't answer). */
export function Waiting({ error, retry }: { error: string | null; retry: () => void }) {
  return error ? <ErrorNote text={error} retry={retry} /> : <Spinner />;
}
