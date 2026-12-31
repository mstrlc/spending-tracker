import SwiftUI
import UserNotifications

@main
struct SpendingTrackerApp: App {
    @State private var session = SessionStore()
    @State private var reminders: Reminders
    /** The notification center keeps only a weak reference. */
    private let reminderTaps: ReminderTaps

    init() {
        AppFont.register()
        let reminders = Reminders(system: LiveReminderSystem())
        _reminders = State(initialValue: reminders)
        reminderTaps = ReminderTaps { reminders.opensInbox = true }
        // Before the app is up, or a tap that starts it is missed.
        UNUserNotificationCenter.current().delegate = reminderTaps
    }

    var body: some Scene {
        WindowGroup {
            // Unit tests run inside the app; they shouldn't also log in or load anything.
            if ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil {
                RootView()
                    .environment(session)
                    .environment(reminders)
                    .font(AppFont.body)
                    .foregroundStyle(Theme.foreground)
                    .tint(Theme.primary)
            }
        }
        .backgroundTask(.appRefresh(LiveReminderSystem.checkId)) { await checkInbox() }
    }

    private func checkInbox() async {
        await reminders.check(backend: session.backend)
    }
}
