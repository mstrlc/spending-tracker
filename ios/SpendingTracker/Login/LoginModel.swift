import AuthenticationServices
import Observation
import Shared

/**
 * The login screen's state. Logging in goes through the server's web page, so password managers match its address; the
 * email and password form is there for servers without that page. A release build refuses plain http, which only a debug
 * build's Info.plist allows.
 */
@Observable
final class LoginModel {
    var serverUrl: String { didSet { error = nil } }
    var email = "" { didSet { error = nil } }
    var password = "" { didSet { error = nil } }
    /** Shows the email and password form instead of using the web page. */
    var usesPassword = false { didSet { error = nil } }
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
        !isLoading && !serverUrl.allSatisfy(\.isWhitespace)
            && (!usesPassword || (!email.allSatisfy(\.isWhitespace) && !password.isEmpty))
    }

    /** `openPage` shows the web page and returns the URL it ends on. */
    func submit(openPage: (URL) async throws -> URL) async {
        guard canSubmit else { return }
        let url = normalizeServerUrl(serverUrl)
        guard isAllowed(url) else {
            error = "This build only accepts https:// server URLs."
            return
        }
        isLoading = true
        error = nil
        defer { isLoading = false }
        do {
            if usesPassword {
                try await session.login(serverUrl: url) { try await $0.login(email: email, password: password) }
            } else {
                try await session.login(serverUrl: url) { try await logInOnPage(of: $0, openPage: openPage) }
            }
        } catch WebLogin.Failure.cancelled, ASWebAuthenticationSessionError.canceledLogin, is CancellationError {
            // The user's own doing; the form is still there.
        } catch WebLogin.Failure.invalidAnswer {
            error = "The server's login page didn't answer as expected. Try again, or use your email and password."
        } catch let failure as ApiFailure where failure.status == 404 && !usesPassword {
            usesPassword = true
            error = "This server doesn't have the web login yet. Use your email and password."
        } catch let failure as ApiFailure {
            error = failure.message ?? (failure.status == 404
                // A server from before the bearer-token route the app logs in with.
                ? "This server is too old for the app. Update it and try again."
                : "Could not log in (HTTP \(failure.status)).")
        } catch {
            self.error = "Couldn't reach \(url). Check the URL and that the server is running."
        }
    }

    private func logInOnPage(of backend: Backend, openPage: (URL) async throws -> URL) async throws -> Me {
        let login = WebLogin()
        let page = try login.url(page: try await backend.appLoginPage())
        // The password is typed there, so the page is held to the same rule as the server.
        guard isAllowed(page.absoluteString) else { throw WebLogin.Failure.invalidAnswer }
        let code = try login.code(from: try await openPage(page))
        return try await backend.finishAppLogin(code: code, codeVerifier: login.verifier)
    }

    private func isAllowed(_ url: String) -> Bool {
        isDebugBuild || !url.lowercased().hasPrefix("http://")
    }
}
