import SwiftUI

@main
struct SpendingTrackerApp: App {
    @State private var session = SessionStore()

    init() {
        AppFont.register()
    }

    var body: some Scene {
        WindowGroup {
            // Unit tests run inside the app; they shouldn't also log in or load anything.
            if ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil {
                RootView()
                    .environment(session)
                    .font(AppFont.body)
                    .foregroundStyle(Theme.foreground)
                    .tint(Theme.primary)
            }
        }
    }
}
