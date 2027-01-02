import AVKit
import MediaPlayer
import MPVUI
import SwiftUI
import UIKit

/// The full-screen player. Same layout and controls as Apple's iOS 26 player (glass circles,
/// thin timeline, Speed / Audio & Subtitles / More menus), with mpv underneath so every file
/// plays directly, plus a few extras: two subtitles at once, sync, skip intro, next episode.
struct PlayerScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    let request: PlaybackRequest

    @State private var controller: PlaybackController?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let controller {
                PlayerContent(controller: controller, close: close)
            } else {
                ProgressView().tint(.white)
            }
        }
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .preferredColorScheme(.dark)
        .task {
            guard controller == nil else { return }
            // Signed out (or the account changed) before the player opened: nothing to play.
            guard let client = model.client else { dismiss(); return }
            let c = PlaybackController(request: request, model: model, client: client)
            c.player.pictureInPicture.allowsAutomaticStartFromInline = model.settings.pipAutomatically
            controller = c
            OrientationLock.enterPlayer(landscape: model.settings.startInLandscape)
            UIApplication.shared.isIdleTimerDisabled = true
            await c.start()
        }
        // Closed some other way than the close button (signed out, account switched): stop playing,
        // and let the screen sleep and the app go back to portrait as close() does.
        .onDisappear {
            guard let c = controller else { return }
            Task { await c.stop() }
            UIApplication.shared.isIdleTimerDisabled = false
            OrientationLock.exitPlayer()
        }
        // Paused, or ended with nothing after it: the screen may sleep as usual.
        .onChange(of: controller?.keepsScreenOn) { _, on in
            guard let on else { return }
            UIApplication.shared.isIdleTimerDisabled = on
        }
        .onChange(of: controller?.hasFinished) { _, finished in
            if finished == true { close() }
        }
        .onChange(of: scenePhase) { _, phase in
            guard let c = controller else { return }
            if phase == .background && !model.settings.backgroundAudio && !c.player.pictureInPicture.isActive
                && !(model.settings.pipAutomatically && c.usesNativeOutput) && !c.isOnAirPlay {
                c.pause()
            }
        }
    }

    private func close() {
        Task {
            await controller?.stop()   // returns at once; the server is told in the background
            UIApplication.shared.isIdleTimerDisabled = false
            OrientationLock.exitPlayer()
            dismiss()
        }
    }
}

// MARK: - Orientation

/// The app is portrait; the player unlocks landscape while it's open.
enum OrientationLock {
    @MainActor static var mask: UIInterfaceOrientationMask = .portrait

    @MainActor static func enterPlayer(landscape: Bool) {
        mask = .allButUpsideDown
        if landscape { request(.landscape) }
    }

    @MainActor static func exitPlayer() {
        rotationLocked = false
        mask = .portrait
        request(.portrait)
    }

    /// Rotation lock (the player's ⋯ menu): the picture stays the way it is now, whichever way
    /// the phone is turned, until unlocked (or the player closes).
    @MainActor private(set) static var rotationLocked = false

    @MainActor static func setRotationLocked(_ on: Bool) {
        rotationLocked = on
        if on {
            let current = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first?.effectiveGeometry.interfaceOrientation
            switch current {
            case .landscapeLeft: mask = .landscapeLeft
            case .landscapeRight: mask = .landscapeRight
            default: mask = .portrait
            }
        } else {
            mask = .allButUpsideDown
        }
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
        scene.keyWindow?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
    }

    @MainActor static func request(_ orientations: UIInterfaceOrientationMask) {
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
        scene.requestGeometryUpdate(.iOS(interfaceOrientations: orientations)) { _ in }
        scene.keyWindow?.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations()
    }

    @MainActor static var isLandscape: Bool {
        (UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first?.effectiveGeometry.interfaceOrientation.isLandscape) ?? false
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        MainActor.assumeIsolated { OrientationLock.mask }
    }
}

enum PlayerPanel: String, Identifiable {
    case chapters, episodes
    var id: String { rawValue }
}

// MARK: - Content

private struct PlayerContent: View {
    @Environment(AppModel.self) private var model
    let controller: PlaybackController
    let close: () -> Void

    @State private var showControls = true
    /// The segment whose skip button has had its time on screen (or was put away with the controls):
    /// from then on it only shows while the controls do, as on Netflix.
    @State private var skipButtonRested: String?
    @State private var skipButtonTask: Task<Void, Never>?
    @State private var hideTask: Task<Void, Never>?
    @State private var panel: PlayerPanel?
    @State private var locked = false
    @State private var layout = ScreenLayout(landscape: true, safe: EdgeInsets())
    /// Playback info stays on screen (also when the controls hide) until its X is tapped, as on the PC.
    @State private var showInfo = false
    /// Rotation lock from the ⋯ menu (OrientationLock keeps the actual mask).
    @State private var rotationLocked = OrientationLock.rotationLocked
    @State private var scrubbing: Double?
    @State private var hud: HUD?
    @State private var hudTask: Task<Void, Never>?
    @State private var pinch: CGFloat?          // live pinch scale (nil when not pinching)
    @State private var volume = SystemVolume()
    /// The volume capsule on its own while the controls are hidden (volume buttons, Control Centre),
    /// like Apple's player; it goes away 1.5 s after the last change.
    @State private var volumePopup = false
    @State private var volumePopupTask: Task<Void, Never>?
    @State private var menuOpen = false

    enum HUD: Equatable {
        case jump(Double), text(String)
    }

    private var player: MPVPlayer { controller.player }
    private var isLoading: Bool { controller.phase == .loading || player.state == .buffering || player.state == .loading }
    private var settings: AppSettings { model.settings }
    private var uiVisible: Bool { showControls || panel != nil || menuOpen || showInfo }

