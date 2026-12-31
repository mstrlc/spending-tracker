import Foundation
import Security
import Shared

/**
 * The bearer token in the Keychain, on this device only and never part of a backup or iCloud. It's readable only while
 * the device is unlocked, unless reminders are on: they look at the Inbox while it's locked too.
 * It's stored under the server it belongs to, so a token is never sent to another server.
 *
 * The shared client calls the `__` methods (Kotlin's suspend functions, as Swift implements them) from its own threads;
 * the Keychain is safe to use from any.
 */
nonisolated final class KeychainTokenStore: TokenStore, Sendable {
    private static let service = "dev.spendingtracker.ios.session"
    private let server: String

    init(server: String) {
        self.server = server
    }

    private var item: [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: Self.service, kSecAttrAccount: server]
    }

    func read() -> String? {
        var query = item
        query[kSecReturnData] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func save(_ token: String) throws {
        delete()
        var attributes = item
        attributes[kSecValueData] = Data(token.utf8)
        attributes[kSecAttrAccessible] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        let status = SecItemAdd(attributes as CFDictionary, nil)
        guard status == errSecSuccess else { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }

    /** "While locked" still means after the first unlock since the device started. */
    func setReadableWhileLocked(_ readable: Bool) {
        let access = readable ? kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly : kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        SecItemUpdate(item as CFDictionary, [kSecAttrAccessible: access] as CFDictionary)
    }

    func delete() {
        SecItemDelete(item as CFDictionary)
    }

    func __get(completionHandler: @escaping (String?, (any Error)?) -> Void) {
        completionHandler(read(), nil)
    }

    func __set(token: String, completionHandler: @escaping ((any Error)?) -> Void) {
        do {
            try save(token)
            completionHandler(nil)
        } catch {
            completionHandler(error)
        }
    }

    func __clear(completionHandler: @escaping ((any Error)?) -> Void) {
        delete()
        completionHandler(nil)
    }
}
