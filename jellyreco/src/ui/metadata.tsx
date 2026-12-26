// Edit metadata: every field Jellyfin's own editor has, shown for the kinds of items it shows them for
// (checked against jellyfin-web 12.4's metadataEditor.js and personEditor.js). Saved the way it saves:
// the same set of fields, dates keep their time of day, and the content type has its own request.

import { type ReactNode, useEffect, useState } from "react";
import { ageBucket } from "../core/age";
import type { Item, Person } from "../core/types";
import { Field, Group, Modal, Spinner, Toggle, useAction, useLoad } from "./components";
import { Icon } from "./icons";
import { Select } from "./select";
import { ui, useModel } from "./state";

type Draft = Item & Record<string, any>; // eslint-disable-line @typescript-eslint/no-explicit-any
interface Named { Name?: string | null; DisplayName?: string | null; TwoLetterISOLanguageName?: string | null; TwoLetterISORegionName?: string | null }
interface EditorInfo {
  Cultures?: Named[]; Countries?: Named[];
  ExternalIdInfos?: { Name: string; Key: string; Type?: string | null }[];
  ContentType?: string | null; ContentTypeOptions?: { Name: string; Value: string }[];
}

const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const PERSON_KINDS = ["Actor", "Director", "Writer", "Producer", "GuestStar", "Composer", "Conductor", "Lyricist", "Arranger", "Engineer", "Mixer", "Remixer", "Creator", "Artist", "AlbumArtist",
  "Author", "Illustrator", "Penciller", "Inker", "Colorist", "Letterer", "CoverArtist", "Editor", "Translator"];
const SERIES_ORDER = [["", "Aired"], ["originalAirDate", "Original air date"], ["absolute", "Absolute"], ["dvd", "DVD"], ["digital", "Digital"], ["storyArc", "Story arc"], ["production", "Production"],
  ["tv", "TV"], ["alternate", "Alternate"], ["regional", "Regional"], ["altdvd", "Alternate DVD"]];
const COLLECTION_ORDER = [["Default", "Date modified"], ["SortName", "Name"], ["PremiereDate", "Release date"]];
const FORMATS_3D = [["", "None"], ["HalfSideBySide", "Half side by side (HSBS)"], ["HalfTopAndBottom", "Half top and bottom (HTAB)"], ["FullSideBySide", "Full side by side (FSBS)"], ["FullTopAndBottom", "Full top and bottom (FTAB)"], ["MVC", "MVC"]];
const HEIGHTS = [["0", "Unknown"], ["480", "SD"], ["576", "SD (PAL)"], ["720", "HD"], ["1080", "Full HD"], ["2160", "Ultra HD (4K)"]];
const words = (s: string) => s.replace(/([a-z])([A-Z])/g, "$1 $2");
const day = (v: unknown) => (v ? String(v).slice(0, 10) : "");

/** A date from the form: the same day keeps the time it had. */
export function withTime(value: string, before: unknown): string | null {
  if (!value) return null;
  return before && String(before).startsWith(value) ? String(before) : value;
}

