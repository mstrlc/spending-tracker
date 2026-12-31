import Foundation
import Observation
import Shared

/**
 * The app's session: restores a stored login at start, logs in and out, and holds the household being looked at. Its
 * `phase` decides which screen `RootView` shows.
 */
@Observable
final class SessionStore {
    enum Phase: Equatable {
        case launching
        /** A login is stored, but its server didn't answer. */
        case unreachable
        case loggedOut
        case choosingHousehold
        case open(Household)
    }

    /** The host's API from the simulator, on the main checkout's port. */
    static let defaultServerUrl = "http://localhost:8080"
    private static let serverUrlKey = "serverUrl"

    private(set) var phase = Phase.launching
    private(set) var me: Me?
    /** The server last logged in to; remembered across launches. */
    private(set) var serverUrl: String
    /** Why the login screen is showing, when it isn't the user's own doing. */
    private(set) var notice: String?
    /** Whether there's another household to switch to. */
    private(set) var hasOtherHouseholds = false

    @ObservationIgnored private(set) var backend: Backend
    @ObservationIgnored private let makeBackend: (String) -> Backend
    @ObservationIgnored private let settings: UserDefaults

    init(settings: UserDefaults = .standard, makeBackend: @escaping (String) -> Backend = { LiveBackend(serverUrl: $0) }) {
        let url = settings.string(forKey: Self.serverUrlKey) ?? Self.defaultServerUrl
        self.settings = settings
        self.makeBackend = makeBackend
        serverUrl = url
        backend = makeBackend(url)
    }

    /** Skips the login screen when the stored token still works. The launching screen calls this once it's up. */
    func restore() async {
        guard backend.hasToken else {
            phase = .loggedOut
            return
        }
        do {
            me = try await backend.me()
            phase = .choosingHousehold
        } catch let failure as ApiFailure where failure.isUnauthorized {
            expire()
        } catch {
            // Server down, or a proxy answering for it: the login may still be good.
            phase = .unreachable
        }
    }

    /** Tries `restore` again, by way of the launching screen. */
    func retry() {
        phase = .launching
    }

    /** Opens a session on `serverUrl` with `logIn`, which picks the way; the server is remembered once that works. */
    func login(serverUrl: String, with logIn: (Backend) async throws -> Me) async throws {
        let backend = makeBackend(serverUrl)
        let me = try await logIn(backend)
        settings.set(serverUrl, forKey: Self.serverUrlKey)
        self.serverUrl = serverUrl
        self.backend = backend
        self.me = me
        notice = nil
        phase = .choosingHousehold
    }

    func logout() async {
        await backend.logout()
        reset()
    }

    /** Leaves the stored login alone; for when its server can't be reached. */
    func showLogin() {
        reset()
    }

    /** `hasOthers`: whether the user could pick a different one. */
    func open(_ household: Household, hasOthers: Bool) {
        hasOtherHouseholds = hasOthers
        phase = .open(household)
    }

    func switchHousehold() {
        phase = .choosingHousehold
    }

    /**
     * The text to show for a failed request, or nil when there's nothing to show: the screen went away and cancelled it,
     * or the session has ended (the shared client has already dropped the token), which goes back to the login screen.
     */
    func message(for error: any Error, fallback: String) -> String? {
        if error is CancellationError || Task.isCancelled { return nil }
        guard let failure = error as? ApiFailure else {
            return "Couldn't reach \(serverUrl). Check your connection and try again."
        }
        if failure.isUnauthorized {
            expire()
            return nil
        }
        return failure.message ?? "\(fallback) (HTTP \(failure.status))"
    }

    private func expire() {
        reset()
        notice = "Your session has ended. Log in again."
    }

    private func reset() {
        me = nil
        notice = nil
        hasOtherHouseholds = false
        phase = .loggedOut
    }
}