    var body: some View {
        ZStack {
            // Every layer has a fixed z order: without it SwiftUI draws a view that's fading out
            // *below* the others, so the controls vanished at once over the video (the native
            // video view covered them) while over the black bars they still faded out.
            VideoSurface(controller: controller, pinch: pinch)
                .ignoresSafeArea()
                .zIndex(0)

            if controller.isOnAirPlay {
                AirPlayCard(name: controller.airPlayName, connecting: !controller.player.externalPlayback.isActive)
                    .allowsHitTesting(false).transition(.opacity).zIndex(0.5)
            }

            TouchLayer(
                onTap: { toggleControls() },
                onDoubleTap: { side in doubleTap(side) },
                onPinch: { scale, ended in pinchChanged(scale, ended: ended) },
                onSwipeDown: { close() },
                isLocked: locked
            )
            .ignoresSafeArea()
            .zIndex(1)

            if case .failed(let message) = controller.phase {
                ErrorCard(message: message, controller: controller, close: close).zIndex(2)
            } else if isLoading && !(showControls || panel != nil || menuOpen) {
                // Controls hidden: just Apple's spinner, no box.
                ProgressView().controlSize(.large).tint(.white).allowsHitTesting(false).zIndex(2)
            }

            if locked {
                lockedOverlay.zIndex(3)
            } else if showControls || panel != nil || menuOpen {
                controls.transition(.opacity).zIndex(3)
                if panel == nil {
                    // Centred on the screen itself (not between the bars), like Apple's player.
                    transport.transition(.opacity).zIndex(4)
                }
            }

            if !locked { cornerCards.zIndex(5) }
            // Episodes open as a panel on the right of the screen (a vertical list).
            if panel == .episodes && !locked {
                EpisodesStrip(controller: controller) { withAnimation(.snappy) { panel = nil } }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .trailing)
                    .padding(.trailing, 16)
                    .padding(.vertical, 16)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                    .zIndex(6)
            }
            if showInfo && !locked {
                InfoCard(controller: controller) { withAnimation(.snappy) { showInfo = false } }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    .padding(.horizontal, 24)
                    .padding(.top, showControls || panel != nil || menuOpen ? 72 : 16)
                    .transition(.opacity)
                    .zIndex(6)
            }
            if let hud { HUDView(hud: hud).allowsHitTesting(false).transition(.opacity).zIndex(7) }
            if volumePopup && !(showControls || panel != nil || menuOpen) {
                // Exactly where the controls' volume capsule sits (left of the AirPlay button).
                VolumeCapsule(volume: volume)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    .padding(.trailing, (layout.landscape ? 38 : 16) + 44 + 12)
                    .padding(.top, layout.landscape ? 24 : layout.safe.top + 8)
                    .ignoresSafeArea()
                    .allowsHitTesting(!locked)
                    .transition(.opacity)
                    .zIndex(7)
            }
            if controller.askStillWatching { StillWatchingCard(controller: controller, close: close).zIndex(8) }
            VolumeViewHost(volume: volume).frame(width: 1, height: 1).opacity(0.01).allowsHitTesting(false)
        }
        .tint(.white)
        .animation(.easeInOut(duration: 0.25), value: showControls)
        .animation(.easeOut(duration: 0.2), value: hud)
        .animation(.snappy, value: panel)
        .animation(.snappy, value: showInfo)
        .animation(.easeInOut(duration: 0.25), value: volumePopup)
        .onChange(of: volume.shown) { _, _ in showVolumePopup() }
        .alert("AirPlay", isPresented: Binding(get: { controller.airPlayProblem != nil }, set: { if !$0 { controller.airPlayProblem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(controller.airPlayProblem ?? "") }
        // Measured on a view that fills the whole screen, so it sees the real safe area insets.
        .background {
            Color.clear.ignoresSafeArea()
                .onGeometryChange(for: ScreenLayout.self) { ScreenLayout(landscape: $0.size.width > $0.size.height, safe: $0.safeAreaInsets) } action: { layout = $0 }
        }
        .onAppear { scheduleHide(); controller.controlsVisible = uiVisible }
        // Back in the app: the controls are there. On a dark scene it looked as if the app had crashed.
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)) { _ in
            showControls = true
            if player.isPaused { hideTask?.cancel() } else { scheduleHide() }
        }
        // Battery: the controller ticks quickly only while something is on screen (or due).
        .onChange(of: uiVisible) { _, visible in controller.controlsVisible = visible }
        .onChange(of: controller.activeSegment?.id, initial: true) { _, id in armSkipButton(id) }
        .onDisappear { skipButtonTask?.cancel(); volumePopupTask?.cancel() }
        .onChange(of: player.isPaused) { _, paused in if paused { hideTask?.cancel() } else { scheduleHide() } }
        .onChange(of: menuOpen) { _, open in if open { hideTask?.cancel() } else { scheduleHide() } }
    }

