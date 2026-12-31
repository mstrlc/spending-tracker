import Observation

/** The login screen's state. A release build refuses plain http, which only a debug build's Info.plist allows. */
@Observable
final class LoginModel {
    var serverUrl: String { didSet { error = nil } }
    var email = "" { didSet { error = nil } }
    var password = "" { didSet { error = nil } }
    private(set) var isLoading = false
    private(set) var error: String?

    @ObservationIgnored private let session: SessionStore
    @ObservationIgnored private let isDebugBuild: Bool

    init(session: SessionStore, isDebugBuild: Bool = BuildInfo.isDebug) {
        self.session = session
        self.isDebugBuild = isDebugBuild
        serverUrl = session.serverUrl
        error = session.notice
    }

    var canSubmit: Bool {
        !serverUrl.allSatisfy(\.isWhitespace) && !email.allSatisfy(\.isWhitespace) && !password.isEmpty && !isLoading
    }

    func submit() async {
        guard canSubmit else { return }
        let url = normalizeServerUrl(serverUrl)
        if !isDebugBuild && url.lowercased().hasPrefix("http://") {
            error = "This build only accepts https:// server URLs."
            return
        }
        isLoading = true
        error = nil
        defer { isLoading = false }
        do {
            try await session.login(serverUrl: url, email: email, password: password)
        } catch let failure as ApiFailure {
            error = failure.message ?? (failure.status == 404
                // A server from before the bearer-token route the app logs in with.
                ? "This server is too old for the app. Update it and try again."
                : "Could not log in (HTTP \(failure.status)).")
        } catch {
            self.error = "Couldn't reach \(url). Check the URL and that the server is running."
        }
    }
}
