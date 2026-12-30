// Settings › About: where the data comes from, and everything others made that JellyReco is built with (the lists
// are made with the app by tools/licences/make_licences.py). The iPhone's page: JellyReco/Views/CreditsViews.swift.

import { useMemo, useState } from "react";
import tmdbLogo from "../assets/tmdb.svg";
import { Empty, Group, Modal, Spinner, useLoad } from "./components";
import { Icon } from "./icons";
import { ui } from "./state";

const SOURCE = "https://github.com/HARDWELL9191/AniTrack/tree/third-party-sources";
const open = async (url: string) => { const { openUrl } = await import("@tauri-apps/plugin-opener"); await openUrl(url); };

/** The wording each one asks for, where it asks for one. */
const DATA: { name: string; url: string; text: string }[] = [
  { name: "AniList", url: "https://anilist.co", text: "Anime details, covers, your lists and what fans recommend." },
  { name: "Kitsu", url: "https://kitsu.app", text: "Age ratings of anime." },
  { name: "node-appletv-remote", url: "https://github.com/energee/node-appletv-remote", text: "How AirPlay talks to an Apple TV (MIT licence, © 2025 Ted Slesinski)." },
  { name: "TheIntroDB", url: "https://theintrodb.org", text: "Times of intros, recaps and credits." },
  { name: "IntroDB", url: "https://introdb.app", text: "Contains data from IntroDB (introdb.app), available under the ODbL." },
  { name: "AniSkip", url: "https://aniskip.com", text: "Skip times from AniSkip (https://aniskip.com), available under the ODbL 1.0." },
  { name: "Anime season list", url: "https://github.com/Fribb/anime-lists", text: "Contains information from Fribb/anime-lists, which is made from anime-offline-database (manami-project), available under the ODbL 1.0, and Anime-Lists/anime-lists. JellyReco's shortened copy is available under the ODbL 1.0 too." },
];

export function Credits() {
  return (
    <Group title="Credits">
      <div className="credit-tmdb">
        <button onClick={() => void open("https://www.themoviedb.org")} title="themoviedb.org"><img src={tmdbLogo} alt="TMDB" /></button>
        <p>This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB.</p>
      </div>
      <div className="credit-list">
        {DATA.map((d) => <div key={d.name}><button className="link-button" onClick={() => void open(d.url)}>{d.name}</button><span className="muted small">{d.text}</span></div>)}
      </div>
      <p className="muted small">JellyReco plays with mpv and FFmpeg, which are under the GNU Lesser General Public License (LGPL). Their source code, as used here, is on GitHub.</p>
      <div className="row-line">
        <button className="glass-button" onClick={() => ui.openSheet({ kind: "licences" })}><Icon name="info" size={15} /> Licences</button>
        <button className="glass-button" onClick={() => void open(SOURCE)}><Icon name="external" size={15} /> Source code</button>
      </div>
      <p className="muted small">JellyReco is an unofficial Jellyfin client, not affiliated with the Jellyfin project. Jellyfin is a trademark of Jellyfin, Inc.</p>
    </Group>
  );
}

interface Part { g: "player" | "ai" | "app" | "system"; n: string; v: string; l: string; u: string; t: number[] }
const GROUPS: [Part["g"], string][] = [["player", "Player"], ["ai", "On-device AI"], ["app", "App"], ["system", "Libraries it comes with"]];

export function Licences({ close }: { close: () => void }) {
  const { data, error } = useLoad(async () => {
    const { invoke } = await import("@tauri-apps/api/core");
    return JSON.parse(await invoke<string>("licences")) as { parts: Part[]; texts: string[] };
  }, []);
  const [part, setPart] = useState<Part | null>(null);
  const [query, setQuery] = useState("");
  const found = useMemo(() => {
    const q = query.trim().toLowerCase();
    return (data?.parts ?? []).filter((p) => !q || p.n.toLowerCase().includes(q) || p.l.toLowerCase().includes(q));
  }, [data, query]);
  if (part && data) return (
    <Modal title={part.n} onClose={() => setPart(null)} width={760} closeLabel="Back" actions={<button className="glass-button" onClick={() => void open(part.u)}><Icon name="external" size={15} /> Website</button>}>
      <p className="muted small">{[part.v && `Version ${part.v}`, part.l].filter(Boolean).join(" · ")}</p>
      {part.t.map((t) => <pre key={t} className="licence-text">{data.texts[t]}</pre>)}
    </Modal>
  );
  return (
    <Modal title="Licences" onClose={close} width={760}>
      {error ? <Empty icon="info" title="The licences couldn't be opened" text={String(error)} /> : !data ? <Spinner /> : <>
        <p className="muted small">What JellyReco is made with, by the people who made it. Choose one to read its licence.</p>
        <label className="search-field"><Icon name="search" size={16} /><input placeholder="Search" value={query} onChange={(e) => setQuery(e.target.value)} spellCheck={false} /></label>
        {GROUPS.map(([id, title]) => {
          const list = found.filter((p) => p.g === id);
          return list.length > 0 && <section key={id} className="licence-group">
            <h3>{title}</h3>
            {list.map((p) => <button key={`${p.n} ${p.v}`} onClick={() => setPart(p)}><span>{p.n}{p.v && <small className="muted"> {p.v}</small>}</span><small className="muted">{p.l}</small></button>)}
          </section>;
        })}
      </>}
    </Modal>
  );
}
