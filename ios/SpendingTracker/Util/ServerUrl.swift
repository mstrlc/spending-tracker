import Foundation

/**
 * Normalizes a server URL the user typed: trims whitespace and trailing slashes, and adds a scheme when missing, with
 * the same rules as the Android app: `https://`, but plain `http://` for this machine, so local development works without
 * typing it. A URL that has a scheme is only trimmed.
 */
func normalizeServerUrl(_ raw: String) -> String {
    var url = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    while url.hasSuffix("/") { url.removeLast() }
    if url.contains("://") { return url }
    let host = URLComponents(string: "http://\(url)")?.host ?? url
    let isLocal = ["localhost", "127.0.0.1", "::1", "[::1]"].contains(host)
    return "\(isLocal ? "http" : "https")://\(url)"
}
