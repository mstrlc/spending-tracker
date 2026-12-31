import Foundation
import Shared
import Testing
@testable import SpendingTracker

struct BankProblemTests {
    private let now = try! Date("2026-12-31T12:00:00Z", strategy: .iso8601)

    private func kinds(_ connection: BankConnection, synced: String? = "2026-12-31T05:00:00.123456Z", nextSync: String? = "2027-01-01T05:00:00Z") -> [BankProblem.Kind] {
        BankProblem.problems(
            in: .fake([connection], nextSync: nextSync), feeds: [.fake(account: "a", connection: "c1", synced: synced)], now: now
        ).map(\.kind)
    }

    @Test func accessThatEndedNeedsConnectingAgain() {
        #expect(kinds(.fake("c1", .expired)) == [.lapsed])
        #expect(kinds(.fake("c1", .revoked)) == [.lapsed])
        // The server marks it only at the next sync.
        #expect(kinds(.fake(expires: "2026-12-31T11:00:00.5Z")) == [.lapsed])
    }

    @Test func aWorkingBankIsNoProblem() {
        #expect(kinds(.fake(expires: "2027-03-01T00:00:00Z")).isEmpty)
        // Connecting hasn't finished, or the first sync hasn't run.
        #expect(kinds(.fake("c1", .pending)).isEmpty)
        #expect(kinds(.fake(), synced: nil).isEmpty)
    }

    @Test func aDayWithoutSyncingIsLeftToHealButThreeAreNot() {
        #expect(kinds(.fake(), synced: "2026-12-30T05:00:00Z").isEmpty)
        #expect(kinds(.fake(), synced: "2026-12-28T12:00:00Z") == [.behind(since: Day(year: 2026, month: 12, day: 28))])
        // Nobody syncs it daily, so being behind is how it's set up.
        #expect(kinds(.fake(), synced: "2026-12-28T12:00:00Z", nextSync: nil).isEmpty)
    }

    @Test func aConnectionReplacedByANewOneIsForgotten() {
        let banks = BankConnections.fake([.fake("old", .expired), .fake("c1")])
        let feeds = [BankFeed.fake(account: "a", connection: "c1", synced: "2026-12-31T05:00:00Z")]
        #expect(BankProblem.problems(in: banks, feeds: feeds, now: now).isEmpty)
    }

    @Test func theInboxListsThem() async {
        let backend = FakeBackend()
        backend.banks = (.fake([.fake("c1", .revoked)]), [.fake(account: "a", connection: "c1")])
        let model = InboxModel(session: makeSession(backend), household: .fake())
        await model.load()
        #expect(model.bankProblems.map(\.bank) == ["KB"])
        #expect(model.openCount == 0)
    }
}