    /// A volume change shows the capsule by itself while the controls are hidden (with them up,
    /// their own capsule moves). Every change keeps it up for another 1.5 s.
    private func showVolumePopup() {
        guard !(showControls || panel != nil || menuOpen) || volumePopup else { return }
        volumePopup = true
        volumePopupTask?.cancel()
        volumePopupTask = Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard !Task.isCancelled else { return }
            volumePopup = false
        }
    }

    // MARK: Apple-style controls

    private var controls: some View {
        ZStack {
            // Like Apple's player: the whole picture dims evenly while the controls are up.
            Color.black.opacity(0.3)
                .ignoresSafeArea()
                .allowsHitTesting(false)

            VStack(spacing: 0) {
                topBar
                Spacer()
                if let panel, panel != .episodes { panelView(panel).padding(.bottom, 12) }
                bottomBar
            }
            // Measured from Apple's player: in landscape the controls reach out to 38 pt from the
            // screen's sides (past the safe area) and sit 24 pt from the top and bottom edges; in
            // portrait they stay clear of the Dynamic Island and the home indicator.
            .padding(.horizontal, layout.landscape ? 38 : 16)
            .padding(.top, layout.landscape ? 24 : layout.safe.top + 8)
            // The seek bar (no glass) sits at the height of Apple's player's bar: its centre 46 pt
            // above the screen's bottom (measured). Its 28 pt touch area is centred on it.
            .padding(.bottom, layout.landscape ? 32 : layout.safe.bottom + 8)
            .ignoresSafeArea()
        }
        .foregroundStyle(.white)
        .tint(.white)
    }

    private var topBar: some View {
        HStack(alignment: .top) {
            GlassEffectContainer(spacing: 12) {
                HStack(spacing: 12) {
                    glassCircle("xmark", size: 44, font: .title3, action: close)
                    if player.pictureInPicture.isSupported {
                        glassCircle(player.pictureInPicture.isActive ? "pip.exit" : "pip.enter", size: 44, font: .title3) {
                            player.pictureInPicture.toggle()
                        }
                        .disabled(!player.pictureInPicture.isPossible)
                    }
                }
            }
            Spacer()
            GlassEffectContainer(spacing: 12) {
                HStack(spacing: 12) {
                    VolumeCapsule(volume: volume)
                    MPVRoutePicker(player: player)
                        .frame(width: 44, height: 44)
                        .glassEffect(.regular.interactive(), in: .circle)
                }
            }
        }
    }

    private var transport: some View {
        HStack(spacing: 64) {
            transportButton("gobackward.\(settings.jumpBackward)", glyph: 30, size: 64) {
                controller.jump(-Double(settings.jumpBackward))
                scheduleHide()
            }
            if isLoading {
                // Like Apple: while loading, the spinner takes the play button's place.
                ProgressView().controlSize(.large).tint(.white).frame(width: 92, height: 92)
            } else {
                transportButton(player.isPaused ? "play.fill" : "pause.fill", glyph: 42, size: 92,
                                // The play triangle's visual centre sits left of its box (Apple nudges it).
                                nudge: player.isPaused ? 3 : 0) {
                    controller.togglePlay()
                    scheduleHide()
                }
            }
            transportButton("goforward.\(settings.jumpForward)", glyph: 30, size: 64) {
                controller.jump(Double(settings.jumpForward))
                scheduleHide()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .foregroundStyle(.white)
    }

    /// One transport button: white glyph, exactly centred in its glass circle.
    private func transportButton(_ symbol: String, glyph: CGFloat, size: CGFloat, nudge: CGFloat = 0,
                                 action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: glyph, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .offset(x: nudge)
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .glassEffect(.regular.interactive(), in: .circle)
    }

    private func episodeButton(_ symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button {
            action()
            scheduleHide()
        } label: {
            Image(systemName: symbol)
                .font(.system(size: 17, weight: .semibold))
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .accessibilityLabel(label)
    }

    private var bottomBar: some View {
        VStack(alignment: .leading, spacing: 5) {   // 15 pt from the buttons to the bar, as on Apple TV
            HStack(alignment: .bottom, spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    if controller.item.kind == .episode {
                        Text([controller.item.seriesName, controller.item.episodeLabel].compactMap { $0 }.joined(separator: " · "))
                            .font(.subheadline).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                    }
                    Text(controller.item.displayName).font(.headline).lineLimit(1)
                }
                Spacer()
                // Like Apple's player: the buttons share one glass capsule (not a circle each).
                HStack(spacing: 10) {
                    // Previous / next episode where the speed button was (speed is in the ⋯ menu
                    // now). Each one is only there when that episode exists: no previous on the
                    // show's first episode, no next on the last episode of its last season.
                    if controller.item.kind == .episode {
                        if controller.previousEpisode != nil {
                            episodeButton("backward.end.fill", label: "Previous episode") {
                                Task { await controller.playPrevious() }
                            }
                        }
                        if controller.upNext != nil {
                            episodeButton("forward.end.fill", label: "Next episode") {
                                Task { await controller.playNext(auto: false) }
                            }
                        }
                    }
                    audioMenu
                    subtitleMenu
                    moreMenu
                }
                .padding(.horizontal, 2)
                .frame(height: 44)
                .glassEffect(.regular.interactive(), in: .capsule)
            }
            AppleTimeline(controller: controller, scrubbing: $scrubbing, onInteract: scheduleHide)
        }
    }

    // MARK: Menus (native iOS menus, like Apple's player; the controls stay up while one is open)

    /// Playback speed, a submenu of the ⋯ menu.
    private var speedMenu: UIMenu {
        let current = player.playbackRate
        let rates = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0]
        let label = abs(current - 1) < 0.01 ? "Normal" : String(format: "%g×", current)
        return UIMenu(title: "Playback Speed", subtitle: label, image: UIImage(systemName: "gauge.with.dots.needle.67percent"),
                      options: .singleSelection, children: rates.map { rate in
            UIAction(title: rate == 1 ? "1× (Normal)" : String(format: "%g×", rate),
                     state: abs(current - rate) < 0.01 ? .on : .off) { _ in controller.setSpeed(rate) }
        })
    }

    private var audioMenu: some View {
        PlayerMenuButton(symbol: "waveform", onOpenChange: { menuOpen = $0 }) {
            let tracks = UIMenu(title: "Audio", options: [.displayInline, .singleSelection], children:
                controller.audioOptions.map { t in
                    UIAction(title: t.title, subtitle: t.detail.isEmpty ? nil : t.detail, state: t.isSelected ? .on : .off) { _ in
                        controller.selectAudio(t.id)
                    }
                })
            let extras = UIMenu(title: "", options: .displayInline, children: [
                delayMenu("Audio Timing", symbol: "waveform.badge.plus", value: { controller.audioDelay }) { controller.setAudioDelay($0) },
            ])
            return UIMenu(children: [tracks, extras])
        }
        .frame(width: 44, height: 44)
    }

    private var subtitleMenu: some View {
        PlayerMenuButton(symbol: "captions.bubble", onOpenChange: { menuOpen = $0 }) {
            let subtitleOptions = controller.subtitleOptions
            let anySelected = subtitleOptions.contains(where: \.isSelected)
            let subs = UIMenu(title: "Subtitles", options: [.displayInline, .singleSelection], children:
                [UIAction(title: "Off", state: anySelected ? .off : .on) { _ in controller.selectSubtitle(nil) }] +
                subtitleOptions.map { t in
                    UIAction(title: t.title, subtitle: t.detail.isEmpty ? nil : t.detail, state: t.isSelected ? .on : .off) { _ in
                        controller.selectSubtitle(t.id)
                    }
                })
            let sizes: [(String, Double)] = [("Small", 0.8), ("Medium", 1.0), ("Large", 1.25), ("Extra Large", 1.5)]
            let size = UIMenu(title: "Subtitle Size", image: UIImage(systemName: "textformat.size"), options: .singleSelection, children:
                sizes.map { name, value in
                    UIAction(title: name, state: abs(settings.subtitleSize - value) < 0.01 ? .on : .off) { _ in
                        settings.subtitleSize = value
                        controller.applySubtitleScale()
                    }
                })
            let extras = UIMenu(title: "", options: .displayInline, children: [
                delayMenu("Subtitle Timing", symbol: "text.badge.checkmark", value: { controller.subtitleDelay }) { controller.setSubtitleDelay($0) },
                size,
            ])
            return UIMenu(children: [subs, extras])
        }
        .frame(width: 44, height: 44)
    }

    /// Timing submenu; it stays open so you can tap several steps in a row.
    private func delayMenu(_ title: String, symbol: String, value: @escaping () -> Double, set: @escaping (Double) -> Void) -> UIMenu {
        func step(_ label: String, _ delta: Double) -> UIAction {
            UIAction(title: label, attributes: .keepsMenuPresented) { _ in set(((value() + delta) * 10).rounded() / 10) }
        }
        return UIMenu(title: title, subtitle: String(format: "%+.1f s", value()), image: UIImage(systemName: symbol), children: [
            step("Earlier by 0.5 s", -0.5), step("Earlier by 0.1 s", -0.1),
            step("Later by 0.1 s", 0.1), step("Later by 0.5 s", 0.5),
            UIAction(title: "Reset", attributes: value() == 0 ? .disabled : []) { _ in set(0) },
        ])
    }

    private var moreMenu: some View {
        PlayerMenuButton(symbol: "ellipsis", onOpenChange: { menuOpen = $0 }) {
            var top: [UIMenuElement] = []
            if !controller.chapters.isEmpty {
                top.append(UIAction(title: "Chapters", image: UIImage(systemName: "list.bullet.rectangle")) { _ in openPanel(.chapters) })
            }
            if controller.item.kind == .episode {
                top.append(UIAction(title: "Episodes", image: UIImage(systemName: "rectangle.stack")) { _ in openPanel(.episodes) })
            }
            let current = controller.aspectMode
            let modes: [(PlaybackController.AspectMode, String, String)] = [
                (.fit, "Fit", "arrow.down.right.and.arrow.up.left"),
                (.fill, "Fill", "arrow.up.left.and.arrow.down.right"),
                (.stretch, "Stretch", "arrow.left.and.right"),
            ]
            let aspect = UIMenu(title: "Aspect Ratio", subtitle: modes.first { $0.0 == current }?.1,
                                image: UIImage(systemName: "aspectratio"), options: .singleSelection, children: modes.map { mode, title, symbol in
                UIAction(title: title, image: UIImage(systemName: symbol), state: mode == current ? .on : .off) { _ in
                    withAnimation(.smooth(duration: 0.35)) { controller.setAspect(mode) }
                }
            })
            let rotation = UIAction(title: rotationLocked ? "Unlock Rotation" : "Lock Rotation",
                                    image: UIImage(systemName: rotationLocked ? "lock.rotation.open" : "lock.rotation"),
                                    state: rotationLocked ? .on : .off) { _ in
                rotationLocked.toggle()
                OrientationLock.setRotationLocked(rotationLocked)
            }
            let view = UIMenu(title: "", options: .displayInline, children: [
                speedMenu,
                aspect,
                rotation,
                UIAction(title: "Lock Controls", image: UIImage(systemName: "lock")) { _ in withAnimation { locked = true } },
            ])
            let info = UIAction(title: "Playback Info", image: UIImage(systemName: "info.circle"),
                                state: showInfo ? .on : .off) { _ in withAnimation(.snappy) { showInfo.toggle() } }
            return UIMenu(children: [UIMenu(title: "", options: .displayInline, children: top), view,
                                     UIMenu(title: "", options: .displayInline, children: [info])])
        }
        .frame(width: 44, height: 44)
    }

    private func glassCircle(_ symbol: String, size: CGFloat, font: Font = .body, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(font.weight(.semibold))
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .glassEffect(.regular.interactive(), in: .circle)
    }

    @ViewBuilder
    private func panelView(_ p: PlayerPanel) -> some View {
        switch p {
        case .chapters: ChaptersStrip(controller: controller) { panel = nil }
        case .episodes: EpisodesStrip(controller: controller) { panel = nil }
        }
    }

    // MARK: Cards outside the controls

    private var cornerCards: some View {
        VStack(alignment: .trailing, spacing: 12) {
            Spacer()
            if let segment = controller.activeSegment, controller.upNextCountdown == nil,
               showControls || skipButtonRested != segment.id {
                Button { controller.skip(segment) } label: {
                    Text(controller.skipLabel(segment)).font(.headline).padding(.horizontal, 18).padding(.vertical, 12)
                }
                .buttonStyle(.plain)
                .foregroundStyle(.white)
                .glassEffect(.regular.interactive(), in: .capsule)
                .transition(.move(edge: .trailing).combined(with: .opacity))
            }
            if let next = controller.upNext, let left = controller.upNextCountdown {
                UpNextCard(controller: controller, next: next, secondsLeft: left)
                    .transition(.move(edge: .trailing).combined(with: .opacity))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
        // With the controls up: right above the buttons' capsule (12 pt), its right edge in line
        // with the capsule's. The capsule's top is 77 pt above the controls' bottom padding
        // (seek bar 28 + 5 + capsule 44). Without them: in the corner, clear of the safe area.
        .padding(.trailing, showControls ? (layout.landscape ? 38 : 16) : layout.safe.trailing + 24)
        .padding(.bottom, showControls ? (layout.landscape ? 32 : layout.safe.bottom + 8) + 77 + 12 : layout.safe.bottom + 36)
        .ignoresSafeArea()
        .animation(.snappy, value: controller.activeSegment)
        .animation(.snappy, value: controller.upNextCountdown)
        .animation(.easeInOut(duration: 0.3), value: skipButtonRested)
    }

    /// A skip button stays up for 8 seconds when its segment starts, then goes away by itself;
    /// while the segment lasts it comes back with the controls (tap the screen) and leaves with them.
    private func armSkipButton(_ id: String?) {
        skipButtonTask?.cancel()
        skipButtonRested = nil
        guard let id else { return }
        skipButtonTask = Task {
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            guard !Task.isCancelled, controller.activeSegment?.id == id else { return }
            skipButtonRested = id
        }
    }

    private var lockedOverlay: some View {
        VStack {
            if showControls {
                Button {
                    withAnimation { locked = false }
                    scheduleHide()
                } label: {
                    Label("Unlock", systemImage: "lock.open.fill").font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 16).padding(.vertical, 10)
                }
                .buttonStyle(.plain)
                .foregroundStyle(.white)
                .glassEffect(.regular.interactive(), in: .capsule)
            }
            Spacer()
        }
        .padding(24)
    }

    // MARK: Gestures

    private func toggleControls() {
        withAnimation(.easeInOut(duration: 0.25)) { showControls.toggle() }
        // Putting the controls away puts the skip button away with them, also before its time is up.
        if !showControls, let id = controller.activeSegment?.id { skipButtonRested = id }
        if showControls { scheduleHide() } else if panel != nil { panel = nil }
    }

    private func doubleTap(_ side: TouchLayer.Side) {
        guard !locked else { return }
        // Apple's player: double-tap a side to skip, the middle to zoom.
        switch side {
        case .left:
            controller.jump(-Double(settings.jumpBackward)); showHUD(.jump(-Double(settings.jumpBackward)))
        case .right:
            controller.jump(Double(settings.jumpForward)); showHUD(.jump(Double(settings.jumpForward)))
        case .center:
            withAnimation(.smooth(duration: 0.35)) { controller.toggleFill() }
        }
    }

    private func pinchChanged(_ scale: CGFloat, ended: Bool) {
        guard !locked else { return }
        if ended {
            // One transaction: the live pinch size eases into fit or fill (no jump back first).
            let fill = controller.isFilled ? scale > 0.92 : scale > 1.08
            withAnimation(.smooth(duration: 0.3)) {
                pinch = nil
                controller.setFill(fill)
            }
        } else {
            var t = Transaction()
            t.disablesAnimations = true
            withTransaction(t) { pinch = scale }
        }
    }

    private func scheduleHide() {
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled, panel == nil, !menuOpen, !player.isPaused, scrubbing == nil else { return }
            withAnimation(.easeInOut(duration: 0.3)) { showControls = false }
        }
    }

    private func openPanel(_ p: PlayerPanel) {
        hideTask?.cancel()
        withAnimation(.snappy) { panel = p }
    }

    private func showHUD(_ h: HUD) {
        hud = h
        hudTask?.cancel()
        hudTask = Task {
            try? await Task.sleep(nanoseconds: 900_000_000)
            guard !Task.isCancelled else { return }
            hud = nil
        }
    }
}

