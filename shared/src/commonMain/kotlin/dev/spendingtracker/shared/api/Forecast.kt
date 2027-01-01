package dev.spendingtracker.shared.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class PlannedKind {
    @SerialName("income") INCOME,
    @SerialName("expense") EXPENSE,
}

/**
 * Money expected to come or go: once on [date], or every [intervalMonths] months from it through [lastDate]. Amounts
 * are positive minor units of the household currency, income as it arrives (after tax).
 */
@Serializable
data class PlannedItem(
    val id: String,
    val kind: PlannedKind,
    val name: String,
    val amountMinor: Long,
    val date: LocalDate,
    /** 1, 2, 3, 6 or 12; null for once. */
    val intervalMonths: Int?,
    val lastDate: LocalDate?,
    /** Whose it is; null for joint. */
    val ownerUserId: String?,
    /** The goal an expense is paid from. */
    val goalId: String?,
    val notes: String,
    val version: Int,
)

/** Body for creating and updating a planned item; [version] is required when updating. */
@Serializable
data class PlannedItemInput(
    val kind: PlannedKind,
    val name: String,
    val amountMinor: Long,
    val date: LocalDate,
    val intervalMonths: Int? = null,
    val lastDate: LocalDate? = null,
    val ownerUserId: String? = null,
    val goalId: String? = null,
    val notes: String = "",
    val version: Int? = null,
)

/** One month's projection. The running month holds only what is still to come. */
@Serializable
data class ForecastMonth(
    /** YYYY-MM. */
    val month: String,
    /** Planned income. */
    val incomeMinor: Long,
    /** Recurring payments due. */
    val recurringMinor: Long,
    /** Everyday spending, as in a typical month without its recurring payments. */
    val otherSpendingMinor: Long,
    /** Money usually put into assets and loan repayments. */
    val investedMinor: Long,
    /** Planned expenses. */
    val plannedMinor: Long,
    /** What credit cards are owed today, paid off in the running month; 0 in the others. */
    val cardsMinor: Long,
    /** Money at hand at the month's end. */
    val endMinor: Long,
    /** About two times in three the month should end between these; null with too little history to tell. */
    val lowMinor: Long?,
    val highMinor: Long?,
    /** What the goals claim by then, if their monthly plans are kept. */
    val goalsMinor: Long,
    /** What no goal claims, negative when the plans ask for more than there will be. */
    val freeMinor: Long,
)

/** How a goal fares in the forecast, when every goal's plan is kept and higher priorities are served first. */
@Serializable
data class GoalForecast(
    val goalId: String,
    val name: String,
    /** The first month its whole target is there, within the forecast. */
    val reachedMonth: String?,
    /** The first month there isn't enough money for what it claims. */
    val shortMonth: String?,
    /** The most it is short by in any month; 0 when it never is. */
    val shortMinor: Long,
)

/** What's left to pay of a goal's budget line that has a due date, counted as a planned expense paid from the goal. */
@Serializable
data class ForecastGoalPayment(val goalId: String, val goalName: String, val lineId: String, val name: String, val date: LocalDate, val amountMinor: Long)

@Serializable
data class Forecast(
    /** Money at hand today; null (with no [months]) while no balance is known. */
    val startMinor: Long?,
    /** The running month, then as many as asked for. */
    val months: List<ForecastMonth>,
    /** In the goals' own order: the highest priority first. */
    val goals: List<GoalForecast>,
    /** The first month the goals claim more than there is. */
    val shortMonth: String?,
    /** The first month money at hand runs out altogether. */
    val emptyMonth: String?,
    /** What a full month's [ForecastMonth.otherSpendingMinor] is, and how many past months it comes from. */
    val otherSpendingMinor: Long,
    val basedOnMonths: Int,
    /** By date. */
    val planned: List<PlannedItem>,
    /** From the goals' budgets, by date; overdue ones count in the running month. */
    val goalPayments: List<ForecastGoalPayment>,
)
