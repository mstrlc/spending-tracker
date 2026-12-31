import Observation
import Shared

/** One month of the household at a glance. Categories come along for the names and hues of the top categories. */
@Observable
final class OverviewModel {
    enum State: Equatable {
        case loading
        /** May still hold the month before while the next one loads; `Overview.month` says which it is. */
        case ready(Overview, [Shared.Category])
        case failed(String)
    }

    private(set) var state = State.loading
    /** Why the last reload of a month already on screen failed. */
    private(set) var refreshError: String?
    var month: Month { months.month }

    let months: MonthPager
    let household: Household
    @ObservationIgnored private let session: SessionStore

    init(session: SessionStore, household: Household, months: MonthPager = MonthPager()) {
        self.session = session
        self.household = household
        self.months = months
    }

    /** Whether what's on screen belongs to another month than the title says. */
    var isStale: Bool {
        if case .ready(let overview, _) = state { overview.month != month.description } else { false }
    }

    /** Loads `month`. Paging on before the answer lands drops it, so an older month can't replace a newer one. */
    func load() async {
        let requested = month
        refreshError = nil
        if case .failed = state { state = .loading }
        do {
            let overview = try await session.backend.overview(householdId: household.id, month: requested)
            let categories = try await session.backend.categories(householdId: household.id)
            guard requested == month else { return }
            state = .ready(overview, categories)
        } catch {
            guard requested == month, let message = session.message(for: error, fallback: "Could not load the overview.") else { return }
            // Figures of the same month stay, with a note; another month's would sit under the wrong title.
            if case .ready = state, !isStale { refreshError = message } else { state = .failed(message) }
        }
    }
}

extension Overview {
    var savedMinor: Int64 { thisMonth.incomeMinor - thisMonth.spendingMinor }

    /** Spending so far as a percentage of a typical month's by the same day; nil without a typical month to compare. */
    var spendingPacePercent: Int? {
        guard let typical = typicalMonth, typical.spendingMinor > 0, daysInMonth > 0, daysElapsed > 0 else { return nil }
        let expected = Double(typical.spendingMinor) * Double(daysElapsed) / Double(daysInMonth)
        return Int((Double(thisMonth.spendingMinor) / expected * 100).rounded())
    }
}
