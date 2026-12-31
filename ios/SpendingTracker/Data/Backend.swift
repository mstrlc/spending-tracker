import Foundation
import Shared

/**
 * What the app asks of one server, over the shared client SDK. Screens and `SessionStore` depend on this protocol, so
 * tests fake it (`FakeBackend`). Failures are an `ApiFailure` when the server answered, anything else when it didn't.
 */
protocol Backend {
    /** Whether a token from an earlier login is stored for this server. */
    var hasToken: Bool { get }

    /** Logs in and stores the token. */
    func login(email: String, password: String) async throws -> Me
    /** The address of the server's web page for logging in to the app; a 404 on servers without one. */
    func appLoginPage() async throws -> String
    /** Finishes a login on that page and stores the token. */
    func finishAppLogin(code: String, codeVerifier: String) async throws -> Me
    func me() async throws -> Me
    /** Ends the session on the server when it can be reached, and forgets the token either way. */
    func logout() async

    func households() async throws -> [Household]
    func overview(householdId: String, month: Month) async throws -> Overview
    func categories(householdId: String) async throws -> [Shared.Category]
    func accounts(householdId: String) async throws -> [Account]
    func members(householdId: String) async throws -> [Member]

    /** The month's expenses, newest first. */
    func expenses(householdId: String, month: Month) async throws -> [Expense]
    func createExpense(householdId: String, input: ExpenseInput) async throws -> Expense
    /** Replaces the whole expense: whatever `input` leaves out is lost. */
    func updateExpense(householdId: String, id: String, input: ExpenseInput) async throws -> Expense
    func deleteExpense(householdId: String, id: String, version: Int32) async throws

    /** Whether the stored login can be used while the phone is locked, which looking at the Inbox in the background needs. */
    func keepLoginReadableWhileLocked(_ readable: Bool)
    /** The bank rows waiting in the Inbox with their suggestions, newest first. */
    func inbox(householdId: String) async throws -> [BankRow]
    /** The bank rows already decided whose bank day is `since` or later. */
    func decided(householdId: String, since: Day) async throws -> [BankRow]
    func bankFeeds(householdId: String) async throws -> [BankFeed]
    func bankConnections(householdId: String) async throws -> BankConnections
    func assets(householdId: String) async throws -> [Asset]
    /** Takes `rows` out of the Inbox by making them what `filing` says. A row's version goes up by one. */
    func file(householdId: String, rows: [BankRowRef], as filing: Filing) async throws
    /** Puts filed rows back in the Inbox, and deletes what was made from them. */
    func undoFiling(householdId: String, rows: [BankRowRef]) async throws
}

/** What bank rows become. */
nonisolated enum Filing: Equatable {
    /** `ExpenseInput.bankRows` and `IncomeInput.bankRows` hold the rows. */
    case expense(ExpenseInput)
    case income(IncomeInput)
    /** With two rows the other account is known from the second. */
    case transfer(otherAccountId: String?)
    case settlement(from: String, to: String)
    case contribution(assetId: String)
    case skip(reason: String)
    /** The same as an expense or income line that's already there. */
    case existingExpense(id: String)
    case existingIncome(id: String)
}

/** A non-2xx answer from the API: the Swift side of the shared client's `ApiException`. */
nonisolated struct ApiFailure: Error, Equatable {
    let status: Int
    let code: String
    var message: String?

    var isUnauthorized: Bool { status == 401 }
    /** The row changed since it was read. */
    var isVersionConflict: Bool { status == 409 && code == "version_conflict" }
    /** What it was about changed, was decided or went away since it was read, so reading it again settles it. */
    var isOutOfDate: Bool { status == 409 || status == 404 }
}

/** The real `Backend`: the shared repositories over one `ApiClient`, with the token in the Keychain. */
final class LiveBackend: Backend {
    private let tokens: KeychainTokenStore
    private let auth: AuthRepository
    private let householdRepository: HouseholdRepository
    private let overviewRepository: OverviewRepository
    private let categoryRepository: CategoryRepository
    private let accountRepository: AccountRepository
    private let expenseRepository: ExpenseRepository
    private let incomeRepository: IncomeRepository
    private let assetRepository: AssetRepository
    private let inboxRepository: InboxRepository

    init(serverUrl: String) {
        tokens = KeychainTokenStore(server: serverUrl)
        let api = ApiClient(baseUrl: serverUrl, tokenStore: tokens, engine: nil, debugBuild: BuildInfo.isDebug)
        auth = AuthRepository(api: api)
        householdRepository = HouseholdRepository(api: api)
        overviewRepository = OverviewRepository(api: api)
        categoryRepository = CategoryRepository(api: api)
        accountRepository = AccountRepository(api: api)
        expenseRepository = ExpenseRepository(api: api)
        incomeRepository = IncomeRepository(api: api)
        assetRepository = AssetRepository(api: api)
        inboxRepository = InboxRepository(api: api)
    }

    var hasToken: Bool { tokens.read() != nil }

    func keepLoginReadableWhileLocked(_ readable: Bool) { tokens.setReadableWhileLocked(readable) }

    func login(email: String, password: String) async throws -> Me {
        let response = try await failures { try await auth.login(email: email, password: password) }
        try tokens.save(response.token)
        return response.me
    }

    func appLoginPage() async throws -> String {
        try await failures { try await auth.appLoginPage() }.url
    }

    func finishAppLogin(code: String, codeVerifier: String) async throws -> Me {
        let response = try await failures { try await auth.finishAppLogin(code: code, codeVerifier: codeVerifier) }
        try tokens.save(response.token)
        return response.me
    }

    func me() async throws -> Me {
        try await failures { try await auth.me() }
    }

