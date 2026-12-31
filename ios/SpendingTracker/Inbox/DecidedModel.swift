import Foundation
import Observation
import Shared

/** What one decision did: a bank row, or the rows that were filed as one record together, such as both sides of a transfer. */
struct DecidedItem: Equatable, Identifiable {
    let rows: [BankRow]

    /** The one that stands for all: the outgoing side of a transfer. */
    var row: BankRow { rows.first { $0.amountMinor < 0 } ?? rows[0] }
    var id: String { row.id }
    var title: String { row.outcomeLabel.flatMap { $0.isEmpty ? nil : $0 } ?? row.title }
    /** Putting it back also deletes what was made from it. */
    var hasRecord: Bool { row.outcome != .skipped }

    /** When it was decided, to the second: "2026-12-31T12:00:05". The server's times are in UTC, so they sort as text. */
    var decidedAt: String { Self.second(row.decidedAt) }
    var decidedOn: Day? { (try? Date(decidedAt + "Z", strategy: .iso8601)).map { Day(containing: $0) } }

    /** The decisions among `rows` since `start`, latest first. */
    static func items(of rows: [BankRow], since start: Date) -> [DecidedItem] {
        let recent = rows.filter { second($0.decidedAt) >= second(start.formatted(.iso8601)) }
        // One request files its rows at one moment. Rows added to a record at another time were another decision.
        let groups = Dictionary(grouping: recent) { row in
            let record = row.expenseId ?? row.incomeId ?? row.transferId ?? row.settlementId ?? row.contributionId
            return record.map { "\($0) \(row.decidedAt ?? "")" } ?? row.id
        }
        return groups.values.map(DecidedItem.init).sorted { ($0.decidedAt, $0.id) > ($1.decidedAt, $1.id) }
    }

    private static func second(_ timestamp: String?) -> String { String((timestamp ?? "").prefix(19)) }
}

/** What was decided lately, by a person or by a rule, to put back a mistake noticed after the Inbox stopped offering undo. */
@Observable
final class DecidedModel {
    enum State: Equatable {
        case loading
        case ready([DecidedItem])
        case failed(String)
    }

    private(set) var state = State.loading
    private(set) var problem: String?
    private(set) var isPuttingBack = false

    let inbox: InboxModel

    /** How far back decisions are listed. */
    static let days = 7
    /** The server filters by the bank's day, and a row may have waited long before it was decided. */
    private static let rowDays = 90

    init(inbox: InboxModel) {
        self.inbox = inbox
    }

    func load(now: Date = .now) async {
        problem = nil
        await reload(now: now)
    }

    private func reload(now: Date = .now) async {
        if case .failed = state { state = .loading }
        func ago(_ days: Int) -> Date { Calendar.current.date(byAdding: .day, value: -days, to: now)! }
        do {
            let rows = try await inbox.session.backend.decided(
                householdId: inbox.household.id, since: Day(containing: ago(Self.rowDays))
            )
            state = .ready(DecidedItem.items(of: rows, since: ago(Self.days)))
        } catch {
            guard let message = inbox.session.message(for: error, fallback: "Could not load what was decided.") else { return }
            if case .ready = state { problem = message } else { state = .failed(message) }
        }
    }

    func putBack(_ item: DecidedItem) async {
        guard !isPuttingBack else { return }
        isPuttingBack = true
        defer { isPuttingBack = false }
        problem = nil
        do {
            try await inbox.putBack(item.rows.map(\.ref))
        } catch let error as ApiFailure where error.isOutOfDate {
            // Changed or put back on another device: the reload shows it as it is.
        } catch {
            problem = inbox.session.message(for: error, fallback: "Could not put it back.")
        }
        await reload()
    }
}
