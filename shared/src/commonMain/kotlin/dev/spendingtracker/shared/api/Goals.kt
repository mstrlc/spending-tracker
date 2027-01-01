package dev.spendingtracker.shared.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class GoalStatus {
    /** Claims the money assigned to it. */
    @SerialName("active") ACTIVE,
    /** Finished or given up: kept for the record, its money is free again. */
    @SerialName("done") DONE,
}

@Serializable
enum class GoalPriority {
    @SerialName("high") HIGH,
    @SerialName("normal") NORMAL,
    @SerialName("low") LOW,
}

/** How a goal stands on the day asked about. */
@Serializable
enum class GoalHealth {
    /** At least the target is assigned. */
    @SerialName("reached") REACHED,
    /** The planned monthly amount gets there by the target date. */
    @SerialName("on_track") ON_TRACK,
    /** The planned monthly amount is too little to get there by the target date. */
    @SerialName("behind") BEHIND,
    /** The target date passed before the target was reached. */
    @SerialName("overdue") OVERDUE,
    /** Nothing to judge by: no target date, no monthly plan, or no typical month to work the target out from. */
    @SerialName("open") OPEN,
    /** The goal is done. */
    @SerialName("done") DONE,
}

/** Part of an account's balance that is meant for a goal; a null [accountId] is money at hand in general. */
@Serializable
data class GoalAllocation(val accountId: String?, val amountMinor: Long)

/** An expense that paid for a [GoalLine]; [amountMinor] has its refunds taken off. */
@Serializable
data class GoalExpense(val expenseId: String, val date: LocalDate, val merchant: String, val amountMinor: Long)

/** A part of a goal's budget, like a wedding's photographer. */
@Serializable
data class GoalLine(
    val id: String,
    val name: String,
    /** The most it may cost. */
    val plannedMinor: Long,
    /** The price agreed, once there is one. */
    val agreedMinor: Long?,
    /** When what's left of it has to be paid. */
    val dueDate: LocalDate?,
    /** Nothing more will be paid. */
    val settled: Boolean,
    val notes: String,
    val version: Int,
    /** What its [expenses] add up to. */
    val paidMinor: Long,
    /** What it will cost in all: the agreed price, or the planned one without it, or what was paid if that's more or it's settled. */
    val expectedMinor: Long,
    /** Newest first. */
    val expenses: List<GoalExpense>,
)

/** Body for creating and updating a budget line; [version] is required when updating. */
@Serializable
data class GoalLineInput(
    val name: String,
    val plannedMinor: Long,
    val agreedMinor: Long? = null,
    val dueDate: LocalDate? = null,
    val settled: Boolean = false,
    val notes: String = "",
    val version: Int? = null,
)

/** The budget line an expense pays for; null takes it off the one it's on. */
@Serializable
data class GoalExpenseInput(val lineId: String?)

/**
 * Something the household saves for. Its money stays in the accounts: [allocations] say which parts of their balances
 * were put aside for it. What its budget [lines] paid is drawn from them, and [claims] are what's left. Amounts are
 * minor units of the household currency.
 */
@Serializable
data class Goal(
    val id: String,
    val name: String,
    val status: GoalStatus,
    val priority: GoalPriority,
    /** The amount to reach; worked out from [targetMonths] when that is set, null while there is no typical month. */
    val targetMinor: Long?,
    /** Set when the target is this many months of the household's typical spending. */
    val targetMonths: Int?,
    val targetDate: LocalDate?,
    /** What the household plans to put aside for it each month; 0 without a plan. */
    val monthlyMinor: Long,
    /** Whose it is; null for joint. */
    val ownerUserId: String?,
    val notes: String,
    val version: Int,
    val allocations: List<GoalAllocation>,
    /** What was put towards it: the [allocations]' sum, or [paidMinor] when more than that was paid. */
    val savedMinor: Long,
    /** What was paid for it already. */
    val paidMinor: Long,
    /** The parts of balances it still claims: [allocations] less what was paid. Empty for a done goal. */
    val claims: List<GoalAllocation>,
    /** Its budget, in the order the lines were added; may be empty. */
    val lines: List<GoalLine>,
    /** What is still missing, 0 once reached; null without a target. */
    val remainingMinor: Long?,
    /** What it takes each month to get there by the target date; null without a date ahead or anything missing. */
    val neededMonthlyMinor: Long?,
    /** The month (YYYY-MM) the planned monthly amount gets there; null without a plan or anything missing. */
    val expectedMonth: String?,
    val health: GoalHealth,
)

/**
 * Body for creating and updating a goal; [version] is required when updating. Exactly one of [targetMinor] and
 * [targetMonths] is set. [allocations] replace the ones there were, at most one per account.
 */
@Serializable
data class GoalInput(
    val name: String,
    val targetMinor: Long? = null,
    val targetMonths: Int? = null,
    val targetDate: LocalDate? = null,
    val monthlyMinor: Long = 0,
    val status: GoalStatus = GoalStatus.ACTIVE,
    val priority: GoalPriority = GoalPriority.NORMAL,
    val ownerUserId: String? = null,
    val notes: String = "",
    val allocations: List<GoalAllocation> = emptyList(),
    val version: Int? = null,
)

/** An account money can be assigned from, with how much of it active goals claim. */
@Serializable
data class GoalAccount(
    val accountId: String,
    /** Null when neither the bank nor a balance check says what it holds. */
    val valueMinor: Long?,
    val assignedMinor: Long,
    /** What no goal claims, negative when they claim more than it holds; null without a value. */
    val freeMinor: Long?,
)

@Serializable
data class GoalsOverview(
    /** Active goals first, by priority, then target date, then name; done ones last. */
    val goals: List<Goal>,
    /** Money at hand, as on the overview: current, savings and cash accounts, and savings. Null while nothing says. */
    val liquidMinor: Long?,
    /** What active goals claim. */
    val assignedMinor: Long,
    /** Money at hand no goal claims, negative when more is assigned than there is. */
    val unassignedMinor: Long?,
    /** What the active goals that aren't reached plan to take each month, together. */
    val monthlyMinor: Long,
    /** The household's typical month's spending, which targets in months are worked out from. */
    val typicalSpendingMinor: Long?,
    val accounts: List<GoalAccount>,
)
