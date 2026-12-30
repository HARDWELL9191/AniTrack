// Anime lists, Movie list and TV Show list (the iPhone's, AniReco's design): rows with the cover,
// one line of facts, then score · match · age. Anime lists are your AniList lists (AniReco's
// Watching / Planning / … dropdown on the right, a Filter on the left for "On your server" and
// AniReco's categories, sorting top right). Movie list and TV Show list, saved in your account's
// JellyReco storage on the server, have the same controls: My List or Already seen on the right.
// Not for me: For You picks you turned down, by type and category.

import { type MouseEvent as RMouseEvent, type ReactNode, useEffect, useState } from "react";
import { LIST_FIELDS } from "../core/api";
import { ageLabel, type AnimeCategory, aniListLibrary, categoryId, categoryMatches, FEATURED, formatLabel, LIST_STATUSES, type ListEntry, type ListStatus, type Media, seasonLabel, type ShowRow, thumbURL, plainDescription } from "../core/anilist";
import { ageBucket } from "../core/age";
import { categoriesOf, type TitleType, titleType } from "../core/categories";
import { type ExternalListName } from "../core/storage";
import { type ExternalTitle, entryId, isAniList, isMovie, metaLine, type MyListEntry, resized, titleId } from "../core/titles";
import type { Item } from "../core/types";
import { cardImage, Cover, Dropdown, type DropItem, Empty, MatchBubble, Modal, PageHeader, RefreshButton, SearchField, Segmented, useLoad, menuSpot } from "./components";
import { AniListAgeBubble, ExternalAgeBubble, outsideMatch, titleAction } from "./foryou";
import { Icon } from "./icons";
import { type MenuAction, routeFor, ui, useModel, useNavigate } from "./state";

type Model = ReturnType<typeof useModel>;

// MARK: Pieces shared by the three lists

type ServerFilter = "all" | "server" | "outside";
const SERVER_FILTERS: { value: ServerFilter; label: string; icon: string }[] = [
  { value: "all", label: "All", icon: "bookmark" },
  { value: "server", label: "On your server", icon: "server" },
  { value: "outside", label: "Not on server yet", icon: "cloudDown" },
];
const keeps = (f: ServerFilter, onServer: boolean) => f === "all" || (f === "server") === onServer;
const serverLabel = (f: ServerFilter) => SERVER_FILTERS.find((x) => x.value === f)!;

/** Age labels, strictest first (for "Age rating" sorting). */
function ageRank(label: string | null | undefined) {
  return ({ "18+": 4, "17+": 3, "13+": 2, PG: 1 } as Record<string, number>)[label ?? ""] ?? 0;
}
const byName = (a: string, b: string) => a.localeCompare(b, undefined, { sensitivity: "base" });
const textMatches = (text: string, names: (string | null | undefined)[]) => {
  const t = text.trim().toLowerCase();
  return !t || names.some((n) => !!n && n.toLowerCase().includes(t));
};

/** AniReco's score: a face and x/10, green from 7.5, orange from 6, red below. */
export function ScoreBadge({ score }: { score?: number | null }) {
  if (!score || score <= 0) return null;
  const tone = score >= 75 ? "good" : score >= 60 ? "ok" : "low";
  return <span className={`score score-${tone}`}><Icon name={score >= 75 ? "smileHappy" : score >= 60 ? "smile" : "smileDashed"} size={16} />{(score / 10).toFixed(1)}/10</span>;
}

/** The wand and the pink match bubble of a list row. */
export function MatchBadge({ value }: { value: number | null | undefined }) {
  return value == null ? null : <span className="row-match"><Icon name="wand" size={15} /><MatchBubble value={value} /></span>;
}

/** AniReco's list row: cover, title, one line of facts, then score · match · age. Click opens it;
 *  right-click or … opens its actions (the iPhone's swipes and long-press menu). */
export function ListRow({ cover, icon, title, subtitle, badges, notOnServer, onOpen, onMenu, action }: {
  cover?: string | null; icon: string; title: string; subtitle: string; badges: ReactNode; notOnServer?: boolean;
  onOpen: () => void; onMenu?: (e: RMouseEvent) => void;
  /** The row's own button (Rate, Plan to watch…). */
  action?: { label: string; icon: string; on?: boolean; busy?: boolean; run: () => void };
}) {
  return (
    <div className="row list-row" role="button" tabIndex={0} onClick={onOpen} onContextMenu={onMenu}
      onKeyDown={(e) => { if (e.key === "Enter") onOpen(); }} title={title}>
      <Cover url={cover ?? undefined} width={58} height={84} radius={8} icon={icon} />
      <div className="row-text">
        <div className="row-title">{title}</div>
        <div className="row-sub">{subtitle}</div>
        <div className="row-badges">{badges}</div>
      </div>
      {action && <button className={`glass-button small list-row-action ${action.on ? "on" : ""}`} disabled={action.busy} onClick={(e) => { e.stopPropagation(); action.run(); }} onKeyDown={(e) => e.stopPropagation()}><Icon name={action.icon} size={14} /> {action.label}</button>}
      {notOnServer && <span className="list-row-cloud" title="Not on your server yet"><Icon name="cloudDown" size={18} /></span>}
      {onMenu && <button className="round-button list-row-more" aria-label="More" title="More" onClick={(e) => { e.stopPropagation(); onMenu(e); }}><Icon name="more" size={16} /></button>}
      <Icon name="chevronRight" size={16} className="row-chevron" />
    </div>
  );
}

