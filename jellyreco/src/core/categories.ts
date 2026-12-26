// Not for me's types and categories (the iPhone's NotForMeCategories.swift does the same).
import { type ExternalTitle, isAnime, isMovie } from "./titles";

export type TitleType = "movie" | "show" | "anime" | "animeMovie";

export const titleType = (t: ExternalTitle): TitleType => (isAnime(t) ? (isMovie(t) ? "animeMovie" : "anime") : isMovie(t) ? "movie" : "show");

/** AniList genres only anime has. (AniList's tags, such as Isekai, are anime's too.) */
const ANIME_ONLY = new Set(["Ecchi", "Hentai", "Mahou Shoujo", "Mecha", "Slice of Life"]);
/** TMDB genres only TV shows or only movies have. */
const TMDB_ONLY = new Set(["Kids", "News", "Reality", "Soap", "Talk", "TV Movie"]);
/** TMDB's names for genres the others call something else. */
const SHARED: Record<string, string[]> = {
  "Science Fiction": ["Sci-Fi"], "Sci-Fi & Fantasy": ["Sci-Fi", "Fantasy"], "Action & Adventure": ["Action", "Adventure"], "War & Politics": ["War"],
};

/** The categories a title counts under: with a type picked, its own genres and anime tags; with every
 *  type shown, only what all types share, under one name. */
export function categoriesOf(genres: string[], tags: string[], everyType: boolean): string[] {
  if (!everyType) return [...genres, ...tags];
  return [...new Set(genres.filter((g) => !ANIME_ONLY.has(g) && !TMDB_ONLY.has(g)).flatMap((g) => SHARED[g] ?? [g]))];
}
