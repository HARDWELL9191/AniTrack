import SwiftUI
import UIKit

// MARK: - Tinted Liquid Glass button (instead of the flat blue .glassProminent)

/// A prominent button that is real Liquid Glass: refractive glass tinted with the accent colour
/// (the same recipe AniReco uses for its accent glass), white label, presses like glass.
struct TintedGlassButtonStyle: ButtonStyle {
    var tint: Color = Theme.accent

    func makeBody(configuration: Configuration) -> some View {
        TintedGlassBody(configuration: configuration, tint: tint)
    }

    private struct TintedGlassBody: View {
        let configuration: ButtonStyleConfiguration
        let tint: Color
        @Environment(\.isEnabled) private var isEnabled
        @Environment(\.controlSize) private var controlSize

        var body: some View {
            let vertical: CGFloat = controlSize == .large ? 14 : (controlSize == .small || controlSize == .mini ? 7 : 10)
            let horizontal: CGFloat = controlSize == .small || controlSize == .mini ? 12 : 18
            configuration.label
                .font((controlSize == .small || controlSize == .mini ? Font.subheadline : .body).weight(.semibold))
                .foregroundStyle(.white)
                .padding(.vertical, vertical)
                .padding(.horizontal, horizontal)
                .contentShape(Capsule())
                // Not .interactive(): a button style shouldn't add its own touch handling.
                .glassEffect(.regular.tint(tint.opacity(isEnabled ? 0.65 : 0.25)), in: .capsule)
                .opacity(isEnabled ? 1 : 0.55)
                .scaleEffect(configuration.isPressed ? 0.97 : 1)
                .animation(.snappy(duration: 0.15), value: configuration.isPressed)
        }
    }
}

extension ButtonStyle where Self == TintedGlassButtonStyle {
    /// Accent-tinted Liquid Glass (use instead of `.glassProminent`).
    static var tintedGlass: TintedGlassButtonStyle { TintedGlassButtonStyle() }
    static func tintedGlass(_ tint: Color) -> TintedGlassButtonStyle { TintedGlassButtonStyle(tint: tint) }
}

// MARK: - Glass segmented control

/// A few choices side by side in Liquid Glass, matching the glass dropdowns around it and the tab
/// bar: a clear glass bar, and a lighter pill with the label in the accent colour that slides to
/// the chosen one (instead of the system's flat grey segments).
struct GlassSegments<Value: Hashable>: View {
    let options: [(value: Value, label: String)]
    @Binding var selection: Value
    @Namespace private var glass

    var body: some View {
        HStack(spacing: 0) {
            ForEach(options, id: \.value) { option in
                let chosen = option.value == selection
                Button {
                    withAnimation(.snappy(duration: 0.28)) { selection = option.value }
                } label: {
                    Text(option.label)
                        .font(.footnote.weight(.semibold))
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .foregroundStyle(chosen ? AnyShapeStyle(Theme.accent) : AnyShapeStyle(.primary))
                        .padding(.horizontal, 6)
                        .frame(maxWidth: .infinity, minHeight: 34)
                        .background {
                            if chosen {
                                Capsule().fill(.primary.opacity(0.14))
                                    .overlay { Capsule().strokeBorder(.white.opacity(0.18), lineWidth: 0.5) }
                                    .matchedGeometryEffect(id: "pill", in: glass)
                            }
                        }
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(chosen ? .isSelected : [])
            }
        }
        .padding(4)
        .glassEffect(.regular.interactive(), in: .capsule)
    }
}

// MARK: - Dropdowns (AniReco)

extension View {
    /// AniReco's one height for every glass dropdown button (category, season, status…):
    /// the height of a bookmark icon, whatever the label shows.
    func menuButtonHeight() -> some View {
        ZStack {
            Image(systemName: "bookmark.fill").hidden()
            self
        }
    }
}

/// AniReco's dropdown label: optional leading icon, text, chevron.
struct DropdownLabel: View {
    let text: String
    var symbol: String? = nil
    /// Shown after the text and never cut off (the text shortens first).
    var count: Int? = nil
    var body: some View {
        HStack(spacing: 6) {
            if let symbol { Image(systemName: symbol) }
            Text(text).lineLimit(1)
            if let count { Text("(\(count))").lineLimit(1).fixedSize().layoutPriority(1) }
            Image(systemName: "chevron.down").font(.caption.weight(.semibold))
        }
        .menuButtonHeight()
        .font(.subheadline.weight(.semibold))
    }
}

// MARK: - Keyboard (AniReco: a Done bar, Return closes it, scrolling closes it)

extension View {
    /// Adds AniReco's "Done" bar above the keyboard and lets scrolling dismiss it.
    /// Put it once per screen (inside its NavigationStack).
    func keyboardDoneBar() -> some View {
        self
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { Keyboard.dismiss() }.fontWeight(.semibold)
                }
            }
    }
}

