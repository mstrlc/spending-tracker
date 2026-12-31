import Shared
import SwiftUI

/** The app's main shell: tabs for one household, which look at the same month. */
struct MainView: View {
    let session: SessionStore
    let household: Household
    @State private var months: MonthPager
    @State private var expenses: ExpensesModel
    @Environment(\.scenePhase) private var scenePhase

    init(session: SessionStore, household: Household) {
        self.session = session
        self.household = household
        let months = MonthPager()
        _months = State(initialValue: months)
        _expenses = State(initialValue: ExpensesModel(session: session, household: household, months: months))
    }

    var body: some View {
        TabView {
            Tab("Overview", systemImage: "house") {
                OverviewView(session: session, household: household, months: months)
            }
            Tab("Expenses", systemImage: "list.bullet.rectangle") {
                ExpensesView(model: expenses)
            }
            Tab("Account", systemImage: "person") {
                AccountView(session: session, household: household, beforeLeaving: expenses.commitDelete)
            }
        }
        .onChange(of: scenePhase) {
            if scenePhase == .background { commitDeleteInBackground() }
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
