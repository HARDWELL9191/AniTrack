// Settings: account, display, home, playback (your server-side Jellyfin preferences), the player
// (mpv), subtitles, For You, devices & servers, and about. Everything except a few per-PC options
// is saved to your Jellyfin account, so a new PC picks it up.

import { useEffect, useMemo, useRef, useState } from "react";
import { Select } from "./select";
import { type AiAvailable, getEmbedder, type EngineStatus } from "../core/ai";
import { APP_VERSION } from "../core/api";
import { getEngine } from "../core/engine";
import { availableUpdate, checkForUpdate, installUpdate, updatesSupported } from "../core/updater";
import { ALL_HOME_SECTIONS, BITRATES, DEFAULT_SETTINGS, DEFAULT_SUB_STYLE, SUBTITLE_COLORS, subtitleFont, subtitleFontChoice, subtitleFontChoices, type AiHardware, type SubtitleASSMode, type SubtitleBackground, type SubtitleColor, type HomeSection, type SegmentAction, STILL_WATCHING, type Settings, type StillWatching } from "../core/settings";
import type { Culture, UserConfiguration } from "../core/types";
import { Range, Cover, Field, Group, PageHeader, Segmented, Toggle, useAction, useLoad } from "./components";
import darkIcon from "../assets/app-icon-dark.png";
import lightIcon from "../assets/app-icon-light.png";
import { Icon } from "./icons";
import { ui, useModel } from "./state";
import { AniListLogin } from "./foryou";
import { tabsFor } from "./library";

type Section = "account" | "display" | "home" | "playback" | "player" | "subtitles" | "forYou" | "devices" | "about";
const SECTIONS: { id: Section; label: string; icon: string }[] = [
  { id: "account", label: "Account", icon: "user" },
  { id: "display", label: "Display", icon: "palette" },
  { id: "home", label: "Home", icon: "home" },
  { id: "playback", label: "Playback", icon: "play" },
  { id: "player", label: "Player", icon: "film" },
  { id: "subtitles", label: "Subtitles", icon: "subtitles" },
  { id: "forYou", label: "For You", icon: "wand" },
  { id: "devices", label: "Devices & servers", icon: "devices" },
  { id: "about", label: "About", icon: "info" },
];

export function SettingsPage() {
  const [section, setSection] = useState<Section>("account");
  const body = useRef<HTMLDivElement>(null);
  // A new section starts at its top.
  useEffect(() => { body.current?.scrollTo({ top: 0 }); }, [section]);
  return (
    <div className="page settings-page">
      <PageHeader title="Settings" />
      <div className="settings-layout">
        <nav className="settings-nav">
          {SECTIONS.map((s) => <button key={s.id} className={`nav-item ${s.id === section ? "on" : ""}`} onClick={() => setSection(s.id)}><Icon name={s.icon} size={18} /> {s.label}</button>)}
        </nav>
        <div className="settings-body" ref={body}>
          {section === "account" && <AccountSettings />}
          {section === "display" && <DisplaySettings />}
          {section === "home" && <HomeSettings />}
          {section === "playback" && <PlaybackSettings />}
          {section === "player" && <PlayerSettings />}
          {section === "subtitles" && <SubtitleSettings />}
          {section === "forYou" && <><ForYouSettings /><AniListSettings /></>}
          {section === "devices" && <DevicesSettings />}
          {section === "about" && <About />}
        </div>
      </div>
    </div>
  );
}

function useSet() {
  const model = useModel();
  return <K extends keyof Settings>(k: K, v: Settings[K]) => model.updateSettings({ [k]: v } as Partial<Settings>);
}

// MARK: Account

function AccountSettings() {
  const model = useModel();
  const api = model.api!;
  const user = model.user!;
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [confirm, setConfirm] = useState("");
  const { busy, run } = useAction();
  const uploadPicture = async () => {
    try {
      const { open } = await import("@tauri-apps/plugin-dialog");
      const path = await open({ filters: [{ name: "Images", extensions: ["jpg", "jpeg", "png", "webp"] }] });
      if (typeof path !== "string") return;
      const { readFile } = await import("./native");
      const b64 = await readFile(path);
      await run(async () => { await api.request("POST", `/Users/${user.Id}/Images/Primary`, { body: b64, contentType: /\.png$/i.test(path) ? "image/png" : "image/jpeg" }); await model.refreshUser(); }, "Picture updated");
    } catch (e) { model.fail(e); }
  };
  return (
    <>
      <Group title="Profile">
        <div className="profile-header">
          <Cover url={user.PrimaryImageTag ? api.userImage(user.Id, user.PrimaryImageTag, 160) : undefined} width={72} height={72} radius={36} icon="user" />
          <div>
            <div className="profile-name">{user.Name}</div>
            <div className="muted small">{model.isAdmin ? "Administrator" : "User"} on {model.server?.name}</div>
          </div>
          <div className="page-head-actions">
            <button className="glass-button" disabled={busy} onClick={() => void uploadPicture()}><Icon name="image" size={15} /> Change picture</button>
            {user.PrimaryImageTag && <button className="glass-button danger" disabled={busy} onClick={() => void run(async () => { await api.del(`/Users/${user.Id}/Images/Primary`); await model.refreshUser(); }, "Picture removed")}>Remove</button>}
          </div>
        </div>
      </Group>
      <Group title="Password">
        <form className="form" onSubmit={async (e) => {
          e.preventDefault();
          if (next !== confirm) return model.toast("The new passwords don't match.", "error");
          if (await run(() => api.post("/Users/Password", { CurrentPw: current, NewPw: next }, { userId: user.Id }), "Password changed")) { setCurrent(""); setNext(""); setConfirm(""); }
        }}>
          {user.HasPassword && <Field label="Current password"><input type="password" value={current} onChange={(e) => setCurrent(e.target.value)} autoComplete="current-password" /></Field>}
          <Field label="New password"><input type="password" value={next} onChange={(e) => setNext(e.target.value)} autoComplete="new-password" /></Field>
          <Field label="Confirm new password"><input type="password" value={confirm} onChange={(e) => setConfirm(e.target.value)} autoComplete="new-password" /></Field>
          <button className="glass-button prominent" disabled={busy || !next}>Change password</button>
        </form>
      </Group>
      <Group title="Sign in other devices">
        <p className="muted small">Approve a device showing a Quick Connect code.</p>
        <button className="glass-button" onClick={() => ui.openSheet({ kind: "quickConnectApprove" })}><Icon name="zap" size={15} /> Quick Connect</button>
      </Group>
      <Group title="Watch together & remote">
        <div className="row-line">
          <button className="glass-button" onClick={() => ui.openSheet({ kind: "syncPlay" })}><Icon name="syncplay" size={15} /> SyncPlay</button>
          <button className="glass-button" onClick={() => ui.openSheet({ kind: "remoteControl" })}><Icon name="remote" size={15} /> Control another device</button>
        </div>
      </Group>
      <Group>
        <button className="glass-button danger" onClick={() => ui.openSheet({ kind: "confirm", title: "Sign out?", text: `You'll need to sign in to ${model.server?.name} again on this computer.`, confirmLabel: "Sign out", danger: true, run: () => model.signOut() })}>
          <Icon name="logout" size={15} /> Sign out
        </button>
      </Group>
    </>
  );
}