    func logout() async {
        try? await auth.logout()
        tokens.delete()
    }

    func households() async throws -> [Household] {
        try await failures { try await householdRepository.listHouseholds() }
    }

    func overview(householdId: String, month: Month) async throws -> Overview {
        try await failures { try await overviewRepository.get(householdId: householdId, month: month.description) }
    }

    func categories(householdId: String) async throws -> [Shared.Category] {
        try await failures { try await categoryRepository.list(householdId: householdId) }
    }

    func accounts(householdId: String) async throws -> [Account] {
        try await failures { try await accountRepository.list(householdId: householdId) }
    }

    func members(householdId: String) async throws -> [Member] {
        try await failures { try await householdRepository.listMembers(householdId: householdId) }
    }

    func expenses(householdId: String, month: Month) async throws -> [Expense] {
        try await failures {
            try await expenseRepository.list(householdId: householdId, from: month.firstDay.shared, to: month.lastDay.shared)
        }
    }

    func createExpense(householdId: String, input: ExpenseInput) async throws -> Expense {
        try await failures { try await expenseRepository.create(householdId: householdId, input: input) }
    }

    func updateExpense(householdId: String, id: String, input: ExpenseInput) async throws -> Expense {
        try await failures { try await expenseRepository.update(householdId: householdId, id: id, input: input) }
    }

    func deleteExpense(householdId: String, id: String, version: Int32) async throws {
        try await failures { try await expenseRepository.delete(householdId: householdId, id: id, version: version) }
    }

    func inbox(householdId: String) async throws -> [BankRow] {
        try await failures { try await inboxRepository.pending(householdId: householdId) }
    }

    func decided(householdId: String, since: Day) async throws -> [BankRow] {
        try await failures { try await inboxRepository.decided(householdId: householdId, from: since.shared) }
    }

    func bankFeeds(householdId: String) async throws -> [BankFeed] {
        try await failures { try await inboxRepository.feeds(householdId: householdId) }
    }

    func bankConnections(householdId: String) async throws -> BankConnections {
        try await failures { try await inboxRepository.connections(householdId: householdId) }
    }

    func assets(householdId: String) async throws -> [Asset] {
        try await failures { try await assetRepository.list(householdId: householdId) }
    }

    func file(householdId: String, rows: [BankRowRef], as filing: Filing) async throws {
        try await failures {
            switch filing {
            case .expense(let input):
                _ = try await expenseRepository.create(householdId: householdId, input: input)
            case .income(let input):
                _ = try await incomeRepository.create(householdId: householdId, input: input)
            case .transfer(let otherAccountId):
                let input = TransferBankRows(rows: rows, otherAccountId: otherAccountId, notes: "")
                _ = try await inboxRepository.transfer(householdId: householdId, input: input)
            case .settlement(let from, let to):
                let input = SettleBankRows(rows: rows, fromUserId: from, toUserId: to, notes: "")
                _ = try await inboxRepository.settle(householdId: householdId, input: input)
            case .contribution(let assetId):
                let input = ContributeBankRows(rows: rows, assetId: assetId, notes: "")
                _ = try await inboxRepository.contribute(householdId: householdId, input: input)
            case .skip(let reason):
                _ = try await inboxRepository.skip(householdId: householdId, input: SkipBankRows(rows: rows, reason: reason))
            case .existingExpense(let id):
                _ = try await inboxRepository.link(householdId: householdId, input: LinkBankRows(rows: rows, expenseId: id, incomeId: nil))
            case .existingIncome(let id):
                _ = try await inboxRepository.link(householdId: householdId, input: LinkBankRows(rows: rows, expenseId: nil, incomeId: id))
            }
        }
    }

    func undoFiling(householdId: String, rows: [BankRowRef]) async throws {
        _ = try await failures { try await inboxRepository.undo(householdId: householdId, rows: rows) }
    }

    /** Turns the Kotlin `ApiException` inside an `NSError` into an `ApiFailure`; other errors pass through. */
    private func failures<T>(_ call: () async throws -> T) async throws -> T {
        do {
            return try await call()
        } catch {
            guard let exception = (error as NSError).userInfo["KotlinException"] as? ApiException else { throw error }
            throw ApiFailure(status: Int(exception.status), code: exception.error.code, message: exception.error.message)
        }
    }
}

// Kotlin classes aren't Sendable to Swift. The repositories hold nothing but the ApiClient, which is safe to call from any
// thread.
extension AuthRepository: @retroactive @unchecked Sendable {}
extension HouseholdRepository: @retroactive @unchecked Sendable {}
extension OverviewRepository: @retroactive @unchecked Sendable {}
extension CategoryRepository: @retroactive @unchecked Sendable {}
extension AccountRepository: @retroactive @unchecked Sendable {}
extension ExpenseRepository: @retroactive @unchecked Sendable {}
extension IncomeRepository: @retroactive @unchecked Sendable {}
extension AssetRepository: @retroactive @unchecked Sendable {}
extension InboxRepository: @retroactive @unchecked Sendable {}
// Kotlin data classes of nothing but immutable values.
extension ExpenseInput: @retroactive @unchecked Sendable {}
extension IncomeInput: @retroactive @unchecked Sendable {}
extension BankRowRef: @retroactive @unchecked Sendable {}
extension TransferBankRows: @retroactive @unchecked Sendable {}
extension SettleBankRows: @retroactive @unchecked Sendable {}
extension ContributeBankRows: @retroactive @unchecked Sendable {}
extension SkipBankRows: @retroactive @unchecked Sendable {}
extension LinkBankRows: @retroactive @unchecked Sendable {}

enum BuildInfo {
    #if DEBUG
    static let isDebug = true
    #else
    static let isDebug = false
    #endif
}