export const menuAt = (e: RMouseEvent, title: string, movie: boolean, actions: MenuAction[], about?: string | null) => {
  e.preventDefault();
  e.stopPropagation();
  ui.showMenu({ ...menuSpot(e), item: { Id: `list:${title}`, Name: title, Type: movie ? "Movie" : "Series", Overview: about ?? undefined }, actions });
};

/** A movie or show on your server, as a list row (its usual right-click menu, or `actions`). */
function ServerRow({ item, actions }: { item: Item; actions?: MenuAction[] }) {
  const model = useModel();
  const navigate = useNavigate();
  const series = item.Type === "Series";
  const facts = [series ? "TV show" : "Movie", item.ProductionYear ? String(item.ProductionYear) : null,
    series && item.ChildCount ? (item.ChildCount === 1 ? "1 season" : `${item.ChildCount} seasons`) : null,
    !series && item.RunTimeTicks ? runtime(item.RunTimeTicks / 10_000_000) : null].filter(Boolean).join(" · ");
  const age = ageBucket(item.OfficialRating);
  return (
    <ListRow cover={cardImage(model.api!, item, "poster", 58)} icon={series ? "tv" : "film"} title={item.Name ?? ""} subtitle={facts}
      onOpen={() => navigate(routeFor(item))}
      onMenu={(e) => { if (actions) { menuAt(e, item.Name ?? "", !series, actions, item.Overview); return; } e.preventDefault(); e.stopPropagation(); ui.showMenu({ ...menuSpot(e), item }); }}
      badges={<>
        <ScoreBadge score={item.CommunityRating ? Math.round(item.CommunityRating * 10) : null} />
        <MatchBadge value={model.reco.match(item)} />
        {age && <span className="bubble bubble-age">{age}</span>}
      </>} />
  );
}

function runtime(seconds: number) {
  const m = Math.round(seconds / 60);
  return m >= 60 ? `${Math.floor(m / 60)}h ${m % 60}m` : `${m}m`;
}

/** Is this server title in a library named Anime / Anime Movies (those live on Anime lists)? */
function inAnimeLibrary(model: Model, itemId: string) {
  const lib = model.reco.itemLibrary.get(itemId);
  return !!lib && !!aniListLibrary(model.views.find((v) => v.Id === lib)?.Name);
}

/** My List's server titles, read in batches (the library index first, the server for the rest). */
function useServerItems(entries: MyListEntry[]) {
  const model = useModel();
  const ids = entries.flatMap((e) => (e.serverId ? [e.serverId] : []));
  const key = ids.join(",");
  const { data } = useLoad(async () => {
    const out = new Map<string, Item>();
    for (let i = 0; i < ids.length; i += 100) {
      const r = await model.api!.items({ ids: ids.slice(i, i + 100), fields: LIST_FIELDS, enableUserData: true });
      for (const it of r.Items) out.set(it.Id, it);
    }
    return out;
  }, [key, model.dataVersion]);
  return data;
}

function SortMenu<T extends string>({ value, options, onPick }: { value: T; options: readonly T[]; onPick: (v: T) => void }) {
  return <Dropdown compact icon="sort" title={`Sort: ${value}`} label={null} items={options.map((o) => ({ value: o, label: o, selected: o === value }))} onPick={onPick} />;
}

/** The library index (what's on your server) loads once for these pages. */
function useLibraryIndex() {
  const model = useModel();
  useEffect(() => { void model.reco.ensure().then(() => model.notify()).catch(() => {}); }, [model]);
}

// MARK: Anime lists

const ANIME_SORTS = ["Best match", "Recently added", "Last updated", "Title", "My score", "Average score", "Age rating"] as const;
type AnimeSort = (typeof ANIME_SORTS)[number];

/** AniReco's category items: Any category, its popular genres and tags, then "All categories…". */
export function aniCategoryItems(model: Model, selected: AnimeCategory | null): DropItem<string>[] {
  const known = model.anilist.categories.length ? new Set(model.anilist.categories.map(categoryId)) : null;
  const featured = FEATURED.filter((c) => !known || known.has(categoryId(c)));
  const item = (c: AnimeCategory) => ({ value: categoryId(c), label: c.name, selected: !!selected && categoryId(c) === categoryId(selected) });
  const picked = selected && !featured.some((c) => categoryId(c) === categoryId(selected)) ? [item(selected)] : [];
  return [
    { value: "", label: "Any category", selected: !selected },
    ...picked,
    "divider",
    { section: "Genres" },
    ...featured.filter((c) => c.kind === "genre").map(item),
    { section: "Tags" },
    ...featured.filter((c) => c.kind === "tag").map(item),
    "divider",
    { value: "all", label: "All categories…", icon: "grid" },
  ];
}

/** Every AniList genre and tag, searchable (AniReco's "All categories"). */
export function AniCategoriesModal({ onPick, close }: { onPick: (c: AnimeCategory) => void; close: () => void }) {
  const model = useModel();
  const [text, setText] = useState("");
  useEffect(() => { void model.anilist.loadCategories(); }, [model]);
  const all = model.anilist.categories.length ? model.anilist.categories : FEATURED;
  const shown = all.filter((c) => textMatches(text, [c.name]));
  const section = (title: string, list: AnimeCategory[]) => list.length > 0 && (
    <section key={title}>
      <div className="menu-section">{title}</div>
      <div className="category-grid">{list.map((c) => <button key={categoryId(c)} className="chip chip-button" onClick={() => { onPick(c); close(); }}>{c.name}</button>)}</div>
    </section>
  );
  return (
    <Modal title="All categories" onClose={close} width={620}>
      <SearchField value={text} onChange={setText} placeholder="Isekai, Romance, Ecchi…" autoFocus />
      <div className="category-sheet">
        {section("Genres", [...shown.filter((c) => c.kind === "genre")].sort((a, b) => byName(a.name, b.name)))}
        {section("Tags", [...shown.filter((c) => c.kind === "tag")].sort((a, b) => byName(a.name, b.name)))}
        {!shown.length && <p className="muted">No category called "{text}".</p>}
      </div>
    </Modal>
  );
}

