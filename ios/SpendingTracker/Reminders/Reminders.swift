import Foundation
import Observation
import Shared

/** What reminders need from iOS: permission, a notification, the icon's badge and time in the background. */
protocol ReminderSystem {
    func permission() async -> ReminderPermission
    /** Shows iOS's question the first time; later it answers what was picked then. */
    func askPermission() async -> Bool
    /** Whether the user lets this app refresh in the background. */
    var canCheckInBackground: Bool { get }
    /** Replaces the last one of its kind. A nil `date` is now. */
    func remind(_ reminder: Reminder, count: Int, at date: Date?) async
    /** Whether one is waiting for its time. */
    func isWaiting(_ reminder: Reminder) async -> Bool
    /** Takes it away, shown or still to come. */
    func clear(_ reminder: Reminder)
    func setBadge(_ count: Int)
    /** Asks iOS to run `Reminders.check` some time after `date`. */
    func scheduleCheck(after date: Date)
    func cancelCheck()
}

enum ReminderPermission: Equatable {
    case notAsked, allowed, denied
}

/** The kinds of reminder; each has at most one notification. */
nonisolated enum Reminder: String, CaseIterable {
    /** New rows to decide. */
    case rows
    /** Banks whose rows no longer come. */
    case banks
}

/**
 * Tells about new bank rows to decide while the app is closed: iOS lets the app look at the Inbox now and then, and a
 * notification says when something came, or when a bank stopped sending. Off until it's turned on. It speaks once about each thing, so nobody's nagged
 * about what they leave, and never at night.
 */
@Observable
final class Reminders {
    private enum Key {
        static let isOn = "remindersOn"
        static let household = "reminderHousehold"
        static let currency = "reminderCurrency"
        static let seen = "reminderSeenRows"
        static let announced = "reminderAnnouncedRows"
        /** Bank problems seen or told about, while they last. */
        static let banks = "reminderKnownBankProblems"

        static let known = [seen, announced, banks]
    }

    /** iOS mostly waits longer; asking more often doesn't bring the banks' daily rows sooner. */
    private static let interval: TimeInterval = 3 * 3600
    private static let wakingHours = 9..<21

    private(set) var isOn: Bool
    /** Turned on here, but not allowed in the system's settings. */
    private(set) var isBlocked = false
    /** A reminder was tapped: the Inbox should come up. */
    var opensInbox = false

    @ObservationIgnored private let system: ReminderSystem
    @ObservationIgnored private let settings: UserDefaults
    @ObservationIgnored private let calendar: Calendar

    init(system: ReminderSystem, settings: UserDefaults = .standard, calendar: Calendar = .current) {
        self.system = system
        self.settings = settings
        self.calendar = calendar
        isOn = settings.bool(forKey: Key.isOn)
    }

    var canCheckInBackground: Bool { system.canCheckInBackground }

    /** `openIds`: the rows on screen now, which need no reminder. */
    func turnOn(session: SessionStore, openIds: [String]) async {
        guard await system.askPermission() else {
            isBlocked = true
            return
        }
        isBlocked = false
        setOn(true)
        session.backend.keepLoginReadableWhileLocked(true)
        saw(openIds)
        scheduleCheck()
    }

    func turnOff(session: SessionStore) {
        setOn(false)
        isBlocked = false
        session.backend.keepLoginReadableWhileLocked(false)
        silence()
    }

    /** `household` is on screen: it's the one to look after from now on. */
    func opened(_ household: Household, session: SessionStore) async {
        if settings.string(forKey: Key.household) != household.id {
            for key in Key.known { settings.removeObject(forKey: key) }
        }
        settings.set(household.id, forKey: Key.household)
        settings.set(household.currency, forKey: Key.currency)
        guard isOn else { return }
        // A new login is stored as readable only while unlocked.
        session.backend.keepLoginReadableWhileLocked(true)
        scheduleCheck()
        await refreshPermission()
    }

