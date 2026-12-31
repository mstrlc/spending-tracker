import Foundation
import Shared
import Testing
@testable import SpendingTracker

struct DecidedModelTests {
    private let now = try! Date("2026-12-31T12:00:00Z", strategy: .iso8601)

    private func makeModel(_ backend: FakeBackend) async -> DecidedModel {
        let session = makeSession(backend)
        session.open(.fake(), hasOthers: false)
        let model = DecidedModel(inbox: InboxModel(session: session, household: .fake()))
        await model.load(now: now)
        return model
    }

    private func items(_ model: DecidedModel) -> [DecidedItem] {
        if case .ready(let items) = model.state { items } else { [] }
    }

    @Test func listsTheLastWeeksDecisionsLatestFirst() async {
        let backend = FakeBackend()
        backend.onDecided = { [
            .decided("old", record: "x0", at: "2026-12-24T11:59:59Z"),
            .decided("a", record: "x1", at: "2026-12-30T10:00:00.5Z"),
            .decided("b", .skipped, at: "2026-12-31T10:00:00Z", label: nil),
        ] }
        let model = await makeModel(backend)
        #expect(items(model).map(\.id) == ["b", "a"])
        #expect(items(model).map(\.title) == ["LIDL", "Lidl"])
        // Rows can wait for long before they're decided.
        #expect(backend.decidedSince == Day(year: 2026, month: 10, day: 2))
    }

    @Test func bothSidesOfATransferGoBackTogether() async {
        let backend = FakeBackend()
        backend.onDecided = { [
            .decided("in", .transfer, record: "t1", amount: 5_000), .decided("out", .transfer, record: "t1", amount: -5_000, version: 3),
        ] }
        let model = await makeModel(backend)
        #expect(items(model).map(\.id) == ["out"])
        backend.onDecided = { [] }
        await model.putBack(items(model)[0])
        #expect(backend.unfiled == [[BankRowRef(id: "in", version: 2), BankRowRef(id: "out", version: 3)]])
        #expect(items(model).isEmpty)
        #expect(model.inbox.content != nil)
    }

    @Test func rowsAddedToARecordLaterAreADecisionOfTheirOwn() async {
        let backend = FakeBackend()
        backend.onDecided = { [.decided("a", at: "2026-12-30T10:00:00Z"), .decided("b", at: "2026-12-31T10:00:00Z")] }
        #expect(items(await makeModel(backend)).map(\.id) == ["b", "a"])
    }

    @Test func puttingBackWhatChangedElsewhereJustReloads() async {
        let backend = FakeBackend()
        backend.onDecided = { [.decided("a")] }
        let model = await makeModel(backend)
        backend.onDecided = { [] }
        backend.undoFilingResult = .failure(ApiFailure(status: 409, code: "version_conflict"))
        await model.putBack(items(model)[0])
        #expect(items(model).isEmpty)
        #expect(model.problem == nil)
    }

    @Test func aFailureKeepsTheListAndSaysSo() async {
        let backend = FakeBackend()
        // Decided now, as the reload after putting back looks from today.
        backend.onDecided = { [.decided("a", at: Date.now.formatted(.iso8601))] }
        let model = await makeModel(backend)
        backend.undoFilingResult = .failure(offline)
        await model.putBack(items(model)[0])
        #expect(items(model).map(\.id) == ["a"])
        #expect(model.problem != nil)
    }

    @Test func puttingBackWhatWasJustFiledEndsTheOfferToUndoIt() async {
        let backend = FakeBackend()
        backend.onInbox = { [.fake("a")] }
        let model = await makeModel(backend)
        await model.inbox.load()
        await model.inbox.file(FilingDraft(row: .fake("a"), pair: nil, content: model.inbox.content!, currency: "CZK"))
        #expect(model.inbox.lastFiled != nil)
        await model.putBack(DecidedItem(rows: [.decided("a")]))
        #expect(model.inbox.lastFiled == nil)
    }

    @Test func reasonsToSkipStartWithTheRowsOwn() async {
        let model = await makeModel(FakeBackend())
        await model.inbox.load()
        func reasons(_ row: BankRow) -> [String] {
            FilingDraft(row: row, pair: nil, content: model.inbox.content!, currency: "CZK").skipReasons
        }
        #expect(reasons(.fake(hint: "A top-up")).first == "A top-up")
        #expect(reasons(.fake(hint: "Paid back")).count == reasons(.fake()).count)
        #expect(reasons(.fake()).first == "Between own accounts")
    }
}
