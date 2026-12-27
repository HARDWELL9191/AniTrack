// Smaller editors from Jellyfin's own app: playlist details, a song's lyrics, and a planned recording's options.

import { useState } from "react";
import type { Item, Lyrics } from "../core/types";
import { Empty, Field, Modal, Segmented, Spinner, Toggle, useAction, useLoad, Waiting } from "./components";
import { Icon } from "./icons";
import { ui, useModel } from "./state";

/** Opens a file from this computer: its name and its contents (base64). */
export async function pickFile(name: string, extensions: string[]): Promise<{ path: string; data: string } | null> {
  const { open } = await import("@tauri-apps/plugin-dialog");
  const path = await open({ filters: [{ name, extensions }] });
  if (typeof path !== "string") return null;
  const { readFile } = await import("./native");
  return { path, data: await readFile(path) };
}

// MARK: Playlist

export function EditPlaylist({ item, close }: { item: Item; close: () => void }) {
  const model = useModel(), api = model.api!;
  const { data } = useLoad(() => api.get<{ OpenAccess?: boolean }>(`/Playlists/${item.Id}`).catch((): { OpenAccess?: boolean } => ({})), [item.Id]);
  const [name, setName] = useState(item.Name ?? "");
  const [open, setOpen] = useState<boolean | null>(null);
  const { busy, run } = useAction();
  // (Not known and not chosen here: left out, so the server keeps what it is.)
  const isPublic = open ?? data?.OpenAccess;
  const save = () => run(async () => { await api.post(`/Playlists/${item.Id}`, { Name: name.trim(), IsPublic: isPublic }); close(); model.dataChanged(); }, "Playlist saved");
  return (
    <Modal title="Edit playlist" onClose={close} width={460}>
      {!data ? <Spinner /> : (
        <div className="form">
          <Field label="Name"><input value={name} onChange={(e) => setName(e.target.value)} /></Field>
          <Toggle label="Everyone on the server can see it" detail="Off: only you" checked={!!isPublic} onChange={setOpen} />
          <button className="glass-button prominent" disabled={busy || !name.trim()} onClick={() => void save()}>Save</button>
        </div>
      )}
    </Modal>
  );
}

// MARK: Lyrics

interface RemoteLyrics { Id: string; ProviderName?: string; Lyrics?: Lyrics }
const lyricText = (l?: Lyrics | null) => (l?.Lyrics ?? []).map((x) => x.Text ?? "").join("\n");

export function EditLyrics({ item, close }: { item: Item; close: () => void }) {
  const model = useModel(), api = model.api!;
  const { data: now, loading, reload } = useLoad(() => api.lyrics(item.Id).catch(() => null), [item.Id]);
  const [found, setFound] = useState<RemoteLyrics[] | null>(null);
  const { busy, run } = useAction();
  const done = () => { reload(); model.dataChanged(); };
  const upload = () => run(async () => {
    const f = await pickFile("Lyrics", ["lrc", "elrc", "txt"]);
    if (!f) return;
    const text = new TextDecoder().decode(Uint8Array.from(atob(f.data), (c) => c.charCodeAt(0)));
    const saved = await api.request<Lyrics>("POST", `/Audio/${item.Id}/Lyrics`, { query: { fileName: f.path.split(/[\\/]/).pop()! }, body: text, contentType: "text/plain" });
    await api.lyricsBecome(item.Id, saved ?? null);
    model.toast("Lyrics uploaded", "success");
    done();
  });
  return (
    <Modal title={`Lyrics · ${item.Name}`} onClose={close} width={640}>
      <h3>On the server</h3>
      {loading ? <Spinner /> : !lyricText(now) ? <p className="muted">No lyrics yet.</p> : <pre className="lyrics-text">{lyricText(now)}</pre>}
      <div className="modal-actions">
        {!!lyricText(now) && <button className="glass-button danger" disabled={busy} onClick={() => void run(async () => { await api.del(`/Audio/${item.Id}/Lyrics`); await api.lyricsBecome(item.Id, null); done(); }, "Lyrics deleted")}>Delete</button>}
        <button className="glass-button" disabled={busy} onClick={() => void upload()}><Icon name="plus" size={15} /> Upload</button>
        <button className="glass-button prominent" disabled={busy} onClick={() => void run(async () => setFound(await api.get<RemoteLyrics[]>(`/Audio/${item.Id}/RemoteSearch/Lyrics`)))}>Search online</button>
      </div>
      {found && (found.length ? (
        <div className="rows">{found.map((r) => (
          <button key={r.Id} className="row" disabled={busy} onClick={() => void run(async () => { const saved = await api.post<Lyrics>(`/Audio/${item.Id}/RemoteSearch/Lyrics/${encodeURIComponent(r.Id)}`); await api.lyricsBecome(item.Id, saved ?? null); done(); }, "Lyrics saved")}>
            <Icon name="download" size={18} />
            <div className="row-text">
              <div className="row-title">{lyricText(r.Lyrics).split("\n").filter(Boolean).slice(0, 2).join(" / ") || item.Name}</div>
              <div className="row-sub">{[r.ProviderName, r.Lyrics?.Lyrics?.some((x) => x.Start != null) ? "Follows the song" : "Plain text"].filter(Boolean).join(" · ")}</div>
            </div>
          </button>
        ))}</div>
      ) : <Empty icon="music" title="No lyrics found" text="Check that a lyrics provider plugin (like LrcLib) is installed on the server." />)}
    </Modal>
  );
}

