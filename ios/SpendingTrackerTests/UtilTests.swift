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
}
