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
    func me() async throws -> Me
    /** Ends the session on the server when it can be reached, and forgets the token either way. */
    func logout() async

    func households() async throws -> [Household]
    func overview(householdId: String, month: Month) async throws -> Overview
    func categories(householdId: String) async throws -> [Shared.Category]
}

/** A non-2xx answer from the API: the Swift side of the shared client's `ApiException`. */
nonisolated struct ApiFailure: Error, Equatable {
    let status: Int
    let code: String
    var message: String?

    var isUnauthorized: Bool { status == 401 }
}

/** The real `Backend`: the shared repositories over one `ApiClient`, with the token in the Keychain. */
final class LiveBackend: Backend {
    private let tokens: KeychainTokenStore
    private let auth: AuthRepository
    private let householdRepository: HouseholdRepository
    private let overviewRepository: OverviewRepository
    private let categoryRepository: CategoryRepository

    init(serverUrl: String) {
        tokens = KeychainTokenStore(server: serverUrl)
        let api = ApiClient(baseUrl: serverUrl, tokenStore: tokens, engine: nil, debugBuild: BuildInfo.isDebug)
        auth = AuthRepository(api: api)
        householdRepository = HouseholdRepository(api: api)
        overviewRepository = OverviewRepository(api: api)
        categoryRepository = CategoryRepository(api: api)
    }

    var hasToken: Bool { tokens.read() != nil }

    func login(email: String, password: String) async throws -> Me {
        let response = try await failures { try await auth.login(email: email, password: password) }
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

enum BuildInfo {
    #if DEBUG
    static let isDebug = true
    #else
    static let isDebug = false
    #endif
}
