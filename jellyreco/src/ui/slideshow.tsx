// Photos full screen, one after the other (like Jellyfin's slideshow): arrows, space to pause, Esc to close.

import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import type { Item } from "../core/types";
import { Icon } from "./icons";
import { useModel } from "./state";

export function Slideshow({ photos, start, close }: { photos: Item[]; start: number; close: () => void }) {
  const model = useModel();
  const [at, setAt] = useState(start);
  const [playing, setPlaying] = useState(false);
  const [bars, setBars] = useState(true);
  const go = (d: number) => setAt((i) => (i + d + photos.length) % photos.length);
  const seconds = Math.max(1, model.settings.slideshowSeconds);
  useEffect(() => {
    if (!playing || photos.length < 2) return;
    const t = setTimeout(() => go(1), seconds * 1000);
    return () => clearTimeout(t);
  }, [playing, at, seconds]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      const act: Record<string, () => void> = { ArrowRight: () => go(1), ArrowLeft: () => go(-1), " ": () => setPlaying((p) => !p), Escape: close };
      if (act[e.key]) { e.preventDefault(); e.stopPropagation(); act[e.key](); }
    };
    window.addEventListener("keydown", key, true);
    return () => window.removeEventListener("keydown", key, true);
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  // The next picture is ready before its turn.
  const url = (i: Item) => model.api!.image(i.Id, "Primary", { tag: i.ImageTags?.Primary, maxWidth: Math.round(window.innerWidth * (window.devicePixelRatio || 1)) });
  useEffect(() => { if (photos.length > 1) { const n = url(photos[(at + 1) % photos.length]); if (n) new Image().src = n; } }, [at]); // eslint-disable-line react-hooks/exhaustive-deps
  const p = photos[at];
  return createPortal(
    <div className="slideshow" role="dialog" aria-modal="true" aria-label={p.Name ?? "Photo"} onClick={() => setBars((b) => !b)}>
      <img src={url(p)} alt={p.Name ?? ""} />
      {bars && (
        <div className="slideshow-bar" onClick={(e) => e.stopPropagation()}>
          <button className="round-button" title="Close (Esc)" aria-label="Close" onClick={close}><Icon name="x" size={16} /></button>
          {photos.length > 1 && <>
            <button className="round-button" title="Previous" aria-label="Previous" onClick={() => go(-1)}><Icon name="chevronLeft" size={16} /></button>
            <button className="round-button" title={playing ? "Pause (Space)" : "Slideshow (Space)"} aria-label={playing ? "Pause" : "Slideshow"} onClick={() => setPlaying(!playing)}><Icon name={playing ? "pauseFill" : "playFill"} size={16} /></button>
            <button className="round-button" title="Next" aria-label="Next" onClick={() => go(1)}><Icon name="chevronRight" size={16} /></button>
          </>}
          <span className="slideshow-name">{p.Name}{photos.length > 1 && <span className="muted"> · {at + 1} of {photos.length}</span>}</span>
        </div>
      )}
    </div>, document.body);
}
