import Shared
import SwiftUI

/** The app's main shell: tabs for one household, which look at the same month. */
struct MainView: View {
    let session: SessionStore
    let household: Household
    @State private var months: MonthPager
    @State private var expenses: ExpensesModel
    @State private var inbox: InboxModel
    @State private var tab = MainTab.overview
    @Environment(\.scenePhase) private var scenePhase
    @Environment(Reminders.self) private var reminders

    private enum MainTab {
        case overview, inbox, expenses, account
    }

    init(session: SessionStore, household: Household) {
        self.session = session
        self.household = household
        let months = MonthPager()
        _months = State(initialValue: months)
        _expenses = State(initialValue: ExpensesModel(session: session, household: household, months: months))
        _inbox = State(initialValue: InboxModel(session: session, household: household))
    }

    var body: some View {
        TabView(selection: $tab) {
            Tab("Overview", systemImage: "house", value: MainTab.overview) {
                OverviewView(session: session, household: household, months: months)
            }
            Tab("Inbox", systemImage: "tray", value: MainTab.inbox) {
                // Without a container, VoiceOver gives the badge's number to what's inside.
                InboxView(model: inbox).accessibilityElement(children: .contain)
            }
            .badge(inbox.openCount)
            Tab("Expenses", systemImage: "list.bullet.rectangle", value: MainTab.expenses) {
                ExpensesView(model: expenses)
            }
            Tab("Account", systemImage: "person", value: MainTab.account) {
                AccountView(session: session, household: household, inbox: inbox, beforeLeaving: expenses.commitDelete)
            }
        }
        // For the badge, before the Inbox is opened.
        .task { await inbox.load() }
        .task { await reminders.opened(household, session: session) }
        // Also when this appears, for a tap that started the app.
        .onChange(of: reminders.opensInbox, initial: true) {
            guard reminders.opensInbox else { return }
            tab = .inbox
            reminders.opensInbox = false
        }
        .onChange(of: inbox.openIds) { sawInbox() }
        .onChange(of: inbox.bankProblems) { sawInbox() }
        .onChange(of: tab) { sawInbox() }
        .onChange(of: scenePhase) { before, now in
            if now == .background {
                commitDeleteInBackground()
                reminders.scheduleCheck()
                #if targetEnvironment(simulator)
                checkSoon()
                #endif
            }
            if now == .active {
                sawInbox()
                Task { await reminders.refreshPermission() }
            }
            // The banks are read once a day, so rows may have come while the app was away.
            if now == .active, before != .active, inbox.content != nil { Task { await inbox.load() } }
        }
    }

    /** iOS can also load this screen in the background, when nobody sees it. */
    private func sawInbox() {
        guard scenePhase == .active, inbox.content != nil else { return }
        reminders.saw(inbox.openIds)
        // Unlike the number of rows, these show only in the Inbox itself.
        if tab == .inbox { reminders.saw(inbox.bankProblems) }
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

    #if targetEnvironment(simulator)
    /** The simulator never refreshes apps in the background, so to try reminders it checks a little after leaving the app. */
    private func checkSoon() {
        let task = UIApplication.shared.beginBackgroundTask()
        Task {
            try? await Task.sleep(for: .seconds(8))
            if scenePhase != .active { await reminders.check(backend: session.backend) }
            UIApplication.shared.endBackgroundTask(task)
        }
    }
    #endif
}
