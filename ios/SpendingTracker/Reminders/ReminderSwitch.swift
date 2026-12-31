import SwiftUI

/** The Account tab's switch for reminders, with what's in their way. */
struct ReminderSwitch: View {
    let session: SessionStore
    let inbox: InboxModel
    @Environment(Reminders.self) private var reminders
    @Environment(\.openURL) private var openURL

    var body: some View {
        Section {
            Toggle("Inbox reminders", isOn: Binding { reminders.isOn } set: { on in
                if on {
                    Task { await reminders.turnOn(session: session, openIds: inbox.openIds) }
                } else {
                    reminders.turnOff(session: session)
                }
            })
            .tint(Theme.income)
            if obstacle != nil {
                Button("Open Settings") { openURL(URL(string: UIApplication.openSettingsURLString)!) }
            }
        } footer: {
            Text(obstacle ?? "Tells you when new bank rows come, or a bank stops sending them. iOS picks the time, usually a few times a day, and never at night.")
                .font(AppFont.small)
                .foregroundStyle(Theme.muted)
        }
    }

    private var obstacle: String? {
        if reminders.isBlocked { return "Notifications for this app are off in Settings." }
        if reminders.isOn, !reminders.canCheckInBackground {
            return "Background App Refresh is off in Settings, so the app can't look for new rows."
        }
        return nil
    }
}
