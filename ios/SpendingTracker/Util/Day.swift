import Foundation
import Shared

/** A calendar date without a time, as the API has it; its `description` is YYYY-MM-DD. */
nonisolated struct Day: Hashable, Comparable, CustomStringConvertible {
    let year: Int
    /** 1–12. */
    let month: Int
    let day: Int

    init(year: Int, month: Int, day: Int) {
        self.year = year
        self.month = month
        self.day = day
    }

    init(_ date: Kotlinx_datetimeLocalDate) {
        self.init(year: Int(date.year), month: Int(date.month.ordinal) + 1, day: Int(date.day))
    }

    /** The day `date` falls on by this device's clock. */
    init(containing date: Date, timeZone: TimeZone = .current) {
        let parts = Self.calendar(timeZone).dateComponents([.year, .month, .day], from: date)
        self.init(year: parts.year!, month: parts.month!, day: parts.day!)
    }

    static var today: Day { Day(containing: .now) }

    /** The same date for the shared client. */
    var shared: Kotlinx_datetimeLocalDate { Kotlinx_datetimeLocalDate(year: Int32(year), month: Int32(month), day: Int32(day)) }

    var inMonth: Month { Month(year: year, number: month) }

    /** Noon of this day on the device's clock, for a date picker: no clock change can move it to another day. */
    func date(timeZone: TimeZone = .current) -> Date {
        Self.calendar(timeZone).date(from: DateComponents(year: year, month: month, day: day, hour: 12))!
    }

    var description: String { "\(inMonth)-\(day < 10 ? "0" : "")\(day)" }

    /** "Thu 29 Oct" in the user's language and order. */
    func title(locale: Locale = .current) -> String {
        date().formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated).locale(locale))
    }

    static func < (a: Day, b: Day) -> Bool {
        (a.year, a.month, a.day) < (b.year, b.month, b.day)
    }

    private static func calendar(_ timeZone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }
}