type AnimeRow = { kind: "show"; row: ShowRow } | { kind: "server"; entry: MyListEntry; item: Item };

export function AnimeListsPage({ back }: { back?: () => void }) {
  const model = useModel();
  const navigate = useNavigate();
  const ani = model.anilist;
  const [status, setStatus] = useState<ListStatus>("CURRENT");
  const [notForMe, setNotForMe] = useState(false);
  const [picked, setPicked] = useState(false);
  const [sort, setSort] = useState<AnimeSort>("Last updated");
  const [text, setText] = useState("");
  const [server, setServer] = useState<ServerFilter>("all");
  /** Completed only: shows with or without a score of yours. */
  const [rated, setRated] = useState<"all" | "rated" | "unrated">("all");
  const [category, setCategory] = useState<AnimeCategory | null>(null);
  const [allCategories, setAllCategories] = useState(false);
  useLibraryIndex();
  useEffect(() => { ani.syncAccount(); void ani.loadCategories(); }, [ani]);

  const owned = (m: Media) => (model.reco.ready ? ani.ownedIndex().find(m) : undefined);
  // Anime-library titles saved to My List on your server that aren't on your AniList list (Planning).
  const myList = model.storage?.myList ?? [];
  const serverItems = useServerItems(myList.filter((e) => e.serverId && inAnimeLibrary(model, e.serverId)));
  const onAniList = new Set(ani.entries.flatMap((e) => { const o = owned(e.media); return o ? [o.Id] : []; }));
  const serverAnime = myList.flatMap((entry) => {
    const item = entry.serverId ? serverItems?.get(entry.serverId) : undefined;
    return item && inAnimeLibrary(model, item.Id) && !onAniList.has(item.Id) ? [{ entry, item }] : [];
  });
  const count = (s: ListStatus) => ani.showCount(s) + (s === "PLANNING" ? serverAnime.length : 0);

  // Opens on the first list that has shows, unless you picked one (AniReco).
  useEffect(() => {
    if (picked || notForMe || count(status) > 0) return;
    const first = (["CURRENT", "REPEATING", "PLANNING", "COMPLETED", "PAUSED", "DROPPED"] as ListStatus[]).find((s) => count(s) > 0);
    if (first) setStatus(first);
  }); // eslint-disable-line react-hooks/exhaustive-deps

  const showTitles = (r: ShowRow) => [r.entry.media.title, ...r.foldedTitles].flatMap((t) => [t.english, t.romaji, t.native]);
  const byRating = status === "COMPLETED" && !notForMe;
  // The open list with the category and search, worked out once: the rows and every count come from it.
  const listed = ani.shows([status]).filter((r) => (!category || categoryMatches(category, r.entry.media)) && textMatches(text, showTitles(r)))
    .map((row) => ({ row, here: !!owned(row.entry.media), scored: byRating && ani.hasMyScore(row.entry.media) }));
  type Listed = (typeof listed)[number];
  const ratingFits = (r: Listed, f = rated) => !byRating || f === "all" || r.scored === (f === "rated");
  const shows = listed.filter((r) => ratingFits(r) && keeps(server, r.here)).map((r) => r.row);
  const title = (m: Media) => ani.titleOf(m);
  const age = (e: ListEntry) => ageRank(ageLabel(ani.ages.get(e.mediaId)));
  const sorted = [...shows];
  const by = (f: (r: ShowRow) => number) => sorted.sort((a, b) => f(b) - f(a));
  switch (sort) {
    case "Last updated": by((r) => r.entry.updatedAt ?? 0); break;
    case "Recently added": by((r) => r.entry.createdAt ?? r.entry.updatedAt ?? 0); break;
    case "Title": sorted.sort((a, b) => byName(title(a.entry.media), title(b.entry.media))); break;
    case "My score": by((r) => r.entry.score ?? 0); break;
    case "Average score": by((r) => r.entry.media.averageScore ?? 0); break;
    case "Age rating": sorted.sort((a, b) => age(b.entry) - age(a.entry) || byName(title(a.entry.media), title(b.entry.media))); break;
    case "Best match": by((r) => ani.match(r.entry.media) ?? r.entry.score ?? 0); break; // rated shows fall back to your score
  }
  const rows: AnimeRow[] = sorted.map((row) => ({ kind: "show", row }));
  const planned = status === "PLANNING" && !category ? serverAnime.filter((x) => textMatches(text, [x.item.Name, x.item.OriginalTitle])) : [];
  if (server !== "outside") rows.push(...planned.map((x) => ({ kind: "server" as const, ...x })));
  // "Age rating" needs Kitsu's ratings for the whole list.
  useEffect(() => { if (sort === "Age rating") if (notForMe) for (const m of ani.notForMeTitles) ani.requestAge(m.id, m.idMal); else for (const r of ani.shows([status])) ani.requestAge(r.entry.mediaId, r.entry.media.idMal); }, [sort, status, notForMe, ani.entries]); // eslint-disable-line react-hooks/exhaustive-deps
  const out = !notForMe ? [] : ani.notForMeTitles.filter((m) => (!category || categoryMatches(category, m)) && textMatches(text, [m.title.english, m.title.romaji, m.title.native]))
    .map((m) => ({ m, here: !!owned(m) }));
  const outRows = out.filter((x) => keeps(server, x.here))
    .map(({ m }) => [m, sort === "Average score" ? m.averageScore ?? 0 : sort === "Best match" ? ani.match(m) ?? -1 : sort === "Age rating" ? ageRank(ageLabel(ani.ages.get(m.id))) : 0] as const)
    .sort((a, b) => b[1] - a[1] || byName(title(a[0]), title(b[0]))).map(([m]) => m);

  const open = (m: Media) => { const o = owned(m); if (o) navigate(routeFor(o)); else ui.openSheet({ kind: "tmdb", item: ani.title(m) }); };
  const completed = async (m: Media) => {
    if (await ani.markCompleted(m)) { model.toast("Marked Completed on AniList", "success"); if (ani.ratePrompt) ui.openSheet({ kind: "anilistRate", media: ani.ratePrompt }); }
  };
  const showActions = (r: ShowRow): MenuAction[] => {
    const o = owned(r.entry.media);
    return [
      ...(o ? [{ label: "Open on your server", icon: "play", run: () => navigate(routeFor(o)) }] : []),
      { label: "Details", icon: "info", run: () => ui.openSheet({ kind: "tmdb", item: ani.title(r.entry.media) }) },
      ...(r.entry.status !== "COMPLETED" ? [{ label: "Completed", icon: "checkCircle", run: () => void completed(r.entry.media) }] : []),
      { label: "Remove from your AniList list", icon: "trash", danger: true, run: () => void ani.removeFromList(r.entry.mediaId).then((ok) => { if (ok) model.toast("Removed from your AniList list", "success"); }) },
    ];
  };
  const ratedFor = (f: "all" | "rated" | "unrated") => listed.filter((r) => ratingFits(r, f) && keeps(server, r.here)).length;
  const animeRow = (m: Media, subtitle: string, actions: MenuAction[], key: string, onRate?: () => void) => (
    <ListRow key={key} cover={thumbURL(m)} icon="tv" title={title(m)} subtitle={subtitle} notOnServer={model.reco.ready && !owned(m)}
      action={onRate && { label: "Rate", icon: "star", run: onRate }} onOpen={() => open(m)} onMenu={(e) => menuAt(e, title(m), m.format === "MOVIE", actions, plainDescription(m))}
      badges={<><ScoreBadge score={m.averageScore} /><MatchBadge value={ani.match(m)} /><AniListAgeBubble id={m.id} /></>} />
  );

  // How many anime each "Show" choice lists, for the list that's open (with the category and search).
  const shownFor = (f: ServerFilter) => notForMe ? out.filter((x) => keeps(f, x.here)).length
    : listed.filter((r) => ratingFits(r) && keeps(f, r.here)).length + (f !== "outside" ? planned.length : 0);
  const filterLabel = `${[server === "all" ? null : serverLabel(server).label, category?.name].filter(Boolean).join(" · ") || "All"} (${shownFor(server)})`;
  const filterItems: DropItem<string>[] = [
    { section: "Show" },
    ...SERVER_FILTERS.map((f) => ({ value: `server:${f.value}`, label: `${f.label} (${shownFor(f.value)})`, icon: f.icon, selected: server === f.value })),
    "divider",
    ...aniCategoryItems(model, category),
  ];
  const pickFilter = (v: string) => {
    if (v.startsWith("server:")) setServer(v.slice(7) as ServerFilter);
    else if (v === "all") setAllCategories(true);
    else setCategory(v ? (ani.categories.length ? ani.categories : FEATURED).find((c) => categoryId(c) === v) ?? category : null);
  };
  const current = LIST_STATUSES.find((s) => s.status === status)!;
  const listItems: DropItem<string>[] = [
    ...LIST_STATUSES.map((s) => ({ value: s.status as string, label: `${s.label} (${count(s.status)})`, icon: s.icon, selected: !notForMe && s.status === status })),
    "divider",
    { value: "notForMe", label: `Not for me (${ani.notForMeTitles.length})`, icon: "thumbsDown", selected: notForMe },
  ];
  const pickList = (v: string) => { setPicked(true); if (v === "notForMe") setNotForMe(true); else { setNotForMe(false); setStatus(v as ListStatus); } };

  let body: ReactNode;
  if (!ani.loggedIn) body = <Empty icon="sparkles" title="Connect AniList" text="Anime lists are your AniList lists, as in AniReco. Connect your AniList account in For You (pick the Anime library) or in Settings." />;
  else if (notForMe) body = (
    <>
      {outRows.length > 0 && <p className="footnote">Hidden from your picks. Right-click a show to bring it back.</p>}
      {!outRows.length && <p className="muted">{!ani.dismissed.size ? 'Nothing here. Shows you mark "Not for me" in For You appear here.' : text || server !== "all" || category ? "No matches." : "Loading…"}</p>}
      <div className="rows columns">{outRows.map((m) => animeRow(m, [formatLabel(m), seasonLabel(m)].filter(Boolean).join(" · "), [
        { label: "Undo Not for me", icon: "undo", run: () => void ani.undoNotForMe(m.id) },
        { label: "Details", icon: "info", run: () => ui.openSheet({ kind: "tmdb", item: ani.title(m) }) },
      ], `o${m.id}`))}</div>
    </>
  );
  else body = (
    <>
      {!rows.length && <p className="muted">{ani.loadingList || !ani.listLoadedOnce ? "Loading…" : text || server !== "all" || category ? "No matches." : `No shows marked ${current.label.toLowerCase()}.`}</p>}
      <div className="rows columns">{rows.map((r) => r.kind === "show"
        ? animeRow(r.row.entry.media, animeSubtitle(r.row), showActions(r.row), `a${r.row.entry.id}`,
            byRating && !ani.hasMyScore(r.row.entry.media) ? () => ui.openSheet({ kind: "anilistRate", media: r.row.entry.media }) : undefined)
        : <ServerRow key={`s${entryId(r.entry)}`} item={r.item} />)}</div>
    </>
  );

  return (
    <div className="page">
      <PageHeader title="Anime lists" back={back} subtitle={ani.viewer ? `Your AniList lists (${ani.viewer.name})` : "Your AniList lists"}>
        {ani.toRate.length > 0 && <button className="glass-button" onClick={() => ui.openSheet({ kind: "rateFinished" })}><Icon name="star" size={15} /> Rate finished ({ani.toRate.length})</button>}
        <RefreshButton run={() => Promise.all([ani.refreshList(), model.storage?.load(), model.reco.ensure(true)].map((p) => p?.catch(() => {}))).then(() => model.dataChanged())} />
        <SortMenu value={sort} options={ANIME_SORTS} onPick={setSort} />
      </PageHeader>
      <div className="toolbar-row list-controls">
        <Dropdown label={filterLabel} icon="filter" align="left" title="Filter" items={filterItems} onPick={pickFilter} />
        <SearchField value={text} onChange={setText} placeholder="Filter this list" />
        <Dropdown label={notForMe ? `Not for me (${ani.notForMeTitles.length})` : `${current.label} (${count(status)})`} icon={notForMe ? "thumbsDown" : current.icon} title="Lists" items={listItems} onPick={pickList} />
      </div>
      {byRating && (
        <div className="rated-filter">
          <Segmented value={rated} onChange={setRated} options={[{ value: "all", label: `All (${ratedFor("all")})` }, { value: "rated", label: `Rated (${ratedFor("rated")})` }, { value: "unrated", label: `Not rated (${ratedFor("unrated")})` }]} />
        </div>
      )}
      {body}
      {allCategories && <AniCategoriesModal onPick={setCategory} close={() => setAllCategories(false)} />}
    </div>
  );
}