// MARK: Display & Home

function DisplaySettings() {
  const model = useModel();
  const set = useSet();
  const s = model.settings;
  return (
    <Group title="Display">
      <div className="toggle-row"><span>Theme</span><Segmented value={s.theme} options={[{ value: "system", label: "System" }, { value: "dark", label: "Dark" }, { value: "light", label: "Light" }]} onChange={(v) => set("theme", v)} /></div>
      <div className="toggle-row">
        <span className="toggle-text"><span>App icon</span><small className="muted">In the app and on the taskbar while it's open</small></span>
        <div className="icon-pick" role="radiogroup" aria-label="App icon">
          {(["dark", "light"] as const).map((v) => (
            <button key={v} role="radio" aria-checked={s.appIcon === v} className={s.appIcon === v ? "on" : ""} onClick={() => set("appIcon", v)}>
              <img src={v === "dark" ? darkIcon : lightIcon} alt="" />
              <span>{v === "dark" ? "Dark" : "Light"}</span>
            </button>
          ))}
        </div>
      </div>
      <Toggle label="Backdrops on details pages" checked={s.showBackdrops} onChange={(v) => set("showBackdrops", v)} />
      <Toggle label="Blur unwatched episode thumbnails" detail="No spoilers in episode stills" checked={s.blurUnwatched} onChange={(v) => set("blurUnwatched", v)} />
      <Toggle label="Show ratings on cards" checked={s.showRatings} onChange={(v) => set("showRatings", v)} />
      <div className="slider-row">
        <div className="slider-head"><span>Poster size</span><span className="muted tabular">{s.libraryCardSize}px</span></div>
        <Range min={120} max={260} step={4} value={s.libraryCardSize} onChange={(e) => set("libraryCardSize", Number(e.target.value))} />
      </div>
      <Toggle label="Theme songs" detail="Play a title's theme song while its page is open, when the server has one" checked={s.enableThemeSongs} onChange={(v) => set("enableThemeSongs", v)} />
      <Toggle label="Theme videos" detail="Play a title's theme video behind its page, when the server has one" checked={s.enableThemeVideos} onChange={(v) => set("enableThemeVideos", v)} />
      <div className="slider-row">
        <div className="slider-head"><span>Photo slideshow: each picture for</span><span className="muted tabular">{s.slideshowSeconds}s</span></div>
        <Range min={2} max={30} value={s.slideshowSeconds} onChange={(e) => set("slideshowSeconds", Number(e.target.value))} />
      </div>
    </Group>
  );
}