// MARK: Recordings

export interface RecordingTimer {
  Id: string; Name?: string; ChannelName?: string; StartDate?: string; PrePaddingSeconds?: number; PostPaddingSeconds?: number;
  RecordAnyChannel?: boolean; RecordAnyTime?: boolean; RecordNewOnly?: boolean; SkipEpisodesInLibrary?: boolean; KeepUpTo?: number;
}

export function EditTimer({ id, series, close }: { id: string; series: boolean; close: () => void }) {
  const model = useModel(), api = model.api!, path = `/LiveTv/${series ? "SeriesTimers" : "Timers"}/${id}`;
  const { data, error, reload } = useLoad(() => api.get<RecordingTimer>(path), [path]);
  const [draft, setDraft] = useState<Partial<RecordingTimer>>({});
  const { busy, run } = useAction();
  const t = { ...data, ...draft };
  const set = (p: Partial<RecordingTimer>) => setDraft({ ...draft, ...p });
  const minutes = (key: "PrePaddingSeconds" | "PostPaddingSeconds") => (
    <input type="number" min={0} value={Math.round((t[key] ?? 0) / 60)} onChange={(e) => set({ [key]: Math.max(0, Number(e.target.value) || 0) * 60 })} />
  );
  return (
    <Modal title={t.Name ?? "Recording"} onClose={close} width={500}>
      {!data ? <Waiting error={error} retry={reload} /> : (
        <div className="form">
          {series && <>
            <Field label="Record"><Segmented value={t.RecordNewOnly ? "new" : "all"} options={[{ value: "new", label: "New episodes only" }, { value: "all", label: "All episodes" }]} onChange={(v) => set({ RecordNewOnly: v === "new" })} /></Field>
            <Toggle label="Skip episodes already in my library" checked={!!t.SkipEpisodesInLibrary} onChange={(v) => set({ SkipEpisodesInLibrary: v })} />
            <Field label="Channels"><Segmented value={t.RecordAnyChannel ? "all" : "one"} options={[{ value: "one", label: t.ChannelName ? `Only ${t.ChannelName}` : "One channel" }, { value: "all", label: "All channels" }]} onChange={(v) => set({ RecordAnyChannel: v === "all" })} /></Field>
            <Field label="Air time"><Segmented value={t.RecordAnyTime ? "any" : "same"} options={[{ value: "same", label: t.StartDate ? `Around ${new Date(t.StartDate).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}` : "The same time" }, { value: "any", label: "Any time" }]} onChange={(v) => set({ RecordAnyTime: v === "any" })} /></Field>
            <Field label="Keep at most" hint="0: as many as possible"><input type="number" min={0} max={50} value={t.KeepUpTo ?? 0} onChange={(e) => set({ KeepUpTo: Math.max(0, Math.min(50, Number(e.target.value) || 0)) })} /></Field>
          </>}
          <Field label="Start early (minutes)">{minutes("PrePaddingSeconds")}</Field>
          <Field label="Stop late (minutes)">{minutes("PostPaddingSeconds")}</Field>
          <button className="glass-button prominent" disabled={busy} onClick={() => void run(async () => { await api.post(path, { ...data, ...draft }); close(); model.dataChanged(); }, "Saved")}>Save</button>
        </div>
      )}
    </Modal>
  );
}

export const editTimer = (id: string, series: boolean) => ui.openSheet({ kind: "editTimer", id, series });
