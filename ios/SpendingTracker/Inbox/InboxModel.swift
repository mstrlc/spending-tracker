import Foundation
import Observation
import Shared

/** One thing to decide in the Inbox: a bank row, or both rows of a transfer or settlement. */
struct InboxItem: Equatable, Identifiable {
    enum Status: Equatable {
        /** One tap files it. */
        case ready
        /** Someone should look first, for the reason given. */
        case look(String)
        /** The other side should still come. */
        case waiting
    }

    let draft: FilingDraft
    let status: Status

    var id: String { draft.row.id }
    var isExactTransfer: Bool { status == .ready && draft.isExactTransfer }

    init(draft: FilingDraft, today: Day = .today) {
        self.draft = draft
        status = draft.isWaiting(today: today) ? .waiting : (draft.problem ?? draft.doubt).map { .look($0) } ?? .ready
    }

    /**
     * The rows with each move of money between accounts as one item, in the rows' order. Two rows belong together only when
     * each is the other's best candidate, like on the web (`web/src/inbox/moves.ts`).
     */
    static func items(of content: InboxModel.Content, currency: String, today: Day = .today) -> [InboxItem] {
        let byId = Dictionary(content.rows.map { ($0.id, $0) }) { first, _ in first }
        var taken: Set<String> = []
        return content.rows.compactMap { row in
            guard taken.insert(row.id).inserted else { return nil }
            let kind = FilingDraft.suggestedKind(row)
            var pair: BankRow?
            if kind == .transfer || kind == .settlement,
               let other = row.suggestion?.transferCandidates.first.flatMap({ byId[$0.rowId] }),
               FilingDraft.suggestedKind(other) == kind, other.suggestion?.transferCandidates.first?.rowId == row.id,
               taken.insert(other.id).inserted {
                pair = other
            }
            return InboxItem(draft: FilingDraft(row: row, pair: pair, content: content, currency: currency), today: today)
        }
    }
}

/**
 * The bank rows waiting to be filed. Filing goes to the server at once, so nothing is lost when the app is left; the last
 * one can be put back for a while.
 */
@Observable
final class InboxModel {
    struct Content: Equatable {
        var rows: [BankRow]
        let categories: [Shared.Category]
        let accounts: [Account]
        let members: [Member]
        let assets: [Asset]
        /** Accounts a bank reports, so both sides of a transfer between them arrive. */
        let readAccountIds: Set<String>
        /** Banks whose rows no longer come. */
        var bankProblems: [BankProblem] = []

        static func load(from backend: Backend, householdId: String, now: Date = .now) async throws -> Content {
            let feeds = try await backend.bankFeeds(householdId: householdId)
            return Content(
                rows: try await backend.inbox(householdId: householdId),
                categories: try await backend.categories(householdId: householdId),
                accounts: try await backend.accounts(householdId: householdId),
                members: try await backend.members(householdId: householdId),
                assets: try await backend.assets(householdId: householdId),
                readAccountIds: Set(feeds.map(\.accountId)),
                bankProblems: BankProblem.problems(in: try await backend.bankConnections(householdId: householdId), feeds: feeds, now: now)
            )
        }

        func owner(of accountId: String) -> String? { accounts.first { $0.id == accountId }?.ownerUserId }
        func accountName(_ id: String?) -> String { accounts.first { $0.id == id }?.name ?? "Unknown account" }
        func memberName(_ id: String?) -> String { members.first { $0.userId == id }?.displayName ?? "Joint" }
    }

    enum State: Equatable {
        case loading
        case ready(Content)
        case failed(String)
    }

    struct Filed: Equatable {
        let label: String
        let rows: [BankRowRef]
    }

    private(set) var state = State.loading { didSet { makeItems() } }
    /** What was filed last and can still be put back. */
    private(set) var lastFiled: Filed?
    private(set) var problem: String?
    /** Rows on their way to the server: off the list already. */
    private var sending: Set<String> = []
    private var allItems: [InboxItem] = []

    let household: Household
    @ObservationIgnored let session: SessionStore
    @ObservationIgnored private let undoTime: Duration
    @ObservationIgnored private var undoTimer: Task<Void, Never>?
    /** Counts loads and filings, so an answer from before the latest of them is dropped. */
    @ObservationIgnored private var revision = 0

    init(session: SessionStore, household: Household, undoTime: Duration = .seconds(10)) {
        self.session = session
        self.household = household
        self.undoTime = undoTime
    }

    var content: Content? {
        if case .ready(let content) = state { content } else { nil }
    }

    var items: [InboxItem] { allItems.filter { item in !item.draft.rows.contains { sending.contains($0.id) } } }
    /** Things to decide, without the ones that just need time. */
    var openIds: [String] { items.filter { $0.status != .waiting }.map(\.id) }
    var bankProblems: [BankProblem] { content?.bankProblems ?? [] }
    /** What the tab's badge says. */
    var openCount: Int { openIds.count }
    var exactTransfers: [InboxItem] { items.filter(\.isExactTransfer) }

    private func makeItems() {
        allItems = content.map { InboxItem.items(of: $0, currency: household.currency) } ?? []
    }

    func load() async {
        problem = nil
        await reload()
    }