enum Keyboard {
    @MainActor static func dismiss() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
}

/// Tapping anywhere outside a text field closes the keyboard (installed once on the window).
struct KeyboardDismissOnTapOutside: UIViewRepresentable {
    func makeUIView(context: Context) -> UIView {
        let view = InstallerView()
        view.isUserInteractionEnabled = false
        return view
    }
    func updateUIView(_ uiView: UIView, context: Context) {}

    final class InstallerView: UIView, UIGestureRecognizerDelegate {
        private weak var installedOn: UIWindow?
        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard let window, installedOn !== window else { return }
            installedOn = window
            let tap = UITapGestureRecognizer(target: self, action: #selector(tapped))
            tap.cancelsTouchesInView = false
            tap.requiresExclusiveTouchType = false
            tap.delegate = self
            window.addGestureRecognizer(tap)
        }
        @objc private func tapped() { window?.endEditing(true) }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            // Only while typing, and never for taps on a text field / text view itself.
            var v: UIView? = touch.view
            while let current = v {
                if current is UITextField || current is UITextView || current is UISearchBar { return false }
                v = current.superview
            }
            return true
        }
        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    }
}

// MARK: - Settings rows (Apple's Settings look)

/// A dropdown row like Apple's Settings: title (and help) on the left, the grey value with its
/// chevrons on the right — never a value wrapped onto its own line.
struct MenuPickerRow<Value: Hashable, Options: View>: View {
    let title: String
    var help: String? = nil
    @Binding var selection: Value
    @ViewBuilder let options: () -> Options

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            LabelValueRowLayout(spacing: 12) {
                Text(title)   // wraps onto more lines, never "Hardware accel…"
                Picker(title, selection: $selection, content: options)
                    .labelsHidden()
                    .pickerStyle(.menu)
                    .tint(Color.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)   // a shortened value keeps its end, e.g. "(YADIF)"
            }
            // Help spans the whole row underneath, like Apple's footnotes.
            if let help { Text(help).font(.caption).foregroundStyle(.secondary) }
        }
    }
}

/// A title on the left and a value on the right. The value gets its full width while both fit
/// side by side; when they don't, the title keeps at least `minLabelShare` of the row (and wraps)
/// and the value is shortened, so a long value can't squeeze the title into a column one
/// letter wide.
private struct LabelValueRowLayout: Layout {
    var spacing: CGFloat = 12
    var minLabelShare: CGFloat = 0.4

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard subviews.count == 2 else { return .zero }
        let label = subviews[0].sizeThatFits(.unspecified)
        let value = subviews[1].sizeThatFits(.unspecified)
        guard let width = proposal.width, width.isFinite else {
            return CGSize(width: label.width + spacing + value.width, height: max(label.height, value.height))
        }
        let (labelWidth, valueWidth) = widths(in: width, label: label.width, value: value.width)
        let labelHeight = subviews[0].sizeThatFits(ProposedViewSize(width: labelWidth, height: nil)).height
        let valueHeight = subviews[1].sizeThatFits(ProposedViewSize(width: valueWidth, height: nil)).height
        return CGSize(width: width, height: max(labelHeight, valueHeight))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard subviews.count == 2 else { return }
        let (labelWidth, valueWidth) = widths(in: bounds.width,
                                              label: subviews[0].sizeThatFits(.unspecified).width,
                                              value: subviews[1].sizeThatFits(.unspecified).width)
        subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading,
                          proposal: ProposedViewSize(width: labelWidth, height: nil))
        subviews[1].place(at: CGPoint(x: bounds.maxX, y: bounds.midY), anchor: .trailing,
                          proposal: ProposedViewSize(width: valueWidth, height: nil))
    }

    private func widths(in width: CGFloat, label: CGFloat, value: CGFloat) -> (label: CGFloat, value: CGFloat) {
        let available = max(0, width - spacing)
        let valueWidth = min(value, max(available - label, available * (1 - minLabelShare)))
        return (available - valueWidth, valueWidth)
    }
}

/// A menu entry (Settings, Dashboard): the icon in the app's purple accent.
struct MenuLabel: View {
    let title: String
    let symbol: String
    init(_ title: String, _ symbol: String) { self.title = title; self.symbol = symbol }
    var body: some View {
        Label { Text(title) } icon: { Image(systemName: symbol).foregroundStyle(Theme.accent) }
    }
}

// MARK: - Green switches (like the PC version)

/// Every switch in the app is green when on. Applied once at the root; all toggles inherit it.
struct GreenSwitchToggleStyle: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Toggle(configuration)
            .toggleStyle(.switch)
            .tint(.green)
    }
}
