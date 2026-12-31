import Foundation
import Observation

/** A calendar month; its `description` is the API's YYYY-MM. */
nonisolated struct Month: Hashable, CustomStringConvertible {
    let year: Int
    /** 1–12. */
    let number: Int

    init(year: Int, number: Int) {
        self.year = year
        self.number = number
    }

    /** The month `date` falls in on this device's clock (always the Gregorian calendar, whatever the device uses). */
    init(containing date: Date, timeZone: TimeZone = .current) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        self.init(year: calendar.component(.year, from: date), number: calendar.component(.month, from: date))
    }

    static var current: Month { Month(containing: .now) }

    var description: String { String(format: "%04d-%02d", locale: Locale(identifier: "en_US_POSIX"), year, number) }

    func shifted(by months: Int) -> Month {
        let index = year * 12 + number - 1 + months
        return Month(year: index / 12, number: index % 12 + 1)
    }

    var firstDay: Day { Day(year: year, month: number, day: 1) }
    var lastDay: Day {
        let isLeap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        return Day(year: year, month: number, day: [31, isLeap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][number - 1])
    }

    /** "November 2026" in the user's language. */
    func title(locale: Locale = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        guard let date = calendar.date(from: DateComponents(year: year, month: number, day: 1, hour: 12)) else { return description }
        let formatter = DateFormatter()
        formatter.locale = locale
        formatter.calendar = calendar
        formatter.timeZone = .gmt
        formatter.dateFormat = "LLLL yyyy"
        let text = formatter.string(from: date)
        return text.prefix(1).uppercased(with: locale) + text.dropFirst()
    }
}

/** The month being looked at, shared by the tabs that show one. */
@Observable
final class MonthPager {
    var month: Month

    init(_ month: Month = .current) {
        self.month = month
    }
}
