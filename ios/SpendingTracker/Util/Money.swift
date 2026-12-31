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

    private static func decimal(_ amountMinor: Int64, _ currency: String) -> Decimal {
        // Exact: a Decimal shifted by the currency's digits, never a Double.
        Decimal(sign: amountMinor < 0 ? .minus : .plus, exponent: -fractionDigits(currency), significand: Decimal(amountMinor.magnitude))
    }
}
