import Foundation
import Shared
import Testing
@testable import SpendingTracker

@MainActor
struct SessionTests {
    @Test func startsAtLoginWithoutAStoredToken() async {
        let session = makeSession()
        await session.restore()
        #expect(session.phase == .loggedOut)
        #expect(session.notice == nil)
    }

    @Test func restoresAStoredLogin() async {
        let backend = FakeBackend()
        backend.hasToken = true
        let session = makeSession(backend)
        await session.restore()
        #expect(session.phase == .choosingHousehold)
        #expect(session.me == .alice)
    }

    @Test func anExpiredTokenGoesToLoginAndSaysWhy() async {
        let backend = FakeBackend()
        backend.hasToken = true
        backend.meResult = .failure(unauthorized)
        let session = makeSession(backend)
        await session.restore()
        #expect(session.phase == .loggedOut)
        #expect(LoginModel(session: session).error == "Your session has ended. Log in again.")
    }

    @Test(arguments: [offline as any Error, ApiFailure(status: 502, code: "http_502")])
    func aServerThatIsDownKeepsTheLogin(error: any Error) async {
        let backend = FakeBackend()
        backend.hasToken = true
        backend.meResult = .failure(error)
        let session = makeSession(backend)
        await session.restore()
        #expect(session.phase == .unreachable)

        backend.meResult = .success(.alice)
        session.retry()
        #expect(session.phase == .launching)
        await session.restore()
        #expect(session.phase == .choosingHousehold)
    }

    @Test func loginRemembersTheServerOnlyWhenItWorks() async throws {
        let settings = emptySettings()
        let backend = FakeBackend()
        backend.loginResult = .failure(offline)
        let session = SessionStore(settings: settings, makeBackend: { _ in backend })
        await #expect(throws: URLError.self) { try await session.login(serverUrl: "https://a.example", email: "a", password: "b") }
        #expect(session.serverUrl == SessionStore.defaultServerUrl)

        backend.loginResult = .success(.alice)
        try await session.login(serverUrl: "https://a.example", email: "a", password: "b")
        #expect(session.phase == .choosingHousehold)
        #expect(SessionStore(settings: settings, makeBackend: { _ in backend }).serverUrl == "https://a.example")
    }

    @Test func logoutEndsTheSession() async {
        let backend = FakeBackend()
        let session = makeSession(backend)
        session.open(.fake(), hasOthers: true)
        await session.logout()
        #expect(backend.logoutCount == 1)
        #expect(session.phase == .loggedOut)
        #expect(!session.hasOtherHouseholds)
    }
}

@MainActor
struct LoginModelTests {
    private func model(_ backend: FakeBackend = FakeBackend(), isDebugBuild: Bool = true) -> (LoginModel, SessionStore) {
        let session = makeSession(backend)
        let model = LoginModel(session: session, isDebugBuild: isDebugBuild)
        model.email = "alice@example.com"
        model.password = "secret"
        return (model, session)
    }

    @Test func needsEveryField() {
        let (model, _) = model()
        #expect(model.canSubmit)
        model.serverUrl = "  "
        #expect(!model.canSubmit)
    }

    @Test func logsInWithANormalizedUrl() async {
        let (model, session) = model()
        model.serverUrl = " spend.example.com/ "
        await model.submit()
        #expect(session.phase == .choosingHousehold)
        #expect(session.serverUrl == "https://spend.example.com")
    }

    @Test func aReleaseBuildRefusesPlainHttp() async {
        let (model, session) = model(isDebugBuild: false)
        model.serverUrl = "HTTP://spend.example.com"
        await model.submit()
        #expect(model.error == "This build only accepts https:// server URLs.")
        #expect(session.phase == .launching)
    }

    @Test func showsTheServersMessageUntilTheNextEdit() async {
        let backend = FakeBackend()
        backend.loginResult = .failure(ApiFailure(status: 401, code: "invalid_credentials", message: "Wrong email or password"))
        let (model, _) = model(backend)
        await model.submit()
        #expect(model.error == "Wrong email or password")
        #expect(!model.isLoading)
        model.password = "another"
        #expect(model.error == nil)
    }

    @Test func tellsAnOldServerFromAnUnreachableOne() async {
        let backend = FakeBackend()
        backend.loginResult = .failure(ApiFailure(status: 404, code: "http_404"))
        let (model, _) = model(backend)
        await model.submit()
        #expect(model.error?.contains("too old") == true)
        backend.loginResult = .failure(offline)
        await model.submit()
        #expect(model.error?.contains("Couldn't reach http://localhost:8080") == true)
    }
}

@MainActor
struct HouseholdsModelTests {
    @Test func opensASingleHouseholdRightAway() async {
        let session = makeSession()
        await HouseholdsModel(session: session).load()
        #expect(session.phase == .open(.fake()))
        #expect(!session.hasOtherHouseholds)
    }

    @Test func offersAChoiceOfSeveral() async {
        let backend = FakeBackend()
        let cabin = Household.fake(id: "h2", name: "Cabin")
        backend.householdsResult = .success([.fake(), cabin])
        let session = makeSession(backend)
        let model = HouseholdsModel(session: session)
        await model.load()
        #expect(model.state == .ready([.fake(), cabin]))
        model.pick(cabin)
        #expect(session.phase == .open(cabin))
        #expect(session.hasOtherHouseholds)
    }

    @Test func showsAFailure() async {
        let backend = FakeBackend()
        backend.householdsResult = .failure(offline)
        let model = HouseholdsModel(session: makeSession(backend))
        await model.load()
        guard case .failed = model.state else { Issue.record("expected a failure, got \(model.state)"); return }
    }
}

/** Against the simulator's real Keychain. */
struct KeychainTokenStoreTests {
    @Test func keepsATokenPerServer() throws {
        let one = KeychainTokenStore(server: "https://one.\(UUID().uuidString)")
        let two = KeychainTokenStore(server: "https://two.\(UUID().uuidString)")
        defer { one.delete(); two.delete() }
        #expect(one.read() == nil)
        try one.save("first")
        try one.save("second")
        #expect(one.read() == "second")
        #expect(two.read() == nil)
        one.delete()
        #expect(one.read() == nil)
    }
}
