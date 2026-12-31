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
    var accountsResult: Result<[Account], any Error> = .success([])
    var membersResult: Result<[Member], any Error> = .success([])
    var onExpenses: (Month) async throws -> [Expense] = { _ in [] }
    var saveResult: Result<Expense, any Error> = .success(.fake())
    var deleteResult: Result<Void, any Error> = .success(())
    var appLoginPageResult: Result<String, any Error> = .success("https://spend.example.com/app-login")
    private(set) var finishedLogins: [(code: String, verifier: String)] = []
    private(set) var logoutCount = 0
    private(set) var created: [ExpenseInput] = []
    private(set) var updated: [(id: String, input: ExpenseInput)] = []
    private(set) var deleted: [(id: String, version: Int32)] = []

    func login(email: String, password: String) async throws -> Me { try loginResult.get() }
    func appLoginPage() async throws -> String { try appLoginPageResult.get() }

    func finishAppLogin(code: String, codeVerifier: String) async throws -> Me {
        finishedLogins.append((code, codeVerifier))
        return try loginResult.get()
    }

    func me() async throws -> Me { try meResult.get() }
    func logout() async { logoutCount += 1 }
    func households() async throws -> [Household] { try householdsResult.get() }
    func overview(householdId: String, month: Month) async throws -> Overview { try await onOverview(month) }
    func categories(householdId: String) async throws -> [Shared.Category] { try categoriesResult.get() }
    func accounts(householdId: String) async throws -> [Account] { try accountsResult.get() }
    func members(householdId: String) async throws -> [Member] { try membersResult.get() }
    func expenses(householdId: String, month: Month) async throws -> [Expense] { try await onExpenses(month) }

    func createExpense(householdId: String, input: ExpenseInput) async throws -> Expense {
        created.append(input)
        return try saveResult.get()
    }

    func updateExpense(householdId: String, id: String, input: ExpenseInput) async throws -> Expense {
        updated.append((id, input))
        return try saveResult.get()
    }

    func deleteExpense(householdId: String, id: String, version: Int32) async throws {
        deleted.append((id, version))
        try deleteResult.get()
    }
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

extension Account {
    static func fake(_ id: String, owner: String? = nil, status: AccountStatus = .active) -> Account {
        Account(
            id: id, name: id.capitalized, ownerUserId: owner, status: status, version: 1, kind: .bank, iban: nil,
            interestTaxPercent: nil, cards: []
        )
    }
}

extension Member {
    static func fake(_ id: String) -> Member {
        Member(userId: id, displayName: id.capitalized, role: .member, hasLogin: true, legalName: "")
    }
}

extension Expense {
    static func fake(
        id: String = "e1", day: Day = Day(year: 2026, month: 11, day: 5), amount: Int64 = 12_990, merchant: String = "Lidl",
        category: String? = nil, account: String? = nil, notes: String = "", version: Int32 = 3, trip: String? = nil,
        original: (Int64, String)? = nil, split: [Share]? = nil, createsDebt: Bool = true, lines: [ExpenseLine] = [],
        refundOf: String? = nil
    ) -> Expense {
        Expense(
            id: id, date: day.shared, amountMinor: amount, merchantId: nil, merchant: merchant, categoryId: category,
            accountId: account, paidByUserId: nil, notes: notes, version: version, tripId: trip,
            originalAmountMinor: original.map { KotlinLong(longLong: $0.0) }, originalCurrency: original?.1, split: split,
            createsDebt: createsDebt, debts: [], lines: lines, refundOfId: refundOf, refundedMinor: 0
        )
    }
}

extension Shared.Category {
    static func fake(
        _ id: String, parent: String? = nil, kind: CategoryKind = .consumption, archived: Bool = false
    ) -> Shared.Category {
        Shared.Category(id: id, parentId: parent, name: id.capitalized, kind: kind, archived: archived, sortOrder: 0, version: 1)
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
