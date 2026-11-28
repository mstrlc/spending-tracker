package dev.spendingtracker.shared.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class OrderItemKind {
    @SerialName("item") ITEM,
    @SerialName("shipping") SHIPPING,
    /** A payment or handling fee. */
    @SerialName("fee") FEE,
    /** Negative: a voucher, a member discount, a discount on one item. */
    @SerialName("discount") DISCOUNT,
}

/**
 * An e-shop order read from the shop's email. [totalMinor] is what the shop charged in [currency]; the items'
 * amounts may differ from it by rounding. While its bank row ([bankRowId]) is pending, the order fills that row's
 * split draft; once the row becomes an expense, [expenseId] is that expense and the items stay with it.
 */
@Serializable
data class Order(
    val id: String,
    val shop: String,
    val number: String,
    val orderedOn: LocalDate,
    val totalMinor: Long,
    val currency: String,
    val merchant: String,
    val items: List<OrderItem>,
    val bankRowId: String?,
    /**
     * The expense that paid it: the one its row became, or one it was matched to directly ([linkedToExpense]). Paid
     * by several (one card payment entered as an expense per category), the first of [expenseIds].
     */
    val expenseId: String?,
    /** Matched by hand, so the matcher leaves it alone. */
    val matchedByHand: Boolean,
    /** Pending rows it could be, the likeliest first; empty once matched. */
    val candidates: List<BankRowRef>,
    val version: Int,
    /** Matched to an already filed expense rather than through a pending row. */
    val linkedToExpense: Boolean = false,
    /** Every expense that paid it: one, or several adding up to it. */
    val expenseIds: List<String> = emptyList(),
    /** When the shop's email said it was cancelled: it was never paid, so it's matched to nothing. */
    val cancelledOn: LocalDate? = null,
    /** Expenses already filed it could be, when no pending row is: the likeliest first; empty once matched. */
    val expenseCandidates: List<OrderExpenseCandidate> = emptyList(),
    /**
     * Once it has an expense: that expense's lines as its items say (grouped by category and whose, scaled to the
     * expense's amount), for "Split by items". Empty otherwise.
     */
    val split: List<ExpenseLineInput> = emptyList(),
)

/** An expense an order could belong to: its date, amount (in the household's currency) and merchant. */
@Serializable
data class OrderExpenseCandidate(val id: String, val date: LocalDate, val amountMinor: Long, val merchant: String)

/**
 * One line of an order, [amountMinor] its total in the order's currency. [assigned] says whether [categoryId] and
 * [paidByUserId] were decided (by a person or from earlier orders): a null whose on an assigned item is joint.
 * [imageUrl] is the product's picture from the shop's email (an https address on the shop's site), when it had one.
 */
@Serializable
data class OrderItem(
    val id: String,
    val kind: OrderItemKind,
    val name: String,
    val quantity: Double,
    val amountMinor: Long,
    val categoryId: String?,
    val paidByUserId: String?,
    val assigned: Boolean,
    val imageUrl: String? = null,
    /** Of an order paid by several expenses, the one this line fell to (each expense is what its lines add up to). */
    val expenseId: String? = null,
)

/**
 * An order as a parser read it, for `POST /orders`: what an email parser produces, and what anything else reading
 * orders (a mailbox watcher, another shop's export) sends. [shop] names the parser (e.g. "alza") and with [number]
 * identifies the order: sending it again replaces its items, keeping what was decided about items of the same name.
 */
@Serializable
data class OrderInput(
    val shop: String,
    val number: String,
    val orderedOn: LocalDate,
    val totalMinor: Long,
    val currency: String,
    val merchant: String = "",
    val items: List<OrderItemInput>,
    /** The text it was read from, kept to read again later. */
    val raw: String? = null,
)

@Serializable
data class OrderItemInput(
    val name: String,
    val amountMinor: Long,
    val quantity: Double = 1.0,
    val kind: OrderItemKind = OrderItemKind.ITEM,
    /** The product's picture in the email: an https address. */
    val imageUrl: String? = null,
)

/** An order's email as a whole `.eml` file (MIME), or the text of one pasted from a mail app. */
@Serializable
data class OrderEmailInput(val email: String)

/** Where each item goes: by item id, its category and whose (null for joint). Items left out stay as they are. */
@Serializable
data class OrderItemsInput(val items: List<OrderItemAssignment>, val version: Int)

@Serializable
data class OrderItemAssignment(val itemId: String, val categoryId: String?, val paidByUserId: String?)

/** Matches an order to a pending [row] by hand, or with null unmatches it (and the matcher then leaves it alone). */
@Serializable
data class MatchOrder(val row: BankRowRef?, val version: Int, val expenseId: String? = null)
