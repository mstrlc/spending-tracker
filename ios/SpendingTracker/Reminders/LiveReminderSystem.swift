import BackgroundTasks
import UIKit
import UserNotifications

/** Notifications and background refresh as iOS has them. */
final class LiveReminderSystem: ReminderSystem {
    /** Also in the Info.plist files, or iOS refuses to run it. */
    nonisolated static let checkId = "dev.spendingtracker.ios.inbox-check"

    private var center: UNUserNotificationCenter { .current() }

    func permission() async -> ReminderPermission {
        switch await center.notificationSettings().authorizationStatus {
        case .notDetermined: .notAsked
        case .denied: .denied
        default: .allowed
        }
    }

    func askPermission() async -> Bool {
        (try? await center.requestAuthorization(options: [.alert, .badge, .sound])) ?? false
    }

    var canCheckInBackground: Bool { UIApplication.shared.backgroundRefreshStatus == .available }

    func remind(_ reminder: Reminder, count: Int, at date: Date?) async {
        // No names or amounts: it shows on the lock screen.
        let content = UNMutableNotificationContent()
        switch reminder {
        case .rows:
            content.title = count == 1 ? "1 bank row to confirm" : "\(count) bank rows to confirm"
            content.body = "New ones came to the Inbox."
        case .banks:
            content.title = count == 1 ? "A bank stopped syncing" : "\(count) banks stopped syncing"
            content.body = "New rows may be missing. The Inbox says what to do."
        }
        content.sound = .default
        let trigger = date.map {
            UNCalendarNotificationTrigger(
                dateMatching: Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: $0), repeats: false
            )
        }
        try? await center.add(UNNotificationRequest(identifier: reminder.rawValue, content: content, trigger: trigger))
    }

    func isWaiting(_ reminder: Reminder) async -> Bool {
        await center.pendingNotificationRequests().contains { $0.identifier == reminder.rawValue }
    }

    func clear(_ reminder: Reminder) {
        center.removePendingNotificationRequests(withIdentifiers: [reminder.rawValue])
        center.removeDeliveredNotifications(withIdentifiers: [reminder.rawValue])
    }

    func setBadge(_ count: Int) {
        center.setBadgeCount(count)
    }

    func scheduleCheck(after date: Date) {
        let request = BGAppRefreshTaskRequest(identifier: Self.checkId)
        request.earliestBeginDate = date
        // Fails in the simulator, which has no background refresh, and when the user has turned that off.
        try? BGTaskScheduler.shared.submit(request)
    }

    func cancelCheck() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.checkId)
    }
}

/** Hears when a reminder is tapped. The system calls it from its own threads. */
nonisolated final class ReminderTaps: NSObject, UNUserNotificationCenterDelegate {
    private let onTap: @MainActor @Sendable () -> Void

    init(onTap: @escaping @MainActor @Sendable () -> Void) {
        self.onTap = onTap
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        if Reminder(rawValue: response.notification.request.identifier) != nil {
            let onTap = onTap
            Task { @MainActor in onTap() }
        }
        completionHandler()
    }
}