// MARK: - Video surface (fit / fill / pinch)

/// What subtitle sizing depends on: the aspect mode, the screen and the picture's size.
private struct SubtitleFit: Equatable {
    let mode: PlaybackController.AspectMode
    let container: CGSize
    let video: CGSize
}

/// Fit and fill change the video view's real size (centred, clipped), the way MPVUI's surface
/// is built to animate: during the animation it keeps the current picture and stretches it
/// smoothly, then renders sharp at the final size. Subtitles are scaled back while filled and keep
/// their gap to the lowest part of the picture that's still on screen.
struct VideoSurface: View {
    let controller: PlaybackController
    let pinch: CGFloat?

    var body: some View {
        GeometryReader { geo in
            let container = geo.size
            let dims = controller.player.mediaInformation.dimensions
            let video = (dims?.width ?? 0) > 0 && (dims?.height ?? 0) > 0
                ? CGSize(width: CGFloat(dims!.width), height: CGFloat(dims!.height))
                : CGSize(width: 16, height: 9)
            let fit = min(container.width / video.width, container.height / video.height)
            let fitted = CGSize(width: video.width * fit, height: video.height * fit)
            let fillScale = max(container.width / max(fitted.width, 1), container.height / max(fitted.height, 1))
            let mode = controller.aspectMode
            let base: CGFloat = mode == .fill ? fillScale : 1
            let scale = min(max(base * (pinch ?? 1), 1), fillScale * 1.25)
            // Stretch: the fitted picture pulled to the screen's shape (non-uniform scale).
            let stretchX: CGFloat = mode == .stretch && pinch == nil ? container.width / max(fitted.width, 1) : 1
            let stretchY: CGFloat = mode == .stretch && pinch == nil ? container.height / max(fitted.height, 1) : 1
            MPVVideoPlayer(player: controller.player)
                .frame(width: fitted.width * (mode == .stretch ? 1 : scale), height: fitted.height * (mode == .stretch ? 1 : scale))
                .scaleEffect(x: stretchX, y: stretchY)
                .frame(width: container.width, height: container.height)
                .clipped()
                .allowsHitTesting(false)
                // Recomputed whenever the mode, the screen (rotation) or the picture's size changes.
                .onChange(of: SubtitleFit(mode: mode, container: container, video: video), initial: true) { _, fit in
                    let filled = fit.mode == .fill
                    let hidden = filled ? SubtitlePlacement.cutOff(zoom: fillScale, pictureHeight: fitted.height, screenHeight: container.height) : 0
                    // How much taller a 16:9 picture would be on this screen than this one (Fit); less than 1 when this
                    // one is taller (4:3 on an iPad, or on a phone held upright).
                    let reference = min(container.height, container.width * 9 / 16)
                    let textScale = fitted.height > 1 ? max(0.5, min(2, reference / fitted.height)) : 1
                    controller.applyFill(hiddenFraction: hidden, scale: filled ? fillScale : 1, textScale: textScale)
                }
        }
    }
}

