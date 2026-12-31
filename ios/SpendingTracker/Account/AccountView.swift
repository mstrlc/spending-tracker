import Shared
import SwiftUI

/** Who's logged in, the household and server in use, switching household and logging out. */
struct AccountView: View {
    let session: SessionStore
    let household: Household
    let inbox: InboxModel
    /** What has to reach the server while there's still a session. */
    let beforeLeaving: () async -> Void
    @State private var confirmsLogout = false
    @State private var isLoggingOut = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    row(session.me?.displayName ?? "", detail: session.me?.email ?? "")
                }
                Section {
                    row(household.name, detail: household.currency)
                    if session.hasOtherHouseholds {
                        Button("Switch household") { session.switchHousehold() }
                    }
                }
                ReminderSwitch(session: session, inbox: inbox)
                Section {
                    row("Server", detail: session.serverUrl)
                }
                Section {
                    Button("Log out", role: .destructive) { confirmsLogout = true }
                        .foregroundStyle(Theme.destructive)
                        .disabled(isLoggingOut)
                        .confirmationDialog("Log out?", isPresented: $confirmsLogout, titleVisibility: .visible) {
                            Button("Log out", role: .destructive) {
                                isLoggingOut = true
                                Task {
                                    await beforeLeaving()
                                    await session.logout()
                                }
                            }
                        } message: {
                            Text("You'll need to log in again on this device.")
                        }
                }
            }
            .navigationTitle("Account")
        }
    }

    private func row(_ title: String, detail: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(detail).font(AppFont.small).foregroundStyle(Theme.muted)
        }
        .accessibilityElement(children: .combine)
    }
}