/** "2 seasons · Your score ★ 8.5 · TV · Fall 2023" (AniReco). */
function animeSubtitle(r: ShowRow) {
  const e = r.entry;
  const parts: string[] = [];
  if (r.extraSeasons > 0) parts.push(`${r.extraSeasons + 1} seasons`);
  if ((e.score ?? 0) > 0) { const ten = (e.score ?? 0) / 10; parts.push(`Your score ★ ${Number.isInteger(ten) ? ten : ten.toFixed(1)}`); }
  parts.push(formatLabel(e.media));
  const season = seasonLabel(e.media);
  if (season) parts.push(season);
  return parts.join(" · ");
}

// MARK: Movie list / TV Show list

const TITLE_SORTS = ["Best match", "Recently added", "Title", "Average score", "Age rating", "Year"] as const;
type TitleSort = (typeof TITLE_SORTS)[number];

/** "Any category", then the genres (and tags) the list's titles have. */
function genreItems(genres: string[], selected: string | null, tags: string[] = []): DropItem<string>[] {
  const item = (g: string) => ({ value: g, label: g, selected: g === selected });
  return [
    { value: "", label: "Any category", selected: !selected },
    ...(genres.length ? ["divider" as const, { section: "Genres" }, ...genres.map(item)] : []),
    ...(tags.length ? [{ section: "Tags" }, ...tags.map(item)] : []),
  ];
}