/// What the phone shows while the video plays on a TV, as in Apple's player.
struct AirPlayCard: View {
    let name: String?
    let connecting: Bool

    var body: some View {
        ZStack {
            Color.black
            VStack(spacing: 10) {
                Image(systemName: "airplay.video").font(.system(size: 54, weight: .light))
                Text(connecting ? "Connecting…" : "AirPlay").font(.headline)
                Text(connecting ? name ?? "TV" : "This video is playing on “\(name ?? "TV")”.").font(.subheadline)
            }
            .foregroundStyle(.white.opacity(0.6))
            // (Above the middle, where the play buttons are.)
            .offset(y: -96)
        }
        .ignoresSafeArea()
    }
}

// MARK: - Timeline (Apple style)

private struct AppleTimeline: View {
    let controller: PlaybackController
    @Binding var scrubbing: Double?
    let onInteract: () -> Void
    @Environment(AppModel.self) private var model

    var body: some View {
        let duration = max(controller.durationSeconds, 0.001)
        let position = scrubbing ?? controller.currentSeconds
        let buffered = controller.player.bufferStatus.bufferedEnd.map { controller.seconds($0) } ?? position
        let active = scrubbing != nil
        // Apple TV's seek bar: no glass, just the times either side of the bar (measured: 12 pt
        // times, 9 pt from the bar, a 7.5 pt bar).
        HStack(spacing: 9) {
            Text(Fmt.clock(position)).monospacedDigit()
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.white.opacity(0.6))
            GeometryReader { geo in
                let w = geo.size.width
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.35))
                    Capsule().fill(.white.opacity(0.48)).frame(width: w * min(1, max(0, buffered / duration)))
                    Capsule().fill(.white).frame(width: w * min(1, max(0, position / duration)))
                    if model.settings.showChaptersOnSlider {
                        ForEach(Array(controller.chapters.enumerated()), id: \.offset) { _, ch in
                            if ch.start > 1 && ch.start < duration - 1 {
                                Rectangle().fill(.black.opacity(0.7)).frame(width: 2)
                                    .offset(x: w * ch.start / duration - 1)
                            }
                        }
                    }
                }
                .frame(height: active ? 12 : 7.5)
                .clipShape(Capsule())
                .frame(maxHeight: .infinity)
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { g in
                            scrubbing = min(duration, max(0, g.location.x / max(w, 1) * duration))
                            onInteract()
                        }
                        .onEnded { _ in
                            if let s = scrubbing { controller.seek(to: s) }
                            scrubbing = nil
                            onInteract()
                        }
                )
                .overlay(alignment: .bottomLeading) {
                    if let s = scrubbing {
                        ScrubPreview(controller: controller, seconds: s)
                            .offset(x: min(max(0, w * s / duration - 90), max(0, w - 180)), y: -30)
                            .allowsHitTesting(false)
                    }
                }
            }
            .frame(height: 28)
            .animation(.snappy(duration: 0.15), value: active)
            Text("−\(Fmt.clock(max(0, duration - position)))").monospacedDigit()
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.white.opacity(0.6))
        }
    }
}