/** What Jellyfin's editor sends. */
export function metadataBody(d: Draft): Record<string, unknown> {
  return {
    Id: d.Id, Name: d.Name ?? "", OriginalTitle: d.OriginalTitle ?? "", OriginalLanguage: d.OriginalLanguage ?? "", ForcedSortName: d.ForcedSortName ?? "",
    CommunityRating: d.CommunityRating ?? null, CriticRating: d.CriticRating ?? null, IndexNumber: d.IndexNumber ?? null, ParentIndexNumber: d.ParentIndexNumber ?? null,
    AirsBeforeSeasonNumber: d.AirsBeforeSeasonNumber ?? null, AirsAfterSeasonNumber: d.AirsAfterSeasonNumber ?? null, AirsBeforeEpisodeNumber: d.AirsBeforeEpisodeNumber ?? null,
    DisplayOrder: d.DisplayOrder ?? "", Album: d.Album ?? "", AlbumArtists: (d.AlbumArtists ?? []).map((a: Named) => ({ Name: a.Name })), ArtistItems: (d.ArtistItems ?? []).map((a: Named) => ({ Name: a.Name })),
    SeriesName: d.SeriesName ?? "", Overview: d.Overview ?? "", Status: d.Status ?? "", AirDays: d.AirDays ?? [], AirTime: d.AirTime ?? "",
    Genres: d.Genres ?? [], Tags: d.Tags ?? [], Studios: (d.Studios ?? []).map((s) => ({ Name: s.Name })),
    PremiereDate: d.PremiereDate ?? null, DateCreated: d.DateCreated ?? null, EndDate: d.EndDate ?? null, ProductionYear: d.ProductionYear ?? null,
    Height: d.Height ?? null, AspectRatio: d.AspectRatio ?? "", Video3DFormat: d.Video3DFormat || null, OfficialRating: d.OfficialRating ?? "", CustomRating: d.CustomRating ?? "",
    People: d.People ?? [], LockData: !!d.LockData, LockedFields: d.LockedFields ?? [], ProviderIds: d.ProviderIds ?? {},
    PreferredMetadataLanguage: d.PreferredMetadataLanguage ?? "", PreferredMetadataCountryCode: d.PreferredMetadataCountryCode ?? "",
    ProductionLocations: d.ProductionLocations ?? [], RunTimeTicks: d.RunTimeTicks ?? null, Taglines: d.Taglines ?? [],
  };
}