interface TitleRow { entry: MyListEntry; item?: Item; external?: ExternalTitle }

export function TitleListPage({ kind, back }: { kind: "movies" | "shows"; back?: () => void }) {
  const model = useModel();
  const navigate = useNavigate();
  const st = model.storage;
  const [seen, setSeen] = useState(false);
  const [server, setServer] = useState<ServerFilter>("all");
  const [genre, setGenre] = useState<string | null>(null);
  const [sort, setSort] = useState<TitleSort>("Recently added");
  const [text, setText] = useState("");
  useLibraryIndex();
  const myList = st?.myList ?? [];
  const items = useServerItems(myList);
  const c = model.discoveryContext();
  const owned = (t: ExternalTitle) => (c && model.reco.ready ? model.discovery.ownedItem(c, t) : undefined);

  const ofKind = (t: ExternalTitle) => !isAniList(t) && isMovie(t) === (kind === "movies");
  // Titles you marked Already seen: newest first, as they're saved.
  const seenRows: TitleRow[] = (st?.seenElsewhere ?? []).filter(ofKind).map((t, i, l) => ({ entry: { external: t, name: t.title, addedAt: l.length - i }, item: owned(t), external: t }));
  const listed: TitleRow[] = myList.flatMap((entry): TitleRow[] => {
    if (entry.serverId) {
      const item = items?.get(entry.serverId) ?? model.reco.byId.get(entry.serverId);
      if (!item || inAnimeLibrary(model, item.Id)) return [];
      if (item.Type !== (kind === "movies" ? "Movie" : "Series")) return [];
      return [{ entry, item }];
    }
    const t = entry.external;
    if (!t || !ofKind(t)) return [];
    return [{ entry, item: owned(t), external: t }];
  });
  const all = seen ? seenRows : listed;
  const name = (r: TitleRow) => r.item?.Name ?? r.external?.title ?? r.entry.name ?? "";
  const genresOf = (r: TitleRow) => r.item?.Genres ?? r.external?.genres ?? [];
  const yearOf = (r: TitleRow) => r.item?.ProductionYear ?? r.external?.year ?? 0;
  const scoreOf = (r: TitleRow) => { const s = r.item?.CommunityRating ?? r.external?.score; return s ? Math.round(s * 10) : 0; };
  const ageOf = (r: TitleRow) => ageBucket(r.item?.OfficialRating ?? r.external?.ageRating);
  const genres = [...new Set(all.flatMap(genresOf))].sort(byName);
  const shownFor = (f: ServerFilter) => all.filter((r) => keeps(f, !!r.item) && (!genre || genresOf(r).includes(genre)) && textMatches(text, [name(r), r.item?.OriginalTitle, r.external?.originalTitle])).length;

  const rows = all.filter((r) => keeps(server, !!r.item) && (!genre || genresOf(r).includes(genre)) && textMatches(text, [name(r), r.item?.OriginalTitle, r.external?.originalTitle]));
  const by = (f: (r: TitleRow) => number) => rows.sort((a, b) => f(b) - f(a) || byName(name(a), name(b)));
  switch (sort) {
    case "Recently added": rows.sort((a, b) => b.entry.addedAt - a.entry.addedAt); break;
    case "Title": rows.sort((a, b) => byName(name(a), name(b))); break;
    case "Average score": by(scoreOf); break;
    case "Year": by(yearOf); break;
    case "Age rating": by((r) => ageRank(ageOf(r))); break;
    case "Best match": by((r) => (r.item ? model.reco.match(r.item) : outsideMatch(model, r.external!)) ?? -1); break;
  }

  const remove = (r: TitleRow) => void st?.removeEntries(new Set([entryId(r.entry)]), entryId).then(() => { model.toast("Removed from My List", "success"); model.tasteChanged(); }).catch((e) => model.fail(e, "Couldn't save My List"));
  const undoSeen = (t: ExternalTitle): MenuAction => ({ label: "Undo Already seen", icon: "undo", run: () => void titleAction(model, t, "undoSeen") });
  const noun = kind === "movies" ? "movies" : "shows";
  return (
    <div className="page">
      <PageHeader title={kind === "movies" ? "Movie list" : "TV Show list"} back={back} subtitle={seen ? `${kind === "movies" ? "Movies" : "Shows"} you've already seen, saved on your Jellyfin server` : `My List's ${noun}, saved on your Jellyfin server`}>
        <RefreshButton run={() => Promise.all([model.storage?.load(), model.reco.ensure(true)].map((p) => p?.catch(() => {}))).then(() => model.dataChanged())} />
        <SortMenu value={sort} options={TITLE_SORTS} onPick={setSort} />
      </PageHeader>
      <div className="toolbar-row list-controls">
        <Dropdown label={`${[server === "all" ? null : serverLabel(server).label, genre].filter(Boolean).join(" · ") || "All"} (${shownFor(server)})`} icon="filter" align="left" title="Filter"
          items={[
            { section: "Show" },
            ...SERVER_FILTERS.map((f) => ({ value: `server:${f.value}`, label: `${f.label} (${shownFor(f.value)})`, icon: f.icon, selected: f.value === server })),
            "divider",
            ...genreItems(genres, genre),
          ]}
          onPick={(v: string) => { if (v.startsWith("server:")) setServer(v.slice(7) as ServerFilter); else setGenre(v || null); }} />
        <SearchField value={text} onChange={setText} placeholder="Filter this list" />
        <Dropdown label={seen ? `Already seen (${seenRows.length})` : `My List (${listed.length})`} icon={seen ? "eye" : "bookmark"} title="Lists"
          items={[
            { value: "list", label: `My List (${listed.length})`, icon: "bookmark", selected: !seen },
            { value: "seen", label: `Already seen (${seenRows.length})`, icon: "eye", selected: seen },
          ]} onPick={(v: string) => { setSeen(v === "seen"); setGenre(null); }} />
      </div>
      {!st?.loaded ? <div className="spinner-wrap"><span className="spinner" /></div>
        : !rows.length ? <p className="muted">{all.length ? "No matches." : seen ? `Nothing here. ${kind === "movies" ? "Movies" : "Shows"} you mark "Already seen" appear here.` : `No ${noun} on My List yet. Add them with "Add to My List" on a title's page, on For You picks, or by right-clicking a poster.`}</p>
        : (
          <div className="rows columns">{rows.map((r) => {
            // A pick you've since added to the server: that title, its menu removes the saved pick.
            if (r.item) return <ServerRow key={entryId(r.entry)} item={r.item} actions={r.external ? [
              { label: "Open", icon: "play", run: () => navigate(routeFor(r.item!)) },
              seen ? undoSeen(r.external) : { label: "Remove from My List", icon: "bookmark", danger: true, run: () => remove(r) },
            ] : undefined} />;
            const t = r.external!;
            return (
              <ListRow key={entryId(r.entry)} cover={resized(t.posterURL, "w185")} icon={isMovie(t) ? "film" : "tv"} title={t.title} subtitle={metaLine(t)} notOnServer
                onOpen={() => ui.openSheet({ kind: "tmdb", item: t })}
                onMenu={(e) => menuAt(e, t.title, isMovie(t), seen ? turnedDownActions(model, t, "seenelsewhere") : [
                  { label: "Details", icon: "info", run: () => ui.openSheet({ kind: "tmdb", item: t }) },
                  { label: "Already seen", icon: "eye", run: () => void titleAction(model, t, "seen") },
                  { label: "Not for me", icon: "thumbsDown", run: () => void titleAction(model, t, "notForMe") },
                  { label: "Remove from My List", icon: "bookmark", danger: true, run: () => remove(r) },
                ], t.overview)}
                badges={<><ScoreBadge score={scoreOf(r)} /><MatchBadge value={outsideMatch(model, t)} /><ExternalAgeBubble t={t} /></>} />
            );
          })}</div>
        )}
    </div>
  );
}