private struct ScrubPreview: View {
    let controller: PlaybackController
    let seconds: Double

    var body: some View {
        VStack(spacing: 6) {
            if let tp = controller.trickplay {
                Group {
                    if let image = tp.thumbnail(at: seconds) {
                        Image(uiImage: image).resizable().aspectRatio(tp.aspect, contentMode: .fill)
                    } else {
                        Rectangle().fill(.black.opacity(0.5))
                    }
                }
                .frame(width: 180, height: 180 / tp.aspect)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            Text(Fmt.clock(seconds))
                .font(.subheadline.weight(.bold).monospacedDigit())
                .foregroundStyle(.white)
                .padding(.horizontal, 10).padding(.vertical, 4)
                .glassEffect(.regular, in: .capsule)
        }
    }
}

// MARK: - Touch handling (UIKit recognizers, like Apple's player)

private struct TouchLayer: UIViewRepresentable {
    enum Side { case left, center, right }

    let onTap: () -> Void
    let onDoubleTap: (Side) -> Void
    let onPinch: (CGFloat, Bool) -> Void
    let onSwipeDown: () -> Void
    let isLocked: Bool

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        let c = context.coordinator

        let double = UITapGestureRecognizer(target: c, action: #selector(Coordinator.doubleTap(_:)))
        double.numberOfTapsRequired = 2
        let single = UITapGestureRecognizer(target: c, action: #selector(Coordinator.tap(_:)))
        single.require(toFail: double)
        let pinch = UIPinchGestureRecognizer(target: c, action: #selector(Coordinator.pinch(_:)))
        let pan = UIPanGestureRecognizer(target: c, action: #selector(Coordinator.pan(_:)))
        pan.maximumNumberOfTouches = 1
        for g in [double, single, pinch, pan] as [UIGestureRecognizer] {
            g.delegate = c
            view.addGestureRecognizer(g)
        }
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.parent = self
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var parent: TouchLayer
        private var dismissing = false

        init(parent: TouchLayer) { self.parent = parent }

        private func side(_ g: UIGestureRecognizer) -> Side {
            guard let v = g.view else { return .center }
            let x = g.location(in: v).x / max(v.bounds.width, 1)
            return x < 0.35 ? .left : (x > 0.65 ? .right : .center)
        }

        @objc func tap(_ g: UITapGestureRecognizer) { parent.onTap() }

        @objc func doubleTap(_ g: UITapGestureRecognizer) {
            guard !parent.isLocked else { parent.onTap(); return }
            parent.onDoubleTap(side(g))
        }

        @objc func pinch(_ g: UIPinchGestureRecognizer) {
            switch g.state {
            case .changed: parent.onPinch(g.scale, false)
            case .ended, .cancelled, .failed: parent.onPinch(g.scale, true)
            default: break
            }
        }

        /// Swipe down to close, like Apple's player.
        @objc func pan(_ g: UIPanGestureRecognizer) {
            guard let v = g.view, !parent.isLocked else { return }
            let t = g.translation(in: v)
            switch g.state {
            case .began:
                let vel = g.velocity(in: v)
                dismissing = vel.y > 0 && abs(vel.y) > abs(vel.x)
            case .ended:
                if dismissing && t.y > v.bounds.height * 0.22 { parent.onSwipeDown() }
                dismissing = false
            default:
                if g.state != .changed { dismissing = false }
            }
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            g is UIPinchGestureRecognizer || other is UIPinchGestureRecognizer
        }
    }
}

// MARK: - Volume

/// System volume: read live from the audio session (so the hardware buttons move the slider)
/// and set through a hidden MPVolumeView slider (the supported way; it also keeps the system
/// volume HUD from covering the video).
@Observable
@MainActor
final class SystemVolume {
    @ObservationIgnored weak var slider: UISlider?
    @ObservationIgnored private var observation: NSKeyValueObservation?
    var shown: Float = AVAudioSession.sharedInstance().outputVolume

    init() {
        observation = AVAudioSession.sharedInstance().observe(\.outputVolume, options: [.new]) { [weak self] session, _ in
            let v = session.outputVolume
            Task { @MainActor in self?.shown = v }
        }
    }

    var value: Float {
        get { shown }
        set {
            let v = min(1, max(0, newValue))
            shown = v
            slider?.value = v
            slider?.sendActions(for: .valueChanged)
        }
    }
}

private struct VolumeViewHost: UIViewRepresentable {
    let volume: SystemVolume
    func makeUIView(context: Context) -> MPVolumeView {
        let view = MPVolumeView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        DispatchQueue.main.async {
            volume.slider = view.subviews.compactMap { $0 as? UISlider }.first
        }
        return view
    }
    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

/// Apple's volume control: a glass capsule with the speaker icon and a white track (9 pt, as in
/// Apple's TV app) that thickens while you drag it, following the hardware buttons live.
private struct VolumeCapsule: View {
    let volume: SystemVolume
    @State private var dragging = false
    @State private var dragStart: Float = 0
    private let trackWidth: CGFloat = 140

    private var symbol: String {
        switch volume.shown {
        case 0: return "speaker.slash.fill"
        case ..<0.34: return "speaker.wave.1.fill"
        case ..<0.67: return "speaker.wave.2.fill"
        default: return "speaker.wave.3.fill"
        }
    }

    var body: some View {
        HStack(spacing: 14) {
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.42))
                Capsule().fill(.white).frame(width: trackWidth * CGFloat(volume.shown))
            }
            .frame(width: trackWidth, height: dragging ? 12.5 : 9)
            .frame(height: 44)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { g in
                        if !dragging { dragging = true; dragStart = volume.shown }
                        volume.value = dragStart + Float(g.translation.width / trackWidth)
                    }
                    .onEnded { _ in dragging = false }
            )
            .animation(.easeOut(duration: 0.15), value: dragging)
            Image(systemName: symbol)
                .font(.system(size: 17, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 28, alignment: .trailing)
        }
        .foregroundStyle(.white)
        .padding(.leading, 13)
        .padding(.trailing, 10)
        .frame(height: 44)
        .glassEffect(.regular.interactive(), in: .capsule)
    }
}

// MARK: - Menu button (UIKit menu, so the player knows while it's open)

/// A glass circle that opens a native iOS menu, like Apple's player. Unlike SwiftUI's Menu it
/// reports when the menu opens and closes, so the controls don't hide while you're choosing.
/// The menu is rebuilt each time it opens, so checkmarks are always current.
private struct PlayerMenuButton: UIViewRepresentable {
    let symbol: String
    let onOpenChange: (Bool) -> Void
    let makeMenu: () -> UIMenu