    /** Leaves `problem` alone, so a load after a failure doesn't hide what went wrong. */
    private func reload() async {
        revision += 1
        let current = revision
        if case .failed = state { state = .loading }
        do {
            let content = try await Content.load(from: session.backend, householdId: household.id)
            if current == revision { state = .ready(content) }
        } catch {
            guard current == revision, let message = session.message(for: error, fallback: "Could not load the Inbox.") else { return }
            if case .ready = state { problem = message } else { state = .failed(message) }
        }
    }

    /** Files `draft`; false when it should be tried again. */
    @discardableResult
    func file(_ draft: FilingDraft) async -> Bool {
        guard let filing = draft.filing else { return false }
        return await send([(draft.rows, filing)]) { _ in label(of: draft) }
    }

    /** Files the draft's row as the same thing as a record that's already there. */
    func link(_ draft: FilingDraft, to duplicate: DuplicateCandidate) async -> Bool {
        let filing: Filing = duplicate.record == .income ? .existingIncome(id: duplicate.id) : .existingExpense(id: duplicate.id)
        return await send([([draft.row], filing)]) { _ in "Linked to \(duplicate.label.isEmpty ? draft.row.title : duplicate.label)" }
    }

    /** Skips the draft's rows, whatever they were going to be. */
    @discardableResult
    func skip(_ draft: FilingDraft, reason: String) async -> Bool {
        var draft = draft
        draft.kind = .skip
        draft.reason = reason
        return await file(draft)
    }

    /** Files every transfer whose two sides say the same amount. */
    func confirmTransfers() async {
        let filings = exactTransfers.compactMap { item in item.draft.filing.map { (item.draft.rows, $0) } }
        await send(filings) { $0 == 1 ? "Added a transfer" : "Added \($0) transfers" }
    }

    /** `label` says what was done, given how many of `filings` were. */
    @discardableResult
    private func send(_ filings: [(rows: [BankRow], filing: Filing)], label: (Int) -> String) async -> Bool {
        let ids = Set(filings.flatMap { $0.rows.map(\.id) })
        // A second tap, or a sheet still open on a row that's being filed.
        guard !ids.isEmpty, sending.isDisjoint(with: ids) else { return false }
        problem = nil
        sending.formUnion(ids)
        revision += 1
        var filed: [BankRow] = []
        var filedCount = 0
        var outOfDate: [BankRow] = []
        var failure: (any Error)?
        for (rows, filing) in filings {
            do {
                try await session.backend.file(householdId: household.id, rows: rows.map(\.ref), as: filing)
                filed += rows
                filedCount += 1
            } catch let error as ApiFailure where error.isOutOfDate {
                // Mostly filed on the web or another phone already. The reload brings back what still needs deciding.
                outOfDate += rows
            } catch {
                failure = error
                break
            }
        }
        if var content {
            let gone = Set((filed + outOfDate).map(\.id))
            content.rows.removeAll { gone.contains($0.id) }
            revision += 1
            state = .ready(content)
        }
        sending.subtract(ids)
        if !filed.isEmpty { offerUndo(Filed(label: label(filedCount), rows: filed.map { BankRowRef(id: $0.id, version: $0.version + 1) })) }
        if let failure { problem = session.message(for: failure, fallback: "Could not file it.") }
        // Filing one row teaches the server about the others. After a failure, it says what really happened.
        if sending.isEmpty { Task { await reload() } }
        return failure == nil
    }

    func undo() async {
        guard let filed = lastFiled else { return }
        settleUndo()
        problem = nil
        do {
            try await session.backend.undoFiling(householdId: household.id, rows: filed.rows)
        } catch let error as ApiFailure where error.isOutOfDate {
            // Said out loud: the row doesn't come back, or came back without this.
            problem = "Couldn't undo: it was changed on another device since."
        } catch {
            problem = session.message(for: error, fallback: "Could not put it back.")
        }
        await reload()
    }

    /** Puts rows back that were decided a while ago. */
    func putBack(_ rows: [BankRowRef]) async throws {
        try await session.backend.undoFiling(householdId: household.id, rows: rows)
        // The offer to undo the same thing has nothing left to do.
        if let lastFiled, lastFiled.rows.contains(where: { filed in rows.contains { $0.id == filed.id } }) { settleUndo() }
        await load()
    }

    private func offerUndo(_ filed: Filed) {
        settleUndo()
        lastFiled = filed
        undoTimer = Task {
            try? await Task.sleep(for: undoTime)
            if !Task.isCancelled { lastFiled = nil }
        }
    }

    private func settleUndo() {
        undoTimer?.cancel()
        undoTimer = nil
        lastFiled = nil
    }

    private func label(of draft: FilingDraft) -> String {
        switch draft.kind {
        case .expense: "Added \(draft.merchant.isEmpty ? draft.row.title : draft.merchant)"
        case .income, .deduction: "Added \(draft.source.isEmpty ? draft.row.title : draft.source)"
        case .transfer: "Added a transfer"
        case .settlement: "Added a settlement"
        case .contribution: "Added an investment"
        case .skip: "Skipped \(draft.row.title)"
        }
    }
}