const TURNED_DOWN_SORTS = ["Title", "Type", "Best match", "Average score", "Age rating", "Year"] as const;
type TurnedDownSort = (typeof TURNED_DOWN_SORTS)[number];
const TITLE_TYPES: { value: TitleType | "all"; label: string; icon: string }[] = [
  { value: "all", label: "All types", icon: "filter" },
  { value: "movie", label: "Movies", icon: "film" },
  { value: "show", label: "TV shows", icon: "tv" },
  { value: "anime", label: "Anime", icon: "sparkles" },
  { value: "animeMovie", label: "Anime movies", icon: "film" },
];
const FEATURED_TAGS = new Set(FEATURED.filter((c) => c.kind === "tag").map((c) => c.name));

/** Not for me: every For You pick you turned down, with the lists' Filter (type and category), search
 *  and sorting. Movies and shows are saved on your server, anime on AniList's private list. */
export function NotForMePage({ back }: { back?: () => void }) {
  const model = useModel();
  const navigate = useNavigate();
  const st = model.storage, ani = model.anilist;
  const [type, setType] = useState<TitleType | "all">("all");
  const [category, setCategory] = useState<string | null>(null);
  const [sort, setSort] = useState<TurnedDownSort>("Title");
  const [text, setText] = useState("");
  useLibraryIndex();
  useEffect(() => { ani.syncAccount(); }, [ani]);
  const c = model.discoveryContext();
  const all = [
    ...(st?.notForMe ?? []).map((t) => ({ t, media: undefined as Media | undefined })),
    ...ani.notForMeTitles.map((m) => ({ t: ani.title(m), media: m as Media | undefined })),
  ].map((r) => ({
    ...r,
    type: titleType(r.t),
    item: !model.reco.ready ? undefined : r.media ? ani.ownedIndex().find(r.media) : c ? model.discovery.ownedItem(c, r.t) : undefined,
    name: r.media ? ani.titleOf(r.media) : r.t.title,
    score: r.media ? r.media.averageScore ?? 0 : r.t.score ? Math.round(r.t.score * 10) : 0,
    age: r.media ? ageLabel(ani.ages.get(r.media.id)) : ageBucket(r.t.ageRating),
    match: r.media ? ani.match(r.media) : outsideMatch(model, r.t),
    categories: categoriesOf(r.media?.genres ?? r.t.genres, (r.media?.tags ?? []).map((x) => x.name).filter((n) => FEATURED_TAGS.has(n)), type === "all"),
  }));
  type Row = (typeof all)[number];
  const fits = (r: Row, ty: TitleType | "all" = type) => (ty === "all" || r.type === ty)
    && textMatches(text, [r.name, r.t.title, r.t.originalTitle, r.media?.title.english, r.media?.title.romaji, r.media?.title.native]);
  const rows = all.filter((r) => fits(r) && (!category || r.categories.includes(category)));
  const by = (f: (r: Row) => number) => rows.sort((x, y) => f(y) - f(x) || byName(x.name, y.name));
  const order: Record<TitleType, number> = { movie: 4, show: 3, anime: 2, animeMovie: 1 };
  switch (sort) {
    case "Title": rows.sort((x, y) => byName(x.name, y.name)); break;
    case "Type": by((r) => order[r.type]); break;
    case "Best match": by((r) => r.match ?? -1); break;
    case "Average score": by((r) => r.score); break;
    case "Age rating": by((r) => ageRank(r.age)); break;
    case "Year": by((r) => r.t.year ?? 0); break;
  }
  useEffect(() => { if (sort === "Age rating") for (const m of ani.notForMeTitles) ani.requestAge(m.id, m.idMal); }, [sort, ani.dismissed.size]); // eslint-disable-line react-hooks/exhaustive-deps
  const inType = all.filter((r) => type === "all" || r.type === type);
  const names = [...new Set(inType.flatMap((r) => r.categories))].sort(byName);
  const typeLabel = TITLE_TYPES.find((x) => x.value === type)!;
  return (
    <div className="page">
      <PageHeader title="Not for me" back={back} subtitle="For You picks you turned down: they aren't suggested again">
        <RefreshButton run={() => Promise.all([model.storage?.load(), ani.refreshList(), model.reco.ensure(true)].map((p) => p?.catch(() => {}))).then(() => model.dataChanged())} />
        {(st?.notForMe.length ?? 0) > 0 && <button className="glass-button" onClick={() => ui.openSheet({ kind: "confirm", title: "Clear Not for me?", text: ani.notForMeTitles.length ? 'Movies and shows here can be suggested by For You again. Anime on your AniList "Not for me" list stay: right-click one to undo it.' : "These titles can be suggested by For You again.", confirmLabel: "Clear all", danger: true, run: async () => { await st?.clear("notforme"); model.tasteChanged(); } })}>Clear all</button>}
        <SortMenu value={sort} options={TURNED_DOWN_SORTS} onPick={setSort} />
      </PageHeader>
      <div className="toolbar-row list-controls">
        <Dropdown label={`${typeLabel.label} (${rows.length})`} icon={typeLabel.icon} align="left" title="Type"
          items={TITLE_TYPES.map((x) => ({ ...x, label: `${x.label} (${all.filter((r) => fits(r, x.value)).length})`, selected: x.value === type }))} onPick={(v) => { setType(v); setCategory(null); }} />
        <SearchField value={text} onChange={setText} placeholder="Filter this list" />
        <Dropdown label={category ?? "Any category"} icon="grid" title="Category"
          items={genreItems(names.filter((n) => !FEATURED_TAGS.has(n)), category, names.filter((n) => FEATURED_TAGS.has(n)))} onPick={(v: string) => setCategory(v || null)} />
      </div>
      {!st?.loaded && !all.length ? <div className="spinner-wrap"><span className="spinner" /></div>
        : !rows.length ? <p className="muted">{all.length ? "No matches." : 'Nothing here. Titles you mark "Not for me" in For You appear here.'}</p>
        : (
          <div className="rows columns">{rows.map((r) => (
            <ListRow key={titleId(r.t)} cover={r.media ? thumbURL(r.media) : resized(r.t.posterURL, "w185")} icon={isMovie(r.t) ? "film" : "tv"} title={r.name}
              subtitle={r.media ? [formatLabel(r.media), seasonLabel(r.media)].filter(Boolean).join(" · ") : metaLine(r.t)} notOnServer={model.reco.ready && !r.item}
              onOpen={() => { if (r.item) navigate(routeFor(r.item)); else ui.openSheet({ kind: "tmdb", item: r.t }); }}
              onMenu={(e) => menuAt(e, r.name, isMovie(r.t), turnedDownActions(model, r.t, "notforme"), r.t.overview)}
              badges={<><ScoreBadge score={r.score} /><MatchBadge value={r.match} /><ExternalAgeBubble t={r.t} /></>} />
          ))}</div>
        )}
      <p className="footnote">Right-click a title to bring it back. For titles on your server, Not for me is Jellyfin's own thumbs-down: undo it on the title's page.</p>
    </div>
  );
}