function HomeSettings() {
  const model = useModel();
  const set = useSet();
  const api = model.api!;
  const sections = model.settings.homeSections;
  const [config, setConfig] = useState<UserConfiguration | null>(model.user?.Configuration ?? null);
  const { run } = useAction();
  const saveConfig = (patch: Partial<UserConfiguration>) => {
    if (!config) return;
    const next = { ...config, ...patch } as UserConfiguration;
    setConfig(next);
    void run(async () => { await api.post("/Users/Configuration", next, { userId: model.user!.Id }); await model.refreshUser(); await model.loadViews(); });
  };
  const move = (i: number, d: number) => {
    const a = [...sections];
    const j = i + d;
    if (j < 0 || j >= a.length) return;
    [a[i], a[j]] = [a[j], a[i]];
    set("homeSections", a);
  };
  const { data: grouping } = useLoad(() => api.get<{ Name?: string; Id?: string }[]>("/UserViews/GroupingOptions", { userId: model.user!.Id }).catch(() => []), []);
  const landable = model.views.map((view) => ({ view, tabs: tabsFor(view.CollectionType) })).filter((x) => x.tabs.length > 1);
  const toggle = (id: HomeSection) => set("homeSections", sections.includes(id) ? sections.filter((x) => x !== id) : [...sections, id]);
  const ordered = config?.OrderedViews?.length ? [...model.views].sort((a, b) => (config.OrderedViews!.indexOf(a.Id) + 1 || 999) - (config.OrderedViews!.indexOf(b.Id) + 1 || 999)) : model.views;
  const moveView = (i: number, d: number) => {
    const ids = ordered.map((v) => v.Id);
    const j = i + d;
    if (j < 0 || j >= ids.length) return;
    [ids[i], ids[j]] = [ids[j], ids[i]];
    saveConfig({ OrderedViews: ids });
  };
  return (
    <>
      <Group title="Home sections">
        <p className="muted small">Turn sections on and put them in your order.</p>
        {[...sections, ...ALL_HOME_SECTIONS.map((x) => x.id).filter((id) => !sections.includes(id))].map((id) => {
          const on = sections.includes(id);
          const i = sections.indexOf(id);
          return (
            <div key={id} className="toggle-row">
              <span>{ALL_HOME_SECTIONS.find((x) => x.id === id)?.label}</span>
              <span className="row-line">
                {on && <><button className="round-button" onClick={() => move(i, -1)}><Icon name="arrowUp" size={14} /></button><button className="round-button" onClick={() => move(i, 1)}><Icon name="arrowDown" size={14} /></button></>}
                <input type="checkbox" className="switch" checked={on} onChange={() => toggle(id)} />
              </span>
            </div>
          );
        })}
        <Toggle label="Hide watched items in Latest" checked={model.settings.hideWatchedInLatest || !!config?.HidePlayedInLatest} onChange={(v) => { set("hideWatchedInLatest", v); saveConfig({ HidePlayedInLatest: v }); }} />
      </Group>
      <Group title="Next up">
        <div className="slider-row">
          <div className="slider-head"><span>Drop shows you haven't watched for</span><span className="muted tabular">{model.settings.nextUpMaxDays ? `${model.settings.nextUpMaxDays} days` : "Never"}</span></div>
          <Range min={0} max={730} step={5} value={model.settings.nextUpMaxDays} onChange={(e) => set("nextUpMaxDays", Number(e.target.value))} />
        </div>
        <Toggle label="Include shows you're watching again" detail="Next up also continues shows you've finished and started over" checked={model.settings.nextUpRewatching} onChange={(v) => set("nextUpRewatching", v)} />
        <Toggle label="Episode pictures" detail="In Next up and Continue watching. Off: the show's picture instead" checked={model.settings.episodeImages} onChange={(v) => set("episodeImages", v)} />
      </Group>
      {config && (
        <Group title="Libraries (saved in your Jellyfin account)">
          {ordered.map((v, i) => (
            <div key={v.Id} className="toggle-row">
              <span>{v.Name}</span>
              <span className="row-line">
                <button className="round-button" onClick={() => moveView(i, -1)}><Icon name="arrowUp" size={14} /></button>
                <button className="round-button" onClick={() => moveView(i, 1)}><Icon name="arrowDown" size={14} /></button>
                <label className="mini-check"><input type="checkbox" className="switch sm" checked={!(config.LatestItemsExcludes ?? []).includes(v.Id)} onChange={(e) => saveConfig({ LatestItemsExcludes: e.target.checked ? (config.LatestItemsExcludes ?? []).filter((x) => x !== v.Id) : [...(config.LatestItemsExcludes ?? []), v.Id] })} /> Latest</label>
                <label className="mini-check"><input type="checkbox" className="switch sm" checked={!(config.MyMediaExcludes ?? []).includes(v.Id)} onChange={(e) => saveConfig({ MyMediaExcludes: e.target.checked ? (config.MyMediaExcludes ?? []).filter((x) => x !== v.Id) : [...(config.MyMediaExcludes ?? []), v.Id] })} /> My media</label>
              </span>
            </div>
          ))}
          <Toggle label="Show a Collections library" checked={config.DisplayCollectionsView} onChange={(v) => saveConfig({ DisplayCollectionsView: v })} />
          <Toggle label="Show missing episodes" detail="Episodes you don't have, inside seasons" checked={config.DisplayMissingEpisodes} onChange={(v) => saveConfig({ DisplayMissingEpisodes: v })} />
        </Group>
      )}
      {config && !!grouping?.length && (
        <Group title="Grouping (saved in your Jellyfin account)">
          <p className="muted small">Libraries that are on are shown together as one, by kind: all your movie libraries as Movies, all your show libraries as TV Shows.</p>
          {grouping.map((g) => (
            <Toggle key={g.Id} label={g.Name ?? ""} checked={(config.GroupedFolders ?? []).includes(g.Id!)}
              onChange={(v) => saveConfig({ GroupedFolders: v ? [...(config.GroupedFolders ?? []), g.Id!] : (config.GroupedFolders ?? []).filter((x) => x !== g.Id) })} />
          ))}
        </Group>
      )}
      {!!landable.length && (
        <Group title="Libraries open on">
          {landable.map(({ view, tabs }) => (
            <div key={view.Id} className="toggle-row">
              <span>{view.Name}</span>
              <Select value={model.settings.landing[view.Id] ?? ""} onChange={(e) => { const { [view.Id]: _, ...rest } = model.settings.landing; set("landing", e.target.value ? { ...rest, [view.Id]: e.target.value } : rest); }}>
                <option value="">Where I left off</option>{tabs.map((t) => <option key={t.id} value={t.id}>{t.label}</option>)}
              </Select>
            </div>
          ))}
        </Group>
      )}
    </>
  );
}

// MARK: Playback (server-side user configuration, like jellyfin-web's Playback page)