    init(symbol: String, onOpenChange: @escaping (Bool) -> Void, makeMenu: @escaping () -> UIMenu) {
        self.symbol = symbol
        self.onOpenChange = onOpenChange
        self.makeMenu = makeMenu
    }

    func makeUIView(context: Context) -> MenuButton {
        let button = MenuButton(type: .system)
        var config = UIButton.Configuration.plain()   // inside the shared glass capsule
        config.cornerStyle = .capsule
        config.baseForegroundColor = .white
        config.contentInsets = .zero
        config.preferredSymbolConfigurationForImage = UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold)
        config.image = UIImage(systemName: symbol)
        button.configuration = config
        button.tintColor = .white
        button.showsMenuAsPrimaryAction = true
        button.menu = UIMenu(children: [UIDeferredMenuElement.uncached { [weak button] completion in
            completion(button?.provider?().children ?? [])
        }])
        update(button)
        return button
    }

    func updateUIView(_ button: MenuButton, context: Context) { update(button) }

    private func update(_ button: MenuButton) {
        button.provider = makeMenu
        button.onOpenChange = onOpenChange
        if var config = button.configuration, config.image != UIImage(systemName: symbol) {
            config.image = UIImage(systemName: symbol)
            button.configuration = config
        }
    }

    final class MenuButton: UIButton {
        var provider: (() -> UIMenu)?
        var onOpenChange: ((Bool) -> Void)?

