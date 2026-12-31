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
    var onInbox: () async throws -> [BankRow] = { [] }
    var onDecided: () async throws -> [BankRow] = { [] }
    private(set) var decidedSince: Day?
    var feedAccountIds: [String] = []
    var banks = (connections: BankConnections.fake([]), feeds: [BankFeed]())
    var assetsResult: Result<[Asset], any Error> = .success([])
    /** Called per request, so a test can fail one or answer late. */
    var onFile: ([BankRowRef]) async throws -> Void = { _ in }
    var undoFilingResult: Result<Void, any Error> = .success(())
    private(set) var filed: [(rows: [String], filing: Filing)] = []
    private(set) var unfiled: [[BankRowRef]] = []
    var appLoginPageResult: Result<String, any Error> = .success("https://spend.example.com/app-login")
    private(set) var finishedLogins: [(code: String, verifier: String)] = []
    private(set) var logoutCount = 0
    private(set) var created: [ExpenseInput] = []
    private(set) var updated: [(id: String, input: ExpenseInput)] = []
    private(set) var deleted: [(id: String, version: Int32)] = []

    private(set) var readableWhileLocked = false

    func keepLoginReadableWhileLocked(_ readable: Bool) { readableWhileLocked = readable }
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

    func inbox(householdId: String) async throws -> [BankRow] { try await onInbox() }

    func decided(householdId: String, since: Day) async throws -> [BankRow] {
        decidedSince = since
        return try await onDecided()
    }

    func bankFeeds(householdId: String) async throws -> [BankFeed] { feedAccountIds.map { .fake(account: $0) } + banks.feeds }
    func bankConnections(householdId: String) async throws -> BankConnections { banks.connections }
    func assets(householdId: String) async throws -> [Asset] { try assetsResult.get() }

    func file(householdId: String, rows: [BankRowRef], as filing: Filing) async throws {
        filed.append((rows.map(\.id), filing))
        try await onFile(rows)
    }

    func undoFiling(householdId: String, rows: [BankRowRef]) async throws {
        unfiled.append(rows)
        try undoFilingResult.get()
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

extension BankFeed {
    static func fake(account: String, connection: String? = nil, synced: String? = nil) -> BankFeed {
        BankFeed(
            id: "feed-\(account)", accountId: account, name: account, institution: .kb, source: "gocardless", iban: nil, currency: "CZK",
            importFrom: nil, version: 1, rowCount: 0, pendingCount: 0, lastDate: nil, connectionId: connection, lastSyncedAt: synced, syncsToday: 0,
            balance: nil, lastSync: nil
        )
    }
}

extension BankConnections {
    static func fake(_ connections: [BankConnection], configured: Bool = true, nextSync: String? = "2027-01-01T05:00:00Z") -> BankConnections {
        BankConnections(configured: configured, connections: connections, nextSyncAt: nextSync)
    }
}

extension BankConnection {
    static func fake(_ id: String = "c1", _ status: BankConnectionStatus = .active, expires: String? = nil) -> BankConnection {
        BankConnection(
            id: id, institutionId: "KB", institutionName: "KB", status: status, consentExpiresAt: expires, lastError: "", version: 1, accounts: []
        )
    }
}

extension BankRow {
    static func fake(
        _ id: String = "r1", day: Day = Day(year: 2026, month: 11, day: 5), amount: Int64 = -12_990, currency: String = "CZK",
        account: String = "joint", text: String = "LIDL", hint: String = "", version: Int32 = 1, suggestion: BankRowSuggestion? = .fake(),
        draft: SplitDraft? = nil
    ) -> BankRow {
        BankRow(
            id: id, feedId: "f", accountId: account, date: day.shared, bookingDate: day.shared, amountMinor: amount, currency: currency,
            counterpartyName: "", counterpartyIban: nil, counterpartyAccount: "", text: text, message: "", code: "", hint: hint,
            merchantKey: text, outcome: .pending, expenseId: nil, incomeId: nil, transferId: nil, settlementId: nil, contributionId: nil,
            skipReason: nil, decidedByUserId: nil, decidedAuto: false, ruleId: nil, decidedAt: nil, version: version,
            suggestion: suggestion, outcomeLabel: nil, remember: true, draft: draft
        )
    }
}

extension BankRow {
    static func decided(
        _ id: String, _ outcome: BankRowOutcome = .expense, record: String? = "x1", at: String = "2026-12-31T10:00:00.123456Z",
        amount: Int64 = -12_990, label: String? = "Lidl", version: Int32 = 2
    ) -> BankRow {
        let day = Day(year: 2026, month: 12, day: 30).shared
        return BankRow(
            id: id, feedId: "f", accountId: "joint", date: day, bookingDate: day, amountMinor: amount, currency: "CZK",
            counterpartyName: "", counterpartyIban: nil, counterpartyAccount: "", text: "LIDL", message: "", code: "", hint: "",
            merchantKey: "LIDL", outcome: outcome, expenseId: outcome == .expense ? record : nil, incomeId: nil,
            transferId: outcome == .transfer ? record : nil, settlementId: nil, contributionId: nil,
            skipReason: outcome == .skipped ? "Not ours" : nil, decidedByUserId: "alice", decidedAuto: false, ruleId: nil, decidedAt: at,
            version: version, suggestion: nil, outcomeLabel: label, remember: true, draft: nil
        )
    }
}

extension BankRowSuggestion {
    static func fake(
        _ record: SuggestedRecord = .expense, amount: Int64? = 12_990, merchant: String = "Lidl", category: String? = "food",
        owner: String? = nil, source: String = "", duplicates: [DuplicateCandidate] = [], transferTo: [String] = [],
        transferAccount: String? = nil, settle: (String, String)? = nil, rule: String? = nil, skip: String? = nil,
        incomeKind: IncomeKind = .earning, earnedMonth: String? = nil, refunds: [RefundCandidate] = [], tax: Int64? = nil,
        asset: String? = nil, notes: String? = nil
    ) -> BankRowSuggestion {
        BankRowSuggestion(
            record: record, amountMinor: amount.map { KotlinLong(longLong: $0) }, originalAmountMinor: nil, originalCurrency: nil,
            merchant: merchant, categoryId: category, paidByUserId: owner, incomeSource: source, duplicates: duplicates,
            transferCandidates: transferTo.map {
                TransferCandidate(
                    rowId: $0, version: 1, accountId: "revolut", date: Day(year: 2026, month: 11, day: 5).shared, amountMinor: 0,
                    currency: "CZK", text: ""
                )
            },
            transferAccountId: transferAccount, settleFromUserId: settle?.0, settleToUserId: settle?.1, ruleId: rule, ruleName: rule,
            skipReason: skip, incomeKind: incomeKind, earnedMonth: earnedMonth, refundCandidates: refunds,
            withheldTaxMinor: tax.map { KotlinLong(longLong: $0) }, assetId: asset, notes: notes
        )
    }
}

extension RefundCandidate {
    static func fake(_ id: String, label: String) -> RefundCandidate {
        RefundCandidate(id: id, date: Day(year: 2026, month: 10, day: 1).shared, amountMinor: 99_000, refundedMinor: 0, label: label)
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
