import Foundation
import Testing
@testable import SpendingTracker

@MainActor
struct UtilTests {
    @Test(arguments: [
        ("spend.example.com", "https://spend.example.com"),
        (" example.com/api/ ", "https://example.com/api"),
        ("localhost:8080", "http://localhost:8080"),
        ("127.0.0.1:8080", "http://127.0.0.1:8080"),
        ("[::1]:8080", "http://[::1]:8080"),
        ("localhost.example.com", "https://localhost.example.com"),
        ("http://192.168.0.8:9090/", "http://192.168.0.8:9090"),
    ])
    func normalizesServerUrls(raw: String, expected: String) {
        #expect(normalizeServerUrl(raw) == expected)
    }

    @Test func monthsShiftAcrossYears() {
        #expect(Month(year: 2026, number: 1).shifted(by: -1).description == "2025-12")
        #expect(Month(year: 2026, number: 12).shifted(by: 1).description == "2027-01")
        #expect(Month(year: 2026, number: 6).shifted(by: -18).description == "2024-12")
    }

    @Test func theCurrentMonthFollowsTheTimeZone() throws {
        let date = try Date("2026-11-30T23:30:00Z", strategy: .iso8601)
        #expect(Month(containing: date, timeZone: .gmt).description == "2026-11")
        #expect(Month(containing: date, timeZone: try #require(TimeZone(identifier: "Europe/Prague"))).description == "2026-12")
    }

    @Test func monthTitlesUseTheUsersLanguage() {
        let month = Month(year: 2026, number: 11)
        #expect(month.title(locale: Locale(identifier: "en_GB")) == "November 2026")
        #expect(month.title(locale: Locale(identifier: "cs_CZ")) == "Listopad 2026")
    }

    @Test func amountsKeepTheCurrencysPrecision() {
        let uk = Locale(identifier: "en_GB")
        #expect(Money.format(12_990, "EUR", locale: uk) == "€129.90")
        #expect(Money.format(-5, "EUR", locale: uk) == "-€0.05")
        #expect(Money.formatAmount(130, "JPY", locale: uk) == "130")
        #expect(Money.formatAmount(1_299_050, "CZK", locale: uk) == "12,990.50")
        // Beyond what a Double holds exactly.
        #expect(Money.formatAmount(9_007_199_254_740_993, "CZK", locale: uk) == "90,071,992,547,409.93")
    }

    @Test(arguments: [
        ("129.90", 12_990), ("129,9", 12_990), ("129", 12_900), ("129,", 12_900), ("-45.5", -4_550), ("1 299,50", 129_950),
        ("1\u{a0}299,50", 129_950), ("0.01", 1),
    ] as [(String, Int64)])
    func readsAmounts(text: String, minor: Int64) {
        #expect(Money.parse(text, "CZK") == minor)
    }

    @Test(arguments: ["", "abc", "1.234", ".5", "1.2.3", "--1", "12345678901234567890", "٣"])
    func refusesWhatIsNotAnAmount(text: String) {
        #expect(Money.parse(text, "CZK") == nil)
    }

    @Test func currenciesWithoutMinorUnitsTakeNoDecimals() {
        #expect(Money.parse("130", "JPY") == 130)
        #expect(Money.parse("1.5", "JPY") == nil)
    }

    @Test(arguments: ["en_GB", "cs_CZ"])
    func editableTextReadsBackTheSame(locale: String) {
        let text = Money.inputText(129_905, "CZK", locale: Locale(identifier: locale))
        #expect(text == (locale == "cs_CZ" ? "1299,05" : "1299.05"))
        #expect(Money.parse(text, "CZK") == 129_905)
    }

    @Test func monthsKnowTheirDays() {
        #expect(Month(year: 2026, number: 10).firstDay.description == "2026-10-01")
        #expect(Month(year: 2026, number: 10).lastDay.description == "2026-10-31")
        #expect(Month(year: 2028, number: 2).lastDay.day == 29)
        #expect(Month(year: 2100, number: 2).lastDay.day == 28)
    }

    @Test func daysSurviveTheSharedClientAndTheDatePicker() throws {
        let day = Day(year: 2026, month: 3, day: 29)
        #expect(Day(day.shared) == day)
        #expect(day.shared.description() == day.description)
        // Clocks change in Prague on this day.
        let prague = try #require(TimeZone(identifier: "Europe/Prague"))
        #expect(Day(containing: day.date(timeZone: prague), timeZone: prague) == day)
    }
}
