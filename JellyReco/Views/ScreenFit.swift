import SwiftUI
import UIKit

/// The same app on every iPhone: on a narrower screen everything is smaller, not laid out differently.
/// Made for the largest iPhone (440 points wide); there, and on anything wider, nothing changes.
@MainActor
enum ScreenFit {
    private static let designWidth: CGFloat = 440
    private static var known: CGFloat?

    /// 1 on the largest iPhone, less on a narrower one.
    static var scale: CGFloat {
        if let known { return known }
        guard let screen = UIApplication.shared.connectedScenes.lazy.compactMap({ ($0 as? UIWindowScene)?.screen }).first else { return 1 }
        return measure(screen)
    }

    @discardableResult
    private static func measure(_ screen: UIScreen) -> CGFloat {
        let scale = min(1, min(screen.bounds.width, screen.bounds.height) / designWidth)
        known = scale
        return scale
    }

    /// How far a button's text may shrink to stay on one line: a little further on a narrower screen (iOS' text sizes go in steps).
    static var minimumTextScale: CGFloat { scale == 1 ? 0.8 : 0.7 }

    /// A width or height made for the largest iPhone, on this one.
    static func x(_ size: CGFloat) -> CGFloat { scale == 1 ? size : (size * scale).rounded() }

    /// Text, icons and buttons: iOS' own text sizes, a step or more below the one you chose (which still counts).
    /// Set on the scene, so every page, sheet and menu follows.
    static func start() {
        let center = NotificationCenter.default
        center.addObserver(forName: UIScene.willConnectNotification, object: nil, queue: .main) { note in
            nonisolated(unsafe) let scene = note.object as? UIWindowScene
            MainActor.assumeIsolated { if let scene { apply(to: scene) } }
        }
        center.addObserver(forName: UIContentSizeCategory.didChangeNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated {
                for scene in UIApplication.shared.connectedScenes { if let scene = scene as? UIWindowScene { apply(to: scene) } }
            }
        }
    }

    private static func apply(to scene: UIWindowScene) {
        let fewer = steps(measure(scene.screen))
        guard fewer > 0 else { return }
        scene.traitOverrides.preferredContentSizeCategory = smaller(UIApplication.shared.preferredContentSizeCategory, by: fewer)
    }

    /// iOS' text sizes are about a point apart (17 is the usual one).
    static func steps(_ scale: CGFloat) -> Int {
        let points = 17 * (1 - scale)
        return points < 0.5 ? 0 : Int(points.rounded(.up))
    }

    /// The accessibility sizes stay as they are: whoever picked one needs it.
    static func smaller(_ chosen: UIContentSizeCategory, by steps: Int) -> UIContentSizeCategory {
        let sizes: [UIContentSizeCategory] = [.extraSmall, .small, .medium, .large, .extraLarge, .extraExtraLarge, .extraExtraExtraLarge]
        guard let at = sizes.firstIndex(of: chosen) else { return chosen }
        return sizes[max(0, at - steps)]
    }
}