        override func contextMenuInteraction(_ interaction: UIContextMenuInteraction,
                                             willDisplayMenuFor configuration: UIContextMenuConfiguration,
                                             animator: (any UIContextMenuInteractionAnimating)?) {
            super.contextMenuInteraction(interaction, willDisplayMenuFor: configuration, animator: animator)
            onOpenChange?(true)
        }

        override func contextMenuInteraction(_ interaction: UIContextMenuInteraction,
                                             willEndFor configuration: UIContextMenuConfiguration,
                                             animator: (any UIContextMenuInteractionAnimating)?) {
            super.contextMenuInteraction(interaction, willEndFor: configuration, animator: animator)
            onOpenChange?(false)
        }
    }
}

// MARK: - HUD & cards

private struct HUDView: View {
    let hud: PlayerContent.HUD
    var body: some View {
        Group {
            switch hud {
            case .jump(let s):
                Image(systemName: s < 0 ? "gobackward.\(Int(abs(s)))" : "goforward.\(Int(s))")
                    .font(.system(size: 30, weight: .semibold))
                    .frame(width: 72, height: 72)
            case .text(let t):
                Text(t).font(.headline).padding(.horizontal, 18).padding(.vertical, 12)
            }
        }
        .foregroundStyle(.white)
        .glassEffect(.regular, in: hud.isJump ? AnyShape(Circle()) : AnyShape(Capsule()))
    }
}

private extension PlayerContent.HUD {
    var isJump: Bool { if case .jump = self { return true } else { return false } }
}

private struct ErrorCard: View {
    let message: String
    let controller: PlaybackController
    let close: () -> Void
    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: "exclamationmark.triangle.fill").font(.largeTitle).foregroundStyle(.yellow)
            Text("Couldn't play this").font(.title3.bold())
            Text(message).font(.subheadline).multilineTextAlignment(.center).foregroundStyle(.white.opacity(0.8))
            HStack(spacing: 10) {
                Button("Close", action: close).buttonStyle(.glass)
                Button("Try again") { Task { await controller.retry() } }.buttonStyle(.glass)
                if controller.method != .transcode {
                    Button("Convert on server") { Task { await controller.retryWithConversion() } }.buttonStyle(.tintedGlass)
                }
            }
        }
        .foregroundStyle(.white)
        .padding(26)
        .frame(maxWidth: 460)
        .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
        .padding()
    }
}

private struct UpNextCard: View {
    @Environment(AppModel.self) private var model
    let controller: PlaybackController
    let next: BaseItem
    let secondsLeft: Int
    var body: some View {
        HStack(spacing: 12) {
            RemoteImage(url: model.client?.landscapeURL(next, width: 400))
                .frame(width: 128, height: 72)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
            VStack(alignment: .leading, spacing: 4) {
                Text("Next episode in \(secondsLeft)").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.7))
                Text([next.episodeLabel, next.name].compactMap { $0 }.joined(separator: " · ")).font(.subheadline.weight(.semibold)).lineLimit(2)
                HStack(spacing: 8) {
                    Button("Play now") { Task { await controller.playNext(auto: false) } }.buttonStyle(.tintedGlass).controlSize(.small)
                    Button("Cancel") { controller.cancelCountdown() }.buttonStyle(.glass).controlSize(.small)
                }
            }
        }
        .foregroundStyle(.white)
        .padding(12)
        .frame(maxWidth: 380)
        .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
    }
}

private struct StillWatchingCard: View {
    let controller: PlaybackController
    let close: () -> Void
    var body: some View {
        VStack(spacing: 14) {
            Text("Are you still watching?").font(.title2.bold())
            HStack(spacing: 10) {
                Button("Stop", action: close).buttonStyle(.glass)
                Button("Keep watching") { controller.confirmStillWatching() }.buttonStyle(.tintedGlass)
            }
        }
        .foregroundStyle(.white)
        .padding(26)
        .glassEffect(.regular, in: RoundedRectangle(cornerRadius: 28, style: .continuous))
    }
}

/// Orientation and safe area of the player's screen (where the controls go).
private struct ScreenLayout: Equatable {
    var landscape: Bool
    var safe: EdgeInsets
}
