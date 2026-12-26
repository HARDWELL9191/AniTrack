// For You's search: any title by name, to plan it right away. It follows the library picked above:
// Anime and Anime Movies search AniList (Plan to watch: your Planning list), movie and show libraries
// TMDB (My List), All everything. Anime always go to AniList once you're logged in, so those libraries
// show them from AniList too, never twice.

import { useEffect, useState } from "react";
import { ageBucket } from "../core/age";
import { aniListLibrary, formatLabel, LIST_STATUSES, type Media, seasonLabel, thumbURL } from "../core/anilist";
import { pseudoItem } from "../core/discovery";
import { type ExternalTitle, isAnime, isMovie, metaLine, resized, titleId } from "../core/titles";
import type { Item } from "../core/types";
import { Empty, ErrorNote, Spinner, useLoad } from "./components";
import { AniListAgeBubble, titleAction } from "./foryou";
import { ListRow, MatchBadge, menuAt, ScoreBadge } from "./lists";
import { type MenuAction, routeFor, ui, useModel, useNavigate } from "./state";

/** Movies, shows or both, and whether only anime. */
export function searchScope(source: { id: string; name: string; collectionType?: string | null } | undefined) {
  const anime = aniListLibrary(source?.name);
  if (anime) return { animeOnly: true, movies: anime === "movies" };
  const type = source?.collectionType;
  return { animeOnly: false, movies: type === "movies" ? true : type === "tvshows" ? false : null };
}

export function useDebounced(text: string, ms = 350) {
  const [value, setValue] = useState(text.trim());
  useEffect(() => { const t = setTimeout(() => setValue(text.trim()), ms); return () => clearTimeout(t); }, [text, ms]);
  return value;
}

type Hit = { t: ExternalTitle; media?: Media };

export function ForYouSearch({ query, animeOnly, movies }: { query: string; animeOnly: boolean; movies: boolean | null }) {
  const model = useModel();
  const ani = model.anilist;
  useEffect(() => { ani.syncAccount(); void model.reco.ensure().then(() => model.notify()).catch(() => {}); }, [model, ani]);
  const { data, error, loading } = useLoad(async (): Promise<Hit[]> => {
    const withAni = animeOnly || ani.loggedIn;
    const tmdb = !animeOnly && model.tmdb.configured ? [...(movies !== false ? [false] : []), ...(movies !== true ? [true] : [])] : [];
    const [anime, ...titles] = await Promise.allSettled([withAni ? ani.search(query, movies) : Promise.resolve([] as Media[]), ...tmdb.map((tv) => model.tmdb.titles(query, tv))]);
    const lists: Hit[][] = [];
    for (const r of titles) if (r.status === "fulfilled") lists.push((r.value as ExternalTitle[]).filter((t) => !(withAni && isAnime(t))).map((t) => ({ t })));
    if (anime.status === "fulfilled") lists.push((anime.value as Media[]).map((m) => ({ t: ani.title(m), media: m })));
    if (!lists.length) throw (anime as PromiseRejectedResult).reason ?? new Error("The search didn't answer.");
    // The best of each site in turn, so neither buries the other's.
    const out: Hit[] = [];
    for (let i = 0; i < Math.max(...lists.map((l) => l.length)); i++) for (const l of lists) if (l[i]) out.push(l[i]);
    return out;
  }, [query, animeOnly, movies, ani.loggedIn]);

  if (error) return <ErrorNote text={error} />;
  if (loading) return <Spinner />;
  if (!data?.length) return <Empty icon="search" title={`Nothing for "${query}"`} text="Try another spelling or fewer words." />;

  return <div className="rows columns">{data.map((h) => <Result key={titleId(h.t)} hit={h} />)}</div>;
}

/** One result: the lists' row with everything the lists show, and a button to plan it. */
function Result({ hit: { t: found, media } }: { hit: Hit }) {
  const model = useModel();
  const navigate = useNavigate();
  const ani = model.anilist, st = model.storage;
  const [busy, setBusy] = useState(false);
  // TMDB's search leaves out the age rating, runtime, seasons and keywords (which the match uses).
  const { data: details } = useLoad(async () => (media || !model.tmdb.configured ? null : model.tmdb.details(found)), [titleId(found)]);
  const t = details ?? found, id = titleId(t), c = model.discoveryContext();
  const owned: Item | undefined = !model.reco.ready ? undefined : media ? ani.ownedIndex().find(media) : c ? model.discovery.ownedItem(c, t) : undefined;
  const status = media ? ani.entry(media.id)?.status : undefined;
  const onList = media ? status === "PLANNING" : !!st?.hasTitle(t);
  const other = status && status !== "PLANNING" ? LIST_STATUSES.find((s) => s.status === status) : undefined;
  const seen = !media && !!st?.seenElsewhere.some((x) => titleId(x) === id);
  // A For You pick keeps the match its card shows; anything else is measured like your own library.
  const match = media ? ani.match(media) : owned ? model.reco.match(owned)
    : [...model.discovery.picks.values()].flat().find((p) => titleId(p.title) === id)?.match ?? (model.reco.ready ? model.reco.match({ ...pseudoItem(t), Id: id, Type: isMovie(t) ? "Movie" : "Series" }) : null);
  const age = ageBucket(owned?.OfficialRating ?? t.ageRating);
  const sheet = () => ui.openSheet({ kind: "tmdb", item: t });
  const open = () => { if (owned) navigate(routeFor(owned)); else sheet(); };
  const act = async (what: "myList" | "seen" | "notForMe") => { setBusy(true); try { await titleAction(model, t, what); } finally { setBusy(false); } };
  // On your server: opens it. Already on a list: says which. Anything else: plan it.
  const action = owned ? { label: "On your server", icon: "play", run: open }
    : other ? { label: other.label, icon: other.icon, on: true, run: sheet }
    : seen ? { label: "Already seen", icon: "eye", on: true, run: sheet }
    : { label: media ? (onList ? "Planned" : "Plan to watch") : onList ? "On My List" : "Add to My List", icon: onList ? "check" : "plus", on: onList, busy, run: () => void act("myList") };
  const menu: MenuAction[] = [
    ...(owned ? [{ label: "Open on your server", icon: "play", run: open }] : []),
    { label: "Details", icon: "info", run: sheet },
    { label: "Already seen", icon: "eye", run: () => void act("seen") },
    { label: "Not for me", icon: "thumbsDown", run: () => void act("notForMe") },
  ];
  return (
    <ListRow cover={media ? thumbURL(media) : resized(t.posterURL, "w185")} icon={isMovie(t) ? "film" : "tv"} title={media ? ani.titleOf(media) : t.title}
      subtitle={media ? [formatLabel(media), seasonLabel(media)].filter(Boolean).join(" · ") : metaLine(t)} action={action}
      notOnServer={model.reco.ready && !owned} onOpen={open} onMenu={(e) => menuAt(e, t.title, isMovie(t), menu)}
      badges={<><ScoreBadge score={media ? media.averageScore : t.score ? Math.round(t.score * 10) : null} /><MatchBadge value={match} />{media ? <AniListAgeBubble id={media.id} /> : age && <span className="bubble bubble-age">{age}</span>}</>} />
  );
}
