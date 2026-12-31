import Foundation
import Shared

/** A connected bank whose new rows no longer come, which otherwise looks the same as having nothing to decide. */
nonisolated struct BankProblem: Hashable, Identifiable {
    enum Kind: Hashable {
        /** The bank no longer gives access: someone has to connect it again. */
        case lapsed
        /** Nothing has been read since that day, though the server tries daily. */
        case behind(since: Day)
    }

    let connectionId: String
    let bank: String
    let kind: Kind

    /** Stays the same while the problem does, so it's told about once. */
    var id: String {
        switch kind {
        case .lapsed: "\(connectionId) lapsed"
        case .behind: "\(connectionId) behind"
        }
    }

    var message: String {
        switch kind {
        case .lapsed: "\(bank) stopped sharing new bank rows. Connect it again in the web app."
        case .behind(let day): "\(bank) hasn't synced since \(day.title()), so rows may be missing. The web app says why."
        }
    }

    /** One failed sync mostly heals by the next day. As long as on the web (`web/src/inbox/syncStatus.ts`). */
    private static let patience: TimeInterval = 2 * 24 * 3600

    static func problems(in banks: BankConnections, feeds: [BankFeed], now: Date = .now) -> [BankProblem] {
        guard banks.configured else { return [] }
        return banks.connections.compactMap { connection in
            // Connecting a bank again moves its feeds to the new connection; the old one no longer matters.
            let feeds = feeds.filter { $0.connectionId == connection.id }
            guard !feeds.isEmpty else { return nil }
            func problem(_ kind: Kind) -> BankProblem {
                BankProblem(connectionId: connection.id, bank: connection.institutionName, kind: kind)
            }
            switch connection.status {
            case .expired, .revoked: return problem(.lapsed)
            case .active: break
            default: return nil
            }
            if let expires = date(connection.consentExpiresAt), expires <= now { return problem(.lapsed) }
            // Without a daily sync it's only as fresh as someone's last press of the button.
            guard banks.nextSyncAt != nil, let oldest = feeds.compactMap({ date($0.lastSyncedAt) }).min(),
                  now.timeIntervalSince(oldest) > patience else { return nil }
            return problem(.behind(since: Day(containing: oldest)))
        }
    }

    /** The server's timestamps are in UTC with a varying number of decimals, which the parser doesn't take. */
    private static func date(_ timestamp: String?) -> Date? {
        timestamp.flatMap { try? Date($0.prefix(19) + "Z", strategy: .iso8601) }
    }
}