export function EditMetadata({ item, close }: { item: Item; close: () => void }) {
  const model = useModel();
  const api = model.api!;
  const { data, error } = useLoad(async () => {
    const [full, info] = await Promise.all([api.itemFull(item.Id), api.metadataEditorInfo(item.Id)]);
    return { full: full as Draft, info: info as unknown as EditorInfo };
  }, [item.Id]);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [contentType, setContentType] = useState("");
  useEffect(() => { if (data) { setDraft(structuredClone(data.full)); setContentType(data.info.ContentType ?? ""); } }, [data]);
  const { busy, run } = useAction();
  if (error) return <Modal title="Edit metadata" onClose={close}><p className="footnote error">{error}</p></Modal>;
  if (!draft || !data) return <Modal title="Edit metadata" onClose={close}><Spinner /></Modal>;

  const { info, full } = data, d = draft, type = d.Type as string;
  const is = (...t: string[]) => t.includes(type);
  const video = d.MediaType === "Video", person = is("Person"), channel = is("TvChannel"), byName = is("Person", "Genre", "Studio", "MusicGenre", "TvChannel");
  const set = (k: string, v: unknown) => setDraft((x) => ({ ...x!, [k]: v }) as Draft);
  const text = (k: string, label: string, hint?: ReactNode) => <Field label={label} hint={hint}><input value={(d[k] as string) ?? ""} onChange={(e) => set(k, e.target.value)} /></Field>;
  const number = (k: string, label: string, step: string = "1", hint?: ReactNode) => (
    <Field label={label} hint={hint}><input type="number" step={step} value={(d[k] as number) ?? ""} onChange={(e) => set(k, e.target.value === "" ? null : Number(e.target.value))} /></Field>
  );
  const date = (k: string, label: string) => <Field label={label}><input type="date" value={day(d[k])} onChange={(e) => set(k, withTime(e.target.value, full[k]))} /></Field>;
  const choice = (k: string, label: string, options: string[][], hint?: ReactNode) => (
    <Field label={label} hint={hint}><Select value={String(d[k] ?? "")} onChange={(e) => set(k, e.target.value)}>
      {d[k] && !options.some(([v]) => v === String(d[k])) ? <option value={String(d[k])}>{String(d[k])}</option> : null}
      {options.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
    </Select></Field>
  );
  const names = (k: string, label: string) => (
    <Field label={label} hint="Separate with ;"><NameList value={((d[k] as Named[]) ?? []).map((a) => a.Name ?? "")} onChange={(v) => set(k, v.map((Name) => ({ Name })))} /></Field>
  );
  // PG, 13+, 17+, 18+ like everywhere in the app; the server gets a rating it knows. One it already
  // has stays as it is (TV-14 doesn't turn into PG-13) until you pick another age.
  const tv = is("Series", "Season", "Episode", "TvChannel");
  const age = (k: string, label: string) => {
    const now = (d[k] as string) || "", bucket = ageBucket(now) ?? now;
    const was = (full[k] as string) || "", raw: Record<string, string> = tv ? { PG: "TV-PG", "13+": "TV-14", "17+": "TV-MA", "18+": "NC-17" } : { PG: "PG", "13+": "PG-13", "17+": "R", "18+": "NC-17" };
    return (
      <Field label={label}><Select value={bucket} onChange={(e) => { const v = e.target.value; set(k, v && v === (ageBucket(was) ?? was) ? was : raw[v] ?? v); }}>
        <option value="">None</option>{Object.keys(raw).map((x) => <option key={x} value={x}>{x}</option>)}
        {bucket && !raw[bucket] ? <option value={bucket}>{bucket}</option> : null}
      </Select></Field>
    );
  };
  const languages = [["", "Automatic"], ...(info.Cultures ?? []).map((c) => [c.TwoLetterISOLanguageName ?? "", c.DisplayName ?? c.Name ?? ""])];
  const countries = [["", "Automatic"], ...(info.Countries ?? []).map((c) => [c.TwoLetterISORegionName ?? "", c.DisplayName ?? c.Name ?? ""])];
  const lockable = [["Name", "Name"], ["Overview", "Overview"], ["Genres", "Genres"], ["OfficialRating", "Parental rating"], ["Cast", "Cast & crew"],
    ["ProductionLocations", person ? "Birth place" : "Production locations"], ...(is("Series") ? [["Runtime", "Runtime"]] : []), ["Studios", "Studios"], ["Tags", "Tags"]];
  const locked: string[] = d.LockedFields ?? [];

  const save = () => run(async () => {
    await api.updateItem(item.Id, metadataBody(d) as unknown as Item);
    if (info.ContentTypeOptions?.length && contentType !== (info.ContentType ?? "")) await api.request("POST", `/Items/${item.Id}/ContentType`, { query: { ContentType: contentType } });
    model.dataChanged();
    close();
  }, "Saved");
  const clear = () => ui.openSheet({
    kind: "confirm", title: "Clear every field?", text: "Empties the form, as Reset does in Jellyfin. Nothing changes on the server until you save.", confirmLabel: "Clear", danger: true,
    run: async () => setDraft((x) => ({ Id: x!.Id, Type: x!.Type, MediaType: x!.MediaType, Path: x!.Path, People: [], Genres: [], Tags: [], Studios: [], LockedFields: [], LockData: false,
      ProviderIds: Object.fromEntries(Object.keys(x!.ProviderIds ?? {}).map((k) => [k, ""])) }) as unknown as Draft),
  });

  return (
    <Modal title={`Edit ${item.Name}`} onClose={close} width={860} actions={<>
      <button className="glass-button" disabled={busy} onClick={clear}>Clear all</button>
      <button className="glass-button prominent" disabled={busy} onClick={() => void save()}>Save</button>
    </>}>
      <div className="metadata-form">
        <Group title="General">
          <div className="form grid-2">
            {!!info.ContentTypeOptions?.length && <Field label="Content type"><Select value={contentType} onChange={(e) => setContentType(e.target.value)}>{info.ContentTypeOptions.map((o) => <option key={o.Value} value={o.Value}>{o.Name}</option>)}</Select></Field>}
            {d.Path && d.EnableMediaSourceDisplay !== false && <Field label="Path"><input value={d.Path} readOnly /></Field>}
            {text("Name", person ? "Name" : "Title")}
            {is("Series", "Season", "Episode", "Movie", "Trailer", "Person") && text("OriginalTitle", person ? "Original name" : "Original title")}
            {(is("Series") || video) && choice("OriginalLanguage", "Original language", languages)}
            {text("ForcedSortName", person ? "Sort name" : "Sort title", d.SortName ? `Now sorted as "${d.SortName}"` : undefined)}
            {!channel && date("DateCreated", "Date added")}
            {is("Series") && choice("Status", "Status", [["", "None"], ["Continuing", "Continuing"], ["Ended", "Ended"], ["Unreleased", "Not released yet"]])}
            {is("Audio", "MusicAlbum", "MusicVideo") && names("ArtistItems", "Artists")}
            {is("Audio", "MusicAlbum", "MusicVideo") && names("AlbumArtists", "Album artists")}
            {is("Book") && text("SeriesName", "Series name")}
            {is("Audio", "MusicVideo") && text("Album", "Album")}
            {is("Audio", "Episode") && number("ParentIndexNumber", is("Episode") ? "Season number" : "Disc number")}
            {is("Audio", "Episode", "Season") && number("IndexNumber", is("Episode") ? "Episode number" : is("Season") ? "Season number" : "Track number")}
            {!byName && number("CommunityRating", "Community rating", "0.1")}
            {is("Movie", "Trailer") && number("CriticRating", "Critics rating", "0.1")}
            {video && !is("Episode", "TvChannel") && <Field label="Tagline"><input value={d.Taglines?.[0] ?? ""} onChange={(e) => set("Taglines", e.target.value ? [e.target.value] : [])} /></Field>}
            {!channel && <Field label="Overview"><textarea rows={6} value={d.Overview ?? ""} onChange={(e) => set("Overview", e.target.value)} /></Field>}
            {!channel && date("PremiereDate", person ? "Birth date" : "Release date")}
            {!channel && number("ProductionYear", person ? "Birth year" : "Year")}
            {person && <Field label="Birth place"><input value={d.ProductionLocations?.[0] ?? ""} onChange={(e) => set("ProductionLocations", e.target.value ? [e.target.value] : [])} /></Field>}
            {is("Series", "Person") && date("EndDate", person ? "Death date" : "End date")}
            {is("Series") && text("AirTime", "Air time", "For example 9:00 PM")}
            {is("Series") && <Field label="Runtime (minutes)"><input type="number" min={0} value={d.RunTimeTicks ? Math.round(d.RunTimeTicks / 600_000_000) : ""} onChange={(e) => set("RunTimeTicks", e.target.value ? Number(e.target.value) * 600_000_000 : null)} /></Field>}
            {(!byName || channel) && age("OfficialRating", "Parental rating")}
            {!byName && age("CustomRating", "Custom rating")}
            {video && channel && choice("Height", "Resolution", HEIGHTS)}
            {video && !channel && text("AspectRatio", "Original aspect ratio", "For example 16:9 or 2.39:1")}
            {video && !channel && choice("Video3DFormat", "3D format", FORMATS_3D)}
            {is("BoxSet") && choice("DisplayOrder", "Display order", COLLECTION_ORDER)}
            {is("Series") && choice("DisplayOrder", "Display order", SERIES_ORDER, "Which episode numbering the files use (needs matching metadata providers)")}
          </div>
          {is("Series") && (
            <div className="field"><span>Air days</span>
              <div className="chips-wrap">{DAYS.map((x) => { const on = (d.AirDays ?? []).includes(x); return <button type="button" key={x} className={`chip chip-button ${on ? "chip-accent" : ""}`} aria-pressed={on} onClick={() => set("AirDays", on ? d.AirDays!.filter((y) => y !== x) : [...(d.AirDays ?? []), x])}>{x}</button>; })}</div>
            </div>
          )}
        </Group>
        {is("Episode") && d.ParentIndexNumber === 0 && (
          <Group title="Special episode">
            <div className="form grid-2">{number("AirsBeforeSeasonNumber", "Airs before season")}{number("AirsAfterSeasonNumber", "Airs after season")}{number("AirsBeforeEpisodeNumber", "Airs before episode")}</div>
          </Group>
        )}
        {!byName && <Group title="Genres"><ChipList value={d.Genres ?? []} onChange={(v) => set("Genres", v)} placeholder="Add a genre" /></Group>}
        {!byName && <Group title="Studios"><ChipList value={(d.Studios ?? []).map((s) => s.Name ?? "")} onChange={(v) => set("Studios", v.map((Name) => ({ Name })))} placeholder="Add a studio" /></Group>}
        <Group title="Tags"><ChipList value={d.Tags ?? []} onChange={(v) => set("Tags", v)} placeholder="Add a tag" /></Group>
        {!byName && <People value={d.People ?? []} onChange={(v) => set("People", v)} />}
        {!!info.ExternalIdInfos?.length && (
          <Group title="External ids">
            <div className="form grid-2">{info.ExternalIdInfos.map((x) => (
              <Field key={x.Key} label={`${x.Name}${x.Type ? ` ${words(x.Type).toLowerCase()}` : ""} ID`}><input value={d.ProviderIds?.[x.Key] ?? ""} onChange={(e) => set("ProviderIds", { ...d.ProviderIds, [x.Key]: e.target.value })} spellCheck={false} /></Field>
            ))}</div>
          </Group>
        )}
        {!channel && (
          <Group title="Metadata settings">
            <div className="form grid-2">
              {choice("PreferredMetadataLanguage", "Metadata language", languages, "Automatic: as the library")}
              {choice("PreferredMetadataCountryCode", "Country", countries, "Automatic: as the library")}
            </div>
            <Toggle label="Lock this item" detail="Nothing on it changes when its metadata is refreshed" checked={!!d.LockData} onChange={(v) => set("LockData", v)} />
            {!d.LockData && (
              <>
                <div className="menu-section">Fields a refresh may change</div>
                {lockable.map(([v, l]) => <Toggle key={v} label={l} checked={!locked.includes(v)} onChange={(on) => set("LockedFields", on ? locked.filter((x) => x !== v) : [...locked, v])} />)}
              </>
            )}
          </Group>
        )}
      </div>
    </Modal>
  );
}

/** Names in one text field, separated with ";" (kept as typed until you leave it). */
function NameList({ value, onChange }: { value: string[]; onChange: (v: string[]) => void }) {
  const [text, setText] = useState(value.join("; "));
  return <input value={text} onChange={(e) => { setText(e.target.value); onChange(e.target.value.split(";").map((x) => x.trim()).filter(Boolean)); }} />;
}

/** Genres, studios, tags: one bubble each, Enter or Add for a new one. */
function ChipList({ value, onChange, placeholder }: { value: string[]; onChange: (v: string[]) => void; placeholder: string }) {
  const [text, setText] = useState("");
  const add = () => { const t = text.trim(); setText(""); if (t && !value.some((x) => x.toLowerCase() === t.toLowerCase())) onChange([...value, t]); };
  return (
    <>
      {value.length > 0 && <div className="chips-wrap">{[...value].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: "base" })).map((x) => (
        <span key={x} className="chip chip-accent chip-remove">{x}<button type="button" aria-label={`Remove ${x}`} title="Remove" onClick={() => onChange(value.filter((y) => y !== x))}><Icon name="x" size={12} /></button></span>
      ))}</div>}
      <form className="row-line" onSubmit={(e) => { e.preventDefault(); add(); }}>
        <input value={text} onChange={(e) => setText(e.target.value)} placeholder={placeholder} aria-label={placeholder} />
        <button className="glass-button" disabled={!text.trim()}><Icon name="plus" size={15} /> Add</button>
      </form>
    </>
  );
}