    /** Permission can be given or taken in the system's settings, while the app is away. */
    func refreshPermission() async {
        let permission = await system.permission()
        isBlocked = isOn ? permission != .allowed : isBlocked && permission == .denied
    }

    /** The user has the app open with these rows to decide. */
    func saw(_ openIds: [String]) {
        guard isOn else { return }
        settings.set(openIds, forKey: Key.seen)
        settings.removeObject(forKey: Key.announced)
        system.clear(.rows)
        system.setBadge(openIds.count)
    }

    /** The user has these bank problems on screen. */
    func saw(_ problems: [BankProblem]) {
        guard isOn else { return }
        settings.set(problems.map(\.id), forKey: Key.banks)
        system.clear(.banks)
    }

    /** Nobody's logged in, so there's nothing to remind of. The switch stays as it was for the next login. */
    func loggedOut() {
        for key in [Key.household, Key.currency] + Key.known { settings.removeObject(forKey: key) }
        silence()
    }

    func scheduleCheck(now: Date = .now) {
        guard isOn, settings.string(forKey: Key.household) != nil else { return }
        system.scheduleCheck(after: now + Self.interval)
    }

    /** Looks at the Inbox from the background, and reminds when there's something nobody has seen or been told of. */
    func check(backend: Backend, now: Date = .now) async {
        // First, so a check that fails or is cut short isn't the last one.
        scheduleCheck(now: now)
        guard isOn, backend.hasToken, let household = settings.string(forKey: Key.household) else { return }
        let currency = settings.string(forKey: Key.currency) ?? ""
        guard let content = try? await InboxModel.Content.load(from: backend, householdId: household, now: now), !Task.isCancelled else { return }
        await checkRows(content, currency: currency, now: now)
        await checkBanks(content.bankProblems, now: now)
    }

    private func checkRows(_ content: InboxModel.Content, currency: String, now: Date) async {
        let open = InboxItem.items(of: content, currency: currency, today: Day(containing: now, timeZone: calendar.timeZone))
            .filter { $0.status != .waiting }
            .map(\.id)
        system.setBadge(open.count)
        guard !open.isEmpty else {
            system.clear(.rows)
            return
        }
        // One still waiting for the morning is written again, as its number may have changed.
        let announced = await system.isWaiting(.rows) ? [] : settings.stringArray(forKey: Key.announced) ?? []
        let known = Set(announced + (settings.stringArray(forKey: Key.seen) ?? []))
        guard !known.isSuperset(of: open) else { return }
        await system.remind(.rows, count: open.count, at: morning(ifNight: now))
        settings.set(open, forKey: Key.announced)
    }

    private func checkBanks(_ problems: [BankProblem], now: Date) async {
        let known = Set(settings.stringArray(forKey: Key.banks) ?? [])
        let ids = problems.map(\.id)
        // Only those that last are remembered, so one that comes back is told about again.
        settings.set(ids, forKey: Key.banks)
        guard !ids.isEmpty else {
            system.clear(.banks)
            return
        }
        // One still waiting for the morning is written again, as its number may have changed.
        let isWaiting = await system.isWaiting(.banks)
        guard isWaiting || !known.isSuperset(of: ids) else { return }
        await system.remind(.banks, count: ids.count, at: morning(ifNight: now))
    }

    /** The next morning when `now` is at night, otherwise nil. */
    private func morning(ifNight now: Date) -> Date? {
        guard !Self.wakingHours.contains(calendar.component(.hour, from: now)) else { return nil }
        return calendar.nextDate(after: now, matching: DateComponents(hour: Self.wakingHours.lowerBound), matchingPolicy: .nextTime)
    }

    private func setOn(_ on: Bool) {
        isOn = on
        settings.set(on, forKey: Key.isOn)
    }

    private func silence() {
        system.cancelCheck()
        Reminder.allCases.forEach(system.clear)
        system.setBadge(0)
    }
}
