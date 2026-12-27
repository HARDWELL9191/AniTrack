// Home: continue watching, next up, picked for you, my media, latest per library, favorites and
// what's on Live TV. Sections and their order are set in Settings → Home.

import { useEffect, useRef, useState } from "react";
import { LIST_FIELDS } from "../core/api";
import type { HomeSection } from "../core/settings";
import type { Item } from "../core/types";
import { viewIcon } from "./app";
import { Cover, Empty, ItemCard, RefreshButton, Shelf, useLoad as useLoadPlain } from "./components";
import { Icon } from "./icons";
import { ui, useModel, useNavigate } from "./state";
import { PlannedCard, TitleCard, useForYou } from "./foryou";
import { entryId, titleId } from "../core/titles";
import { myListActions } from "./lists";

/** Shelves being loaded right now, so Refresh turns until every one of them is up to date. */
const loads = new Set<Promise<unknown>>();
const useLoad = <T,>(load: () => Promise<T>, deps: unknown[]) => useLoadPlain<T>(() => {
  const p = load();
  loads.add(p);
  void p.catch(() => {}).finally(() => loads.delete(p));
  return p;
}, deps);

/** Everything on Home, from the server and AniList: the shelves, your libraries, My List and your
 *  anime lists. (It used to reload only the shelves, with nothing to see while it did.) */
async function reloadHome(model: ReturnType<typeof useModel>, shelves: boolean) {
  const seen = new Promise((r) => setTimeout(r, 600));   // a quick server: the turn still shows
  if (shelves) model.dataChanged();
  void model.reco.ensure(true).then(() => model.notify()).catch(() => {});   // which titles you have now (can take a while)
  await Promise.all([
    model.api?.me().then((u) => { model.user = u; }).catch(() => {}),
    model.loadViews(),   // says so when the server can't be reached
    model.storage?.load().catch(() => {}),
    model.anilist.loggedIn ? model.anilist.refreshList().catch(() => {}) : undefined,
  ]);
  model.notify();
  await new Promise((r) => setTimeout(r, 50));
  await Promise.allSettled([...loads]);
  await seen;
}

