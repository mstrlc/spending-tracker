import Foundation

/** Formatting for amounts, which the API always gives in minor units (cents, haléře). */
enum Money {
    /** Number of minor-unit digits for a currency (2 for EUR, 0 for JPY). */
    static func fractionDigits(_ currency: String) -> Int {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.currencyCode = currency
        return formatter.maximumFractionDigits
    }

    /** With the currency, like "129,90 Kč". */
    static func format(_ amountMinor: Int64, _ currency: String, locale: Locale = .current) -> String {
        decimal(amountMinor, currency).formatted(
            .currency(code: currency).precision(.fractionLength(fractionDigits(currency))).locale(locale)
        )
    }

    /** Without it, in the currency's precision, for lists where the currency is clear. */
    static func formatAmount(_ amountMinor: Int64, _ currency: String, locale: Locale = .current) -> String {
        decimal(amountMinor, currency).formatted(.number.precision(.fractionLength(fractionDigits(currency))).locale(locale))
    }

    /**
     * Reads input like "129.90", "129,9", "-45" or "1 299,50" into minor units; nil when it isn't a number, has more
     * decimals than the currency or is too big. The same rules as the web's `parseMoney`.
     */
    static func parse(_ input: String, _ currency: String) -> Int64? {
        let digits = fractionDigits(currency)
        let compact = String(input.filter { !$0.isWhitespace && $0 != "'" })
        guard let match = compact.wholeMatch(of: /(-?)([0-9]+)(?:[.,]([0-9]*))?/) else { return nil }
        let fraction = match.3 ?? ""
        guard fraction.count <= digits else { return nil }
        return Int64(match.1 + match.2 + fraction + String(repeating: "0", count: digits - fraction.count))
    }

    /** Back to editable text, without grouping and with the user's decimal separator: 12990 CZK is "129.90". */
    static func inputText(_ amountMinor: Int64, _ currency: String, locale: Locale = .current) -> String {
        decimal(amountMinor, currency).formatted(
            .number.precision(.fractionLength(fractionDigits(currency))).grouping(.never).locale(locale)
        )
    }

    private static func decimal(_ amountMinor: Int64, _ currency: String) -> Decimal {
        // Exact: a Decimal shifted by the currency's digits, never a Double.
        Decimal(sign: amountMinor < 0 ? .minus : .plus, exponent: -fractionDigits(currency), significand: Decimal(amountMinor.magnitude))
    }
}
