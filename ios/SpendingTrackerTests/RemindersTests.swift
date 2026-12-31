import Foundation
import Shared
import Testing
@testable import SpendingTracker

private final class FakeReminderSystem: ReminderSystem {
    var allows = true
    var current = ReminderPermission.allowed
    var canCheckInBackground = true
    var waiting: Set<Reminder> = []
    private(set) var reminded: [(kind: Reminder, count: Int, at: Date?)] = []
    private(set) var cleared: [Reminder] = []
    private(set) var badge: Int?
    private(set) var nextCheck: Date?

    func permission() async -> ReminderPermission { current }
    func askPermission() async -> Bool { allows }
    func remind(_ reminder: Reminder, count: Int, at date: Date?) async { reminded.append((reminder, count, date)) }
    func isWaiting(_ reminder: Reminder) async -> Bool { waiting.contains(reminder) }
    func clear(_ reminder: Reminder) { cleared.append(reminder) }
    func setBadge(_ count: Int) { badge = count }
    func scheduleCheck(after date: Date) { nextCheck = date }
    func cancelCheck() { nextCheck = nil }
}

struct RemindersTests {
    private let system = FakeReminderSystem()
    private let settings = emptySettings()
    private let backend = FakeBackend()
    private let noon = try! Date("2026-12-31T12:00:00Z", strategy: .iso8601)

    private func makeReminders() -> Reminders {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        return Reminders(system: system, settings: settings, calendar: calendar)
    }

    /** Turned on with the rows `seen` on screen. */
    private func turnedOn(seen: [String] = []) async -> Reminders {
        backend.hasToken = true
        let session = makeSession(backend)
        let reminders = makeReminders()
        await reminders.opened(.fake(), session: session)
        await reminders.turnOn(session: session, openIds: seen)
        return reminders
    }

    @Test func newRowsAreAnnouncedOnce() async {
        let reminders = await turnedOn(seen: ["a"])
        backend.onInbox = { [.fake("a"), .fake("b")] }
        await reminders.check(backend: backend, now: noon)
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.map(\.count) == [2])
        #expect(system.reminded.first?.at == nil)
        #expect(system.badge == 2)
    }

    @Test func rowsAlreadySeenAreOnlyInTheBadge() async {
        let reminders = await turnedOn(seen: ["a", "b"])
        backend.onInbox = { [.fake("a")] }
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.isEmpty)
        #expect(system.badge == 1)
    }

    @Test func atNightItWaitsForTheMorningWithTheLatestNumber() async throws {
        let reminders = await turnedOn()
        let night = try Date("2026-12-31T23:30:00Z", strategy: .iso8601)
        backend.onInbox = { [.fake("a")] }
        await reminders.check(backend: backend, now: night)
        system.waiting = [.rows]
        backend.onInbox = { [.fake("a"), .fake("b")] }
        await reminders.check(backend: backend, now: night + 3600)
        let morning = try Date("2027-01-01T09:00:00Z", strategy: .iso8601)
        #expect(system.reminded.map(\.count) == [1, 2])
        #expect(system.reminded.map(\.at) == [morning, morning])
    }

    @Test func nothingLeftTakesTheReminderAway() async {
        let reminders = await turnedOn()
        backend.onInbox = { [.fake("a")] }
        await reminders.check(backend: backend, now: noon)
        let before = system.cleared.filter { $0 == .rows }.count
        backend.onInbox = { [] }
        await reminders.check(backend: backend, now: noon)
        #expect(system.cleared.filter { $0 == .rows }.count == before + 1)
        #expect(system.badge == 0)
    }

    @Test func aFailedCheckStillAsksForTheNext() async {
        let reminders = await turnedOn(seen: ["a"])
        backend.onInbox = { throw offline }
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.isEmpty)
        #expect(system.badge == 1)
        #expect(system.nextCheck == noon + 3 * 3600)
    }

    @Test func aBankThatStoppedIsToldAboutOnceUntilItHappensAgain() async {
        let reminders = await turnedOn()
        let working = (connections: BankConnections.fake([.fake()]), feeds: [BankFeed.fake(account: "a", connection: "c1", synced: "2026-12-31T05:00:00Z")])
        let lapsed = (connections: BankConnections.fake([.fake("c1", .expired)]), feeds: working.feeds)
        backend.banks = lapsed
        await reminders.check(backend: backend, now: noon)
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.map(\.kind) == [.banks])
        backend.banks = working
        await reminders.check(backend: backend, now: noon)
        #expect(system.cleared.last == .banks)
        backend.banks = lapsed
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.map(\.kind) == [.banks, .banks])
    }

    @Test func aBankProblemSeenInTheInboxNeedsNoReminder() async {
        let reminders = await turnedOn()
        reminders.saw([BankProblem(connectionId: "c1", bank: "KB", kind: .lapsed)])
        backend.banks = (.fake([.fake("c1", .expired)]), [.fake(account: "a", connection: "c1")])
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.isEmpty)
    }

    @Test func offItNeverLooks() async {
        let reminders = await turnedOn()
        reminders.turnOff(session: makeSession(backend))
        backend.onInbox = { [.fake("a")] }
        await reminders.check(backend: backend, now: noon)
        #expect(system.reminded.isEmpty)
        #expect(system.nextCheck == nil)
        #expect(system.badge == 0)
    }

    @Test func theLoginIsReadableWhileLockedOnlyWhenOn() async {
        let session = makeSession(backend)
        let reminders = makeReminders()
        await reminders.opened(.fake(), session: session)
        #expect(!backend.readableWhileLocked)
        await reminders.turnOn(session: session, openIds: [])
        #expect(backend.readableWhileLocked)
        reminders.turnOff(session: session)
        #expect(!backend.readableWhileLocked)
    }

    @Test func aNoToNotificationsLeavesItOffAndSaysSo() async {
        system.allows = false
        let reminders = await turnedOn()
        #expect(!reminders.isOn)
        #expect(reminders.isBlocked)
        #expect(!backend.readableWhileLocked)
        system.current = .allowed
        await reminders.refreshPermission()
        #expect(!reminders.isBlocked)
    }

    @Test func permissionTakenAwayLaterSaysSo() async {
        let reminders = await turnedOn()
        system.current = .denied
        await reminders.refreshPermission()
        #expect(reminders.isOn)
        #expect(reminders.isBlocked)
    }

    @Test func loggingOutStopsUntilTheNextLogin() async {
        let reminders = await turnedOn()
        reminders.loggedOut()
        #expect(system.nextCheck == nil)
        #expect(system.badge == 0)
        reminders.scheduleCheck()
        #expect(system.nextCheck == nil)
        // The switch is remembered, also by the app's next start.
        await makeReminders().opened(.fake(), session: makeSession(backend))
        #expect(system.nextCheck != nil)
    }

    @Test func theKeychainKeepsTheTokenWhenItsAccessChanges() throws {
        let store = KeychainTokenStore(server: "https://reminders.test")
        defer { store.delete() }
        try store.save("made-up")
        store.setReadableWhileLocked(true)
        #expect(store.read() == "made-up")
        store.setReadableWhileLocked(false)
        #expect(store.read() == "made-up")
    }
}