export function HomePage({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  // F5 / Ctrl+R: the same as the button.
  const [byKey, setByKey] = useState(false);
  const lastKey = useRef(refreshKey);
  useEffect(() => {
    if (lastKey.current === refreshKey) return;
    lastKey.current = refreshKey;
    if (model.tab !== "home") return;
    setByKey(true);
    void reloadHome(model, false).finally(() => setByKey(false));
  }, [refreshKey]); // eslint-disable-line react-hooks/exhaustive-deps
  const sections = model.settings.homeSections.filter((s) => s !== "none");
  return (
    <div className="page">
      <header className="page-head home-head">
        <div className="page-title">
          <h1>{greeting()}, {model.user?.Name}</h1>
          <div className="muted small">{model.server?.name}</div>
        </div>
        {/* Reloads every shelf from the server (also F5 / Ctrl+R): picks up what was watched on
            other devices while the app stayed open. */}
        <div className="page-head-actions">
          <RefreshButton title="Refresh (F5)" run={() => reloadHome(model, true)} running={byKey} />
        </div>
      </header>
      {model.viewsLoaded && !model.views.length && <Empty icon="folder" title="No libraries" text="This account can't see any libraries yet." />}
      {sections.map((s) => <Section key={s} section={s} refreshKey={refreshKey + model.dataVersion} />)}
    </div>
  );
}

function greeting() {
  const h = new Date().getHours();
  return h < 5 ? "Good night" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening";
}

function Section({ section, refreshKey }: { section: HomeSection; refreshKey: number }) {
  switch (section) {
    case "resume": return <ResumeShelf key="video" refreshKey={refreshKey} media="Video" />;
    case "nextUp": return <NextUpShelf refreshKey={refreshKey} />;
    case "forYouRow": return <ForYouShelf />;
    case "watchLater": return <MyListShelf refreshKey={refreshKey} />;
    case "resumeAudio": return <ResumeShelf key="audio" refreshKey={refreshKey} media="Audio" />;
    case "resumeBook": return <ResumeShelf key="book" refreshKey={refreshKey} media="Book" />;
    case "recordings": return <ActiveRecordingsShelf refreshKey={refreshKey} />;
    case "libraries": return <MyMedia />;
    case "librariesSmall": return <MyMediaSmall />;
    case "latest": return <LatestShelves refreshKey={refreshKey} />;
    case "favorites": return <FavoritesShelf refreshKey={refreshKey} />;
    case "liveTv": return <OnNowShelf refreshKey={refreshKey} />;
    default: return null;
  }
}

function ResumeShelf({ refreshKey, media }: { refreshKey: number; media: "Video" | "Audio" | "Book" }) {
  const model = useModel();
  const { data } = useLoad(() => model.api!.resume({ mediaTypes: [media], limit: media === "Video" ? 24 : 12, enableImageTypes: ["Primary", "Backdrop", "Thumb"] }), [refreshKey]);
  if (!data?.Items.length) return null;
  return media === "Video" ? (
    <Shelf title="Continue watching" icon="play">
      {data.Items.map((i) => <ItemCard key={i.Id} item={i} shape="landscape" width={300} context="resume" showArt={!model.settings.episodeImages} onClick={() => void model.player?.playItem(i, { resume: true })} />)}
    </Shelf>
  ) : (
    <Shelf title={media === "Audio" ? "Continue listening" : "Continue reading"} icon={media === "Audio" ? "music" : "book"}>
      {data.Items.map((i) => <ItemCard key={i.Id} item={i} context="resume" />)}
    </Shelf>
  );
}

/** What Live TV is recording right now. */
function ActiveRecordingsShelf({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const hasLive = model.views.some((v) => v.CollectionType === "livetv");
  const { data } = useLoad(async () => (hasLive ? (await model.api!.get<{ Items: Item[] }>("/LiveTv/Recordings", { userId: model.api!.userId, isInProgress: true, limit: 12, fields: LIST_FIELDS, enableImageTypes: ["Primary", "Thumb", "Backdrop"] }).catch(() => ({ Items: [] }))).Items : []), [refreshKey, hasLive]);
  if (!data?.length) return null;
  return <Shelf title="Active recordings" icon="live">{data.map((i) => <ItemCard key={i.Id} item={i} shape="landscape" width={280} />)}</Shelf>;
}

/** The libraries as plain buttons. */
function MyMediaSmall() {
  const model = useModel();
  if (!model.views.length) return null;
  return (
    <Shelf title="My media" icon="folder">
      {model.views.map((v) => (
        <button key={v.Id} className="glass-button" onClick={() => { ui.popToRoot("library"); model.tab = "library"; model.libraryId = v.Id; model.notify(); }}
          onContextMenu={(e) => { e.preventDefault(); ui.showMenu({ x: e.clientX, y: e.clientY, item: v }); }}><Icon name={viewIcon(v.CollectionType)} size={16} /> {v.Name}</button>
      ))}
    </Shelf>
  );
}

function NextUpShelf({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const navigate = useNavigate();
  const { data } = useLoad(() => model.api!.nextUpWith(model.settings, { limit: 24 }), [refreshKey, model.settings.nextUpMaxDays, model.settings.nextUpRewatching]);
  if (!data?.Items.length) return null;
  return (
    <Shelf title="Next up" icon="tv" action={{ label: "See all", run: () => navigate({ kind: "browse", title: "Next up", query: { nextUp: true } }) }}>
      {data.Items.map((i) => <ItemCard key={i.Id} item={i} shape="landscape" width={300} showArt={!model.settings.episodeImages} />)}
    </Shelf>
  );
}

function ForYouShelf() {
  const model = useModel();
  const { picks, building } = useForYou();
  // (Without a TMDB key there are still picks on the Anime libraries, which run on AniList.)
  if (!model.tmdb.configured && !picks.length) return null;
  if (!picks.length) return building ? <Shelf title="Picked for you" icon="wand"><div className="shelf-spinner"><span className="spinner" /></div></Shelf> : null;
  return (
    <Shelf title="Picked for you" icon="wand" action={{ label: "For You", run: () => { model.tab = "forYou"; model.notify(); } }}>
      {picks.slice(0, 20).map((p) => <TitleCard key={titleId(p.title)} t={p.title} match={p.match} width={model.settings.libraryCardSize} />)}
    </Shelf>
  );
}

/** My List: what you plan to watch (titles you've finished drop off). */
function MyListShelf({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const entries = model.storage?.myList ?? [];
  const serverIds = entries.flatMap((e) => (e.serverId ? [e.serverId] : []));
  const key = entries.map(entryId).join(",");
  const { data } = useLoad(async () => {
    const r = serverIds.length ? await model.api!.items({ ids: serverIds.slice(0, 150), fields: LIST_FIELDS, enableUserData: true }) : { Items: [] as Item[] };
    return entries.slice(0, 40).map((e) => (e.serverId ? { e, item: r.Items.find((i) => i.Id === e.serverId) } : { e, item: undefined }))
      .filter((x) => (x.e.external ? true : x.item && !x.item.UserData?.Played));
  }, [key, refreshKey]);
  const c = model.discoveryContext();
  if (!data?.length) return null;
  return (
    <Shelf title="My List" icon="bookmark">
      {data.map((x) => {
        if (x.item) return <ItemCard key={entryId(x.e)} item={x.item} />;
        if (!x.e.external) return null;
        // A pick you've since added to the server: that title, with the green cloud (as on the iPhone).
        const owned = c && model.reco.ready ? model.discovery.ownedItem(c, x.e.external) : undefined;
        return owned ? <ItemCard key={entryId(x.e)} item={owned} nowOnServer /> : <PlannedCard key={entryId(x.e)} t={x.e.external} width={model.settings.libraryCardSize} notOnServer actions={myListActions(model, x.e.external)} />;
      })}
    </Shelf>
  );
}

function MyMedia() {
  const model = useModel();
  if (!model.views.length) return null;
  return (
    <Shelf title="My media" icon="folder">
      {model.views.map((v) => (
        <button key={v.Id} className="library-tile" onClick={() => { ui.popToRoot("library"); model.tab = "library"; model.libraryId = v.Id; model.notify(); }}
          onContextMenu={(e) => { e.preventDefault(); ui.showMenu({ x: e.clientX, y: e.clientY, item: v }); }}>
          <Cover url={v.ImageTags?.Primary ? model.api!.image(v.Id, "Primary", { tag: v.ImageTags.Primary, maxWidth: 520 }) : undefined} width={260} height={146} radius={14} icon={viewIcon(v.CollectionType)} />
          <span className="library-tile-name"><Icon name={viewIcon(v.CollectionType)} size={16} /> {v.Name}</span>
        </button>
      ))}
    </Shelf>
  );
}

function LatestShelves({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const excludes = new Set(model.user?.Configuration?.LatestItemsExcludes ?? []);
  const views = model.views.filter((v) => !excludes.has(v.Id) && v.CollectionType !== "livetv" && v.CollectionType !== "playlists" && v.CollectionType !== "boxsets");
  return <>{views.map((v) => <LatestShelf key={v.Id} view={v} refreshKey={refreshKey} />)}</>;
}

function LatestShelf({ view, refreshKey }: { view: Item; refreshKey: number }) {
  const model = useModel();
  const { data } = useLoad(async () => {
    const items = await model.api!.latest(view.Id, 24);
    return model.settings.hideWatchedInLatest || model.user?.Configuration?.HidePlayedInLatest ? items.filter((i) => !i.UserData?.Played) : items;
  }, [view.Id, refreshKey]);
  if (!data?.length) return null;
  return (
    <Shelf title={`Latest in ${view.Name}`} action={{ label: "Library", run: () => { ui.popToRoot("library"); model.tab = "library"; model.libraryId = view.Id; model.notify(); } }}>
      {data.map((i) => <ItemCard key={i.Id} item={i} />)}
    </Shelf>
  );
}

function FavoritesShelf({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const { data } = useLoad(() => model.api!.items({ filters: ["IsFavorite"], recursive: true, includeItemTypes: ["Movie", "Series", "MusicAlbum", "BoxSet"], sortBy: ["DatePlayed", "SortName"], sortOrder: ["Descending", "Ascending"], limit: 24, fields: LIST_FIELDS }), [refreshKey]);
  if (!data?.Items.length) return null;
  return (
    <Shelf title="Favorites" icon="heart" action={{ label: "See all", run: () => { model.tab = "favorites"; model.notify(); } }}>
      {data.Items.map((i) => <ItemCard key={i.Id} item={i} />)}
    </Shelf>
  );
}

function OnNowShelf({ refreshKey }: { refreshKey: number }) {
  const model = useModel();
  const hasLive = model.views.some((v) => v.CollectionType === "livetv");
  const { data } = useLoad(async () => (hasLive ? model.api!.get<{ Items: Item[] }>("/LiveTv/Programs/Recommended", { userId: model.api!.userId, isAiring: true, limit: 24, fields: ["ChannelInfo", "PrimaryImageAspectRatio"], enableImageTypes: ["Primary", "Thumb", "Backdrop"] }) : { Items: [] }), [refreshKey, hasLive]);
  if (!data?.Items.length) return null;
  return (
    <Shelf title="On now" icon="live">
      {data.Items.map((i) => <ItemCard key={i.Id} item={i} shape="landscape" width={280} onClick={() => void model.player?.playItem({ Id: i.ChannelId!, Type: "TvChannel", Name: i.ChannelName })} />)}
    </Shelf>
  );
}
