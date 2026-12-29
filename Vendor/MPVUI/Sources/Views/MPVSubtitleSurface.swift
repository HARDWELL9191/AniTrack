// JellyReco: subtitles on a surface of their own, so they stay where they are while the video is zoomed.
#if os(iOS)
import SwiftUI
import UIKit

/// Shows the subtitles of a player with native video output. Put it above ``MPVVideoPlayer`` at the size
/// the picture has unzoomed: the video can then change its size without moving or resizing them.
/// Without it, subtitles are drawn on the video view. Not used by the Metal output.
@MainActor
public struct MPVSubtitleSurface: View {
    private let player: MPVPlayer

    public init(player: MPVPlayer) { self.player = player }

    public var body: some View {
        // Another video surface (AirPlay) is showing: it has its own subtitles.
        let covered = player.externalPlayback.isPreparing || player.externalPlayback.isPrepared
        Representable(player: player)
            .id(ObjectIdentifier(player))
            .opacity(covered ? 0 : 1)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private struct Representable: UIViewRepresentable {
        let player: MPVPlayer

        func makeUIView(context _: Context) -> MPVSubtitleHostView { MPVSubtitleHostView(player: player) }
        func updateUIView(_: MPVSubtitleHostView, context _: Context) {}
        static func dismantleUIView(_ view: MPVSubtitleHostView, coordinator _: ()) { view.leave() }
    }
}

@MainActor
final class MPVSubtitleHostView: UIView {
    private weak var player: MPVPlayer?

    init(player: MPVPlayer) {
        self.player = player
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        backgroundColor = .clear
    }

    @available(*, unavailable)
    required init?(coder _: NSCoder) { fatalError("init(coder:) has not been implemented") }

    /// On screen with a size: the subtitles belong here.
    var isUsable: Bool { window != nil && bounds.width > 0 && bounds.height > 0 }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard let player else { return }
        if window != nil {
            player.subtitleHost = self
        } else if player.subtitleHost === self {
            player.subtitleHost = nil
        }
        player.nativeVideoSurface?.updateRenderingConfiguration()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        // The picture's shape became known, or the screen turned.
        player?.nativeVideoSurface?.updateRenderingConfiguration()
    }

    func leave() {
        guard let player, player.subtitleHost === self else { return }
        player.subtitleHost = nil
        player.nativeVideoSurface?.updateRenderingConfiguration()
    }
}
#endif