/** Cast and crew, in their order: add, change, move, remove. */
function People({ value, onChange }: { value: Person[]; onChange: (v: Person[]) => void }) {
  const [editing, setEditing] = useState<number | "new" | null>(null);
  const [showAll, setShowAll] = useState(false);
  const move = (i: number, by: number) => { const a = [...value], j = i + by; if (j < 0 || j >= a.length) return; [a[i], a[j]] = [a[j], a[i]]; onChange(a); };
  const shown = showAll ? value : value.slice(0, 12);
  return (
    <Group title={`Cast & crew${value.length ? ` (${value.length})` : ""}`} actions={<button type="button" className="glass-button" onClick={() => setEditing("new")}><Icon name="plus" size={15} /> Add</button>}>
      {editing === "new" && <PersonForm person={{ Name: "", Type: "Actor" } as Person} onCancel={() => setEditing(null)} onSave={(p) => { onChange([...value, p]); setShowAll(true); setEditing(null); }} />}
      {!value.length && editing !== "new" && <p className="muted small">Nobody yet.</p>}
      {shown.map((p, i) => editing === i
        ? <PersonForm key={i} person={p} onCancel={() => setEditing(null)} onSave={(n) => { onChange(value.map((x, j) => (j === i ? n : x))); setEditing(null); }} />
        : (
          <div key={i} className="toggle-row">
            <span className="toggle-text"><span>{p.Name}</span><small className="muted">{[words(p.Type ?? ""), p.Role].filter(Boolean).join(" · ")}</small></span>
            <span className="row-line">
              <button type="button" className="round-button" title="Move up" aria-label="Move up" disabled={i === 0} onClick={() => move(i, -1)}><Icon name="arrowUp" size={14} /></button>
              <button type="button" className="round-button" title="Move down" aria-label="Move down" disabled={i === value.length - 1} onClick={() => move(i, 1)}><Icon name="arrowDown" size={14} /></button>
              <button type="button" className="round-button" title="Edit" aria-label={`Edit ${p.Name}`} onClick={() => setEditing(i)}><Icon name="edit" size={14} /></button>
              <button type="button" className="round-button" title="Remove" aria-label={`Remove ${p.Name}`} onClick={() => onChange(value.filter((_, j) => j !== i))}><Icon name="trash" size={14} /></button>
            </span>
          </div>
        ))}
      {value.length > shown.length && <button type="button" className="text-button" onClick={() => setShowAll(true)}>Show all {value.length}</button>}
    </Group>
  );
}

