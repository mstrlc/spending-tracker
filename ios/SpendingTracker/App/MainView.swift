import Shared
import SwiftUI

/** The app's main shell: tabs for one household, which look at the same month. */
struct MainView: View {
    let session: SessionStore
    let household: Household
    @State private var months: MonthPager
    @State private var expenses: ExpensesModel
    @State private var inbox: InboxModel
    @Environment(\.scenePhase) private var scenePhase

    init(session: SessionStore, household: Household) {
        self.session = session
        self.household = household
        let months = MonthPager()
        _months = State(initialValue: months)
        _expenses = State(initialValue: ExpensesModel(session: session, household: household, months: months))
        _inbox = State(initialValue: InboxModel(session: session, household: household))
    }

    var body: some View {
        TabView {
            Tab("Overview", systemImage: "house") {
                OverviewView(session: session, household: household, months: months)
            }
            Tab("Inbox", systemImage: "tray") {
                // Without a container, VoiceOver gives the badge's number to what's inside.
                InboxView(model: inbox).accessibilityElement(children: .contain)
            }
            .badge(inbox.openCount)
            Tab("Expenses", systemImage: "list.bullet.rectangle") {
                ExpensesView(model: expenses)
            }
            Tab("Account", systemImage: "person") {
                AccountView(session: session, household: household, beforeLeaving: expenses.commitDelete)
            }
        }
        // For the badge, before the Inbox is opened.
        .task { await inbox.load() }
        .onChange(of: scenePhase) { before, now in
            if now == .background { commitDeleteInBackground() }
            // The banks are read once a day, so rows may have come while the app was away.
            if now == .active, before != .active, inbox.content != nil { Task { await inbox.load() } }
        }
    }

    /** iOS may end the app before the time to undo is over, so a waiting delete goes out now. */
    private func commitDeleteInBackground() {
        guard expenses.pendingDelete != nil else { return }
        let task = UIApplication.shared.beginBackgroundTask()
        Task {
            await expenses.commitDelete()
            UIApplication.shared.endBackgroundTask(task)
        }
    }
}
