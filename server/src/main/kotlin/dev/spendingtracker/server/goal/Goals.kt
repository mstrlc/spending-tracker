package dev.spendingtracker.server.goal

import dev.spendingtracker.server.overview.shift
import dev.spendingtracker.shared.api.GoalAllocation
import dev.spendingtracker.shared.api.GoalHealth
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.number
import kotlinx.datetime.yearMonth

// Pure calculations behind the goals, kept apart from the database so the rules can be tested directly.

data class GoalProgress(
    val remainingMinor: Long?,
    val neededMonthlyMinor: Long?,
    val expectedMonth: YearMonth?,
    val health: GoalHealth,
)

// Further off than this, an expected month says "never" rather than when.
private const val MAX_MONTHS_AHEAD = 1200L

/**
 * How a goal with [savedMinor] of [targetMinor] stands on [today]. Money goes in once a month, so the months left are
 * the calendar months between today's and the target date's: from January 2027 to January 2031 there are 48, and a date
 * within this month leaves one. On track means [monthlyMinor] covers what each of them has to bring.
 */
fun goalProgress(targetMinor: Long?, savedMinor: Long, monthlyMinor: Long, targetDate: LocalDate?, done: Boolean, today: LocalDate): GoalProgress {
    val remaining = targetMinor?.let { (it - savedMinor).coerceAtLeast(0) }
    if (done) return GoalProgress(remaining, null, null, GoalHealth.DONE)
    if (remaining == null) return GoalProgress(null, null, null, GoalHealth.OPEN)
    if (remaining == 0L) return GoalProgress(0, null, null, GoalHealth.REACHED)
    val expected = if (monthlyMinor > 0) {
        ceilDiv(remaining, monthlyMinor).takeIf { it <= MAX_MONTHS_AHEAD }?.let { today.yearMonth.shift(it.toInt()) }
    } else {
        null
    }
    if (targetDate == null) return GoalProgress(remaining, null, expected, GoalHealth.OPEN)
    if (targetDate < today) return GoalProgress(remaining, null, expected, GoalHealth.OVERDUE)
    val needed = ceilDiv(remaining, monthsUntil(today, targetDate).coerceAtLeast(1).toLong())
    val health = when {
        monthlyMinor == 0L -> GoalHealth.OPEN
        monthlyMinor >= needed -> GoalHealth.ON_TRACK
        else -> GoalHealth.BEHIND
    }
    return GoalProgress(remaining, needed, expected, health)
}

/**
 * What a budget line will cost in all: the agreed price, or the planned one while there is none; what was [paidMinor]
 * when that is already more, or when nothing else will be paid.
 */
fun expectedCost(plannedMinor: Long, agreedMinor: Long?, paidMinor: Long, settled: Boolean): Long =
    if (settled) paidMinor else maxOf(agreedMinor ?: plannedMinor, paidMinor)

/** Money that left [accountId] (null when the expense doesn't say) for a goal. */
data class GoalPayment(val accountId: String?, val amountMinor: Long)

/**
 * What [allocations] still claim once [payments] are made from them. A payment takes from its own account's part first,
 * as that balance went down, then from money at hand in general, then from the other parts, the largest first. Paid
 * beyond all of them, it came from money that was never assigned.
 */
fun drawDown(allocations: List<GoalAllocation>, payments: List<GoalPayment>): List<GoalAllocation> {
    val left = allocations.associateTo(LinkedHashMap()) { it.accountId to it.amountMinor }
    fun take(accountId: String?, amount: Long): Long {
        val taken = minOf(left[accountId] ?: 0L, amount)
        if (taken > 0) left[accountId] = left.getValue(accountId) - taken
        return amount - taken
    }
    val byAccount = payments.groupBy { it.accountId }.mapValues { (_, list) -> list.sumOf { it.amountMinor } }
    // A refund beyond what its account paid makes up for the others.
    var rest = byAccount.entries.sumOf { (account, amount) -> if (account != null && amount > 0) take(account, amount) else amount }
    for (account in listOf(null) + allocations.sortedByDescending { it.amountMinor }.map { it.accountId }) {
        if (rest > 0) rest = take(account, rest)
    }
    return allocations.map { it.copy(amountMinor = left.getValue(it.accountId)) }.filter { it.amountMinor > 0 }
}

private fun monthsUntil(from: LocalDate, to: LocalDate): Int = (to.year - from.year) * 12 + to.month.number - from.month.number

private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b
