// Copying text: titles and descriptions can be selected everywhere, and right-click offers Copy.
// Runs before the app's own right-click menus, so a selection always wins from the item's menu.

import type { AppModel } from "../core/model";
import { ui } from "./state";

/** Text that can be read off the page with a right-click, where there's no item menu. */
const TEXT = "h1, h2, h3, p, .synopsis-text, .why-text, .card-title, .card-sub, .row-title, .row-sub, .detail-logo, .pd-eyebrow, .pd-title-text strong";
/** Titles and rows that open something when clicked, and can be selected too. */
const PRESSABLE = ".card, .row, .episode";

export async function copyText(model: AppModel, text: string) {
  try {
    await navigator.clipboard.writeText(text.trim());
    model.toast("Copied", "success");
  } catch (e) {
    model.fail(e, "Copy");
  }
}

function selectionAt(x: number, y: number): string {
  const s = window.getSelection();
  const text = s?.toString().trim() ?? "";
  if (!s || !s.rangeCount || !text) return "";
  const hit = [...s.getRangeAt(0).getClientRects()].some((r) => x >= r.left && x <= r.right && y >= r.top && y <= r.bottom);
  return hit ? text : "";
}

function textOf(target: HTMLElement): string {
  // (A card without a menu of its own, as an AniList one: its title, also from the picture.)
  const el = target.closest<HTMLElement>(TEXT) ?? target.closest(".card")?.querySelector<HTMLElement>(".card-title") ?? target.closest(".row")?.querySelector<HTMLElement>(".row-title");
  return (el instanceof HTMLImageElement ? el.alt : el?.innerText ?? "").trim();
}

export function installCopy() {
  const typing = (t: HTMLElement) => !!t.closest?.("input, textarea, pre, .log, .menu");
  const show = (e: MouseEvent, text: string) => { e.preventDefault(); ui.showMenu({ x: e.clientX, y: e.clientY, item: { Id: "", Type: "Video" }, text }); };
  // Right-click on selected text: Copy, whatever is underneath.
  window.addEventListener("contextmenu", (e) => {
    if (typing(e.target as HTMLElement)) return;
    const text = selectionAt(e.clientX, e.clientY);
    if (text) { e.stopPropagation(); show(e, text); }
  }, true);
  // Right-click on a text that has no menu of its own.
  window.addEventListener("contextmenu", (e) => {
    if (e.defaultPrevented || typing(e.target as HTMLElement)) return;
    const text = textOf(e.target as HTMLElement);
    if (text) show(e, text);
  });
  // Selecting (part of) a title by dragging isn't a click on it: it stays selected, nothing opens.
  // A plain click always opens it, and a click elsewhere drops the selection.
  let down = { x: 0, y: 0 };
  window.addEventListener("mousedown", (e) => {
    if (e.button !== 0) return;
    down = { x: e.clientX, y: e.clientY };
    if (!e.shiftKey && !typing(e.target as HTMLElement) && !selectionAt(e.clientX, e.clientY)) window.getSelection()?.removeAllRanges();
  }, true);
  window.addEventListener("click", (e) => {
    if (Math.hypot(e.clientX - down.x, e.clientY - down.y) < 4) return;
    const el = (e.target as HTMLElement).closest?.(PRESSABLE), s = window.getSelection();
    if (el && s && s.toString().trim() && s.containsNode(el, true)) { e.stopPropagation(); e.preventDefault(); }
  }, true);
}
