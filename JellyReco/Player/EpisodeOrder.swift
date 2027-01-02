import Foundation

enum EpisodeOrder {
    /// What plays after an episode, from the episodes the server lists after it. Specials after the last regular
    /// episode don't count: the show ends there. Ones between regular episodes stay where the server puts them, and
    /// from a special it goes on to the next ones.
    static func following<E>(_ after: [E], from current: E, isSpecial: (E) -> Bool) -> [E] {
        guard !isSpecial(current) else { return after }
        guard let last = after.lastIndex(where: { !isSpecial($0) }) else { return [] }
        return Array(after[...last])
    }
}