function PlaybackSettings() {
  const model = useModel();
  const api = model.api!;
  const set = useSet();
  const s = model.settings;
  const { data: cultures } = useLoad(() => api.get<Culture[]>("/Localization/Cultures"), []);
  const [config, setConfig] = useState<UserConfiguration | null>(model.user?.Configuration ?? null);
  const { run } = useAction();
  const save = (patch: Partial<UserConfiguration>) => {
    if (!config) return;
    const next = { ...config, ...patch } as UserConfiguration;
    setConfig(next);
    void run(async () => { await api.post("/Users/Configuration", next, { userId: model.user!.Id }); await model.refreshUser(); });
  };
  const langs = (cultures ?? []).filter((c) => c.ThreeLetterISOLanguageName);
  return (
    <>
      {config && (
        <Group title="Languages (your Jellyfin account)">
          <Field label="Preferred audio language">
            <Select value={config.AudioLanguagePreference ?? ""} onChange={(e) => save({ AudioLanguagePreference: e.target.value || null })}>
              <option value="">Any (the file's default)</option>{langs.map((c) => <option key={c.ThreeLetterISOLanguageName} value={c.ThreeLetterISOLanguageName!}>{c.DisplayName}</option>)}
            </Select>
          </Field>
          <Toggle label="Play the default audio track whatever its language" checked={config.PlayDefaultAudioTrack} onChange={(v) => save({ PlayDefaultAudioTrack: v })} />
          <Field label="Preferred subtitle language">
            <Select value={config.SubtitleLanguagePreference ?? ""} onChange={(e) => save({ SubtitleLanguagePreference: e.target.value || null })}>
              <option value="">Any</option>{langs.map((c) => <option key={c.ThreeLetterISOLanguageName} value={c.ThreeLetterISOLanguageName!}>{c.DisplayName}</option>)}
            </Select>
          </Field>
          <Field label="Subtitles" hint="Smart: subtitles on when the audio isn't in your language.">
            <Segmented value={config.SubtitleMode} options={[{ value: "Default", label: "Default" }, { value: "Smart", label: "Smart" }, { value: "OnlyForced", label: "Only forced" }, { value: "Always", label: "Always" }, { value: "None", label: "None" }]} onChange={(v) => save({ SubtitleMode: v })} />
          </Field>
          <Toggle label="Remember my audio choices per show" checked={config.RememberAudioSelections} onChange={(v) => { save({ RememberAudioSelections: v }); set("rememberAudio", v); }} />
          <Toggle label="Remember my subtitle choices per show" checked={config.RememberSubtitleSelections} onChange={(v) => { save({ RememberSubtitleSelections: v }); set("rememberSubs", v); }} />
          <Toggle label="Play the next episode automatically" checked={config.EnableNextEpisodeAutoPlay} onChange={(v) => { save({ EnableNextEpisodeAutoPlay: v }); set("autoNext", v ? "smart" : "off"); }} />
        </Group>
      )}
      <Group title="Next episode & skipping">
        <div className="toggle-row"><span>Up next</span><Segmented value={s.autoNext} options={[{ value: "smart", label: "At the credits" }, { value: "always", label: "At the end" }, { value: "off", label: "Off" }]} onChange={(v) => set("autoNext", v)} /></div>
        <Toggle label="Show the Up next card" detail="Off: the next episode follows at the end without announcing itself" checked={s.upNextCard} onChange={(v) => set("upNextCard", v)} />
        <div className="slider-row"><div className="slider-head"><span>Countdown</span><span className="muted tabular">{s.upNextSeconds}s</span></div><Range min={3} max={30} value={s.upNextSeconds} onChange={(e) => set("upNextSeconds", Number(e.target.value))} /></div>
        <div className="toggle-row"><span className="toggle-text"><span>"Are you still watching?"</span><small className="muted">Asks before the next episode when you haven't touched anything</small></span>
          <Select value={s.stillWatching} onChange={(e) => set("stillWatching", e.target.value as StillWatching)}>
            {(Object.keys(STILL_WATCHING) as StillWatching[]).map((k) => <option key={k} value={k}>{STILL_WATCHING[k].label}</option>)}
          </Select></div>
        {(["Intro", "Recap", "Outro", "Preview", "Commercial"] as const).map((t) => (
          <div key={t} className="toggle-row">
            <span>{t === "Outro" ? "Credits" : t === "Commercial" ? "Ads" : t}</span>
            <Select value={s.segmentActions[t]} onChange={(e) => set("segmentActions", { ...s.segmentActions, [t]: e.target.value as SegmentAction })}>
              <option value="ask">Show a skip button</option><option value="skip">Skip automatically</option><option value="skipOnce">Skip the first time</option><option value="none">Never</option>
            </Select>
          </div>
        ))}
        <Toggle label="Online intro database" checked={s.skipDatabase} onChange={(v) => set("skipDatabase", v)} />
        <p className="muted small">Intro and credits times come from your server's media segments (e.g. the Intro Skipper plugin or chapter names). With the online intro database on, an episode or movie the server has no times for gets them from the community databases: TheIntroDB and IntroDB (as in Infuse), and for anime AniSkip for whatever those two have no times for, so intros can be skipped even when nothing is marked in your files. Only the title's TVDB / TMDB / IMDb / MyAnimeList ID, the season and episode number and the runtime are sent.</p>
      </Group>
      <Group title="Starting">
        <Toggle label="Cinema mode" detail="Play the server's intros (trailers, pre-rolls) before a movie or episode, when it has any" checked={s.cinemaMode} onChange={(v) => set("cinemaMode", v)} />
        <div className="toggle-row"><span>Continue where you left off</span><Segmented value={s.resumeBehavior} options={[{ value: "resume", label: "Always" }, { value: "start", label: "Start over" }]} onChange={(v) => set("resumeBehavior", v)} /></div>
        <div className="toggle-row"><span>Skip forward</span><Segmented value={s.seekShort} options={[5, 10, 15, 30].map((n) => ({ value: n, label: `${n}s` }))} onChange={(v) => { set("seekShort", v); if (!s.seekBack) set("seekBack", s.seekShort); }} /></div>
        <div className="toggle-row"><span>Skip back</span><Segmented value={s.seekBack || s.seekShort} options={[5, 10, 15, 30].map((n) => ({ value: n, label: `${n}s` }))} onChange={(v) => set("seekBack", v)} /></div>
        <div className="toggle-row"><span>Long skip (with Shift)</span><Segmented value={s.seekLong} options={[30, 60, 90, 120].map((n) => ({ value: n, label: `${n}s` }))} onChange={(v) => set("seekLong", v)} /></div>
      </Group>
      <Group title="Quality">
        <p className="muted small">Original plays every file as stored. With a limit, the server converts only the files that are above it; it is meant for slow connections.</p>
        <Field label="On your home network"><Select value={s.maxBitrateLocal} onChange={(e) => set("maxBitrateLocal", Number(e.target.value))}>{BITRATES.map((b) => <option key={b.value} value={b.value}>{b.label}</option>)}</Select></Field>
        <Field label="Over the internet"><Select value={s.maxBitrateRemote} onChange={(e) => set("maxBitrateRemote", Number(e.target.value))}>{BITRATES.map((b) => <option key={b.value} value={b.value}>{b.label}</option>)}</Select></Field>
        <Field label="Music over the internet"><Select value={s.maxMusicBitrate} onChange={(e) => set("maxMusicBitrate", Number(e.target.value))}>
          <option value={0}>Original (direct play)</option>{[320, 256, 192, 128, 96, 64].map((k) => <option key={k} value={k * 1000}>{k} kbps</option>)}</Select></Field>
      </Group>
      <Group title="When the server converts a video (this computer)">
        <p className="muted small">JellyReco plays practically everything as it is, so these only count with a quality limit above, or on a server that has to convert.</p>
        <Field label="Largest picture"><Select value={s.maxVideoWidth} onChange={(e) => set("maxVideoWidth", Number(e.target.value))}>
          <option value={0}>Automatic</option><option value={-1}>This screen's size</option><option value={3840}>4K</option><option value={2560}>1440p</option><option value={1920}>1080p</option><option value={1280}>720p</option><option value={854}>480p</option><option value={640}>360p</option></Select></Field>
        {s.maxVideoWidth !== 0 && <Toggle label="Also convert files with a larger picture" detail="Off: they play as they are" checked={s.limitResolution} onChange={(v) => set("limitResolution", v)} />}
        <Field label="Preferred video format"><Select value={s.transcodeVideoCodec} onChange={(e) => set("transcodeVideoCodec", e.target.value as Settings["transcodeVideoCodec"])}>
          <option value="">Automatic</option><option value="h264">H.264</option><option value="hevc">HEVC</option><option value="av1">AV1</option></Select></Field>
        <Field label="Preferred audio format"><Select value={s.transcodeAudioCodec} onChange={(e) => set("transcodeAudioCodec", e.target.value as Settings["transcodeAudioCodec"])}>
          <option value="">Automatic</option><option value="aac">AAC</option><option value="ac3">AC3</option><option value="eac3">EAC3</option><option value="mp3">MP3</option><option value="opus">Opus</option><option value="flac">FLAC</option></Select></Field>
        <Toggle label="Constant audio bitrate" detail="Turns variable bitrate off, for servers whose converted sound drifts" checked={s.constantAudioBitrate} onChange={(v) => set("constantAudioBitrate", v)} />
        <Toggle label="Send as fMP4" detail="Instead of MPEG-TS. AV1, Opus and FLAC always use it" checked={s.transcodeFmp4} onChange={(v) => set("transcodeFmp4", v)} />
        <Toggle label="Short segments" detail="1-second pieces: starts faster, more work for the server" checked={s.shortSegments} onChange={(v) => set("shortSegments", v)} />
        <Toggle label="Burn in subtitles" detail="The server draws subtitles into the picture while converting" checked={s.burnInWhenTranscoding} onChange={(v) => set("burnInWhenTranscoding", v)} />
      </Group>
    </>
  );
}

// MARK: Player (mpv)

function PlayerSettings() {
  const model = useModel();
  const set = useSet();
  const s = model.settings;
  return (
    <>
      <Group title="Picture">
        <div className="toggle-row"><span>Hardware decoding <small className="muted">(this computer)</small></span>
          <Select value={s.hwdec} onChange={(e) => set("hwdec", e.target.value as Settings["hwdec"])}>
            <option value="auto-safe">Automatic (recommended)</option>
            {document.documentElement.classList.contains("platform-linux") ? <>
              <option value="vaapi">VA-API (Intel, AMD)</option><option value="vaapi-copy">VA-API (copy)</option>
              <option value="nvdec">NVDEC (Nvidia)</option><option value="nvdec-copy">NVDEC (copy)</option><option value="vulkan">Vulkan (copy)</option>
            </> : <><option value="d3d11va">Direct3D 11 (zero-copy)</option><option value="d3d11va-copy">Direct3D 11 (copy)</option></>}
            <option value="no">Off (software)</option>
          </Select></div>
        <Toggle label="High-quality rendering" detail="mpv's gpu-next with sharp scaling and dithering" checked={s.highQuality} onChange={(v) => set("highQuality", v)} />
        {s.highQuality && (
          <div className="toggle-row"><span>Upscaler</span>
            <Select value={s.upscaler} onChange={(e) => set("upscaler", e.target.value as Settings["upscaler"])}>
              <option value="ewa_lanczossharp">EWA Lanczos sharp (best)</option><option value="spline36">Spline36</option><option value="lanczos">Lanczos</option><option value="bilinear">Bilinear (fastest)</option>
            </Select></div>
        )}
        <Toggle label="Deband" detail="Smooths color banding (great for anime)" checked={s.deband} onChange={(v) => set("deband", v)} />
        <div className="toggle-row"><span className="toggle-text"><span>Smooth motion</span><small className="muted">Evens out judder when the display's refresh rate isn't a multiple of the video's frame rate (24 fps films on 60 or 165 Hz). Automatic turns it on only then.</small></span>
          <Select value={s.smoothMotion} onChange={(e) => set("smoothMotion", e.target.value as Settings["smoothMotion"])}>
            <option value="auto">Automatic</option><option value="on">Always</option><option value="off">Off</option>
          </Select></div>
        {document.documentElement.classList.contains("platform-windows") && (
          <Toggle label="HDR output and FreeSync for video" detail="Sends full-screen video straight to the display, needed for HDR passthrough. With FreeSync or G-Sync on for JellyReco, films stutter once the controls hide: turn it off for JellyReco in your driver (or turn this off)." checked={s.videoFlipModel} onChange={(v) => set("videoFlipModel", v)} />
        )}
        <KdeAdaptiveSync />
        <div className="toggle-row"><span>HDR tone mapping</span>
          <Select value={s.toneMapping} onChange={(e) => set("toneMapping", e.target.value as Settings["toneMapping"])}>
            <option value="auto">Automatic</option><option value="bt.2390">BT.2390</option><option value="spline">Spline</option><option value="hable">Hable</option><option value="mobius">Mobius</option><option value="reinhard">Reinhard</option><option value="clip">Clip</option>
          </Select></div>
        <Toggle label="Detect HDR peak brightness per scene" checked={s.hdrPeakDetect} onChange={(v) => set("hdrPeakDetect", v)} />
        <div className="toggle-row"><span>Default picture</span><Segmented value={s.videoFit} options={[{ value: "contain", label: "Fit" }, { value: "cover", label: "Fill" }, { value: "stretch", label: "Stretch" }]} onChange={(v) => set("videoFit", v)} /></div>
        <Toggle label="Trickplay previews on the timeline" checked={s.trickplay} onChange={(v) => set("trickplay", v)} />
      </Group>
      <Group title="Sound">
        <Toggle label="Pass surround audio to your receiver" detail="Dolby/DTS bitstream over HDMI or S/PDIF" checked={s.audioPassthrough} onChange={(v) => set("audioPassthrough", v)} />
        <div className="toggle-row"><span>Channels</span><Segmented value={s.audioChannels} options={[{ value: "auto", label: "Automatic" }, { value: "mono", label: "Mono" }, { value: "stereo", label: "Stereo" }, { value: "5.1", label: "5.1" }, { value: "7.1", label: "7.1" }]} onChange={(v) => set("audioChannels", v)} /></div>
        <div className="toggle-row"><span className="toggle-text"><span>Music at an even volume</span><small className="muted">Uses the loudness the server measured for your songs</small></span>
          <Segmented value={s.musicGain} options={[{ value: "track", label: "Per song" }, { value: "album", label: "Per album" }, { value: "off", label: "Off" }]} onChange={(v) => set("musicGain", v)} /></div>
        <Toggle label="Even out loudness" detail="Quiet dialogue louder, explosions softer" checked={s.audioNormalize} onChange={(v) => set("audioNormalize", v)} />
        <div className="slider-row"><div className="slider-head"><span>Volume boost up to</span><span className="muted tabular">{s.volumeBoostMax}%</span></div><Range min={100} max={200} step={10} value={s.volumeBoostMax} onChange={(e) => set("volumeBoostMax", Number(e.target.value))} /></div>
        <div className="toggle-row"><span>Default speed</span><Segmented value={s.defaultSpeed} options={[0.75, 1, 1.25, 1.5].map((v) => ({ value: v, label: `${v}×` }))} onChange={(v) => set("defaultSpeed", v)} /></div>
      </Group>
      <Group title="Controls">
        <Toggle label="Double-click for full screen" checked={s.doubleClickFullscreen} onChange={(v) => set("doubleClickFullscreen", v)} />
        <Toggle label="Mouse wheel changes volume" checked={s.wheelVolume} onChange={(v) => set("wheelVolume", v)} />
        <Toggle label="Start in full screen (this computer)" checked={s.startFullscreen} onChange={(v) => set("startFullscreen", v)} />
        <Toggle label="Show when it ends" checked={s.showClock} onChange={(v) => set("showClock", v)} />
        <Toggle label="Show remaining time" checked={s.remainingTime} onChange={(v) => set("remainingTime", v)} />
        <div className="slider-row"><div className="slider-head"><span>Buffer ahead</span><span className="muted tabular">{s.cacheSeconds}s</span></div><Range min={30} max={600} step={30} value={s.cacheSeconds} onChange={(e) => set("cacheSeconds", Number(e.target.value))} /></div>
        <Field label="Screenshot folder (this computer)" hint="Empty: your Pictures folder">
          <div className="row-line">
            <input value={s.screenshotFolder} onChange={(e) => set("screenshotFolder", e.target.value)} placeholder="Pictures" />
            <button className="glass-button" onClick={async () => { try { const { open } = await import("@tauri-apps/plugin-dialog"); const d = await open({ directory: true }); if (typeof d === "string") set("screenshotFolder", d); } catch { /* */ } }}>Choose…</button>
          </div>
        </Field>
      </Group>
      <button className="text-button" onClick={() => model.updateSettings({ ...pick(DEFAULT_SETTINGS, ["hwdec", "highQuality", "upscaler", "deband", "smoothMotion", "videoFlipModel", "toneMapping", "hdrPeakDetect", "videoFit", "audioPassthrough", "audioChannels", "musicGain", "audioNormalize", "volumeBoostMax", "defaultSpeed", "cacheSeconds"]) })}>
        <Icon name="undo" size={15} /> Reset player settings
      </button>
    </>
  );
}

function pick<T extends object, K extends keyof T>(o: T, keys: K[]): Pick<T, K> {
  const out = {} as Pick<T, K>;
  for (const k of keys) out[k] = o[k];
  return out;
}

/** KDE turns adaptive sync on for any full-screen window when it's on Automatic; films then flicker on
 *  many displays. Shown on KDE only; the answer lives in KDE's own window rules, so it's this computer's. */
function KdeAdaptiveSync() {
  const model = useModel();
  const [off, setOff] = useState<boolean | null>(null);
  const ask = (on: boolean | null) => import("@tauri-apps/api/core").then(({ invoke }) => invoke<boolean | null>("kde_adaptive_sync_off", { on }));
  useEffect(() => { if (document.documentElement.classList.contains("platform-linux")) ask(null).then(setOff).catch(() => {}); }, []);
  if (off === null) return null;
  return (
    <Toggle label="Keep adaptive sync off for JellyReco" detail="KDE's Automatic turns adaptive sync on for full-screen video, which makes many displays flicker. This adds a window rule for JellyReco to KDE (this computer)."
      checked={off} onChange={(v) => { localStorage.setItem("kde-adaptive-sync-set", "1"); ask(v).then(setOff).catch((e) => { model.fail(e); void ask(null).then(setOff); }); }} />
  );
}

// MARK: Subtitles

function SubtitleSettings() {
  const model = useModel();
  const s = model.settings.subtitleStyle;
  const set = (patch: Partial<typeof s>) => model.updateSettings({ subtitleStyle: { ...s, ...patch } });
  // The preview, drawn the way mpv draws it (as on the iPhone): 52 px base on a 720p picture, at half size.
  const unit = 0.5 * s.size;
  const color = `#${SUBTITLE_COLORS[s.color]}`;
  const outline = s.background === "box" ? 0 : (s.background === "shadow" ? 1 : s.outline) * unit;
  const shadow = s.background === "box" ? 0 : (s.background === "shadow" ? 3 : 1) * unit;
  return (
    <Group title="Subtitles">
      <div className="sub-preview">
        <span style={{
          fontFamily: `"${subtitleFont(s.font)}", "Inter Variable", "Segoe UI", sans-serif`, fontWeight: s.bold ? 700 : 500, color, fontSize: 52 * unit, lineHeight: 1.25,
          WebkitTextStroke: outline ? `${outline * 2}px #000` : undefined,
          textShadow: shadow ? `${shadow}px ${shadow}px 0 rgba(0,0,0,0.5)` : undefined,
          background: s.background === "box" ? "rgba(0,0,0,0.6)" : undefined, padding: s.background === "box" ? `0 ${3 * unit}px` : undefined,
          boxDecorationBreak: "clone", WebkitBoxDecorationBreak: "clone",
        }}>A lot has happened,<br />but things are going pretty well.</span>
      </div>
      <div className="slider-row"><div className="slider-head"><span>Size</span><span className="muted tabular">{Math.round(s.size * 100)}%</span></div><Range min={0.6} max={2} step={0.05} value={s.size} onChange={(e) => set({ size: Number(e.target.value) })} /></div>
      <Toggle label="Bold" checked={s.bold} onChange={(v) => set({ bold: v })} />
      <div className="toggle-row"><span>Text color</span>
        <Select value={s.color} onChange={(e) => set({ color: e.target.value as SubtitleColor })}>
          <option value="white">White</option><option value="yellow">Yellow</option><option value="cyan">Cyan</option><option value="green">Green</option>
        </Select></div>
      <div className="toggle-row"><span>Background</span>
        <Select value={s.background} onChange={(e) => set({ background: e.target.value as SubtitleBackground })}>
          <option value="outline">Outline</option><option value="shadow">Drop shadow</option><option value="box">Dark box</option>
        </Select></div>
      {s.background === "outline" && <div className="slider-row"><div className="slider-head"><span>Outline</span><span className="muted tabular">{s.outline}</span></div><Range min={0} max={6} step={0.5} value={s.outline} onChange={(e) => set({ outline: Number(e.target.value) })} /></div>}
      <div className="toggle-row"><span>Font</span><Select value={subtitleFontChoice(s.font)} onChange={(e) => set({ font: e.target.value })}>{subtitleFontChoices().map((f) => <option key={f.value} value={f.value}>{f.label}</option>)}</Select></div>
      <div className="slider-row"><div className="slider-head"><span>Distance from the bottom</span><span className="muted tabular">{s.marginY}</span></div><Range min={0} max={150} value={s.marginY} onChange={(e) => set({ marginY: Number(e.target.value) })} /></div>
      <div className="toggle-row"><span>Styled subtitles</span>
        <Select value={s.assMode} onChange={(e) => set({ assMode: e.target.value as SubtitleASSMode })}>
          <option value="no">Keep their own styling</option><option value="scale">Keep styling, use my size</option><option value="force">Force my style</option><option value="forcefonts">Force my style, keep fonts</option><option value="strip">Plain text</option>
        </Select></div>
      <p className="muted small">Plain subtitles (SRT, WebVTT) always use your style. Styled subtitles are ASS/SSA (typical for anime typesetting): they keep their own fonts, colors and positions unless you choose Force my style or Plain text. Force my style, keep fonts uses your color, outline and weight with each file's own fonts.</p>
      <button className="text-button" onClick={() => model.updateSettings({ subtitleStyle: DEFAULT_SUB_STYLE })}><Icon name="undo" size={15} /> Reset subtitle style</button>
    </Group>
  );
}

// MARK: For You

function ForYouSettings() {
  const model = useModel();
  const set = useSet();
  const s = model.settings;
  const [status, setStatus] = useState<EngineStatus | null>(null);
  const [available, setAvailable] = useState<AiAvailable | null>(null);
  useEffect(() => {
    void getEmbedder().status().then(setStatus).catch(() => {});
    void getEmbedder().available?.().then(setAvailable).catch(() => {});
  }, []);
  // Only hardware this PC really has is offered; a saved choice it doesn't have shows as Automatic.
  const offered = (h: AiHardware) => h === "auto" || h === "cpu" || (h === "npu" ? !!available?.npu : h === "gpu" ? !!available?.gpu : false);
  const pickHardware = async (h: AiHardware) => {
    set("aiHardware", h);
    setStatus({ backend: "cpu", detail: "Starting…" });
    try { setStatus(await getEmbedder().start!()); } catch (e) { model.fail(e, "On-device AI"); }
  };
  return (
    <Group title="For You">
      <Field label="TMDB API Read Access Token or API key" hint="For You picks come from TMDB (free key at themoviedb.org → Settings → API). Saved to your Jellyfin account, so the iPhone app has it too.">
        <input type="password" defaultValue={s.tmdbKey} onBlur={(e) => { if (e.target.value.trim() !== s.tmdbKey) void model.setTmdbKey(e.target.value); }} spellCheck={false} />
      </Field>
      <Toggle label="On-device AI ranking" detail={status ? `Engine: ${status.detail}` : "Compares overviews with a small model on this computer"} checked={s.useOnDeviceAI} onChange={(v) => set("useOnDeviceAI", v)} />
      {s.useOnDeviceAI && available && !available.error && (available.npu || available.gpu) && (
        <div className="toggle-row"><span className="toggle-text"><span>AI hardware</span><small className="muted">{available.npu
          ? `The NPU is the best choice: it's built for this, uses the least power and leaves the graphics card free for video and games. Automatic uses it.`
          : "Automatic uses the graphics card, then the processor."}</small></span>
          <Select value={offered(s.aiHardware) ? s.aiHardware : "auto"} onChange={(e) => void pickHardware(e.target.value as AiHardware)}>
            <option value="auto">Automatic</option>
            {available.npu && <option value="npu">{available.npu} (best)</option>}
            {available.gpu && <option value="gpu">Graphics card · {available.gpu}</option>}
            <option value="cpu">Processor (CPU)</option>
          </Select></div>
      )}
      <Toggle label="Count what you're watching as liked" detail="Shows and movies you're partway through count towards your taste" checked={s.includeWatchingAsLiked} onChange={(v) => { set("includeWatchingAsLiked", v); model.tasteChanged(); }} />
      <Toggle label="Learn from what's on this server" detail="Shows and movies you have but haven't watched yet count a little too, so picks fit your collection. Best when you choose what's on the server." checked={model.learnFromLibrary} onChange={(v) => { set("learnFromLibrary", v); model.tasteChanged(); }} />
      <p className="muted small">For You never suggests anything already on your server: titles are matched by the TMDB, IMDb and TVDB ids Jellyfin stored, then by title and year. Your taste comes from what you finished, favourited or are watching on your server (the chosen library counts most), what you plan to watch, what you gave up on, and what you marked Not for me. The AI reads your library with read-only requests: it can't change, move or delete anything. My List, Not for me, Already seen and your settings are saved in your account's private JellyReco storage on your server, so they follow you to every device, including the iPhone app. Libraries named "placeholder" or "playlist(s)" never appear.</p>
      <div className="row-line">
        <button className="glass-button" onClick={() => { model.discovery.reset(); model.reco.loadedAt = 0; model.toast("Picks will be rebuilt", "success"); }}><Icon name="refresh" size={15} /> Rebuild picks now</button>
        <button className="glass-button" onClick={() => ui.openSheet({ kind: "confirm", title: "Reset Not for me on For You picks?", text: "Titles you passed on can be suggested again.", confirmLabel: "Reset", danger: true, run: async () => { await model.storage?.clear("notforme"); model.tasteChanged(); } })}>Reset "Not for me" on For You picks</button>
      </div>
    </Group>
  );
}

/** For You on the libraries named Anime and Anime Movies: your AniList account, as in AniReco. */
function AniListSettings() {
  const model = useModel();
  const set = useSet();
  const s = model.settings;
  const ani = model.anilist;
  const changed = <K extends "anilistHideChinese" | "anilistIncludeUnreleased">(key: K, v: boolean) => { set(key, v); ani.invalidatePicks(); };
  return (
    <Group title="AniList (Anime libraries)">
      {ani.loggedIn ? (
        <div className="row-line">
          <span>Logged in as <strong>{ani.viewer?.name ?? "…"}</strong></span>
          <button className="glass-button" onClick={() => { ani.invalidatePicks(); void ani.refreshList(); model.toast("Anime picks will be rebuilt", "success"); }}><Icon name="refresh" size={15} /> Rebuild anime picks now</button>
          <button className="glass-button danger" onClick={() => ui.openSheet({ kind: "confirm", title: "Log out of AniList?", text: "Anime picks stop until you log in again. Nothing on your AniList changes.", confirmLabel: "Log out", danger: true, run: () => ani.logOut() })}>Log out of AniList</button>
        </div>
      ) : <AniListLogin />}
      <Toggle label="Hide Chinese animation" checked={s.anilistHideChinese} onChange={(v) => changed("anilistHideChinese", v)} />
      <Toggle label="Include unreleased anime" checked={s.anilistIncludeUnreleased} onChange={(v) => changed("anilistIncludeUnreleased", v)} />
      <Toggle label="Mark finished anime as Completed" detail="When you've watched every season of a show on your server (specials don't count) or an anime movie, it goes to Completed on your AniList and you can rate it" checked={s.anilistMarkFinished} onChange={(v) => set("anilistMarkFinished", v)} />
      <Field label="Titles in">
        <Segmented value={s.anilistTitleLanguage} options={[{ value: "", label: "AniList setting" }, { value: "english", label: "English" }, { value: "romaji", label: "Romaji" }, { value: "native", label: "Native" }]} onChange={(v: string) => set("anilistTitleLanguage", v)} />
      </Field>
      <p className="muted small">For You on the libraries named Anime and Anime Movies runs on your AniList account, the same way as AniReco and the iPhone app: picks are learned from your AniList list, the anime you watched on your server and what fans recommend, Plan to watch puts a show on your AniList Planning list, Not for me is a private, hidden "Not for me" list on AniList (the one AniReco uses), and Already watched marks a show Completed. Anime lists shows your AniList lists. Anything already on your server is never picked. These settings are shared with the iPhone app.</p>
    </Group>
  );
}

// MARK: Devices & servers, about

function DevicesSettings() {
  const model = useModel();
  return (
    <>
      <Group title="Servers & accounts on this computer">
        {model.servers.map((sv) => (
          <div key={sv.id} className="server-block">
            <div className="row static"><Icon name="server" size={20} /><div className="row-text"><div className="row-title">{sv.name}{sv.id === model.server?.id ? " (current)" : ""}</div><div className="row-sub">{sv.url}{sv.version ? ` · Jellyfin ${sv.version}` : ""}</div></div></div>
            <div className="chips-wrap">
              {sv.accounts.map((a) => <button key={a.userId} className={`chip chip-button ${a.userId === model.user?.Id && sv.id === model.server?.id ? "" : "chip-muted"}`} onClick={() => void model.switchAccount(sv, a.userId)}>{a.name}</button>)}
            </div>
          </div>
        ))}
        <button className="glass-button" onClick={() => void model.signOut()}><Icon name="plus" size={15} /> Add a server or account</button>
      </Group>
    </>
  );
}

function About() {
  const model = useModel();
  const [engine, setEngine] = useState<string>("…");
  const [ai, setAi] = useState<string>("…");
  const graphics = useMemo(graphicsInfo, []);
  useEffect(() => {
    void getEngine().info().then((i) => setEngine(i.available ? i.detail : `Not available: ${i.detail}`));
    void getEmbedder().status().then((s) => setAi(s.detail)).catch(() => setAi("Not available"));
  }, []);
  return (
    <Group title="About JellyReco">
      <div className="kv">
        <div className="kv-item"><span>Version</span><strong>{APP_VERSION}</strong></div>
        {updatesSupported() && <UpdateRow />}
        <div className="kv-item"><span>Server</span><strong>{model.server?.name} · Jellyfin {model.server?.version}</strong></div>
        <div className="kv-item"><span>Address</span><strong>{model.server?.url}</strong></div>
        <div className="kv-item"><span>Player engine</span><strong>{engine}</strong></div>
        <div className="kv-item"><span>On-device AI</span><strong>{ai}</strong></div>
        <div className="kv-item"><span>Graphics</span><strong>{graphics}</strong></div>
        <div className="kv-item"><span>This device</span><strong>{model.deviceName}</strong></div>
      </div>
      <p className="muted small">An unofficial Jellyfin client. Playback by mpv and FFmpeg. Recommendations by AniReco's engine with BAAI bge-small-en-v1.5.</p>
    </Group>
  );
}

/** What draws the app's page: the GPU, or the CPU (software rendering, much slower). */
function graphicsInfo(): string {
  try {
    const gl = document.createElement("canvas").getContext("webgl2") ?? document.createElement("canvas").getContext("webgl");
    if (!gl) return "Software (no GPU acceleration)";
    const ext = gl.getExtension("WEBGL_debug_renderer_info");
    const name = String(ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER));
    gl.getExtension("WEBGL_lose_context")?.loseContext();
    return /llvmpipe|softpipe|swiftshader|software|swrast/i.test(name) ? `Software (no GPU acceleration) · ${name}` : `GPU accelerated · ${name}`;
  } catch {
    return "Unknown";
  }
}