/** What a turned-down pick offers (the iPhone's long-press menu): undo, My List, details. */
function turnedDownActions(model: ReturnType<typeof useModel>, t: ExternalTitle, tab: ExternalListName): MenuAction[] {
  const onList = isAniList(t) ? model.anilist.isPlanned(t.sourceId) : !!model.storage?.hasTitle(t);
  return [
    { label: tab === "notforme" ? "Undo Not for me" : "Undo Already seen", icon: "undo", run: () => void titleAction(model, t, tab === "notforme" ? "undoNotForMe" : "undoSeen") },
    { label: onList ? "Remove from My List" : "Add to My List", icon: "bookmark", run: () => void titleAction(model, t, "myList") },
    { label: "Details", icon: "info", run: () => ui.openSheet({ kind: "tmdb", item: t }) },
  ];
}

/** A My List pick's menu (as on the iPhone): remove it, or mark it seen / not for me. */
export function myListActions(model: ReturnType<typeof useModel>, t: ExternalTitle): MenuAction[] {
  return [
    { label: "Details", icon: "info", run: () => ui.openSheet({ kind: "tmdb", item: t }) },
    { label: isAniList(t) ? "Remove from AniList Planning" : "Remove from My List", icon: "bookmark", danger: true, run: () => void titleAction(model, t, "myList") },
    { label: "Already seen", icon: "eye", run: () => void titleAction(model, t, "seen") },
    { label: "Not for me", icon: "thumbsDown", run: () => void titleAction(model, t, "notForMe") },
  ];
}

