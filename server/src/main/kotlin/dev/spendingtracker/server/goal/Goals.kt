package dev.spendingtracker.server.goal

import dev.spendingtracker.server.overview.shift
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

private fun monthsUntil(from: LocalDate, to: LocalDate): Int = (to.year - from.year) * 12 + to.month.number - from.month.number

private fun ceilDiv(a: Long, b: Long): Long = (a + b - 1) / b
