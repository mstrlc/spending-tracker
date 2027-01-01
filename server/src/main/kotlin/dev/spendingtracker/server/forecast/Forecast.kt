package dev.spendingtracker.server.forecast

import dev.spendingtracker.server.overview.shift
import dev.spendingtracker.server.recurring.dueDate
import dev.spendingtracker.shared.api.ForecastMonth
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.number
import kotlinx.datetime.yearMonth
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.uuid.Uuid

// Pure calculations behind the forecast, kept apart from the database so the rules can be tested directly.

/** Something due on [first] and, with an [intervalMonths], every so many months from it through [last]. */
data class Dues(
    val amountMinor: Long,
    val first: LocalDate,
    val intervalMonths: Int?,
    val last: LocalDate? = null,
    /** Should have been paid by now and wasn't: counted in the running month. */
    val overdue: Boolean = false,
) {
    /** The date it falls on in [month], if it does. */
    fun dateIn(month: YearMonth): LocalDate? {
        val apart = monthsApart(first.yearMonth, month)
        val date = when {
            apart == 0 -> first
            apart < 0 || intervalMonths == null || apart % intervalMonths != 0 -> return null
            else -> dueDate(first, intervalMonths, apart / intervalMonths)
        }
        return date.takeIf { last == null || it <= last }
    }
}

data class PlannedOut(val dues: Dues, val goalId: Uuid? = null)

/**
 * What a goal claims: [savedMinor] put towards it now and [monthlyMinor] more at each coming month, up to [targetMinor],
 * less the [paidMinor] of it that already left the accounts.
 */
data class GoalPlan(val id: Uuid, val targetMinor: Long?, val savedMinor: Long, val monthlyMinor: Long, val paidMinor: Long = 0)

data class ForecastInputs(
    val today: LocalDate,
    val startMinor: Long,
    /** Owed on credit cards, as a positive amount. */
    val cardsMinor: Long = 0,
    val otherSpendingMinor: Long = 0,
    /** How much a month's spending usually strays from the average (its standard deviation). */
    val spreadMinor: Long? = null,
    val investingMinor: Long = 0,
    val investedThisMonthMinor: Long = 0,
    val recurring: List<Dues> = emptyList(),
    /** Recurring charges that were due by today and may still come. */
    val awaitedMinor: Long = 0,
    val income: List<Dues> = emptyList(),
    val planned: List<PlannedOut> = emptyList(),
    /** The ones to serve first come first. */
    val goals: List<GoalPlan> = emptyList(),
)

data class GoalOutcome(val id: Uuid, val reachedMonth: YearMonth?, val shortMonth: YearMonth?, val shortMinor: Long)

data class Projection(val months: List<ForecastMonth>, val goals: List<GoalOutcome>)

/**
 * Money at hand at the end of the running month and of the [count] after it. The running month takes only what is
 * still ahead of [ForecastInputs.today]: dues after it, and everyday spending for the days left. A goal's first
 * monthly amount goes in next month, as on the Goals page. Where the goals claim more than there is, the earlier
 * ones in the list get theirs first.
 */
