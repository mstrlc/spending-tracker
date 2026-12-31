import Foundation
import Shared
@testable import SpendingTracker

/** A `Backend` whose answers the test sets. */
final class FakeBackend: Backend {
    var hasToken = false
    var loginResult: Result<Me, any Error> = .success(.alice)
    var meResult: Result<Me, any Error> = .success(.alice)
    var householdsResult: Result<[Household], any Error> = .success([.fake()])
    var categoriesResult: Result<[Shared.Category], any Error> = .success([])
    /** Called per request, so a test can answer late or per month. */
    var onOverview: (Month) async throws -> Overview = { .fake(month: $0) }
    private(set) var logoutCount = 0

    func login(email: String, password: String) async throws -> Me { try loginResult.get() }
    func me() async throws -> Me { try meResult.get() }
    func logout() async { logoutCount += 1 }
    func households() async throws -> [Household] { try householdsResult.get() }
    func overview(householdId: String, month: Month) async throws -> Overview { try await onOverview(month) }
    func categories(householdId: String) async throws -> [Shared.Category] { try categoriesResult.get() }
}

nonisolated let unauthorized = ApiFailure(status: 401, code: "unauthorized", message: "Not logged in")
nonisolated let offline = URLError(.cannotConnectToHost)

/** Settings of its own for each test, so they can run side by side. */
func emptySettings() -> UserDefaults {
    let name = "tests.\(UUID().uuidString)"
    let settings = UserDefaults(suiteName: name)!
    settings.removePersistentDomain(forName: name)
    return settings
}

func makeSession(_ backend: FakeBackend = FakeBackend()) -> SessionStore {
    SessionStore(settings: emptySettings(), makeBackend: { _ in backend })
}

extension Me {
    static var alice: Me { Me(id: "u1", email: "alice@example.com", displayName: "Alice") }
}

extension Household {
    static func fake(id: String = "h1", name: String = "Home") -> Household {
        Household(id: id, name: name, currency: "CZK", role: .owner, debtsFrom: nil, jointFunding: .pot)
    }
}

extension Shared.Category {
    static func fake(_ id: String, parent: String? = nil, kind: CategoryKind = .consumption) -> Shared.Category {
        Shared.Category(id: id, parentId: parent, name: id.capitalized, kind: kind, archived: false, sortOrder: 0, version: 1)
    }
}

extension Overview {
    static func fake(
        month: Month = Month(year: 2026, number: 11), spending: Int64 = 50_000, income: Int64 = 80_000,
        typicalSpending: Int64? = nil, daysElapsed: Int32 = 30
    ) -> Overview {
        let date = Kotlinx_datetimeLocalDate(year: Int32(month.year), month: Int32(month.number), day: 1)
        return Overview(
            month: month.description, daysElapsed: daysElapsed, daysInMonth: 30,
            thisMonth: MonthFlow(month: month.description, incomeMinor: income, spendingMinor: spending, investedMinor: 0),
            typicalMonth: typicalSpending.map {
                TypicalMonth(incomeMinor: 0, spendingMinor: $0, investedMinor: 0, monthCount: 6, outlierMonths: [])
            },
            history: [], anomalyMonth: month.description, anomalies: [], subscriptions: [], topCategories: [], topMerchants: [],
            topSources: [], incomeSources: [], deductionsMinor: 0,
            netWorth: NetWorth(
                on: date, netMinor: 0, accountsMinor: 0, assetsMinor: 0, liabilitiesMinor: 0, liquidMinor: 0, runwayMonths: nil,
                accountsRead: 0
            ),
            freshness: Freshness(feeds: [], pendingRows: 0, pendingInMonth: 0)
        )
    }
}
