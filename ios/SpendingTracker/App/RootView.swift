import SwiftUI

/** Shows the screen for the session's phase: login, the household picker, or the main tabs. */
struct RootView: View {
    @Environment(SessionStore.self) private var session
    @Environment(Reminders.self) private var reminders

    var body: some View {
        // Not a Group: its modifiers would apply to each case, running their effects again on every phase change.
        ZStack {
            switch session.phase {
            case .launching:
                ProgressView().task { await session.restore() }
            case .unreachable:
                UnreachableView()
            case .loggedOut:
                LoginView(session: session)
            case .choosingHousehold:
                HouseholdsView(session: session)
            case .open(let household):
                // A new household is a new set of screens, never the old one's figures.
                MainView(session: session, household: household).id(household.id)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .onChange(of: session.phase) { if session.phase == .loggedOut { reminders.loggedOut() } }
    }
}

/** A stored login whose server can't be reached right now: keep it and offer another try. */
private struct UnreachableView: View {
    @Environment(SessionStore.self) private var session

    var body: some View {
        ContentUnavailableView {
            Label("Can't reach the server", systemImage: "wifi.slash")
        } description: {
            Text("\(session.serverUrl) didn't answer. You're still logged in.")
        } actions: {
            Button("Try again") { session.retry() }
                .buttonStyle(.borderedProminent)
                .foregroundStyle(Theme.onPrimary)
            Button("Log in to another server") { session.showLogin() }
        }
    }
}