function PersonForm({ person, onSave, onCancel }: { person: Person; onSave: (p: Person) => void; onCancel: () => void }) {
  const [p, setP] = useState(person);
  const hasRole = p.Type === "Actor" || p.Type === "GuestStar";
  return (
    <form className="form person-form" onSubmit={(e) => { e.preventDefault(); if (p.Name?.trim()) onSave({ ...p, Name: p.Name.trim(), Role: hasRole ? p.Role || null : p.Role ?? null } as Person); }}>
      <div className="form grid-2">
        <Field label="Name"><input autoFocus value={p.Name ?? ""} onChange={(e) => setP({ ...p, Name: e.target.value })} /></Field>
        <Field label="Type"><Select value={p.Type ?? "Actor"} onChange={(e) => setP({ ...p, Type: e.target.value } as Person)}>{PERSON_KINDS.map((k) => <option key={k} value={k}>{words(k)}</option>)}</Select></Field>
        {hasRole && <Field label="Role"><input value={p.Role ?? ""} onChange={(e) => setP({ ...p, Role: e.target.value })} /></Field>}
      </div>
      <div className="row-line end"><button type="button" className="glass-button" onClick={onCancel}>Cancel</button><button className="glass-button prominent" disabled={!p.Name?.trim()}>Done</button></div>
    </form>
  );
}
