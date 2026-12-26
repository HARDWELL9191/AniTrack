import Foundation

/// Not for me's types and categories (the PC app's core/categories.ts does the same).
enum TitleType: String, CaseIterable, Identifiable {
    case all, movie, show, anime, animeMovie
    var id: String { rawValue }
    var label: String {
        switch self {
        case .all: "All types"
        case .movie: "Movies"
        case .show: "TV shows"
        case .anime: "Anime"
        case .animeMovie: "Anime movies"
        }
    }
    var symbol: String {
        switch self {
        case .all: "line.3.horizontal.decrease"
        case .movie, .animeMovie: "film"
        case .show: "tv"
        case .anime: "sparkles"
        }
    }

    init(of t: ExternalTitle) {
        self = t.isAnime ? (t.isMovie ? .animeMovie : .anime) : (t.isMovie ? .movie : .show)
    }
}

enum TitleCategories {
    /// AniList genres only anime has. (AniList's tags, such as Isekai, are anime's too.)
    private static let animeOnly: Set<String> = ["Ecchi", "Hentai", "Mahou Shoujo", "Mecha", "Slice of Life"]
    /// TMDB genres only TV shows or only movies have.
    private static let tmdbOnly: Set<String> = ["Kids", "News", "Reality", "Soap", "Talk", "TV Movie"]
    /// TMDB's names for genres the others call something else.
    private static let shared: [String: [String]] = [
        "Science Fiction": ["Sci-Fi"], "Sci-Fi & Fantasy": ["Sci-Fi", "Fantasy"],
        "Action & Adventure": ["Action", "Adventure"], "War & Politics": ["War"],
    ]
    /// The popular tags the Anime lists' category menu shows.
    static let tags = Set(AnimeCategory.featured.filter { $0.kind == .tag }.map(\.name))

    /// The categories a title counts under: with a type picked, its own genres and anime tags; with
    /// every type shown, only what all types share, under one name.
    static func of(genres: [String], tags: [String], everyType: Bool) -> Set<String> {
        guard everyType else { return Set(genres + tags) }
        return Set(genres.filter { !animeOnly.contains($0) && !tmdbOnly.contains($0) }.flatMap { shared[$0] ?? [$0] })
    }
}
