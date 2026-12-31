import CryptoKit
import Foundation
import Security

/**
 * One login through the server's own web page, where a password manager sees the server's address. The page answers with
 * a code on `callbackScheme`; the code only works together with `verifier`, which never leaves the app until the
 * exchange, and `state` ties the answer to this login.
 */
nonisolated struct WebLogin {
    static let callbackScheme = "dev.spendingtracker.ios"

    enum Failure: Error, Equatable {
        /** The user turned the login down on the page. */
        case cancelled
        /** The server's answer, or the page's, isn't one this login can use. */
        case invalidAnswer
    }

    let verifier: String
    let state: String

    init() {
        verifier = Self.randomToken()
        state = Self.randomToken()
    }

    /** SHA-256 of the verifier, as PKCE's S256 has it. */
    var challenge: String { Self.base64Url(Data(SHA256.hash(data: Data(verifier.utf8)))) }

    /** `page` (from the server) with this login's parameters. */
    func url(page: String) throws -> URL {
        guard var parts = URLComponents(string: page), ["http", "https"].contains(parts.scheme?.lowercased()), parts.host != nil else {
            throw Failure.invalidAnswer
        }
        parts.queryItems = [URLQueryItem(name: "challenge", value: challenge), URLQueryItem(name: "state", value: state)]
        guard let url = parts.url else { throw Failure.invalidAnswer }
        return url
    }

    /** The code in the URL the page sent the browser back to. */
    func code(from callback: URL) throws -> String {
        let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
        guard callback.scheme == Self.callbackScheme, value("state") == state else { throw Failure.invalidAnswer }
        if value("error") != nil { throw Failure.cancelled }
        guard let code = value("code"), !code.isEmpty else { throw Failure.invalidAnswer }
        return code
    }

    private static func randomToken() -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        precondition(status == errSecSuccess, "No random bytes")
        return base64Url(Data(bytes))
    }

    private static func base64Url(_ data: Data) -> String {
        data.base64EncodedString().replacing("+", with: "-").replacing("/", with: "_").replacing("=", with: "")
    }
}
