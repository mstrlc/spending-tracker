import Foundation
import Observation
import Shared

/**
 * One month's expenses, with search and deleting with undo: a deleted row leaves the list at once, and the request goes
 * out when the time to undo is over. The editor works on the same model, so what it saves or deletes shows here.
 */
@Observable
final class ExpensesModel {
    struct Content: Equatable {
        let month: Month
        /** Newest first. Rows being deleted are still here; `days` leaves them out. */
        var expenses: [Expense]
        let categories: [Shared.Category]
        let accounts: [Account]
        let members: [Member]
    }

    enum State: Equatable {
        case loading
        /** May still hold the month before while the next one loads. */
        case ready(Content)
        case failed(String)
    }

    struct DayGroup: Equatable, Identifiable {
        let day: Day
        let expenses: [Expense]
        var id: Day { day }
    }

    private(set) var state = State.loading
    var search = ""
    /** The deleted expense that can still be brought back. */
    private(set) var pendingDelete: Expense?
    /** Why the last reload or delete failed. */
    private(set) var problem: String?

    let household: Household
    let months: MonthPager
    @ObservationIgnored let session: SessionStore
    @ObservationIgnored private let undoTime: Duration
    /** Deleted here, whatever an answer that was already on its way says. */
    private var hiddenIds: Set<String> = []
    @ObservationIgnored private var undoTimer: Task<Void, Never>?

    init(session: SessionStore, household: Household, months: MonthPager = MonthPager(), undoTime: Duration = .seconds(6)) {
        self.session = session
        self.household = household
        self.months = months
        self.undoTime = undoTime
    }

    var content: Content? {
        if case .ready(let content) = state { content } else { nil }
    }

    /** Whether what's on screen belongs to another month than the title says. */
    var isStale: Bool { content.map { $0.month != months.month } ?? false }

    /** What to list, by day: the month without deleted rows, narrowed to `search`. */
    var days: [DayGroup] {
        guard let content else { return [] }
        let query = Self.normalized(search)
        let visible = content.expenses.filter { expense in
            !hiddenIds.contains(expense.id) && (query.isEmpty || Self.matches(expense, query, content.categories))
        }
        return Dictionary(grouping: visible) { Day($0.date) }
            .map { DayGroup(day: $0.key, expenses: $0.value) }
            .sorted { $0.day > $1.day }
    }

    /** Loads the month. Paging on before the answer lands drops it, so an older month can't replace a newer one. */
    func load() async {
        let requested = months.month
        problem = nil
        if case .failed = state { state = .loading }
        do {
            let backend = session.backend
            let content = Content(
                month: requested,
                expenses: try await backend.expenses(householdId: household.id, month: requested),
                categories: try await backend.categories(householdId: household.id),
                accounts: try await backend.accounts(householdId: household.id),
                members: try await backend.members(householdId: household.id)
            )
            guard requested == months.month else { return }
            state = .ready(content)
        } catch {
            guard requested == months.month, let message = session.message(for: error, fallback: "Could not load expenses.") else { return }
            if case .ready = state, !isStale { problem = message } else { state = .failed(message) }
        }
    }

    /** Puts a saved expense in its place, or takes it out when its date is now in another month. */
    func upsert(_ expense: Expense) {
        guard var content else { return }
        content.expenses.removeAll { $0.id == expense.id }
        if Day(expense.date).inMonth == content.month {
            content.expenses.append(expense)
            // The server's order: newest day first, then by id.
            content.expenses.sort { (Day($1.date), $0.id) < (Day($0.date), $1.id) }
        }
        state = .ready(content)
    }

    /** Takes the row off the list; the request goes out when the time to undo is over. */
    func delete(_ expense: Expense) {
        // One at a time can be undone, so deleting another settles the one before.
        if let previous = pendingDelete { Task { await send(previous) } }
        problem = nil
        settle()
        hiddenIds.insert(expense.id)
        pendingDelete = expense
        undoTimer = Task {
            try? await Task.sleep(for: undoTime)
            if !Task.isCancelled { await commitDelete() }
        }
    }

    func undoDelete() {
        guard let expense = pendingDelete else { return }
        settle()
        pendingDelete = nil
        hiddenIds.remove(expense.id)
    }

    /** Sends a delete still waiting for its undo time, for when the app is being left. */
    func commitDelete() async {
        guard let expense = pendingDelete else { return }
        pendingDelete = nil
        // A task of its own: settling cancels the timer, which may be what's running this.
        let request = Task { await send(expense) }
        settle()
        await request.value
    }

    private func settle() {
        undoTimer?.cancel()
        undoTimer = nil
    }

    private func send(_ expense: Expense) async {
        do {
            try await session.backend.deleteExpense(householdId: household.id, id: expense.id, version: expense.version)
            // The refunded expense shows how much came back, which only the server adds up.
            if expense.refundOfId != nil { await load() }
        } catch let failure as ApiFailure where failure.status == 404 {
            // Already gone.
        } catch {
            hiddenIds.remove(expense.id)
            if let failure = error as? ApiFailure, failure.isVersionConflict {
                problem = "\(expense.title) was changed on another device, so it wasn't deleted. Refresh to see it."
            } else {
                problem = session.message(for: error, fallback: "Could not delete the expense.")
            }
        }
    }

    /** Lower case without diacritics, so "kava" finds "Káva". */
    private static func normalized(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    }

    private static func matches(_ expense: Expense, _ query: String, _ categories: [Shared.Category]) -> Bool {
        let names = ([expense.categoryId] + expense.lines.map(\.categoryId)).compactMap { $0 }.map(categories.name(of:))
        return ([expense.merchant, expense.notes] + names).contains { normalized($0).contains(query) }
    }
}

extension Expense {
    /** What to call it: the merchant, else the note. */
    var title: String { !merchant.isEmpty ? merchant : !notes.isEmpty ? notes : "Expense" }

    /** The API's rule: spending is positive, money back negative. */
    var isRefund: Bool { amountMinor < 0 }

    /** Lines or a split of its own, which only the web can edit. */
    var isSplit: Bool { !lines.isEmpty || split != nil }
}