fun project(input: ForecastInputs, count: Int): Projection {
    val current = input.today.yearMonth
    val daysLeft = (current.numberOfDays - input.today.day).toDouble() / current.numberOfDays
    val spent = input.goals.associateTo(mutableMapOf()) { it.id to it.paidMinor }
    val reached = mutableMapOf<Uuid, YearMonth>()
    val short = mutableMapOf<Uuid, YearMonth>()
    val shortBy = mutableMapOf<Uuid, Long>()
    var balance = input.startMinor

    val months = (0..count).map { i ->
        val month = current.shift(i)
        val share = if (i == 0) daysLeft else 1.0
        fun List<Dues>.total() = filter { dues -> if (dues.overdue) i == 0 else dues.dateIn(month)?.let { it > input.today } == true }.sumOf { it.amountMinor }

        val income = input.income.total()
        val recurring = input.recurring.total() + if (i == 0) input.awaitedMinor else 0L
        val other = (input.otherSpendingMinor * share).roundToLong()
        val invested = if (i == 0) (input.investingMinor - input.investedThisMonthMinor).coerceAtLeast(0) else input.investingMinor
        val planned = input.planned.map { it.dues }.total()
        val cards = if (i == 0) input.cardsMinor else 0L
        balance += income - recurring - other - invested - planned - cards

        for (goal in input.goals) {
            spent[goal.id] = (spent[goal.id] ?: 0L) + input.planned.filter { it.goalId == goal.id }.map { it.dues }.total()
        }
        var left = balance.coerceAtLeast(0)
        val claims = input.goals.sumOf { goal ->
            val byPlan = goal.savedMinor + goal.monthlyMinor * i
            val putAside = if (goal.targetMinor == null) byPlan else maxOf(goal.savedMinor, minOf(goal.targetMinor, byPlan))
            val claim = (putAside - spent.getValue(goal.id)).coerceAtLeast(0)
            val funded = minOf(claim, left)
            left -= funded
            if (funded < claim) {
                short.getOrPut(goal.id) { month }
                shortBy[goal.id] = maxOf(shortBy[goal.id] ?: 0L, claim - funded)
            } else if (goal.targetMinor != null && putAside >= goal.targetMinor) {
                reached.getOrPut(goal.id) { month }
            }
            claim
        }
        // Each month strays on its own, so the uncertainty grows with the square root of the months.
        val stray = input.spreadMinor?.let { (it * sqrt(daysLeft + i)).roundToLong() }
        ForecastMonth(
            month = month.toString(),
            incomeMinor = income,
            recurringMinor = recurring,
            otherSpendingMinor = other,
            investedMinor = invested,
            plannedMinor = planned,
            cardsMinor = cards,
            endMinor = balance,
            lowMinor = stray?.let { balance - it },
            highMinor = stray?.let { balance + it },
            goalsMinor = claims,
            freeMinor = balance - claims,
        )
    }
    return Projection(months, input.goals.map { GoalOutcome(it.id, reached[it.id], short[it.id], shortBy[it.id] ?: 0L) })
}

/** A recurring payment's merchant over some past months: what it was paid, and what its schedule accounts for. */
data class PastRecurring(val spentMinor: Long, val expectedMinor: Long, val anchor: LocalDate, val intervalMonths: Int)

/**
 * An average month's spending over [months] without what recurring payments took, as those are projected on their own.
 * From each merchant at most what its schedule expected is taken out, so other purchases there still count; over the
 * months together rather than one by one, so a charge that slipped into the next month isn't missed.
 */
fun otherSpending(totalMinor: Long, months: List<YearMonth>, recurring: List<PastRecurring>): Long {
    if (months.isEmpty()) return 0
    val scheduled = recurring.sumOf { payment ->
        // The anchor is often the latest charge, so the schedule reaches back before it too.
        val dues = months.count { monthsApart(payment.anchor.yearMonth, it).mod(payment.intervalMonths) == 0 }
        minOf(payment.spentMinor, payment.expectedMinor * dues).coerceAtLeast(0)
    }
    return ((totalMinor - scheduled).toDouble() / months.size).roundToLong().coerceAtLeast(0)
}

private const val MIN_MONTHS_FOR_SPREAD = 3

/** The standard deviation of monthly totals; null with fewer than [MIN_MONTHS_FOR_SPREAD]. */
fun spread(totals: List<Long>): Long? {
    if (totals.size < MIN_MONTHS_FOR_SPREAD) return null
    val mean = totals.average()
    return sqrt(totals.sumOf { (it - mean) * (it - mean) } / (totals.size - 1)).roundToLong()
}

/** The middle value: what is usually invested in a month, whatever a one-off purchase in another one was. */
fun median(values: List<Long>): Long {
    if (values.isEmpty()) return 0
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
}

private fun monthsApart(from: YearMonth, to: YearMonth): Int = (to.year - from.year) * 12 + to.month.number - from.month.number
