import SwiftUI

@main
struct JellyRecoApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var model = AppModel()

    init() {
        // Posters and backdrops load instantly the second time.
        URLCache.shared = URLCache(memoryCapacity: 96 * 1024 * 1024, diskCapacity: 768 * 1024 * 1024)
        ScreenFit.start()
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            if let mode = ProcessInfo.processInfo.environment["JELLYRECO_UITEST"] {
                UITestHost(mode: mode).environment(model)
                    .tint(Theme.accent)
                    .toggleStyle(GreenSwitchToggleStyle())
                    .preferredColorScheme(.dark)
            } else { root }
            #else
            root
            #endif
        }
    }

    private var root: some View {
        RootView()
            .environment(model)
            .tint(Theme.accent)
            .toggleStyle(GreenSwitchToggleStyle())
            .preferredColorScheme(model.settings.appearance.scheme)
            .task { await model.bootstrap() }
    }
}
