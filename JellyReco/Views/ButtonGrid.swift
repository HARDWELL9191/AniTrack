import SwiftUI

/// Buttons side by side, all the same size, every text on one line and never cut off.
///
/// When a text doesn't fit, the whole group changes together, never one button by itself:
/// less empty space, then slightly smaller text (down to 85 %), then no icons, and one button per
/// row only when nothing else fits (very large text).
struct ButtonGrid<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        // The first one whose texts all fit is shown.
        ViewThatFits(in: .horizontal) {
            grid(.init())
            grid(.init(tight: true))
            grid(.init(tight: true, textScale: 0.92))
            grid(.init(tight: true, textScale: 0.85))
            grid(.init(tight: true, textScale: 0.92, icons: false))
            grid(.init(tight: true, textScale: 0.85, icons: false))
            grid(.init(), columns: 1)
        }
    }

    private func grid(_ fit: ButtonFit, columns: Int = 2) -> some View {
        EqualButtons(columns: columns) { content() }.environment(\.buttonFit, fit)
    }
}

struct ButtonFit: Equatable {
    var tight = false
    var textScale: CGFloat = 1
    var icons = true
}

extension EnvironmentValues {
    @Entry var buttonFit = ButtonFit()
}

/// The text and icon of a button in a ButtonGrid.
struct GridButtonLabel: View {
    let text: String
    let symbol: String
    @Environment(\.buttonFit) private var fit
    @Environment(\.font) private var font

    init(_ text: String, _ symbol: String) { self.text = text; self.symbol = symbol }

    var body: some View {
        HStack(spacing: fit.tight ? 6 : 10) {
            if fit.icons { Image(systemName: symbol).accessibilityHidden(true) }
            Text(text).lineLimit(1).fixedSize()
        }
        .font(fit.textScale == 1 ? font : (font ?? .body).scaled(by: fit.textScale))
        .padding(.horizontal, fit.tight ? -8 : 0)   // into the button's own side padding
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

extension View {
    /// This button gets a row of its own in a ButtonGrid (its neighbour isn't there).
    func fullButtonRow(_ on: Bool) -> some View { layoutValue(key: FullButtonRow.self, value: on) }
}

private struct FullButtonRow: LayoutValueKey {
    static let defaultValue = false
}

/// Columns of one width and rows of one height: the widest and the tallest button decide.
private struct EqualButtons: Layout {
    let columns: Int
    var spacing: CGFloat = 10

    private func rows(_ subviews: Subviews) -> [[LayoutSubview]] {
        var rows: [[LayoutSubview]] = []
        var open = false
        for view in subviews {
            if columns == 1 || view[FullButtonRow.self] {
                rows.append([view])
                open = false
            } else if open {
                rows[rows.count - 1].append(view)
                open = rows[rows.count - 1].count < columns
            } else {
                rows.append([view])
                open = true
            }
        }
        return rows
    }

    private func rowHeight(_ subviews: Subviews) -> CGFloat {
        subviews.map { $0.sizeThatFits(.unspecified).height }.max() ?? 0
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let count = CGFloat(rows(subviews).count)
        let height = count * rowHeight(subviews) + max(0, count - 1) * spacing
        // Asked for its own width: what every text needs on one line, in columns of one width.
        let shared = subviews.filter { !$0[FullButtonRow.self] }.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
        let full = subviews.filter { $0[FullButtonRow.self] }.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
        let own = max(full, shared * CGFloat(columns) + spacing * CGFloat(columns - 1))
        guard let width = proposal.width, width.isFinite else { return CGSize(width: own, height: height) }
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let height = rowHeight(subviews)
        let columnWidth = (bounds.width - spacing * CGFloat(columns - 1)) / CGFloat(columns)
        for (r, row) in rows(subviews).enumerated() {
            let width = row.count == 1 ? bounds.width : columnWidth
            for (c, view) in row.enumerated() {
                view.place(at: CGPoint(x: bounds.minX + CGFloat(c) * (columnWidth + spacing), y: bounds.minY + CGFloat(r) * (height + spacing)),
                           anchor: .topLeading, proposal: ProposedViewSize(width: width, height: height))
            }
        }
    }
}