/** Counts for the sidebar: Planning on Anime lists, and My List's movies and shows. */
export function listCounts(model: ReturnType<typeof useModel>) {
  const st = model.storage;
  let movies = 0, shows = 0;
  for (const e of st?.myList ?? []) {
    if (e.external) { if (!isAniList(e.external)) { if (isMovie(e.external)) movies++; else shows++; } continue; }
    const item = e.serverId ? model.reco.byId.get(e.serverId) : undefined;
    if (!item || inAnimeLibrary(model, item.Id)) continue;
    if (item.Type === "Movie") movies++; else if (item.Type === "Series") shows++;
  }
  return { anime: model.anilist.loggedIn ? model.anilist.showCount("PLANNING") + serverAnimeCount(model) : 0, movies, shows, notForMe: (st?.notForMe.length ?? 0) + model.anilist.notForMeTitles.length };
}

/** Anime-library titles on My List that aren't on your AniList list (they show under Planning). */
let animeCountCache: { entries: unknown; list: unknown; owned: unknown; count: number } | null = null;
function serverAnimeCount(model: ReturnType<typeof useModel>) {
  const ani = model.anilist, list = model.storage?.myList ?? [], owned = model.reco.owned;
  if (animeCountCache && animeCountCache.entries === ani.entries && animeCountCache.list === list && animeCountCache.owned === owned) return animeCountCache.count;
  const index = ani.ownedIndex();
  const onAniList = new Set(ani.entries.flatMap((e) => { const o = index.find(e.media); return o ? [o.Id] : []; }));
  const count = list.filter((e) => e.serverId && model.reco.byId.has(e.serverId) && inAnimeLibrary(model, e.serverId) && !onAniList.has(e.serverId)).length;
  animeCountCache = { entries: ani.entries, list, owned, count };
  return count;
}
