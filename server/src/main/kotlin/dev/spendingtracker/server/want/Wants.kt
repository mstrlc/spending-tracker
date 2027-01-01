package dev.spendingtracker.server.want

import dev.spendingtracker.shared.api.ForecastMonth
import dev.spendingtracker.shared.api.WantFit

// Whether something fits beside the goals, kept apart from the database so the rules can be tested directly.

data class Fit(val fit: WantFit, val month: String? = null)

/**
 * Money no goal claims: [todayMinor] now and at the end of each of [months], the running one first. Buying something
 * takes its price from every month after it too, so what can be spent is the least that's free from then on.
 */
class FreeMoney(private val todayMinor: Long, private val months: List<ForecastMonth>) {
    private val lowest: ForecastMonth? = months.minByOrNull { it.freeMinor }

    /** What can be spent today without leaving the goals short later. */
    val nowMinor: Long = minOf(todayMinor, lowest?.freeMinor ?: todayMinor).coerceAtLeast(0)

    /** The month that allows less than today does, if one does. */
    val lowestMonth: String? = lowest?.takeIf { it.freeMinor < todayMinor }?.month

    fun fits(priceMinor: Long): Fit {
        if (priceMinor <= nowMinor) return Fit(WantFit.NOW)
        // The last month it doesn't fit in: from the one after it on, it does.
        val from = months.indexOfLast { it.freeMinor < priceMinor } + 1
        return months.getOrNull(from)?.let { Fit(WantFit.LATER, it.month) } ?: Fit(WantFit.NOT_WITHIN_YEAR)
    }
}