/** Settings › About: check for a newer JellyReco, then download, install and restart. */
function UpdateRow() {
  const model = useModel();
  const [state, setState] = useState<"idle" | "checking" | "current" | "found" | "installing" | "failed">(availableUpdate() ? "found" : "idle");
  const [progress, setProgress] = useState<number | null>(null);
  const update = availableUpdate();
  const check = async () => {
    setState("checking");
    try { setState((await checkForUpdate()) ? "found" : "current"); }
    catch (e) { setState("failed"); model.fail(e, "Checking for updates"); }
  };
  const install = async () => {
    if (!update) return;
    setState("installing");
    try { await installUpdate(update, setProgress); }
    catch (e) { setState("failed"); model.fail(e, "Update"); }
  };
  return (
    <div className="kv-item">
      <span>Updates</span>
      <strong className="update-row">
        {state === "found" && update ? <>
          <span>JellyReco {update.version} is out</span>
          <button className="glass-button prominent" onClick={() => void install()}><Icon name="download" size={15} /> Update and restart</button>
        </> : state === "installing" ? <span>Updating{progress != null ? ` · ${Math.round(progress * 100)}%` : "…"} (JellyReco restarts by itself)</span>
          : <>
            <span>{state === "checking" ? "Checking…" : state === "current" ? "You have the latest version" : state === "failed" ? "Couldn't check" : "Installs new versions from GitHub"}</span>
            <button className="glass-button" disabled={state === "checking"} onClick={() => void check()}>Check for updates</button>
          </>}
      </strong>
    </div>
  );
}
